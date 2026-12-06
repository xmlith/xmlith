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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;

/**
 * The nonblocking feeder equals the blocking parser for every chunking: events, names, attributes,
 * namespace declarations, values, locations (offset, line, column) and errors (code and location).
 */
class AsyncFeederTest {
    static final XmlEngine E = XmlEngine.secure();


    static void event(XmlCursor c, StringBuilder b) {
        XmlEvent e = c.event();
        XmlLocation l = c.location();
        b.append(e).append(' ').append(l.byteOffset()).append(':').append(l.line()).append(':').append(l.column()).append(" d")
                .append(c.depth());
        switch (e) {
            case START_ELEMENT -> {
                b.append(" {").append(c.namespaceUri()).append('}').append(c.prefix()).append(':').append(c.localName());
                for (int i = 0; i < c.namespaceDeclarationCount(); i++) {
                    b.append(" ns[").append(c.namespaceDeclarationPrefix(i)).append('=').append(c.namespaceDeclarationUri(i)).append(']');
                }
                for (int i = 0; i < c.attributeCount(); i++) {
                    b.append(" @{").append(c.attributeNamespaceUri(i)).append('}').append(c.attributePrefix(i)).append(':')
                            .append(c.attributeLocalName(i)).append('=').append(c.attributeValue(i).asString());
                }
            }
            case END_ELEMENT -> b.append(" {").append(c.namespaceUri()).append('}').append(c.localName());
            case TEXT, CDATA, COMMENT -> b.append(" [").append(c.text().asString()).append(']');
            case PROCESSING_INSTRUCTION -> b.append(' ').append(c.piTarget()).append(" [").append(c.text().asString()).append(']');
            default -> {
            }
        }
        b.append('\n');
    }

    static String error(XmlException x) {
        XmlLocation l = x.location();
        return "ERROR " + x.code() + " " + l.byteOffset() + ":" + l.line() + ":" + l.column() + "\n";
    }

    static String blocking(XmlEngine engine, byte[] xml) {
        StringBuilder b = new StringBuilder();
        try (XmlCursor c = engine.open(XmlSource.bytes(xml))) {
            for (;;) {
                XmlEvent e = c.next();
                event(c, b);
                if (e == XmlEvent.END_DOCUMENT) {
                    return b.toString();
                }
            }
        } catch (XmlException x) {
            return b.append(error(x)).toString();
        }
    }

    /** Feeds {@code xml} in chunks of the given sizes (cyclic), polling until the end. */
    static String async(XmlEngine engine, byte[] xml, int... sizes) {
        StringBuilder b = new StringBuilder();
        try (AsyncXmlFeeder f = engine.openAsync()) {
            int at = 0;
            int k = 0;
            byte[] chunk = new byte[0];
            int chunkPos = 0;
            for (int guard = 0; ; guard++) {
                if (guard > 10_000_000) {
                    throw new AssertionError("no progress");
                }
                AsyncXmlFeeder.Status s = f.poll();
                switch (s) {
                    case EVENT -> event(f.cursor(), b);
                    case END -> {
                        event(f.cursor(), b);
                        return b.toString();
                    }
                    case ERROR -> {
                        return b.append(error(f.failure())).toString();
                    }
                    case NEED_INPUT -> {
                        assertTrue(f.needsInput(), "NEED_INPUT implies needsInput()");
                        while (f.needsInput()) {
                            if (chunkPos == chunk.length) {
                                if (at == xml.length) {
                                    f.endOfInput();
                                    break;
                                }
                                int n = Math.min(sizes[k++ % sizes.length], xml.length - at);
                                chunk = Arrays.copyOfRange(xml, at, at + n);
                                chunkPos = 0;
                                at += n;
                            }
                            int n = f.feed(chunk, chunkPos, chunk.length - chunkPos);
                            Arrays.fill(chunk, chunkPos, chunkPos + n, (byte) '#'); // the caller reuses its buffer at once
                            chunkPos += n;
                        }
                    }
                }
            }
        }
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }


    static final List<String> DOCS = List.of(
            "<?xml version='1.0' encoding='UTF-8'?>\n<r xmlns='u' xmlns:p='v' a='1' p:b=\"2&amp;3\"  c='x&#10;y'>"
                    + "<p:e f='é𝄞'/> text &lt;&#x1F600; é\r\nmore<![CDATA[cd]]ata]]><!-- com - ment --><?pi da?ta?>"
                    + "<deep><deeper attr = 'v' >x</deeper ></deep></r>",
            "﻿<a b='1' c='2'>\r\n  <g h='6'/>\r\r\n\n<![CDATA[x\r\ny]]>&#xD;&#13;&quot;</a>\n<!-- epilog -->\n<?e pi?>  \n",
            "<?xml version=\"1.0\" standalone='yes' ?><x:root xmlns:x='urn:x'><x:k x:v='&apos;&gt;'/>€✓𝄞</x:root>",
            "<r>" + "<a i='1'>v</a>".repeat(5) + "<long-element-name-that-is-long attribute-name-long='value value'/></r>");

    static final List<String> BAD = List.of(
            "<r><a></b></r>", "<r>&undefined;</r>", "<r a='1' a='2'/>", "<p:r/>", "<!DOCTYPE r><r/>", "<r>]]></r>",
            "<r>\u0001</r>", "<r/><r/>", "<r>text", "<r attr=value/>", "<?xml version='1.1'?><r/>", "<r><![CDATA[x</r>",
            "<r><!-- a -- b --></r>", "", "   ", "<r>&#0;</r>", "<r xmlns:p=''/>");


    @Test
    void everySplitPointMatchesTheBlockingParser() {
        for (String d : DOCS) {
            byte[] x = utf8(d);
            String ref = blocking(E, x);
            assertTrue(ref.contains("END_DOCUMENT"), ref);
            assertEquals(ref, async(E, x, x.length), "one chunk");
            assertEquals(ref, async(E, x, 1), "single bytes");
            for (int i = 1; i < x.length; i++) {
                assertEquals(ref, async(E, x, i, x.length), "split at " + i + " of " + d);
            }
        }
    }

    @Test
    void everyThreeWaySplitOfASmallDocument() {
        byte[] x = utf8("<a x='é&amp;'>t&#x1F600;\r\n<![CDATA[]]]]><!--c--><?p d?></a>");
        String ref = blocking(E, x);
        for (int i = 1; i < x.length; i++) {
            for (int j = i + 1; j < x.length; j++) {
                assertEquals(ref, async(E, x, i, j - i, x.length), "splits " + i + "," + j);
            }
        }
    }

    @Test
    void malformedAndTruncatedInputFailIdentically() {
        for (String d : BAD) {
            byte[] x = utf8(d);
            String ref = blocking(E, x);
            assertTrue(ref.contains("ERROR"), d + " -> " + ref);
            for (int i = 1; i <= Math.max(1, x.length); i++) {
                assertEquals(ref, async(E, x, i, 1), "chunk " + i + ": " + d);
            }
        }
        // every truncation of a valid document (malformed EOF) fails like the blocking parser on that prefix
        byte[] full = utf8(DOCS.get(0));
        for (int n = 0; n < full.length; n++) {
            byte[] p = Arrays.copyOf(full, n);
            String ref = blocking(E, p);
            assertEquals(ref, async(E, p, 3), "prefix " + n);
            assertEquals(ref, async(E, p, 1), "prefix " + n + " bytes");
        }
    }

    @Test
    void encodingsAtEverySplitPoint() {
        String body = "<?xml version='1.0' encoding='%s'?><r a='é'>café &amp; x\r\n<b/></r>";
        Object[][] cases = {{"UTF-16LE", StandardCharsets.UTF_16LE, true}, {"UTF-16BE", StandardCharsets.UTF_16BE, true},
            {"UTF-16", StandardCharsets.UTF_16LE, true}, {"ISO-8859-1", StandardCharsets.ISO_8859_1, false},
            {"windows-1252", Charset.forName("windows-1252"), false}, {"US-ASCII", StandardCharsets.US_ASCII, false}};
        for (Object[] c : cases) {
            String decl = (String) c[0];
            Charset cs = (Charset) c[1];
            String text = String.format(body, decl.equals("UTF-16") ? "UTF-16" : decl);
            if (cs == StandardCharsets.US_ASCII) {
                text = text.replace("é", "&#233;").replace("é", "&#xE9;");
            }
            byte[] enc = text.getBytes(cs);
            if ((Boolean) c[2]) {
                byte[] bom = cs == StandardCharsets.UTF_16BE ? new byte[] {(byte) 0xFE, (byte) 0xFF} : new byte[] {(byte) 0xFF, (byte) 0xFE};
                byte[] w = new byte[bom.length + enc.length];
                System.arraycopy(bom, 0, w, 0, bom.length);
                System.arraycopy(enc, 0, w, bom.length, enc.length);
                enc = w;
            }
            String ref = blocking(E, enc);
            assertTrue(ref.contains("END_DOCUMENT"), decl + ": " + ref);
            assertEquals(ref, async(E, enc, 1), decl + " single bytes");
            for (int i = 1; i < enc.length; i++) {
                assertEquals(ref, async(E, enc, i, enc.length), decl + " split " + i);
            }
        }
        // a malformed UTF-16 sequence (unpaired surrogate) and a truncated code unit fail identically
        byte[] bad = new byte[] {(byte) 0xFF, (byte) 0xFE, '<', 0, 'r', 0, '>', 0, 0x00, (byte) 0xD8, '<', 0, '/', 0, 'r', 0, '>', 0};
        String ref = blocking(E, bad);
        assertTrue(ref.contains("ERROR"), ref);
        for (int i = 1; i < bad.length; i++) {
            assertEquals(ref, async(E, bad, i, 1), "utf-16 bad split " + i);
        }
        byte[] odd = Arrays.copyOf(new byte[] {(byte) 0xFF, (byte) 0xFE, '<', 0, 'r', 0, '/', 0, '>', 0, 'x'}, 11);
        assertEquals(blocking(E, odd), async(E, odd, 2));
    }

    @Test
    void randomChunkingsOfLargerDocuments() {
        SplittableRandom r = new SplittableRandom(6100);
        StringBuilder sb = new StringBuilder("<?xml version='1.0'?>\n<feed xmlns='urn:f' xmlns:q='urn:q'>\n");
        for (int i = 0; i < 3000; i++) {
            sb.append("  <q:rec id='").append(i).append("' note=\"a&amp;b ").append("é".repeat(i % 5)).append("\">");
            sb.append("<v>").append(i * 7).append("</v><t>").append("x&lt;".repeat(i % 7)).append("€\r\n</t>");
            if (i % 50 == 0) {
                sb.append("<![CDATA[").append("]]".repeat(3)).append("]]><!-- c").append(i).append(" --><?p ").append(i).append("?>");
            }
            sb.append("</q:rec>\n");
        }
        byte[] x = utf8(sb.append("</feed>\n").toString());
        String ref = blocking(E, x);
        for (int[] sizes : new int[][] {{1}, {7}, {64}, {4096}, {65_536}, {3, 1000, 1, 17}}) {
            assertEquals(ref, async(E, x, sizes), "sizes " + Arrays.toString(sizes));
        }
        for (int t = 0; t < 20; t++) {
            int[] sizes = new int[16];
            for (int i = 0; i < sizes.length; i++) {
                sizes[i] = 1 + r.nextInt(r.nextBoolean() ? 16 : 9000);
            }
            assertEquals(ref, async(E, x, sizes), "random " + Arrays.toString(sizes));
        }
    }

    @Test
    void largeTokensInSmallChunksAreLinear() {
        int big = 2_000_000;
        String[] docs = {"<r>" + "t".repeat(big) + "</r>", "<r a='" + "v".repeat(big) + "'/>", "<r><!--" + "c>".repeat(big / 2) + "--></r>",
            "<r>" + "<".repeat(0) + "x&amp;".repeat(big / 5) + "</r>", "<r><![CDATA[" + "]>".repeat(big / 2) + "]]></r>"};
        XmlEngine wide = XmlEngine.builder().limits(XmlLimits.builder().maxAttributeValueLength(4 << 20).build()).build();
        for (String d : docs) {
            byte[] x = utf8(d);
            for (int chunk : new int[] {1, 7, 4096}) {
                try (AsyncXmlFeeder f = wide.openAsync()) {
                    int at = 0;
                    long t0 = System.nanoTime();
                    for (;;) {
                        AsyncXmlFeeder.Status s = f.poll();
                        if (s == AsyncXmlFeeder.Status.END) {
                            break;
                        }
                        assertFalse(s == AsyncXmlFeeder.Status.ERROR, () -> String.valueOf(f.failure()));
                        while (f.needsInput()) {
                            if (at == x.length) {
                                f.endOfInput();
                                break;
                            }
                            at += f.feed(x, at, Math.min(chunk, x.length - at));
                        }
                    }
                    long rescanned = f.rescannedBytes();
                    System.out.println("linear: " + d.substring(0, 8) + " chunk=" + chunk + " bytes=" + x.length + " fed=" + f.fedBytes()
                            + " rescanned=" + rescanned + " ms=" + (System.nanoTime() - t0) / 1_000_000);
                    assertTrue(rescanned <= 10L * x.length, "rescanned " + rescanned + " for " + x.length + " bytes in " + chunk + "-byte "
                            + "chunks (" + d.substring(0, 12) + ")");
                    assertTrue(System.nanoTime() - t0 < 20_000_000_000L, "linear time");
                }
            }
        }
    }

    @Test
    void backpressureBoundedBufferingStarvationAndEmptyChunks() {
        byte[] x = utf8("<r>" + "<a>v</a>".repeat(100_000) + "</r>");
        try (AsyncXmlFeeder f = E.openAsync()) {
            assertTrue(f.needsInput());
            assertEquals(0, f.feed(x, 0, 0), "an empty chunk is not end of input");
            assertTrue(f.needsInput());
            assertEquals(AsyncXmlFeeder.Status.NEED_INPUT, f.poll());
            int n = f.feed(x, 0, x.length); // more than the window: accepted partially
            assertTrue(n > 0 && n < x.length, "partial accept " + n);
            assertFalse(f.needsInput());
            assertThrows(IllegalStateException.class, () -> f.feed(x, 0, 1), "feed only when input is needed");
            int at = n;
            long maxBuffered = 0;
            for (;;) {
                AsyncXmlFeeder.Status s = f.poll();
                maxBuffered = Math.max(maxBuffered, f.bufferedBytes());
                if (s == AsyncXmlFeeder.Status.END) {
                    break;
                }
                if (s == AsyncXmlFeeder.Status.NEED_INPUT) {
                    long before = f.rescannedBytes();
                    assertEquals(AsyncXmlFeeder.Status.NEED_INPUT, f.poll(), "starvation: no progress, no busy rescan");
                    assertEquals(before, f.rescannedBytes());
                    if (at == x.length) {
                        f.endOfInput();
                    } else {
                        at += f.feed(x, at, x.length - at);
                    }
                }
            }
            assertTrue(maxBuffered <= 64 * 1024, "buffered bytes bounded by the window: " + maxBuffered);
        }
    }

    @Test
    void cancellationCloseAndLimits() {
        try (AsyncXmlFeeder f = E.openAsync()) {
            f.feed(utf8("<r><a>"), 0, 6);
            assertEquals(AsyncXmlFeeder.Status.EVENT, f.poll());
            f.cancel();
            assertEquals(AsyncXmlFeeder.Status.ERROR, f.poll());
            assertEquals(XmlErrorCode.CANCELLED, f.failure().code());
            assertEquals(AsyncXmlFeeder.Status.ERROR, f.poll(), "terminal");
            f.close();
            f.close();
            assertThrows(IllegalStateException.class, f::poll);
        }
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(100).maxTextLength(10).build()).build();
        assertEquals(blockingCode(small, utf8("<r>" + "x".repeat(200) + "</r>")), asyncCode(small, utf8("<r>" + "x".repeat(200) + "</r>")));
        assertEquals(XmlErrorCode.INPUT_SIZE_LIMIT, asyncCode(small, utf8("<r>" + "<a/>".repeat(40) + "</r>")));
        assertEquals(XmlErrorCode.TEXT_LENGTH_LIMIT, asyncCode(small, utf8("<r>" + "y".repeat(50) + "</r>")));
        XmlEngine tiny = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build()).build();
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, asyncCode(tiny, utf8("<r a='" + "v".repeat(200_000) + "'/>")));
        // a document of exactly the input limit is accepted
        byte[] exact = utf8("<r>" + "<a/>".repeat(23) + "</r>");
        XmlEngine lim = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(exact.length).build()).build();
        assertEquals(blocking(lim, exact), async(lim, exact, 5));
    }

    @Test
    void bufferApiAndDirectBuffers() {
        byte[] x = utf8(DOCS.get(2));
        String ref = blocking(E, x);
        StringBuilder b = new StringBuilder();
        try (AsyncXmlFeeder f = E.openAsync()) {
            ByteBuffer direct = ByteBuffer.allocateDirect(x.length).put(x).flip();
            for (;;) {
                AsyncXmlFeeder.Status s = f.poll();
                if (s == AsyncXmlFeeder.Status.EVENT || s == AsyncXmlFeeder.Status.END) {
                    event(f.cursor(), b);
                    if (s == AsyncXmlFeeder.Status.END) {
                        break;
                    }
                } else if (s == AsyncXmlFeeder.Status.NEED_INPUT) {
                    if (!direct.hasRemaining()) {
                        f.endOfInput();
                    } else {
                        ByteBuffer slice = direct.slice(direct.position(), Math.min(3, direct.remaining()));
                        int n = f.feed(slice);
                        direct.position(direct.position() + n);
                    }
                } else {
                    throw f.failure();
                }
            }
        }
        assertEquals(ref, b.toString());
        try (AsyncXmlFeeder f = E.openAsync()) {
            f.feed(utf8("<r/>"), 0, 4);
            assertEquals(AsyncXmlFeeder.Status.NEED_INPUT, f.poll(), "'<r/>' could still be '<?xml…': more input or EOF decides");
            f.endOfInput();
            assertEquals(AsyncXmlFeeder.Status.EVENT, f.poll());
            assertThrows(IllegalStateException.class, () -> f.cursor().next(), "the feeder cursor is advanced by poll()");
        }
    }

    static XmlErrorCode blockingCode(XmlEngine e, byte[] x) {
        try (XmlCursor c = e.open(XmlSource.bytes(x))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // drain
            }
            return null;
        } catch (XmlException ex) {
            return ex.code();
        }
    }

    static XmlErrorCode asyncCode(XmlEngine e, byte[] x) {
        String t = async(e, x, 7);
        int i = t.indexOf("ERROR ");
        return i < 0 ? null : XmlErrorCode.valueOf(t.substring(i + 6, t.indexOf(' ', i + 6)));
    }

    @Test
    void manyDocumentsDoNotLeak() {
        byte[] x = utf8(DOCS.get(0));
        List<Long> used = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            try (AsyncXmlFeeder f = E.openAsync()) {
                async(E, x, 13);
            }
            if (i == 10 || i == 1999) {
                System.gc();
                used.add(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
            }
        }
        assertTrue(used.get(1) - used.get(0) < 16L << 20, "retained heap stable: " + used);
    }
}
