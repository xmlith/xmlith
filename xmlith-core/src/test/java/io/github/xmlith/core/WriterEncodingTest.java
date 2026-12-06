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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.testkit.NativeEvents;

/** UTF-16 writer with matching declaration and output encoding. */
class WriterEncodingTest {

    static void document(XmlWriter w, String text) {
        w.writeXmlDeclaration();
        w.writeStartElement("urn:x", "r", "p");
        w.writeNamespace("p", "urn:x");
        w.writeAttribute("a", "é<𝄞>");
        w.writeText(text);
        w.writeCData("c𝄞d");
        w.writeComment("k é");
        w.writeProcessingInstruction("pi", "data 中");
        w.writeEndDocument();
    }

    static byte[] write(String encoding, String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = Xml.ENGINE.newWriter(out, XmlWriterOptions.defaults().withEncoding(encoding), false)) {
            document(w, text);
        }
        return out.toByteArray();
    }

    static String digest(byte[] doc) {
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(doc))) {
            return NativeEvents.digest(c);
        }
    }

    @Test
    void everyOutputEncodingRoundTripsToTheSameDigest() {
        // text long enough that supplementary characters straddle the 8 KiB drain boundary at every offset
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 9000; i++) {
            sb.append(i % 7 == 0 ? "𝄞" : i % 5 == 0 ? "é" : i % 3 == 0 ? "中" : "x");
        }
        String text = sb.toString();
        String expected = digest(write("UTF-8", text));
        for (String e : XmlWriterOptions.ENCODINGS) {
            byte[] doc = write(e, text);
            assertEquals(expected, digest(doc), e);
            String decl = "<?xml version=\"1.0\" encoding=\"" + e + "\"?>";
            Charset cs = Charset.forName(e.equals("UTF-16") ? "UTF-16BE" : e);
            int skip = e.equals("UTF-16") ? 2 : 0;
            assertTrue(new String(doc, skip, doc.length - skip, cs).startsWith(decl), e);
        }
    }

    @Test
    void byteOrderMarks() {
        byte[] be = write("UTF-16", "x");
        assertArrayEquals(new byte[] {(byte) 0xFE, (byte) 0xFF, 0, '<'}, java.util.Arrays.copyOf(be, 4));
        byte[] le = write("UTF-16LE", "x");
        assertArrayEquals(new byte[] {'<', 0, '?', 0}, java.util.Arrays.copyOf(le, 4));
        byte[] nb = write("UTF-16BE", "x");
        assertArrayEquals(new byte[] {0, '<', 0, '?'}, java.util.Arrays.copyOf(nb, 4));
        assertEquals(new String(nb, StandardCharsets.UTF_16BE).replace("UTF-16BE", "X"),
                new String(le, StandardCharsets.UTF_16LE).replace("UTF-16LE", "X"));
    }

    @Test
    void outputLimitCountsEncodedBytes() {
        byte[] full = write("UTF-16", "abc");
        for (long limit : new long[] {full.length, full.length + 1}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (XmlWriter w = Xml.ENGINE.newWriter(out, XmlWriterOptions.defaults().withEncoding("UTF-16").withMaxOutputBytes(limit), false)) {
                document(w, "abc");
            }
            assertEquals(full.length, out.size());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        XmlWriter w = Xml.ENGINE.newWriter(out, XmlWriterOptions.defaults().withEncoding("UTF-16").withMaxOutputBytes(full.length - 1), false);
        XmlException x = assertThrows(XmlException.class, () -> document(w, "abc"));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, x.code());
        assertEquals(full.length - 1, x.limit());
        w.close();
        assertTrue(out.size() <= full.length - 1, "never writes past the limit: " + out.size());
    }

    @Test
    void bytesWrittenReportsEncodedBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = Xml.ENGINE.newWriter(out, XmlWriterOptions.defaults().withEncoding("UTF-16"), false)) {
            document(w, "abc𝄞");
            w.flush();
            assertEquals(out.size(), w.bytesWritten());
        }
    }

    @Test
    void unsupportedOutputEncodingIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> XmlWriterOptions.defaults().withEncoding("ISO-8859-1"));
        assertThrows(IllegalArgumentException.class, () -> XmlWriterOptions.defaults().withEncoding("UTF-32"));
        assertEquals("UTF-16LE", XmlWriterOptions.defaults().withEncoding("utf-16le").encoding());
    }
}
