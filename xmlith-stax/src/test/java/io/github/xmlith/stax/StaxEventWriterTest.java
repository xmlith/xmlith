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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.stax.EventTraces.DOCS;
import static io.github.xmlith.stax.EventTraces.UTF16_DOCS;
import static io.github.xmlith.stax.EventTraces.engine;
import static io.github.xmlith.stax.EventTraces.events;
import static io.github.xmlith.stax.EventTraces.jdk;
import static io.github.xmlith.stax.EventTraces.trace;
import static io.github.xmlith.stax.EventTraces.utf16be;
import static io.github.xmlith.stax.EventTraces.utf8;
import static io.github.xmlith.stax.EventTraces.woodstox;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import javax.xml.stream.XMLEventFactory;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLEventWriter;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.XMLEvent;
import javax.xml.transform.stream.StreamResult;
import org.junit.jupiter.api.Test;

/** XMLEventWriter over the native stream writer: round trips (non-repairing and repairing), foreign events, errors. */
class StaxEventWriterTest {
    static final XMLEventFactory EF = XMLEventFactory.newDefaultFactory();

    static XMLOutputFactory out(boolean repairing) {
        XMLOutputFactory f = new XmlEngineOutputFactory();
        f.setProperty(XMLOutputFactory.IS_REPAIRING_NAMESPACES, repairing);
        return f;
    }

    /** Output as bytes in one of three target forms. */
    static byte[] write(XMLEventReader r, boolean repairing, int target) throws XMLStreamException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        StringWriter s = new StringWriter();
        XMLEventWriter w = switch (target) {
            case 0 -> out(repairing).createXMLEventWriter(b);
            case 1 -> out(repairing).createXMLEventWriter(b, "UTF-16");
            case 2 -> out(repairing).createXMLEventWriter(s);
            default -> out(repairing).createXMLEventWriter(new StreamResult(b));
        };
        w.add(r);
        w.close();
        r.close();
        return target == 2 ? s.toString().getBytes(StandardCharsets.UTF_8) : b.toByteArray();
    }

    /** Repairing writers may declare namespaces differently: compare names, values and content only. */
    static List<String> semantic(List<String> trace) {
        List<String> out = new ArrayList<>();
        for (String t : trace.subList(1, trace.size())) {
            out.add(t.replaceAll(" xmlns:[^ ]*", "").replaceAll(" out:[^ ]*", "").replaceAll(" ctx\\([^)]*\\)=[^ ]*", ""));
        }
        return out;
    }

    @Test
    void eventsFromTheReaderRoundTripThroughTheWriter() throws Exception {
        List<byte[]> inputs = new ArrayList<>();
        for (String d : DOCS) {
            inputs.add(utf8(d));
        }
        for (String d : UTF16_DOCS) {
            inputs.add(utf16be(d));
        }
        for (byte[] in : inputs) {
            List<String> ref = trace(events(woodstox(false), in), true, false);
            for (int target = 0; target < 4; target++) {
                byte[] plain = write(events(engine(false), in), false, target);
                List<String> back = trace(events(woodstox(false), plain), true, false);
                String ctx = new String(in, StandardCharsets.UTF_8) + " -> " + new String(plain,
                        target == 1 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8);
                assertEquals(ref.subList(1, ref.size()), back.subList(1, back.size()), ctx);
                byte[] repaired = write(events(engine(false), in), true, target);
                assertEquals(semantic(ref), semantic(trace(events(woodstox(false), repaired), true, false)),
                        "repairing: " + ctx);
            }
        }
    }

    @Test
    void theDeclarationNamesTheWritersEncodingWhateverTheSourceDeclared() throws Exception {
        String utf16 = "<?xml version='1.0' encoding='UTF-16'?><r>é</r>";
        byte[] asUtf8 = write(events(engine(false), utf16be(utf16)), false, 0);
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><r>é</r>", new String(asUtf8, StandardCharsets.UTF_8));
        byte[] asUtf16 = write(events(engine(false), utf8("<?xml version='1.0' encoding='UTF-8'?><r>é</r>")), false, 1);
        XMLEventReader back = events(woodstox(false), asUtf16);
        javax.xml.stream.events.StartDocument sd = (javax.xml.stream.events.StartDocument) back.nextEvent();
        assertEquals("UTF-16", sd.getCharacterEncodingScheme());
        assertEquals("é", back.nextTag() != null ? back.getElementText() : null);
        // standalone is not written (the native writer has no standalone support; it has no effect without a DTD)
        byte[] sa = write(events(engine(false), utf8("<?xml version='1.0' standalone='yes'?><r/>")), false, 0);
        assertFalse(new String(sa, StandardCharsets.UTF_8).contains("standalone"));
    }

    @Test
    void jdkReaderEventsRoundTripThroughTheEngineWriter() throws Exception {
        for (String d : DOCS) {
            List<String> ref = trace(events(jdk(false), utf8(d)), false, false);
            byte[] o = write(events(jdk(false), utf8(d)), false, 0);
            List<String> back = trace(events(jdk(false), o), false, false);
            assertEquals(ref.subList(1, ref.size()), back.subList(1, back.size()), d);
        }
    }

    @Test
    void factoryConstructedEventsOfEveryKind() throws Exception {
        StringWriter sw = new StringWriter();
        XMLEventWriter w = out(false).createXMLEventWriter(sw);
        w.add(EF.createStartDocument("UTF-16", "1.0", true));
        w.add(EF.createStartElement("", "", "r"));
        w.add(EF.createNamespace("q", "urn:q"));
        w.add(EF.createAttribute("a", "1"));
        w.add(EF.createCharacters("x<"));
        w.add(EF.createCData("c"));
        w.add(EF.createSpace(" "));
        w.add(EF.createIgnorableSpace("\n"));
        w.add(EF.createComment("k"));
        w.add(EF.createProcessingInstruction("t", "d"));
        w.add(EF.createEntityReference("amp", null));
        w.add(EF.createStartElement("q", "urn:q", "e"));
        w.add(EF.createAttribute("q", "urn:q", "z", "2"));
        w.add(EF.createCharacters("t"));
        w.add(EF.createEndElement("q", "urn:q", "e"));
        w.add(EF.createEndElement("", "", "r"));
        w.add(EF.createEndDocument());
        w.close();
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><r xmlns:q=\"urn:q\" a=\"1\">x&lt;<![CDATA[c]]> \n<!--k--><?t d?>&amp;"
                + "<q:e q:z=\"2\">t</q:e></r>", sw.toString());
    }

    @Test
    void inconsistentOrUnsupportedEventsAreRejected() throws Exception {
        XMLEventWriter w = out(false).createXMLEventWriter(new StringWriter());
        w.add(EF.createStartElement("", "", "r"));
        XMLStreamException mismatch = assertThrows(XMLStreamException.class, () -> w.add(EF.createEndElement("", "", "s")));
        assertTrue(mismatch.getMessage().contains("does not match"), mismatch.getMessage());
        assertThrows(XMLStreamException.class, () -> w.add(EF.createDTD("<!DOCTYPE r>")), "secure profile");
        assertThrows(XMLStreamException.class, () -> w.add(EF.createEntityReference("custom", null)), "only predefined entities");
        StringWriter us = new StringWriter();
        XMLEventWriter u = out(false).createXMLEventWriter(us);
        assertThrows(XMLStreamException.class, () -> {
            u.add(EF.createStartElement("p", "urn:unbound", "x"));
            u.add(EF.createEndElement("p", "urn:unbound", "x"));
            u.close();
        }, "non-repairing: an undeclared prefix is an error: " + us);
        XMLEventWriter v = out(false).createXMLEventWriter(new StringWriter());
        assertThrows(XMLStreamException.class, () -> v.add(EF.createStartDocument("UTF-8", "1.1")), "XML 1.0 only");
        XMLEventWriter e = out(false).createXMLEventWriter(new StringWriter());
        assertThrows(XMLStreamException.class, () -> e.add(EF.createEndElement("", "", "r")), "no open element");
        // repairing declares what is missing
        StringWriter rs = new StringWriter();
        XMLEventWriter r = out(true).createXMLEventWriter(rs);
        r.add(EF.createStartElement("p", "urn:p", "x"));
        r.add(EF.createEndElement("p", "urn:p", "x"));
        r.close();
        XMLEventReader back = engine(false).createXMLEventReader(new StringReader(rs.toString()));
        assertEquals("urn:p", back.nextTag().asStartElement().getName().getNamespaceURI(), rs.toString());
    }

    @Test
    void namespaceMethodsDelegateToTheStreamWriter() throws Exception {
        XMLEventWriter w = out(false).createXMLEventWriter(new StringWriter());
        w.setPrefix("p", "urn:p");
        w.setDefaultNamespace("urn:d");
        assertEquals("p", w.getPrefix("urn:p"));
        assertEquals("urn:p", w.getNamespaceContext().getNamespaceURI("p"));
        assertEquals("urn:d", w.getNamespaceContext().getNamespaceURI(""));
        XMLEventWriter c = out(false).createXMLEventWriter(new StringWriter());
        c.setNamespaceContext(new javax.xml.namespace.NamespaceContext() {
            @Override
            public String getNamespaceURI(String prefix) {
                return "z".equals(prefix) ? "urn:z" : null;
            }

            @Override
            public String getPrefix(String namespaceURI) {
                return "urn:z".equals(namespaceURI) ? "z" : null;
            }

            @Override
            public Iterator<String> getPrefixes(String namespaceURI) {
                return List.of("z").iterator();
            }
        });
        assertEquals("z", c.getPrefix("urn:z"));
    }

    @Test
    void closeAndFlushNeverCloseTheTarget() throws Exception {
        boolean[] closed = {false};
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        OutputStream o = new OutputStream() {
            @Override
            public void write(int x) {
                b.write(x);
            }

            @Override
            public void close() {
                closed[0] = true;
            }
        };
        XMLEventWriter w = out(false).createXMLEventWriter(o, "UTF-8");
        w.add(engine(false).createXMLEventReader(new StringReader("<r>t</r>")));
        w.flush();
        assertTrue(b.size() > 0);
        w.close();
        assertFalse(closed[0]);
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><r>t</r>", b.toString(StandardCharsets.UTF_8));
    }

    @Test
    void addingAnEventReaderCopiesAllRemainingEvents() throws Exception {
        XMLEventReader r = engine(false).createXMLEventReader(new ByteArrayInputStream(utf8("<r><a/><b>x</b></r>")));
        r.nextEvent(); // StartDocument
        StringWriter sw = new StringWriter();
        XMLEventWriter w = out(false).createXMLEventWriter(sw);
        XMLEvent root = r.nextEvent();
        w.add(root);
        w.add(r);
        w.close();
        assertEquals("<r><a></a><b>x</b></r>", sw.toString().replace("<a/>", "<a></a>"));
    }
}
