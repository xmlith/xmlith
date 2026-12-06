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
package io.github.xmlith.core.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.XmlEngine;

/** The process-wide writer name cache is bounded in bytes; long names bypass it; output and validation unchanged. */
class WriterNameCacheTest {
    private static final XmlEngine ENGINE = XmlEngine.secure();
    /** Name characters of every UTF-8 width: ASCII, 2-byte, 3-byte (BMP), 4-byte (LINEAR B, surrogate pairs). */
    private static final int[] CPS = {'a', 'Z', '_', 0xE9, 0x3A9, 0x4E2D, 0x30A2, 0x10000, 0x10050};

    static String name(SplittableRandom r, int chars) {
        StringBuilder b = new StringBuilder();
        b.appendCodePoint(CPS[r.nextInt(CPS.length)]);
        while (b.length() < chars) {
            int cp = r.nextInt(4) == 0 ? "-.0123456789".charAt(r.nextInt(12)) : CPS[r.nextInt(CPS.length)];
            if (Character.charCount(cp) + b.length() > chars) {
                cp = 'q';
            }
            b.appendCodePoint(cp);
        }
        return b.toString();
    }

    /** 1,024 code points outside the BMP (the parser's default maxNameLength): 2,048 chars, 4,096 UTF-8 bytes. */
    static String maxLengthName() {
        StringBuilder b = new StringBuilder("m");
        while (b.codePointCount(0, b.length()) < 1024) {
            b.appendCodePoint(0x10000 + b.length() % 500);
        }
        return b.toString();
    }

    private static String write(String prefix, String uri, String local, String attr) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = ENGINE.newWriter(out, XmlWriterOptions.defaults(), false)) {
            if (prefix == null) {
                w.writeStartElement(local);
            } else {
                w.writeStartElement(uri, local, prefix);
                w.writeNamespace(prefix, uri);
            }
            w.writeAttribute(attr, "v");
            w.writeStartElement(local);
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndDocument();
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String expected(String prefix, String uri, String local, String attr) {
        String q = prefix == null ? local : prefix + ":" + local;
        String ns = prefix == null ? "" : " xmlns:" + prefix + "=\"" + uri + "\"";
        return "<" + q + ns + " " + attr + "=\"v\"><" + local + "/></" + q + ">";
    }

    @Test
    void capacityConstantsAccountEveryRetainedByte() {
        assertEquals(432, Utf8XmlWriter.MAX_ENTRY_BYTES);
        assertEquals(512 * 432 + 16 + 8 * 512, Utf8XmlWriter.MAX_RETAINED_BYTES);
        assertTrue(Utf8XmlWriter.MAX_RETAINED_BYTES < 230_000);
    }

    @Test
    void manyDistinctNamesOfEveryWidthStayWithinTheByteBound() {
        SplittableRandom r = new SplittableRandom(1);
        for (int i = 0; i < 20_000; i++) {
            String n = name(r, 1 + r.nextInt(130));
            assertEquals(expected(null, null, n, "a"), write(null, null, n, "a"));
        }
        long[] u = Utf8XmlWriter.nameCacheUsage();
        assertTrue(u[0] <= Utf8XmlWriter.NAME_CACHE_SLOTS, "entries " + u[0]);
        assertTrue(u[1] <= Utf8XmlWriter.MAX_RETAINED_BYTES, "bytes " + u[1]);
    }

    @Test
    void longNamesBypassTheCacheAndShortNamesUseIt() {
        SplittableRandom r = new SplittableRandom(2);
        String atLimit = name(r, Utf8XmlWriter.MAX_CACHED_NAME_CHARS);
        String over = name(r, Utf8XmlWriter.MAX_CACHED_NAME_CHARS + 1);
        String max = maxLengthName();
        assertEquals(expected(null, null, atLimit, "b"), write(null, null, atLimit, "b"));
        assertTrue(Utf8XmlWriter.nameCached(atLimit));
        for (String n : List.of(over, max)) {
            for (int k = 0; k < 2; k++) { // twice: the second use is a miss again, never a hit
                assertEquals(expected(null, null, n, n), write(null, null, n, n));
                assertFalse(Utf8XmlWriter.nameCached(n));
            }
        }
    }

    @Test
    void namespacePrefixesOfEveryLengthAreWrittenAndBoundCorrectly() {
        SplittableRandom r = new SplittableRandom(3);
        for (int len : new int[] {1, 63, 64, 65, 200, 2000}) {
            String p = name(r, len).replace('-', 'p').replace('.', 'p');
            if (!Character.isLetter(p.codePointAt(0))) {
                p = "p" + p.substring(Character.charCount(p.codePointAt(0)));
            }
            String uri = "urn:x:" + len;
            String local = name(r, len);
            assertEquals(expected(p, uri, local, "a"), write(p, uri, local, "a"));
            assertEquals(expected(p, uri, local, "a"), write(p, uri, local, "a"));
        }
    }

    @Test
    void invalidNamesAreRejectedWhateverTheirLength() {
        String longValid = "v".repeat(5000);
        write(null, null, longValid, "a"); // a valid long name must not open a door for invalid ones
        for (String bad : new String[] {"1abc", "a b", "-x", "x".repeat(100) + " ", "\uD800" + "x".repeat(100), "a:b",
                "x".repeat(100) + "\u0000", "é".repeat(70) + "\uDC00"}) {
            assertThrows(XmlException.class, () -> write(null, null, bad, "a"), bad.length() + " chars");
            assertThrows(XmlException.class, () -> write(null, null, "ok", bad), bad.length() + " chars (attribute)");
            assertFalse(Utf8XmlWriter.nameCached(bad));
        }
    }

    @Test
    void concurrentWritersProduceExactOutputAndKeepTheBound() throws Exception {
        SplittableRandom r = new SplittableRandom(4);
        List<String> pool = new ArrayList<>();
        for (int i = 0; i < 1500; i++) {
            pool.add(name(r, 1 + r.nextInt(i % 3 == 0 ? 400 : 64))); // shared String instances, short and long
        }
        ExecutorService ex = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                long seed = t;
                fs.add(ex.submit(() -> {
                    SplittableRandom q = new SplittableRandom(seed);
                    int ok = 0;
                    for (int i = 0; i < 4000; i++) {
                        String a = pool.get(q.nextInt(pool.size()));
                        String b = pool.get(q.nextInt(pool.size()));
                        if (expected(null, null, a, b).equals(write(null, null, a, b))) {
                            ok++;
                        }
                    }
                    return ok;
                }));
            }
            for (Future<Integer> f : fs) {
                assertEquals(4000, f.get());
            }
        } finally {
            ex.shutdownNow();
        }
        assertTrue(Utf8XmlWriter.nameCacheUsage()[1] <= Utf8XmlWriter.MAX_RETAINED_BYTES);
    }

    @Test
    void repeatedEngineCreationRetainsNoLongNameAndKeepsTheBound() throws InterruptedException {
        List<WeakReference<String>> refs = new ArrayList<>();
        SplittableRandom r = new SplittableRandom(5);
        for (int e = 0; e < 200; e++) {
            XmlEngine engine = XmlEngine.secure();
            for (int i = 0; i < 20; i++) {
                String n = name(r, 65 + r.nextInt(3000));
                refs.add(new WeakReference<>(n));
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (XmlWriter w = engine.newWriter(out, XmlWriterOptions.defaults(), false)) {
                    w.writeStartElement(name(r, 1 + r.nextInt(64)));
                    w.writeAttribute(n, "v");
                    w.writeEndElement();
                    w.writeEndDocument();
                }
            }
        }
        for (int i = 0; i < 20 && refs.stream().anyMatch(x -> x.get() != null); i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertEquals(0, refs.stream().filter(x -> x.get() != null).count());
        assertTrue(Utf8XmlWriter.nameCacheUsage()[1] <= Utf8XmlWriter.MAX_RETAINED_BYTES);
    }

    @Test
    void heapAfterGcIsStableUnderDistinctLongNames() throws InterruptedException {
        SplittableRandom r = new SplittableRandom(6);
        Runtime rt = Runtime.getRuntime();
        long[] used = new long[3];
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 3000; i++) {
                String n = name(r, 900 + r.nextInt(1100));
                write(null, null, n, "a");
            }
            System.gc();
            Thread.sleep(50);
            System.gc();
            used[round] = rt.totalMemory() - rt.freeMemory();
        }
        // 3,000 names of ≈ 1–2 K chars per round would retain ≈ 10+ MB per round if any of them were kept
        assertTrue(used[2] - used[0] < 4L << 20, "heap after GC grew " + (used[2] - used[0]) + " bytes");
    }
}
