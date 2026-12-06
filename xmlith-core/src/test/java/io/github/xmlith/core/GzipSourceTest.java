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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.GzipLimits;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;

/** Gzip input (corpus class C11): strict RFC 1952, limits, truncation, corruption and bombs. */
class GzipSourceTest {
    static final XmlEngine E = XmlEngine.secure();

    static byte[] gz(byte[] x) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bo)) {
            g.write(x);
        }
        return bo.toByteArray();
    }

    /** A member with every optional header field (FEXTRA, FNAME, FCOMMENT, FHCRC). */
    static byte[] fancy(byte[] x, boolean badHcrc, int extraFlags) throws IOException {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        h.write(new byte[] {0x1F, (byte) 0x8B, 8, (byte) (2 | 4 | 8 | 16 | extraFlags), 0, 0, 0, 0, 0, 3});
        h.write(new byte[] {3, 0, 'a', 'b', 'c'});
        h.write("name.xml\0".getBytes(StandardCharsets.ISO_8859_1));
        h.write("a comment\0".getBytes(StandardCharsets.ISO_8859_1));
        CRC32 hc = new CRC32();
        hc.update(h.toByteArray());
        int v = (int) hc.getValue() ^ (badHcrc ? 1 : 0);
        h.write(v & 0xFF);
        h.write(v >> 8 & 0xFF);
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        d.setInput(x);
        d.finish();
        byte[] buf = new byte[x.length + 1024];
        int n = d.deflate(buf);
        h.write(buf, 0, n);
        CRC32 c = new CRC32();
        c.update(x);
        long cv = c.getValue();
        for (int i = 0; i < 4; i++) {
            h.write((int) (cv >> (8 * i)) & 0xFF);
        }
        for (int i = 0; i < 4; i++) {
            h.write(x.length >> (8 * i) & 0xFF);
        }
        return h.toByteArray();
    }

    static String trace(XmlSource s) {
        try (XmlCursor c = E.open(s)) {
            StringBuilder b = new StringBuilder();
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                b.append(e).append(e == XmlEvent.START_ELEMENT ? c.localName() : e == XmlEvent.TEXT ? c.text().asString() : "").append(';');
            }
            return b.toString();
        } catch (XmlException x) {
            return "ERROR " + x.code();
        }
    }

    static final byte[] DOC = ("<?xml version='1.0'?><r>" + "<a i='1'>é text &amp; more</a>".repeat(2000) + "</r>").getBytes(StandardCharsets.UTF_8);

    @Test
    void validMembersMatchTheUncompressedDocument(@TempDir Path dir) throws Exception {
        String ref = trace(XmlSource.bytes(DOC));
        byte[] g = gz(DOC);
        assertEquals(ref, trace(XmlSource.gzip(XmlSource.bytes(g), GzipLimits.secureDefaults())));
        Path f = dir.resolve("d.xml.gz");
        Files.write(f, g);
        XmlSource.Gzip src = XmlSource.gzip(XmlSource.path(f), GzipLimits.secureDefaults());
        assertEquals(ref, trace(src));
        assertEquals(g.length, src.stats().compressedBytes());
        assertEquals(DOC.length, src.stats().decompressedBytes());
        assertEquals(1, src.stats().members());
        // two concatenated members (split inside the document) and optional header fields
        int half = DOC.length / 2;
        ByteArrayOutputStream two = new ByteArrayOutputStream();
        two.write(gz(java.util.Arrays.copyOfRange(DOC, 0, half)));
        two.write(fancy(java.util.Arrays.copyOfRange(DOC, half, DOC.length), false, 0));
        XmlSource.Gzip m = XmlSource.gzip(XmlSource.inputStream(new ByteArrayInputStream(two.toByteArray()), true), GzipLimits.secureDefaults());
        assertEquals(ref, trace(m));
        assertEquals(2, m.stats().members());
    }

    static XmlErrorCode code(byte[] g, GzipLimits l) {
        String t = trace(XmlSource.gzip(XmlSource.bytes(g), l));
        return t.startsWith("ERROR ") ? XmlErrorCode.valueOf(t.substring(6)) : null;
    }

    @Test
    void truncationCorruptionAndTrailingDataAreRejected() throws Exception {
        byte[] g = gz(DOC);
        GzipLimits l = GzipLimits.secureDefaults();
        for (int n = 0; n < g.length; n += Math.max(1, g.length / 97)) {
            assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(java.util.Arrays.copyOf(g, n), l), "truncated at " + n);
        }
        for (int n = g.length - 8; n < g.length; n++) {
            assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(java.util.Arrays.copyOf(g, n), l), "truncated trailer at " + n);
        }
        for (int at : new int[] {12, g.length / 2, g.length - 6, g.length - 2}) {
            byte[] c = g.clone();
            c[at] ^= 0x10;
            XmlErrorCode k = code(c, l);
            assertTrue(k == XmlErrorCode.COMPRESSED_INPUT_INVALID, "corrupt byte " + at + " -> " + k);
        }
        byte[] trail = java.util.Arrays.copyOf(g, g.length + 3);
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(trail, l), "trailing garbage");
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(DOC, l), "not gzip");
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(new byte[0], l), "empty");
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(fancy(DOC, true, 0), l), "bad header CRC");
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_INVALID, code(fancy(DOC, false, 0x20), l), "reserved flag");
        assertEquals(null, code(fancy(DOC, false, 0), l), "all optional header fields");
        // a gzip of a malformed document fails with the XML error, not a compression error
        assertEquals(XmlErrorCode.UNEXPECTED_EOF, code(gz(java.util.Arrays.copyOf(DOC, DOC.length - 3)), l));
    }

    @Test
    void limitsAndDecompressionBombs() throws Exception {
        // well-formed but extremely repetitive: 64 MiB of XML in a few dozen KiB (> 200:1)
        byte[] bomb = gz(("<r>" + "<a/>".repeat(16 << 20) + "</r>").getBytes(StandardCharsets.US_ASCII));
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_LIMIT, code(bomb, GzipLimits.secureDefaults()), "ratio");
        byte[] zeros = gz(new byte[64 << 20]);
        assertEquals(XmlErrorCode.CONTENT_OUTSIDE_ROOT, code(zeros, GzipLimits.secureDefaults()), "garbage stops at the first byte");
        byte[] g = gz(DOC);
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_LIMIT, code(g, GzipLimits.secureDefaults().withMaxCompressedBytes(g.length / 2)), "compressed");
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_LIMIT, code(g, GzipLimits.secureDefaults().withMaxDecompressedBytes(10_000)), "decompressed");
        assertEquals(null, code(g, GzipLimits.secureDefaults().withMaxDecompressedBytes(DOC.length)), "exactly at the limit");
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(10_000).build()).build();
        try (XmlCursor c = small.open(XmlSource.gzip(XmlSource.bytes(g), GzipLimits.secureDefaults()))) {
            XmlException x = org.junit.jupiter.api.Assertions.assertThrows(XmlException.class, () -> {
                while (c.next() != XmlEvent.END_DOCUMENT) {
                    // drain
                }
            });
            assertTrue(x.code() == XmlErrorCode.INPUT_SIZE_LIMIT || x.code() == XmlErrorCode.COMPRESSED_INPUT_LIMIT, String.valueOf(x.code()));
        }
        // a bomb inside an allowed ratio but over the engine limit stops at the engine limit
        assertEquals(XmlErrorCode.COMPRESSED_INPUT_LIMIT, code(bomb, GzipLimits.secureDefaults().withMaxExpansionRatio(100_000)
                .withMaxDecompressedBytes(1 << 20)));
    }
}
