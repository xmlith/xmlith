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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.stax.EventTraces.engine;
import static io.github.xmlith.stax.EventTraces.jdk;
import static io.github.xmlith.stax.EventTraces.trace;
import static io.github.xmlith.stax.EventTraces.utf8;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.namespace.QName;
import javax.xml.stream.EventFilter;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.Characters;
import javax.xml.stream.events.EndElement;
import javax.xml.stream.events.Namespace;
import javax.xml.stream.events.ProcessingInstruction;
import javax.xml.stream.events.StartDocument;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamSource;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;

/** XMLEventReader contract over the native stream reader (creation forms, mapping, peek/nextTag/getElementText, errors, close). */
class StaxEventReaderTest {
    static final String DOC = "<?xml version='1.0' encoding='UTF-8' standalone='yes'?>\n"
            + "<a xmlns='urn:d' xmlns:p='urn:p' p:x='1' y='2'>\n <p:b>t&amp;u</p:b><![CDATA[<c>]]><!--k--><?pi d?></a>";

    static XMLInputFactory factory() {
        return new XmlEngineInputFactory();
    }

    static List<XMLEvent> all(XMLEventReader r) throws XMLStreamException {
        List<XMLEvent> out = new ArrayList<>();
        while (r.hasNext()) {
            out.add(r.nextEvent());
        }
        return out;
    }

    @Test
    void everyCreationFormYieldsTheSameEvents() throws Exception {
        XMLInputFactory f = factory();
        List<String> ref = trace(f.createXMLEventReader(new ByteArrayInputStream(utf8(DOC))), true, true);
        assertEquals(ref, trace(f.createXMLEventReader(new ByteArrayInputStream(utf8(DOC)), "UTF-8"), true, true));
        assertEquals(ref, trace(f.createXMLEventReader("urn:sys", new ByteArrayInputStream(utf8(DOC))), true, true));
        assertEquals(ref, trace(f.createXMLEventReader(new StringReader(DOC)), true, true));
        assertEquals(ref, trace(f.createXMLEventReader("urn:sys", new StringReader(DOC)), true, true));
        assertEquals(ref, trace(f.createXMLEventReader(new StreamSource(new StringReader(DOC))), true, true));
        assertEquals(ref, trace(f.createXMLEventReader(new StreamSource(new ByteArrayInputStream(utf8(DOC)))), true, true));
        assertEquals(ref, trace(f.createXMLEventReader(f.createXMLStreamReader(new StringReader(DOC))), true, true));
        // system ids reach every event location
        XMLEventReader r = f.createXMLEventReader("urn:sys", new StringReader(DOC));
        for (XMLEvent e : all(r)) {
            assertEquals("urn:sys", e.getLocation().getSystemId(), e.toString());
        }
        assertThrows(XMLStreamException.class, () -> f.createXMLEventReader(new StreamSource("file:/etc/hosts")),
                "a system-id-only source is never loaded");
        assertThrows(UnsupportedOperationException.class, () -> f.createXMLEventReader(new DOMSource()));
        assertThrows(XMLStreamException.class, () -> f.createXMLEventReader(new ByteArrayInputStream(utf8(DOC)), "UTF-16"),
                "explicit encoding rules of the stream reader apply");
    }

    @Test
    void eventsMapEveryKernelEventWithItsData() throws Exception {
        XMLInputFactory f = factory();
        List<XMLEvent> evs = all(f.createXMLEventReader(new ByteArrayInputStream(utf8(DOC))));
        StartDocument sd = (StartDocument) evs.get(0);
        assertEquals("1.0", sd.getVersion());
        assertEquals("UTF-8", sd.getCharacterEncodingScheme());
        assertTrue(sd.encodingSet());
        assertTrue(sd.isStandalone());
        assertTrue(sd.standaloneSet());
        assertEquals("", sd.getSystemId());
        StartElement a = evs.get(1).asStartElement();
        assertEquals(new QName("urn:d", "a"), a.getName());
        List<String> atts = new ArrayList<>();
        for (Iterator<Attribute> it = a.getAttributes(); it.hasNext(); ) {
            Attribute at = it.next();
            atts.add(at.getName().getPrefix() + ":" + at.getName().getLocalPart() + "=" + at.getValue() + "/" + at.getDTDType());
            assertTrue(at.isSpecified());
            assertTrue(at.isAttribute());
            assertEquals(XMLStreamConstants.ATTRIBUTE, at.getEventType());
        }
        assertEquals(List.of("p:x=1/CDATA", ":y=2/CDATA"), atts, "document order");
        assertEquals("1", a.getAttributeByName(new QName("urn:p", "x")).getValue());
        assertNull(a.getAttributeByName(new QName("x")));
        assertEquals("2", a.getAttributeByName(new QName("y")).getValue());
        List<String> ns = new ArrayList<>();
        for (Iterator<Namespace> it = a.getNamespaces(); it.hasNext(); ) {
            Namespace n = it.next();
            ns.add(n.getPrefix() + "=" + n.getNamespaceURI() + "/" + n.isDefaultNamespaceDeclaration() + "/" + n.getName());
            assertTrue(n.isNamespace());
            assertEquals(XMLStreamConstants.NAMESPACE, n.getEventType());
        }
        assertEquals(List.of("=urn:d/true/{" + XMLConstants.XMLNS_ATTRIBUTE_NS_URI + "}xmlns",
                "p=urn:p/false/{" + XMLConstants.XMLNS_ATTRIBUTE_NS_URI + "}p"), ns);
        assertEquals("urn:p", a.getNamespaceURI("p"));
        assertEquals("urn:d", a.getNamespaceURI(""));
        assertNull(a.getNamespaceURI("q"));
        assertEquals(XMLConstants.XML_NS_URI, a.getNamespaceContext().getNamespaceURI("xml"));
        assertEquals("p", a.getNamespaceContext().getPrefix("urn:p"));
        Characters ws = evs.get(2).asCharacters();
        assertTrue(ws.isWhiteSpace());
        assertFalse(ws.isIgnorableWhiteSpace());
        assertFalse(ws.isCData());
        StartElement b = evs.get(3).asStartElement();
        assertEquals("p", b.getName().getPrefix());
        assertEquals("urn:p", b.getNamespaceURI("p"), "inherited binding");
        assertFalse(b.getNamespaces().hasNext());
        assertEquals("t&u", evs.get(4).asCharacters().getData());
        assertEquals(XMLStreamConstants.CHARACTERS, evs.get(4).getEventType());
        EndElement eb = evs.get(5).asEndElement();
        assertFalse(eb.getNamespaces().hasNext());
        Characters cd = evs.get(6).asCharacters();
        assertTrue(cd.isCData(), "the kernel reports CDATA sections; non-coalescing keeps the flag");
        assertEquals(XMLStreamConstants.CDATA, cd.getEventType());
        assertTrue(cd.isCharacters());
        assertEquals("<c>", cd.getData());
        assertEquals("k", ((javax.xml.stream.events.Comment) evs.get(7)).getText());
        ProcessingInstruction pi = (ProcessingInstruction) evs.get(8);
        assertEquals("pi", pi.getTarget());
        assertEquals("d", pi.getData());
        EndElement ea = evs.get(9).asEndElement();
        List<String> out = new ArrayList<>();
        ea.getNamespaces().forEachRemaining(n -> out.add(n.getPrefix() + "=" + n.getNamespaceURI()));
        assertEquals(List.of("=urn:d", "p=urn:p"), out, "namespaces going out of scope");
        assertTrue(evs.get(10).isEndDocument());
        assertEquals(11, evs.size());
        // locations: start of each event, as the stream reader reports it
        assertEquals(2, a.getLocation().getLineNumber());
        assertEquals(1, a.getLocation().getColumnNumber());
        assertEquals(3, b.getLocation().getLineNumber());
        assertEquals(2, b.getLocation().getColumnNumber());
        // events are immutable copies: still readable after the reader is closed
        assertEquals("1", evs.get(1).asStartElement().getAttributeByName(new QName("urn:p", "x")).getValue());
    }

    @Test
    void documentDefaultsWithoutADeclaration() throws Exception {
        StartDocument bytes = (StartDocument) factory().createXMLEventReader(new ByteArrayInputStream(utf8("<r/>"))).nextEvent();
        assertEquals("1.0", bytes.getVersion());
        assertFalse(bytes.encodingSet());
        assertEquals("UTF-8", bytes.getCharacterEncodingScheme(), "detected encoding");
        assertFalse(bytes.standaloneSet());
        assertFalse(bytes.isStandalone());
        StartDocument chars = (StartDocument) factory().createXMLEventReader(new StringReader("<r/>")).nextEvent();
        assertEquals("UTF-8", chars.getCharacterEncodingScheme(), "documented default for character input");
        byte[] utf16 = EventTraces.utf16le("<r/>");
        StartDocument le = (StartDocument) factory().createXMLEventReader(new ByteArrayInputStream(utf16)).nextEvent();
        assertEquals("UTF-16LE", le.getCharacterEncodingScheme());
        assertFalse(le.encodingSet());
    }

    @Test
    void coalescingMergesCdataIntoOneCharactersEvent() throws Exception {
        List<XMLEvent> evs = all(engine(true).createXMLEventReader(new StringReader("<r>a<![CDATA[b]]>c</r>")));
        assertEquals(4 + 1, evs.size());
        Characters c = evs.get(2).asCharacters();
        assertEquals("abc", c.getData());
        assertFalse(c.isCData());
        List<XMLEvent> split = all(engine(false).createXMLEventReader(new StringReader("<r>a<![CDATA[b]]>c<![CDATA[]]></r>")));
        assertEquals(List.of("a", "b", "c", ""), split.subList(2, 6).stream().map(e -> e.asCharacters().getData()).toList());
        assertEquals(List.of(false, true, false, true), split.subList(2, 6).stream().map(e -> e.asCharacters().isCData()).toList());
    }

    @Test
    void peekIsIdempotentAndNextEventReturnsThePeekedEvent() throws Exception {
        XMLEventReader r = factory().createXMLEventReader(new StringReader("<r>x</r>"));
        XMLEvent p = r.peek();
        assertSame(p, r.peek());
        assertTrue(p.isStartDocument());
        assertSame(p, r.nextEvent());
        assertTrue(r.peek().isStartElement());
        assertSame(r.peek(), r.next());
        assertTrue(r.nextEvent().isCharacters());
        assertTrue(r.nextEvent().isEndElement());
        assertTrue(r.hasNext());
        assertTrue(r.nextEvent().isEndDocument());
        assertFalse(r.hasNext());
        assertNull(r.peek());
        assertThrows(NoSuchElementException.class, r::nextEvent);
        assertThrows(NoSuchElementException.class, r::next);
        assertThrows(UnsupportedOperationException.class, r::remove);
    }

    @Test
    void nextTagSkipsStartDocumentWhitespaceCommentsAndPis() throws Exception {
        XMLEventReader r = factory().createXMLEventReader(new StringReader("<?p?><!--c--><r>\n <!--c--><?p?> <a>t</a> x<b/></r>"));
        assertEquals("r", r.nextTag().asStartElement().getName().getLocalPart());
        assertEquals("a", r.nextTag().asStartElement().getName().getLocalPart());
        XMLStreamException x = assertThrows(XMLStreamException.class, r::nextTag, "text is not skippable");
        assertTrue(x.getMessage().contains("start or end tag"), x.getMessage());
        assertTrue(r.nextEvent().isCharacters(), "the offending event is not consumed");
        assertTrue(r.nextEvent().isEndElement());
        XMLStreamException y = assertThrows(XMLStreamException.class, r::nextTag, "non-whitespace after a peek");
        assertTrue(y.getLocation().getLineNumber() > 0);
        assertEquals(" x", r.nextEvent().asCharacters().getData());
        assertEquals("b", r.nextTag().asStartElement().getName().getLocalPart());
        assertTrue(r.nextTag().isEndElement());
        assertTrue(r.nextTag().isEndElement());
        assertThrows(XMLStreamException.class, r::nextTag, "END_DOCUMENT is not a tag");
        // after a peek of whitespace
        XMLEventReader q = factory().createXMLEventReader(new StringReader("<r> <a/></r>"));
        q.nextTag();
        assertTrue(q.peek().isCharacters());
        assertEquals("a", q.nextTag().asStartElement().getName().getLocalPart());
    }

    @Test
    void getElementTextWithAndWithoutPeek() throws Exception {
        String doc = "<r><a>x<!--c-->y<![CDATA[z]]><?p?></a><b/><c>q</c><d></d></r>";
        XMLEventReader r = factory().createXMLEventReader(new StringReader(doc));
        r.nextTag();
        r.nextTag();
        assertEquals("xyz", r.getElementText());
        assertTrue(r.nextEvent().isStartElement(), "END_ELEMENT of <a> consumed");
        assertTrue(r.nextEvent().isEndElement());
        r.nextEvent();
        assertTrue(r.peek().isCharacters());
        assertEquals("q", r.getElementText(), "with a peeked text event");
        r.nextEvent();
        assertTrue(r.peek().isEndElement());
        assertEquals("", r.getElementText(), "with a peeked END_ELEMENT");
        assertTrue(r.nextEvent().isEndElement());
        assertThrows(XMLStreamException.class, r::getElementText, "not on START_ELEMENT");
        XMLEventReader m = factory().createXMLEventReader(new StringReader("<r><a>t<b/></a></r>"));
        m.nextTag();
        m.nextTag();
        assertThrows(XMLStreamException.class, m::getElementText, "START_ELEMENT inside");
    }

    @Test
    void getElementTextIsBoundedByMaxTextLengthAlsoAfterAPeek() throws Exception {
        XmlEngineInputFactory f = new XmlEngineInputFactory();
        f.setProperty(XmlEngineInputFactory.LIMITS, XmlLimits.builder().maxTextLength(10).build());
        String doc = "<r>123456<!--c-->7890<!--c-->X</r>"; // each text event is within the limit, the element text is not
        XMLEventReader r = f.createXMLEventReader(new StringReader(doc));
        r.nextTag();
        XMLStreamException x = assertThrows(XMLStreamException.class, r::getElementText);
        assertTrue(x.getMessage().contains("TEXT_LENGTH_LIMIT"), x.getMessage());
        XMLEventReader p = f.createXMLEventReader(new StringReader(doc));
        p.nextTag();
        assertTrue(p.peek().isCharacters());
        XMLStreamException y = assertThrows(XMLStreamException.class, p::getElementText);
        assertTrue(y.getMessage().contains("TEXT_LENGTH_LIMIT"), y.getMessage());
        // exactly at the limit, counted in UTF-8 bytes (é = 2 bytes)
        XMLEventReader ok = f.createXMLEventReader(new StringReader("<r>éééé<!--c-->12</r>"));
        ok.nextTag();
        assertEquals("éééé12", ok.getElementText());
        XMLEventReader over = f.createXMLEventReader(new StringReader("<r>éééé<!--c-->123</r>"));
        over.nextTag();
        assertThrows(XMLStreamException.class, over::getElementText);
    }

    @Test
    void malformedInputIsTerminalWithLocationAndTheIteratorWrapsIt() throws Exception {
        XMLEventReader r = factory().createXMLEventReader("urn:s", new StringReader("<r>\n<a></b></r>"));
        XMLStreamException x = assertThrows(XMLStreamException.class, () -> all(r));
        assertEquals(2, x.getLocation().getLineNumber());
        assertInstanceOf(XmlException.class, x.getNestedException());
        assertEquals(XmlErrorCode.MISMATCHED_END_TAG, ((XmlException) x.getNestedException()).code());
        assertFalse(r.hasNext(), "terminal");
        assertSame(x, assertThrows(XMLStreamException.class, r::nextEvent), "the first failure is rethrown");
        assertSame(x, assertThrows(XMLStreamException.class, r::peek));
        assertSame(x, assertThrows(XMLStreamException.class, r::nextTag));
        XMLEventReader it = factory().createXMLEventReader(new StringReader("<r><a></b></r>"));
        NoSuchElementException n = assertThrows(NoSuchElementException.class, () -> {
            while (it.hasNext()) {
                it.next();
            }
        });
        XMLStreamException cause = assertInstanceOf(XMLStreamException.class, n.getCause());
        assertEquals(1, cause.getLocation().getLineNumber());
        // a failure found by peek() is reported by peek() itself
        XMLEventReader p = factory().createXMLEventReader(new StringReader("<r></x>"));
        p.nextEvent();
        p.nextEvent();
        assertThrows(XMLStreamException.class, p::peek);
    }

    @Test
    void closeReleasesTheReaderButNotTheCallerStream() throws Exception {
        boolean[] closed = {false};
        InputStream in = new ByteArrayInputStream(utf8("<r><a/></r>")) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        XMLEventReader r = factory().createXMLEventReader(in);
        r.nextEvent();
        r.close();
        r.close();
        assertFalse(closed[0], "StAX readers never close the caller's stream");
        assertFalse(r.hasNext());
        assertThrows(XMLStreamException.class, r::nextEvent);
        assertThrows(XMLStreamException.class, r::peek);
        all(factory().createXMLEventReader(new ByteArrayInputStream(utf8("<r/>")))); // full read, no close
    }

    @Test
    void propertiesOfTheReaderAndTheFactory() throws Exception {
        XMLEventReader r = engine(true).createXMLEventReader(new StringReader("<r/>"));
        assertEquals(Boolean.TRUE, r.getProperty(XMLInputFactory.IS_NAMESPACE_AWARE));
        assertEquals(Boolean.TRUE, r.getProperty(XMLInputFactory.IS_COALESCING));
        assertEquals(Boolean.FALSE, r.getProperty(XMLInputFactory.SUPPORT_DTD));
        assertNull(r.getProperty("com.example.unknown"), "as the stream reader: unknown properties read as null");
        assertThrows(IllegalArgumentException.class, () -> r.getProperty(null));
        XMLInputFactory f = factory();
        assertThrows(IllegalArgumentException.class, () -> f.setProperty(XMLInputFactory.ALLOCATOR, null));
        assertThrows(UnsupportedOperationException.class, () -> f.setEventAllocator(null));
        assertNull(f.getEventAllocator());
    }

    @Test
    void eventReaderOverAStreamReaderStartsAtItsCurrentEvent() throws Exception {
        XMLStreamReader s = factory().createXMLStreamReader(new StringReader("<r xmlns:p='urn:p'><p:a/></r>"));
        s.nextTag();
        XMLEventReader r = factory().createXMLEventReader(s);
        StartElement first = r.nextEvent().asStartElement();
        assertEquals("r", first.getName().getLocalPart());
        assertEquals("urn:p", r.nextEvent().asStartElement().getName().getNamespaceURI());
        // a foreign (JDK) stream reader works through the interface
        XMLEventReader j = factory().createXMLEventReader(jdk(false).createXMLStreamReader(new StringReader("<r a='1'>t</r>")));
        assertEquals(List.of("SD v=1.0 encSet=false saSet=false sa=false", "SE {}r @{}a=1 t=CDATA spec=true byName=true ctx()= ctx(unbound)=null",
                "T t", "EE {}r", "ED"), trace(j, true, false));
    }

    @Test
    void filteredEventReader() throws Exception {
        String doc = "<r><a>1</a><!--c--><b>2</b></r>";
        EventFilter starts = XMLEvent::isStartElement;
        XMLEventReader r = factory().createFilteredReader(factory().createXMLEventReader(new StringReader(doc)), starts);
        List<String> names = new ArrayList<>();
        assertTrue(r.peek().isStartElement());
        while (r.hasNext()) {
            names.add(r.nextEvent().asStartElement().getName().getLocalPart());
        }
        assertEquals(List.of("r", "a", "b"), names);
        assertNull(r.peek());
        assertThrows(NoSuchElementException.class, r::nextEvent);
        // same sequence as the JDK's filtered reader over its own events
        XMLEventReader j = jdk(false).createFilteredReader(jdk(false).createXMLEventReader(new StringReader(doc)), starts);
        List<String> jn = new ArrayList<>();
        while (j.hasNext()) {
            jn.add(j.nextEvent().asStartElement().getName().getLocalPart());
        }
        assertEquals(jn, names);
        // nextTag and getElementText through the filter
        XMLEventReader t = factory().createFilteredReader(factory().createXMLEventReader(new StringReader(doc)),
                e -> !e.isStartDocument());
        assertEquals("r", t.nextTag().asStartElement().getName().getLocalPart());
        assertEquals("a", t.nextTag().asStartElement().getName().getLocalPart());
        assertEquals("1", t.getElementText());
        assertEquals(Boolean.TRUE, t.getProperty(XMLInputFactory.IS_NAMESPACE_AWARE));
        t.close();
        // a malformed document surfaces through the filter
        XMLEventReader bad = factory().createFilteredReader(factory().createXMLEventReader(new StringReader("<r><a></b></r>")), starts);
        assertThrows(XMLStreamException.class, () -> {
            while (bad.hasNext()) {
                bad.nextEvent();
            }
        });
    }

    @Test
    void filteredStreamReaderMatchesTheJdk() throws Exception {
        String doc = "<r><a>1</a><!--c--><b>2</b></r>";
        for (javax.xml.stream.StreamFilter filter : new javax.xml.stream.StreamFilter[] {XMLStreamReader::isStartElement,
            s -> s.getEventType() == XMLStreamConstants.COMMENT || s.isEndElement()}) {
            XMLStreamReader j = jdk(false).createFilteredReader(jdk(false).createXMLStreamReader(new StringReader(doc)), filter);
            XMLStreamReader w = EventTraces.woodstox(false).createFilteredReader(
                    EventTraces.woodstox(false).createXMLStreamReader(new StringReader(doc)), filter);
            XMLStreamReader e = factory().createFilteredReader(factory().createXMLStreamReader(new StringReader(doc)), filter);
            List<String> ref = streamTrace(j);
            assertEquals(ref, streamTrace(w), "the references agree (both end on an unaccepted END_DOCUMENT)");
            assertEquals(ref, streamTrace(e));
        }
    }

    static List<String> streamTrace(XMLStreamReader r) throws XMLStreamException {
        List<String> out = new ArrayList<>();
        out.add("first " + r.getEventType());
        while (r.hasNext()) {
            int e = r.next();
            out.add(e + (r.hasName() ? " " + r.getLocalName() : ""));
        }
        return out;
    }

    /** An event reader over a START_ELEMENT-only filtered stream reader still sees correct namespace scopes. */
    @Test
    void namespaceContextIsCorrectOverAFilteredStreamReader() throws Exception {
        String doc = "<r><a xmlns:p='urn:p'><p:x/></a><b/></r>";
        XMLStreamReader filtered = factory().createFilteredReader(factory().createXMLStreamReader(new StringReader(doc)),
                XMLStreamReader::isStartElement);
        XMLEventReader r = factory().createXMLEventReader(filtered);
        List<String> seen = new ArrayList<>();
        while (r.hasNext()) {
            XMLEvent e = r.nextEvent();
            if (e.isEndDocument()) { // a filtered stream reader ends on END_DOCUMENT even if rejected (JDK and Woodstox too)
                continue;
            }
            StartElement se = e.asStartElement();
            NamespaceContext ctx = se.getNamespaceContext();
            seen.add(se.getName().getLocalPart() + "=" + se.getNamespaceURI("p") + "/" + ctx.getNamespaceURI("p"));
        }
        assertEquals(List.of("r=null/", "a=urn:p/urn:p", "x=urn:p/urn:p", "b=null/"), seen);
    }

    @Test
    void writeAsEncodedUnicodeEscapesAndToStringUsesIt() throws Exception {
        List<XMLEvent> evs = all(factory().createXMLEventReader(new StringReader(
                "<p:r xmlns:p='urn:p' a='&lt;&amp;&quot;&#9;'>x&lt;&amp;&gt;<![CDATA[c]]><!--k--><?t d?></p:r>")));
        StringWriter w = new StringWriter();
        for (XMLEvent e : evs) {
            e.writeAsEncodedUnicode(w);
        }
        assertEquals("<?xml version=\"1.0\"?><p:r xmlns:p=\"urn:p\" a=\"&lt;&amp;&quot;&#9;\">x&lt;&amp;&gt;<![CDATA[c]]><!--k--><?t d?></p:r>",
                w.toString());
        assertEquals("<p:r xmlns:p=\"urn:p\" a=\"&lt;&amp;&quot;&#9;\">", evs.get(1).toString());
        // the written form parses back to the same events
        assertEquals(trace(factory().createXMLEventReader(new StringReader(w.toString())), true, false).subList(1, 7),
                trace(factory().createXMLEventReader(new StringReader(
                        "<p:r xmlns:p='urn:p' a='&lt;&amp;&quot;&#9;'>x&lt;&amp;&gt;<![CDATA[c]]><!--k--><?t d?></p:r>")), true, false)
                        .subList(1, 7));
    }
}
