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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import org.junit.jupiter.api.Test;

/** The opt-in StAX adapter against Woodstox as the reference, plus contract checks. */
class StaxAdapterTest {
    static final String[] DOCS = {
        "<?xml version='1.0' encoding='UTF-8' standalone='yes'?><r/>",
        "<a xmlns='urn:d' xmlns:p='urn:p' p:x='1' y='2'><p:b>t&amp;u&#x41;</p:b><c xmlns=''>x</c><!--c--><?pi d?></a>",
        "<r>\n  <x>one<![CDATA[<two>]]>three</x>\n  <y a=\"&lt;&quot;\"/>\n</r>",
        "<?pi before?><!-- c --><r xml:lang='en'><q xmlns:z='urn:z'><z:w z:a='v'/></q></r><!-- after -->",
        "<r>é中😀</r>",
    };

    static XMLInputFactory woodstox() {
        XMLInputFactory f = new com.ctc.wstx.stax.WstxInputFactory();
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        return f;
    }

    static XMLInputFactory engine() {
        XMLInputFactory f = new XmlEngineInputFactory();
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        return f;
    }

    /** Event trace with names, namespaces, attributes and text (adjacent text merged). */
    static List<String> trace(XMLStreamReader r) throws XMLStreamException {
        List<String> out = new ArrayList<>();
        out.add("SD " + r.getVersion() + " " + r.standaloneSet() + " " + r.isStandalone());
        StringBuilder text = null;
        while (r.hasNext()) {
            int e = r.next();
            if (e == XMLStreamConstants.CHARACTERS || e == XMLStreamConstants.CDATA || e == XMLStreamConstants.SPACE) {
                text = text == null ? new StringBuilder() : text;
                text.append(r.getText());
                continue;
            }
            if (text != null) {
                out.add("T " + text);
                text = null;
            }
            switch (e) {
                case XMLStreamConstants.START_ELEMENT -> {
                    StringBuilder sb = new StringBuilder("SE " + r.getName() + " p=" + r.getPrefix() + " ns=" + nz(r.getNamespaceURI()));
                    for (int i = 0; i < r.getNamespaceCount(); i++) {
                        sb.append(" xmlns:").append(nz(r.getNamespacePrefix(i))).append('=').append(r.getNamespaceURI(i));
                    }
                    for (int i = 0; i < r.getAttributeCount(); i++) {
                        sb.append(" @").append(r.getAttributeName(i)).append('/').append(r.getAttributePrefix(i)).append('/').append(nz(r.getAttributeNamespace(i)))
                                .append('=').append(r.getAttributeValue(i));
                    }
                    out.add(sb.toString());
                }
                case XMLStreamConstants.END_ELEMENT -> out.add("EE " + r.getName() + " nsc=" + r.getNamespaceCount());
                case XMLStreamConstants.COMMENT -> out.add("C " + r.getText());
                case XMLStreamConstants.PROCESSING_INSTRUCTION -> out.add("PI " + r.getPITarget() + " " + r.getPIData());
                case XMLStreamConstants.END_DOCUMENT -> out.add("ED");
                default -> out.add("? " + e);
            }
        }
        r.close();
        return out;
    }

    /** Woodstox reports "" where the JDK (and this adapter) report null for "no namespace". */
    static String nz(String s) {
        return s == null ? "" : s;
    }

    @Test
    void eventTraceEqualsWoodstox() throws Exception {
        for (String d : DOCS) {
            byte[] b = d.getBytes(StandardCharsets.UTF_8);
            List<String> ref = trace(woodstox().createXMLStreamReader(new ByteArrayInputStream(b)));
            assertEquals(ref, trace(engine().createXMLStreamReader(new ByteArrayInputStream(b))), d);
            assertEquals(ref, trace(engine().createXMLStreamReader(new StringReader(d))), "Reader: " + d);
            assertEquals(ref, trace(engine().createXMLStreamReader(new ByteArrayInputStream(b), "UTF-8")), "explicit: " + d);
        }
    }

    @Test
    void nonCoalescingReportsCdataSeparately() throws Exception {
        XMLStreamReader r = new XmlEngineInputFactory().createXMLStreamReader(new StringReader("<r>a<![CDATA[b]]>c</r>"));
        r.nextTag();
        assertEquals(XMLStreamConstants.CHARACTERS, r.next());
        assertEquals("a", r.getText());
        assertEquals(XMLStreamConstants.CDATA, r.next());
        assertEquals("b", r.getText());
        assertEquals(XMLStreamConstants.CHARACTERS, r.next());
        char[] buf = new char[4];
        assertEquals(1, r.getTextCharacters(0, buf, 0, 4));
        assertEquals('c', buf[0]);
    }

    @Test
    void convenienceMethodsAndNamespaceContext() throws Exception {
        XMLStreamReader r = engine().createXMLStreamReader(new StringReader(
                "<a xmlns:p='urn:p'><p:b x='1'> <!--c--> text<?pi?> </p:b><c/></a>"));
        assertEquals(XMLStreamConstants.START_ELEMENT, r.nextTag());
        assertEquals(XMLStreamConstants.START_ELEMENT, r.nextTag());
        r.require(XMLStreamConstants.START_ELEMENT, "urn:p", "b");
        assertEquals("1", r.getAttributeValue(null, "x"));
        assertNull(r.getAttributeValue(null, "y"));
        assertEquals("urn:p", r.getNamespaceURI("p"));
        assertEquals("p", r.getNamespaceContext().getPrefix("urn:p"));
        assertEquals("  text ", r.getElementText());
        assertEquals(XMLStreamConstants.END_ELEMENT, r.getEventType());
        assertEquals(XMLStreamConstants.START_ELEMENT, r.nextTag());
        assertEquals("c", r.getLocalName());
        assertNull(r.getNamespaceURI());
        assertEquals("", r.getPrefix());
        assertThrows(XMLStreamException.class, () -> r.require(XMLStreamConstants.END_ELEMENT, null, null));
        assertThrows(IllegalStateException.class, r::getText);
        XMLStreamReader m = engine().createXMLStreamReader(new StringReader("<a><b/></a>"));
        m.nextTag();
        assertThrows(XMLStreamException.class, m::getElementText);
    }

    @Test
    void malformedInputIsAnXmlStreamExceptionWithLocation() throws Exception {
        XMLStreamReader r = engine().createXMLStreamReader(new StringReader("<r>\n<a></b></r>"));
        XMLStreamException x = assertThrows(XMLStreamException.class, () -> {
            while (r.hasNext()) {
                r.next();
            }
        });
        assertEquals(2, x.getLocation().getLineNumber());
        assertThrows(XMLStreamException.class, () -> trace(engine().createXMLStreamReader(
                new StringReader("<!DOCTYPE r [<!ENTITY e 'x'>]><r>&e;</r>"))), "DTD refused");
        assertThrows(XMLStreamException.class, () -> trace(engine().createXMLStreamReader(
                new ByteArrayInputStream(new byte[] {'<', 'r', '>', (byte) 0xC3, '<', '/', 'r', '>'}))), "bad UTF-8");
    }

    @Test
    void securePropertiesAreFixedAndUnknownOnesRejected() throws Exception {
        XMLInputFactory f = new XmlEngineInputFactory();
        assertEquals(Boolean.FALSE, f.getProperty(XMLInputFactory.SUPPORT_DTD));
        assertEquals(Boolean.FALSE, f.getProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES));
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false); // same value: allowed
        assertThrows(IllegalArgumentException.class, () -> f.setProperty(XMLInputFactory.SUPPORT_DTD, true));
        assertThrows(IllegalArgumentException.class, () -> f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, true));
        assertThrows(IllegalArgumentException.class, () -> f.setProperty(XMLInputFactory.IS_VALIDATING, true));
        assertThrows(IllegalArgumentException.class, () -> f.setProperty("com.example.unknown", 1));
        assertFalse(f.isPropertySupported(XMLInputFactory.ALLOCATOR));
        assertTrue(f.createXMLEventReader(new StringReader("<r/>")).nextEvent().isStartDocument(), "event reader supported");
        f.setXMLResolver((p, s, b, n) -> {
            throw new AssertionError("never invoked");
        });
        assertThrows(XMLStreamException.class, () -> trace(f.createXMLStreamReader(new StringReader(
                "<!DOCTYPE r SYSTEM 'http://example.invalid/x.dtd'><r/>"))), "DOCTYPE refused, resolver not called");
    }

    @Test
    void callerStreamsAreNotClosed() throws Exception {
        boolean[] closed = {false};
        InputStream in = new ByteArrayInputStream("<r/>".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        trace(engine().createXMLStreamReader(in));
        assertFalse(closed[0], "StAX readers do not close the caller's stream");
    }

    @Test
    void writerOutputParsesBackIdentically() throws Exception {
        for (String d : DOCS) {
            for (boolean toWriter : new boolean[] {false, true}) {
                XMLStreamReader r = new XmlEngineInputFactory().createXMLStreamReader(new StringReader(d));
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                StringWriter chars = new StringWriter();
                XMLStreamWriter w = toWriter ? new XmlEngineOutputFactory().createXMLStreamWriter(chars)
                        : new XmlEngineOutputFactory().createXMLStreamWriter(bytes, "UTF-8");
                copy(r, w);
                String out = toWriter ? chars.toString() : bytes.toString(StandardCharsets.UTF_8);
                List<String> a = trace(woodstox().createXMLStreamReader(new StringReader(d)));
                List<String> b = trace(woodstox().createXMLStreamReader(new StringReader(out)));
                assertEquals(a.subList(1, a.size()), b.subList(1, b.size()), d + " -> " + out);
            }
        }
    }

    static void copy(XMLStreamReader r, XMLStreamWriter w) throws XMLStreamException {
        w.writeStartDocument("UTF-8", "1.0");
        while (r.hasNext()) {
            switch (r.next()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    String p = r.getPrefix();
                    w.writeStartElement(p == null ? "" : p, r.getLocalName(), r.getNamespaceURI() == null ? "" : r.getNamespaceURI());
                    for (int i = 0; i < r.getNamespaceCount(); i++) {
                        String np = r.getNamespacePrefix(i);
                        if (np == null || np.isEmpty()) {
                            w.writeDefaultNamespace(r.getNamespaceURI(i));
                        } else {
                            w.writeNamespace(np, r.getNamespaceURI(i));
                        }
                    }
                    for (int i = 0; i < r.getAttributeCount(); i++) {
                        String ns = r.getAttributeNamespace(i);
                        if (ns == null) {
                            w.writeAttribute(r.getAttributeLocalName(i), r.getAttributeValue(i));
                        } else {
                            w.writeAttribute(r.getAttributePrefix(i), ns, r.getAttributeLocalName(i), r.getAttributeValue(i));
                        }
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> w.writeEndElement();
                case XMLStreamConstants.CHARACTERS -> w.writeCharacters(r.getText());
                case XMLStreamConstants.CDATA -> w.writeCData(r.getText());
                case XMLStreamConstants.COMMENT -> w.writeComment(r.getText());
                case XMLStreamConstants.PROCESSING_INSTRUCTION -> w.writeProcessingInstruction(r.getPITarget(), r.getPIData());
                default -> {
                }
            }
        }
        w.writeEndDocument();
        w.close();
    }

    @Test
    void writerContract() throws Exception {
        StringWriter sw = new StringWriter();
        XMLStreamWriter w = new XmlEngineOutputFactory().createXMLStreamWriter(sw);
        w.writeStartElement("r");
        w.setPrefix("p", "urn:p");
        w.writeStartElement("urn:p", "x");
        w.writeNamespace("p", "urn:p");
        w.writeEmptyElement("e");
        w.writeAttribute("a", "1<2");
        w.writeEntityRef("amp");
        w.writeEndElement();
        w.writeEndElement();
        w.writeEndDocument();
        w.close();
        assertEquals("<r><p:x xmlns:p=\"urn:p\"><e a=\"1&lt;2\"/>&amp;</p:x></r>", sw.toString());
        XMLStreamWriter u = new XmlEngineOutputFactory().createXMLStreamWriter(new StringWriter());
        u.writeStartElement("r");
        assertThrows(XMLStreamException.class, () -> u.writeStartElement("urn:unbound", "x"), "non-repairing needs a binding");
        assertThrows(XMLStreamException.class, () -> u.writeDTD("<!DOCTYPE r>"));
        assertThrows(XMLStreamException.class, () -> u.writeEntityRef("custom"));
        XMLStreamWriter bad = new XmlEngineOutputFactory().createXMLStreamWriter(new StringWriter());
        bad.writeStartElement("r");
        assertThrows(XMLStreamException.class, () -> bad.writeCharacters("\u0001"), "illegal character");
        XMLOutputFactory of = new XmlEngineOutputFactory();
        assertThrows(IllegalArgumentException.class, () -> of.setProperty("unknown", true));
        assertTrue(of.createXMLEventWriter(new StringWriter()) != null, "event writer supported");
        // UTF-16 output with declaration
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        XMLStreamWriter w16 = of.createXMLStreamWriter(b, "UTF-16");
        w16.writeStartDocument("UTF-16", "1.0");
        w16.writeStartElement("r");
        w16.writeCharacters("é");
        w16.writeEndDocument();
        w16.close();
        XMLStreamReader back = woodstox().createXMLStreamReader(new ByteArrayInputStream(b.toByteArray()));
        back.nextTag();
        assertEquals("é", back.getElementText());
        assertTrue(b.size() > 0);
    }
}
