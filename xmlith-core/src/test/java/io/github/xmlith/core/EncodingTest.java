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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/** Encoding detection, strict decoding, cross-encoding semantic equivalence, splits, locations. */
class EncodingTest {

    /** Documents (without declaration) exercising names, attributes, references, line ends, CDATA, PI, supplementary chars. */
    static final String[] BODIES = {
        "<a xmlns='urn:x' xmlns:p='urn:p' p:q='1' r='&amp;&lt;'>é\r\nü<b>𝄞 中文</b><![CDATA[c\rd]]><!--k--><?pi d?></a>",
        "<𝄞x 𝄞a='𝄞'>\n\t text &#x10000; &#233; </𝄞x>",
        "<r>\r\n<s a='x\ty'/>\n<t>ß</t></r>",
    };

    static String withDecl(String enc, String body) {
        return "<?xml version=\"1.0\" encoding=\"" + enc + "\"?>\n" + body;
    }

    static String digest(XmlSource src) {
        try (XmlCursor c = Xml.ENGINE.open(src)) {
            return NativeEvents.digest(c);
        }
    }

    static String utf8Digest(String doc) {
        return digest(XmlSource.bytes(doc.getBytes(StandardCharsets.UTF_8)));
    }

    static byte[] enc(String s, Charset cs, byte... bom) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(bom);
        o.writeBytes(s.getBytes(cs));
        return o.toByteArray();
    }

    static final byte[] BOM_BE = {(byte) 0xFE, (byte) 0xFF};
    static final byte[] BOM_LE = {(byte) 0xFF, (byte) 0xFE};

    /** All encoded variants of a body that must produce the UTF-8 digest. */
    static List<byte[]> variants(String body) {
        List<byte[]> v = new ArrayList<>();
        v.add(enc(body, StandardCharsets.UTF_16BE, BOM_BE));
        v.add(enc(body, StandardCharsets.UTF_16LE, BOM_LE));
        v.add(enc(withDecl("UTF-16", body), StandardCharsets.UTF_16BE, BOM_BE));
        v.add(enc(withDecl("UTF-16", body), StandardCharsets.UTF_16LE, BOM_LE));
        v.add(enc(withDecl("UTF-16BE", body), StandardCharsets.UTF_16BE));
        v.add(enc(withDecl("UTF-16LE", body), StandardCharsets.UTF_16LE));
        v.add(enc(withDecl("utf-16le", body), StandardCharsets.UTF_16LE, BOM_LE));
        v.add(enc(withDecl("UTF-8", body), StandardCharsets.UTF_8, (byte) 0xEF, (byte) 0xBB, (byte) 0xBF));
        return v;
    }

    @Test
    void utf16VariantsHaveTheUtf8Digest() {
        for (String body : BODIES) {
            String expected = utf8Digest(body);
            for (byte[] doc : variants(body)) {
                assertEquals(expected, digest(XmlSource.bytes(doc)), body);
                assertEquals(expected, digest(XmlSource.inputStream(new ChunkedInputStream(doc, 1), true)), body);
                assertEquals(expected, digest(XmlSource.inputStream(new ChunkedInputStream(doc, 3, 1, 7), true)), body);
            }
            assertEquals(expected, digest(XmlSource.reader(new StringReader(body), true)));
            assertEquals(expected, digest(XmlSource.reader(new StringReader(withDecl("ISO-2022-JP", body)), true)),
                    "Reader input: the declared encoding is informational");
        }
    }

    @Test
    void singleByteCharsetsHaveTheUtf8Digest() {
        String body = "<r a='é' b='&#x20AC;'>Grüße ÿ\r\n</r>"; // representable in every charset below
        for (String cs : new String[] {"ISO-8859-1", "windows-1252", "ISO-8859-15", "latin1", "iso-8859-1"}) {
            Charset c = Charset.forName(cs.equals("latin1") ? "ISO-8859-1" : cs);
            byte[] doc = enc(withDecl(cs, body), c);
            assertEquals(utf8Digest(body), digest(XmlSource.bytes(doc)), cs);
            assertEquals(utf8Digest(body), digest(XmlSource.inputStream(new ChunkedInputStream(doc, 1), true)), cs);
        }
        byte[] cp1252Euro = enc(withDecl("windows-1252", "<r>€</r>"), Charset.forName("windows-1252"));
        assertEquals(utf8Digest("<r>€</r>"), digest(XmlSource.bytes(cp1252Euro)));
    }

    /** Every two-way split point of every variant (BOM, surrogate pairs, CRLF and declarations split across reads). */
    @Test
    void everyByteSplitOfEncodedDocuments() {
        int cases = 0;
        for (String body : BODIES) {
            String expected = utf8Digest(body);
            for (byte[] doc : variants(body)) {
                for (int split = 1; split < doc.length; split++) {
                    assertEquals(expected, digest(XmlSource.inputStream(new ChunkedInputStream(doc, split, doc.length), true)),
                            "split " + split);
                    cases++;
                }
            }
        }
        assertTrue(cases > 1000, "cases " + cases);
    }


    static XmlException fails(byte[] doc, XmlErrorCode code) {
        XmlException a = Xml.fails(doc, code);
        XmlException b = assertThrows(XmlException.class,
                () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.inputStream(new ChunkedInputStream(doc, 1), true))));
        assertEquals(code, b.code(), "streamed");
        assertEquals(a.location().byteOffset(), b.location().byteOffset(), "same original offset in memory and streamed");
        return a;
    }

    @Test
    void malformedUtf16() {
        byte[] good = enc("<a>x</a>", StandardCharsets.UTF_16LE, BOM_LE);
        byte[] odd = java.util.Arrays.copyOf(good, good.length + 1);
        XmlException x = fails(odd, XmlErrorCode.INVALID_ENCODED_CHARACTER);
        assertEquals(XmlErrorCategory.INVALID_ENCODING, x.category());
        assertEquals(good.length, x.location().byteOffset());
        // unpaired high surrogate followed by 'A'; lone low surrogate; high surrogate at end
        fails(new byte[] {(byte) 0xFF, (byte) 0xFE, '<', 0, 'a', 0, '>', 0, 0x00, (byte) 0xD8, 'A', 0, '<', 0, '/', 0, 'a', 0, '>', 0},
                XmlErrorCode.INVALID_ENCODED_CHARACTER);
        XmlException low = fails(new byte[] {(byte) 0xFE, (byte) 0xFF, 0, '<', 0, 'a', 0, '>', (byte) 0xDC, 0x00, 0, '<', 0, '/', 0,
            'a', 0, '>'}, XmlErrorCode.INVALID_ENCODED_CHARACTER);
        assertEquals(8, low.location().byteOffset());
        fails(new byte[] {(byte) 0xFE, (byte) 0xFF, 0, '<', 0, 'a', 0, '>', (byte) 0xD8, 0x00}, XmlErrorCode.INVALID_ENCODED_CHARACTER);
        // U+0000 and U+FFFE are well-encoded but not XML characters
        fails(enc("<a>\u0000</a>", StandardCharsets.UTF_16BE, BOM_BE), XmlErrorCode.INVALID_CHARACTER);
        fails(enc("<a>￾</a>", StandardCharsets.UTF_16BE, BOM_BE), XmlErrorCode.INVALID_CHARACTER);
    }

    @Test
    void malformedSingleByte() {
        byte[] doc = enc(withDecl("US-ASCII", "<a>x</a>"), StandardCharsets.US_ASCII);
        int at = doc.length - 5;
        doc[at] = (byte) 0xE9;
        XmlException x = fails(doc, XmlErrorCode.INVALID_ENCODED_CHARACTER);
        assertEquals(at, x.location().byteOffset());
        byte[] cp = enc(withDecl("windows-1252", "<a>x</a>"), StandardCharsets.US_ASCII);
        cp[cp.length - 5] = (byte) 0x81; // undefined in windows-1252
        fails(cp, XmlErrorCode.INVALID_ENCODED_CHARACTER);
    }

    @Test
    void contradictionsAreMismatches() {
        fails(enc(withDecl("UTF-8", "<a/>"), StandardCharsets.UTF_16LE, BOM_LE), XmlErrorCode.ENCODING_MISMATCH);
        fails(enc(withDecl("ISO-8859-1", "<a/>"), StandardCharsets.UTF_16BE, BOM_BE), XmlErrorCode.ENCODING_MISMATCH);
        fails(enc(withDecl("UTF-16BE", "<a/>"), StandardCharsets.UTF_16LE, BOM_LE), XmlErrorCode.ENCODING_MISMATCH);
        fails(enc(withDecl("UTF-16", "<a/>"), StandardCharsets.UTF_16LE), XmlErrorCode.ENCODING_MISMATCH); // needs BOM
        fails(enc(withDecl("UTF-16BE", "<a/>"), StandardCharsets.UTF_16LE), XmlErrorCode.ENCODING_MISMATCH);
        fails(enc("<?xml-stylesheet href='x'?><a/>", StandardCharsets.UTF_16LE), XmlErrorCode.ENCODING_MISMATCH);
        fails(enc(withDecl("ISO-8859-1", "<a/>"), StandardCharsets.UTF_8, (byte) 0xEF, (byte) 0xBB, (byte) 0xBF),
                XmlErrorCode.ENCODING_MISMATCH);
        fails(enc(withDecl("UTF-16", "<a/>"), StandardCharsets.UTF_8), XmlErrorCode.ENCODING_MISMATCH);
    }

    @Test
    void unsupportedEncodingsAreRejectedExplicitly() {
        for (String e : new String[] {"Shift_JIS", "EUC-JP", "GB18030", "UTF-32", "IBM037", "x-unknown-enc"}) {
            XmlException x = fails(enc(withDecl(e, "<a/>"), StandardCharsets.US_ASCII), e.equals("UTF-32")
                    ? XmlErrorCode.ENCODING_MISMATCH : XmlErrorCode.UNSUPPORTED_ENCODING);
            assertTrue(x.getMessage().contains(e) || e.equals("UTF-32"), x.getMessage());
        }
        fails(new byte[] {(byte) 0xFF, (byte) 0xFE, 0, 0, '<', 0, 0, 0}, XmlErrorCode.UNSUPPORTED_ENCODING);
    }

    @Test
    void readerSurrogatesAndOwnership() {
        XmlException x = assertThrows(XmlException.class,
                () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.reader(new StringReader("<a>\uD800x</a>"), true))));
        assertEquals(XmlErrorCode.INVALID_ENCODED_CHARACTER, x.code());
        assertEquals(3, x.location().byteOffset(), "Reader errors report the character offset");
        assertThrows(XmlException.class,
                () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.reader(new StringReader("<a>\uDC00</a>"), true))));
        assertThrows(XmlException.class,
                () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.reader(new StringReader("<a>x</a>\uD800"), true))));
        int[] closes = {0};
        Reader owned = new StringReader("<a/>") {
            @Override
            public void close() {
                closes[0]++;
                super.close();
            }
        };
        NativeEvents.trace(Xml.ENGINE.open(XmlSource.reader(owned, true)));
        assertEquals(1, closes[0]);
        Reader borrowed = new StringReader("<a/>") {
            @Override
            public void close() {
                closes[0]++;
            }
        };
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.reader(borrowed, false))) {
            NativeEvents.trace(c);
        }
        assertEquals(1, closes[0]);
    }

    @Test
    void detectionFailureClosesOwnedStream() {
        ChunkedInputStream in = new ChunkedInputStream(new byte[] {0, 0, (byte) 0xFE, (byte) 0xFF, 0, 0, 0, '<'}, 2);
        assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.inputStream(in, true)));
        assertEquals(1, in.closeCount());
    }


    @Test
    void transcodedLocationsHaveLineAndColumnButNoByteOffset() {
        byte[] doc = enc("<a>\r\n  <b/>é<c/></a>", StandardCharsets.UTF_16LE, BOM_LE);
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(doc))) {
            List<XmlLocation> locs = new ArrayList<>();
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT) {
                    locs.add(c.location());
                }
            }
            assertEquals(List.of(new XmlLocation(-1, 1, 1), new XmlLocation(-1, 2, 3), new XmlLocation(-1, 2, 8)), locs);
            assertEquals(-1, c.location().byteOffset());
        }
    }

    @Test
    void maxInputBytesAppliesToTheOriginalBytes() {
        byte[] doc = enc("<a>" + "x".repeat(100) + "</a>", StandardCharsets.UTF_16BE, BOM_BE);
        XmlEngine exact = Xml.withLimits(XmlLimits.builder().maxInputBytes(doc.length).build());
        NativeEvents.trace(exact.open(XmlSource.bytes(doc)));
        NativeEvents.trace(exact.open(XmlSource.inputStream(new ChunkedInputStream(doc, 7), true)));
        XmlEngine less = Xml.withLimits(XmlLimits.builder().maxInputBytes(doc.length - 1).build());
        for (XmlSource s : new XmlSource[] {XmlSource.bytes(doc), XmlSource.inputStream(new ChunkedInputStream(doc, 7), true)}) {
            XmlException x = assertThrows(XmlException.class, () -> NativeEvents.trace(less.open(s)));
            assertEquals(XmlErrorCode.INPUT_SIZE_LIMIT, x.code());
            assertEquals(doc.length - 1, x.limit());
        }
    }

    @Test
    void sessionsMixEncodings() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            for (int i = 0; i < 30; i++) {
                String body = BODIES[i % BODIES.length];
                byte[] doc = variants(body).get(i % 8);
                try (XmlCursor c = s.open(i % 2 == 0 ? XmlSource.bytes(doc) : XmlSource.inputStream(new ChunkedInputStream(doc, 5), true))) {
                    assertEquals(utf8Digest(body), NativeEvents.digest(c));
                }
                try (XmlCursor c = s.open(XmlSource.bytes(body.getBytes(StandardCharsets.UTF_8)))) {
                    assertEquals(utf8Digest(body), NativeEvents.digest(c));
                }
            }
        }
    }

    @Test
    void minimumBudgetTranscodes() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build());
        byte[] doc = enc("<a>" + "<b>é𝄞</b>".repeat(2000) + "</a>", StandardCharsets.UTF_16LE, BOM_LE);
        try (XmlCursor c = e.open(XmlSource.inputStream(new ChunkedInputStream(doc, 1000), true))) {
            assertEquals(utf8Digest("<a>" + "<b>é𝄞</b>".repeat(2000) + "</a>"), NativeEvents.digest(c));
        }
    }

    /** A decoding error after good output is reported in document order (same error on every read size). */
    @Test
    void decodingErrorsAreReportedInDocumentOrder() {
        byte[] doc = {(byte) 0xFE, (byte) 0xFF, 0x3C, 0x62, (byte) 0xC2, (byte) 0xB7, 0x6B}; // BOM + odd byte count
        XmlException a = assertThrows(XmlException.class, () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.bytes(doc))));
        for (int chunk = 1; chunk <= doc.length; chunk++) {
            int c = chunk;
            XmlException b = assertThrows(XmlException.class,
                    () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.inputStream(new ChunkedInputStream(doc, c), true))));
            assertEquals(a.code(), b.code(), "chunk " + chunk);
        }
        assertEquals(XmlErrorCode.CONTENT_OUTSIDE_ROOT, a.code(), "the decodable prefix is not well-formed and comes first");
    }

    /**
     * (fuzz seed 2402): with the whole document in memory, a decoding error far after an earlier syntax error
     * was reported first (the parser pulled the deferred failure before scanning the decoded prefix).
     */
    @Test
    void decodingErrorAfterAnEarlierSyntaxErrorOnEveryPath() {
        byte[] doc = java.util.HexFormat.of().parseHex("feffefbbbf3c623920786d6c6e733a6e73313d2275726e3a783f793d3126616d"
                + "703b7a3ddf2220786d6c3a6c616e673d22656e223e3c2f62393e3c3f7069");
        XmlException a = assertThrows(XmlException.class, () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.bytes(doc))));
        if (a.code() != XmlErrorCode.CONTENT_OUTSIDE_ROOT) {
            a.printStackTrace();
        }
        assertEquals(XmlErrorCode.CONTENT_OUTSIDE_ROOT, a.code(), "U+EFBB at character 1 precedes the lone surrogate");
        samePathsAndCode(doc, a.code());
        // the other two fuzz findings of the same campaign
        for (String hex : new String[] {"feff3c3f786d6c2076657273696f6e3d22312e302220656e636f64696e673d225554462d38223f3e3cf090808071c2b76b20786d6c6e733a713d2275726e3a632220786d6c6e733d222220713af0908080713d2726237835443b5df09f98805d5d2661706f733b27206974656dc2b76b3d22610a622063267175de743b22205f755f7a3d22e697e69cac27262331333b26616d703b616d703b222f3e0a3c212d2dc3a92d782d2d3e",
            "feff3c3f786d6c2076657273db6f6e3d27312e3027207374616e64616c6f6e653d27796573273f3e3c612e7920c3896c616ec3a93d2222206974656dc3a93d222623393b2220612e793d22262336323b2623393b78262331303b79223e3c3f74313f3e3c2f612e793e3c212d2d2063202d2d3e"}) {
            byte[] d = java.util.HexFormat.of().parseHex(hex);
            XmlException x = assertThrows(XmlException.class, () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.bytes(d))));
            samePathsAndCode(d, x.code());
        }
    }

    private static void samePathsAndCode(byte[] doc, XmlErrorCode expected) {
        for (int chunk = 1; chunk <= doc.length; chunk++) {
            int c = chunk;
            XmlException b = assertThrows(XmlException.class,
                    () -> NativeEvents.trace(Xml.ENGINE.open(XmlSource.inputStream(new ChunkedInputStream(doc, c), true))));
            assertEquals(expected, b.code(), "chunk " + chunk);
        }
        for (int w : new int[] {16, 64, 93, 101, 123, 4096}) {
            int ww = w;
            XmlException b = assertThrows(XmlException.class, () -> NativeEvents.trace(new io.github.xmlith.core.internal.CursorImpl(
                    io.github.xmlith.core.internal.Sources.parser(Xml.ENGINE.limits(), io.github.xmlith.core.internal.ByteInput.of(java.nio.ByteBuffer.wrap(doc)), ww))));
            assertEquals(expected, b.code(), "window " + w);
        }
    }
}
