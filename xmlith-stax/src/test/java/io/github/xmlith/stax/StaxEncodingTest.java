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
package io.github.xmlith.stax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlLimits;

/** Explicit-encoding byte sources, BOM/declaration consistency, bounded text assembly. */
class StaxEncodingTest {
    static XmlEngineInputFactory factory(XmlLimits l) {
        XmlEngineInputFactory f = new XmlEngineInputFactory();
        f.setProperty(XmlEngineInputFactory.LIMITS, l);
        return f;
    }

    static String text(XMLStreamReader r) throws XMLStreamException {
        StringBuilder sb = new StringBuilder();
        while (r.hasNext()) {
            int e = r.next();
            if (e == XMLStreamConstants.CHARACTERS || e == XMLStreamConstants.CDATA) {
                sb.append(r.getText());
            }
        }
        r.close();
        return sb.toString();
    }

    static byte[] bytes(byte[] prefix, String s, Charset cs) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(prefix);
        o.writeBytes(s.getBytes(cs));
        return o.toByteArray();
    }

    static String open(byte[] raw, String enc, long max) throws XMLStreamException {
        return text(factory(XmlLimits.builder().maxInputBytes(max).build()).createXMLStreamReader(new ByteArrayInputStream(raw), enc));
    }

    @Test
    void rawByteLimitHasAnExactBoundaryForEveryExplicitEncoding() throws Exception {
        String doc = "<r>" + "xé".repeat(100) + "</r>";
        for (String enc : new String[] {"UTF-8", "UTF-16BE", "UTF-16LE", "ISO-8859-1"}) {
            byte[] raw = doc.getBytes(Charset.forName(enc));
            assertEquals("xé".repeat(100), open(raw, enc, raw.length), enc);
            XMLStreamException e = assertThrows(XMLStreamException.class, () -> open(raw, enc, raw.length - 1), enc);
            assertTrue(e.getMessage().contains("INPUT_SIZE_LIMIT"), e.getMessage());
        }
        // the BOM counts as raw input
        byte[] withBom = bytes(new byte[] {(byte) 0xFE, (byte) 0xFF}, doc, StandardCharsets.UTF_16BE);
        assertEquals("xé".repeat(100), open(withBom, "UTF-16", withBom.length));
        assertThrows(XMLStreamException.class, () -> open(withBom, "UTF-16", withBom.length - 1));
    }

    @Test
    void bomMustAgreeWithTheExplicitEncoding() throws Exception {
        String doc = "<r>é</r>";
        assertEquals("é", open(bytes(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, doc, StandardCharsets.UTF_8), "UTF-8", 1000));
        assertEquals("é", open(bytes(new byte[] {(byte) 0xFF, (byte) 0xFE}, doc, StandardCharsets.UTF_16LE), "UTF-16", 1000));
        assertEquals("é", open(bytes(new byte[] {(byte) 0xFF, (byte) 0xFE}, doc, StandardCharsets.UTF_16LE), "UTF-16LE", 1000));
        for (Object[] bad : new Object[][] {
            {bytes(new byte[] {(byte) 0xFF, (byte) 0xFE}, doc, StandardCharsets.UTF_16LE), "UTF-8"},
            {bytes(new byte[] {(byte) 0xFF, (byte) 0xFE}, doc, StandardCharsets.UTF_16LE), "UTF-16BE"},
            {bytes(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, doc, StandardCharsets.UTF_8), "ISO-8859-1"},
            {doc.getBytes(StandardCharsets.UTF_16BE), "UTF-16"}}) {
            XMLStreamException e = assertThrows(XMLStreamException.class, () -> open((byte[]) bad[0], (String) bad[1], 1000));
            assertTrue(e.getMessage().contains("ENCODING_MISMATCH"), e.getMessage());
        }
    }

    @Test
    void declarationMustDenoteTheSameCharset() throws Exception {
        String latin = "<?xml version='1.0' encoding='latin1'?><r>é</r>";
        assertEquals("é", open(latin.getBytes(StandardCharsets.ISO_8859_1), "ISO-8859-1", 1000));
        String u16 = "<?xml version='1.0' encoding='UTF-16'?><r>é</r>";
        assertEquals("é", open(u16.getBytes(StandardCharsets.UTF_16LE), "UTF-16LE", 1000));
        assertEquals("é", open(bytes(new byte[] {(byte) 0xFE, (byte) 0xFF}, u16, StandardCharsets.UTF_16BE), "UTF-16", 1000));
        String nodecl = "<r>é</r>";
        assertEquals("é", open(nodecl.getBytes(StandardCharsets.ISO_8859_1), "ISO-8859-1", 1000), "external information decides");
        for (Object[] bad : new Object[][] {
            {"<?xml version='1.0' encoding='UTF-8'?><r/>", "ISO-8859-1", StandardCharsets.ISO_8859_1},
            {"<?xml version='1.0' encoding='UTF-16BE'?><r/>", "UTF-16LE", StandardCharsets.UTF_16LE},
            {"<?xml version='1.0' encoding='EBCDIC-XYZ'?><r/>", "UTF-8", StandardCharsets.UTF_8}}) {
            XMLStreamException e = assertThrows(XMLStreamException.class,
                    () -> open(((String) bad[0]).getBytes((Charset) bad[2]), (String) bad[1], 1000));
            assertTrue(e.getMessage().contains("ENCODING_MISMATCH"), e.getMessage());
        }
        // UTF-16 with a BE BOM but a UTF-16LE declaration contradicts
        byte[] contra = bytes(new byte[] {(byte) 0xFE, (byte) 0xFF}, "<?xml version='1.0' encoding='UTF-16LE'?><r/>", StandardCharsets.UTF_16BE);
        assertThrows(XMLStreamException.class, () -> open(contra, "UTF-16", 1000));
    }

    @Test
    void unsupportedAndMalformedInputFail() {
        for (String enc : new String[] {"UTF-32", "Shift_JIS", "x-unknown"}) {
            XMLStreamException e = assertThrows(XMLStreamException.class, () -> open(Xml8.R, enc, 1000));
            assertTrue(e.getMessage().contains("UNSUPPORTED_ENCODING"), e.getMessage());
        }
        assertThrows(XMLStreamException.class, () -> open(new byte[] {'<', 'r', '>', (byte) 0xC3, '<', '/', 'r', '>'}, "UTF-8", 1000),
                "strict decoding");
    }

    static final class Xml8 {
        static final byte[] R = "<r/>".getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void readerSourcesRemainCharacterBased() throws Exception {
        String doc = "<r>" + "é".repeat(800) + "</r>"; // 807 characters, 1,607 UTF-8 bytes
        XMLInputFactory f = factory(XmlLimits.builder().maxInputBytes(1000).build());
        assertEquals("é".repeat(800), text(f.createXMLStreamReader(new StringReader(doc))));
        assertThrows(XMLStreamException.class, () -> open(doc.getBytes(StandardCharsets.UTF_8), "UTF-8", 1000));
    }

    @Test
    void coalescingAndGetElementTextAreBoundedByMaxTextLength() throws Exception {
        String doc = "<r>" + "a".repeat(60) + "<![CDATA[" + "b".repeat(60) + "]]></r>";
        XmlEngineInputFactory f = factory(XmlLimits.builder().maxTextLength(100).build());
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        XMLStreamException e = assertThrows(XMLStreamException.class, () -> text(f.createXMLStreamReader(new StringReader(doc))));
        assertTrue(e.getMessage().contains("TEXT_LENGTH_LIMIT"), e.getMessage());
        XmlEngineInputFactory g = factory(XmlLimits.builder().maxTextLength(100).build());
        XMLStreamReader r = g.createXMLStreamReader(new StringReader(doc));
        r.nextTag();
        XMLStreamException e2 = assertThrows(XMLStreamException.class, r::getElementText);
        assertTrue(e2.getMessage().contains("TEXT_LENGTH_LIMIT"), e2.getMessage());
        // at the limit: accepted
        XmlEngineInputFactory h = factory(XmlLimits.builder().maxTextLength(120).build());
        h.setProperty(XMLInputFactory.IS_COALESCING, true);
        assertEquals(120, text(h.createXMLStreamReader(new StringReader(doc))).length());
        XMLStreamReader r2 = factory(XmlLimits.builder().maxTextLength(120).build()).createXMLStreamReader(new StringReader(doc));
        r2.nextTag();
        assertEquals(120, r2.getElementText().length());
    }
}
