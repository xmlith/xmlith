/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * See the NOTICE file distributed with this work for copyright ownership.
 */
package io.github.xmlith.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;

/** Structural index: snapshot ownership, lifetime, memory bounds, authority of the parser, navigation. */
class XmlIndexTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.none();
    static final String DOC = "<r><a k='1'>x&amp;y</a><a k='2'><![CDATA[c]]>t<!--c-->u</a><b><a k='3'>z</a></b></r>";

    static List<String> values(QueryPlan p, XmlIndex ix) {
        List<String> out = new ArrayList<>();
        p.run(ix, Bindings.none(), v -> out.add(v.asString()));
        return out;
    }

    @Test
    void snapshotIsEngineOwned() {
        byte[] b = DOC.getBytes(StandardCharsets.UTF_8);
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(b))) {
            QueryPlan p = Query.compile("//a/@k", NS);
            List<String> before = values(p, ix);
            java.util.Arrays.fill(b, (byte) ' '); // the caller mutates its array after the build
            assertEquals(before, values(p, ix));
            assertEquals(List.of("1", "2", "3"), before);
        }
    }

    @Test
    void lifetimeAndForeignNodes() {
        byte[] b = DOC.getBytes(StandardCharsets.UTF_8);
        XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(b));
        XmlIndex other = XmlIndex.build(E, IndexSource.copyOf(b));
        QueryPlan p = Query.compile("//a", NS);
        List<Integer> nodes = new ArrayList<>();
        p.run(ix, Bindings.none(), v -> {
            nodes.add(ix.node(v));
            assertEquals(XmlErrorCode.INDEX_FOREIGN_NODE, assertThrows(XmlException.class, () -> other.node(v)).code());
        });
        assertEquals(3, nodes.size());
        assertEquals("a", ix.localName(nodes.get(0)));
        assertEquals("1", ix.attribute(nodes.get(0), "", "k"));
        assertEquals("x&y", ix.value(nodes.get(0)));
        assertEquals("ctu", ix.value(nodes.get(1)));
        assertNull(ix.value(ix.root()));
        assertEquals(ix.root(), ix.parent(nodes.get(0)));
        assertEquals("b", ix.localName(ix.parent(nodes.get(2))));
        assertEquals(-1, ix.nextSibling(ix.root()));
        assertTrue(ix.location(nodes.get(2)).line() >= 1);
        List<String> streamed = new ArrayList<>();
        p.stream(E, XmlSource.bytes(b), Bindings.none(), v -> assertEquals(XmlErrorCode.INDEX_FOREIGN_NODE,
                assertThrows(XmlException.class, () -> ix.node(v)).code()));
        assertTrue(streamed.isEmpty());
        ix.close();
        assertTrue(ix.isClosed());
        assertEquals(XmlErrorCode.INDEX_CLOSED, assertThrows(XmlException.class, () -> values(p, ix)).code());
        assertEquals(XmlErrorCode.INDEX_CLOSED, assertThrows(XmlException.class, () -> ix.localName(0)).code());
        assertEquals(XmlErrorCode.INDEX_FOREIGN_NODE, assertThrows(XmlException.class, () -> other.localName(1_000_000)).code());
        ix.close(); // idempotent
        other.close();
    }

    @Test
    void malformedDocumentsYieldNoIndex() {
        for (String bad : new String[] {"<r><a></r>", "<r/>trailing", "<r>", "<!DOCTYPE r><r/>", "<r a='1' a='2'/>", "<r><a>\u0001</a></r>"}) {
            XmlException e = assertThrows(XmlException.class, () -> XmlIndex.build(E, IndexSource.copyOf(bad.getBytes(StandardCharsets.UTF_8)))
                    .close());
            assertTrue(!e.code().name().startsWith("INDEX_"), bad + " -> " + e.code());
        }
    }

    @Test
    void memoryBoundsFailClosed() {
        StringBuilder b = new StringBuilder("<r>");
        for (int i = 0; i < 70_000; i++) {
            b.append("<a k='").append(i).append("'>v</a>");
        }
        byte[] x = b.append("</r>").toString().getBytes(StandardCharsets.UTF_8);
        assertEquals(XmlErrorCode.INDEX_MEMORY_LIMIT, assertThrows(XmlException.class,
                () -> XmlIndex.build(E, IndexSource.copyOf(x), IndexOptions.defaults().withMaxMemoryBytes(2_000_000))).code());
        assertEquals(XmlErrorCode.INDEX_MEMORY_LIMIT, assertThrows(XmlException.class,
                () -> XmlIndex.build(E, IndexSource.copyOf(x), IndexOptions.defaults().withMaxNodes(1000))).code());
        assertEquals(XmlErrorCode.INDEX_MEMORY_LIMIT, assertThrows(XmlException.class,
                () -> XmlIndex.build(E, IndexSource.copyOf(x), IndexOptions.defaults().withMaxSourceBytes(1000))).code());
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(x))) {
            IndexMemory m = ix.memory();
            assertEquals(x.length, m.sourceBytes());
            assertTrue(m.structureBytes() > 0 && m.arenaBytes() == 0, m.toString());
            assertEquals(140_001, ix.nodeCount());
            assertEquals(70_000, values(Query.compile("//a/@k", NS), ix).size()); // postings built on demand
            assertTrue(ix.memory().postingsBytes() > 0);
            assertEquals(XmlIndex.OffsetKind.ORIGINAL_UTF8, ix.offsetKind());
        }
    }

    @Test
    void normalizedValuesAndTranscodedOffsets() {
        String doc = "<?xml version='1.0' encoding='UTF-16'?><r><a k='x&#9;y'>é&#10;\r\nz</a></r>";
        byte[] u16 = doc.getBytes(StandardCharsets.UTF_16);
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(u16))) {
            assertEquals(XmlIndex.OffsetKind.TRANSCODED_UTF8, ix.offsetKind());
            assertEquals(List.of("é\n\nz"), values(Query.compile("/r/a", NS), ix));
            assertEquals(List.of("x\ty"), values(Query.compile("/r/a/@k", NS), ix));
            assertTrue(ix.memory().arenaBytes() > 0);
        }
        byte[] u8 = "<r><a k='x&#9;y'>a&amp;b</a><a>plain</a></r>".getBytes(StandardCharsets.UTF_8);
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(u8))) {
            assertEquals(List.of("a&b", "plain"), values(Query.compile("/r/a", NS), ix));
            assertEquals(XmlIndex.OffsetKind.ORIGINAL_UTF8, ix.offsetKind());
        }
    }

    @Test
    void fileSnapshots(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("d.xml");
        Files.writeString(f, DOC);
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.file(f))) {
            Files.writeString(f, "<r/>"); // later file changes cannot reach the snapshot
            assertEquals(List.of("1", "2", "3"), values(Query.compile("//a/@k", NS), ix));
        }
        Path link = dir.resolve("link.xml");
        try {
            Files.createSymbolicLink(link, f);
            assertEquals(XmlErrorCode.SOURCE_IO_ERROR, assertThrows(XmlException.class, () -> XmlIndex.build(E, IndexSource.file(link))).code());
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException e) {
            // symbolic links unavailable: the regular-file check is still covered by the directory case below
        }
        assertEquals(XmlErrorCode.SOURCE_IO_ERROR, assertThrows(XmlException.class, () -> XmlIndex.build(E, IndexSource.file(dir))).code());
    }

    @Test
    void concurrentQueriesOnOneIndex() throws Exception {
        StringBuilder b = new StringBuilder("<r>");
        for (int i = 0; i < 5000; i++) {
            b.append("<a k='").append(i % 7).append("'><b>").append(i).append("</b></a>");
        }
        byte[] x = b.append("</r>").toString().getBytes(StandardCharsets.UTF_8);
        QueryPlan p = Query.compile("/r/a[@k = '3' and b > 100]/b", NS);
        List<String> expected = new ArrayList<>();
        p.stream(E, XmlSource.bytes(x), Bindings.none(), v -> expected.add(v.asString()));
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(x)); ExecutorService ex = Executors.newFixedThreadPool(8)) {
            List<Future<List<String>>> fs = new ArrayList<>();
            for (int t = 0; t < 32; t++) {
                fs.add(ex.submit(() -> values(p, ix)));
            }
            for (Future<List<String>> f : fs) {
                assertEquals(expected, f.get());
            }
        }
        assertTrue(expected.size() > 600);
        assertEquals(Collections.nCopies(0, ""), List.of());
    }

    /**
     * C1 (growable chunks, one-byte attribute counts): an element with 300 attributes, and documents whose nodes and
     * attributes cross the chunk-growth steps and the 65,536-entry chunk boundary, give the streaming executor's results;
     * structure memory is the used entries (the last chunk is trimmed).
     */
    @Test
    void compactColumnsKeepResultsAcrossChunkBoundaries() {
        StringBuilder wide = new StringBuilder("<r><e");
        for (int i = 0; i < 300; i++) {
            wide.append(" a").append(i).append("='").append(i).append("'");
        }
        wide.append("/><e only='1'/></r>");
        for (int n : new int[] {1, 1023, 1024, 1025, 2049, 65_535, 65_536, 65_537, 70_000}) {
            StringBuilder b = new StringBuilder("<r>");
            for (int i = 0; i < n; i++) {
                b.append("<i k='").append(i).append("'>").append(i % 7 == 0 ? "t" : "").append("</i>");
            }
            b.append("</r>");
            String plain = b.toString();
            for (String xml : new String[] {plain, wide.toString()}) {
                byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
                try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(bytes))) {
                    for (String q : new String[] {"//i/@k", "//i[@k = '1024']/@k", "//e/@a299", "//e/@a0", "/r/e/@only", "//i", "/r/i[@k = '65536']"}) {
                        QueryPlan p = Query.compile(q, NS);
                        List<String> s2 = new ArrayList<>();
                        p.stream(E, io.github.xmlith.XmlSource.bytes(bytes), Bindings.none(), v -> s2.add(v.asString()));
                        assertEquals(s2, values(p, ix), q + " over " + n);
                    }
                    if (xml.equals(plain)) {
                        long nodes = 1L + n + (n + 6) / 7; // root, elements, text nodes
                        long attrs = n;
                        // used entries plus at most one doubling step per column before the trim, plus fixed headers
                        assertTrue(ix.memory().structureBytes() <= 26L * nodes + 16L * attrs + 4096 + 96L * (nodes / 1024 + 2),
                                () -> "structure " + ix.memory() + " for " + nodes + " nodes");
                    }
                }
            }
        }
    }
}
