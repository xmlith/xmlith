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
package io.github.xmlith.examples.docs;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLEventWriter;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.stream.events.XMLEvent;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.stax.XmlEngineInputFactory;
import io.github.xmlith.stax.XmlEngineOutputFactory;

/** Documentation example: the opt-in StAX adapter (cursor and event APIs, writer, secure profile). */
public final class StaxExample {
    private StaxExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<orders><order id='1'><total>9.50</total></order><order id='2'><total><![CDATA[3.00]]></total></order></orders>"
            .getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        // tag::reader[]
        XMLInputFactory factory = new XmlEngineInputFactory();      // explicit object; nothing is registered globally
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);  // supported: true or false
        factory.setProperty(XmlEngineInputFactory.LIMITS,          // "io.github.xmlith.limits"
                XmlLimits.secureDefaults().toBuilder().maxDepth(64).build());

        List<String> totals = new ArrayList<>();
        XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(XML));
        while (reader.hasNext()) {
            if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals("total")) {
                totals.add(reader.getElementText());
            }
        }
        reader.close();                                             // the caller's stream is not closed
        // end::reader[]
        check(totals.equals(List.of("9.50", "3.00")), "totals " + totals);

        // tag::pitfall[]
        XMLInputFactory lookedUp = XmlEngineInputFactory.newFactory(); // inherited static lookup:
        // returns the JDK's (or a registered provider's) factory, not the Xmlith adapter
        // end::pitfall[]
        check(!(lookedUp instanceof XmlEngineInputFactory), "static lookup is not the adapter");
        check(!(XMLInputFactory.newDefaultFactory() instanceof XmlEngineInputFactory), "default factory unchanged");

        // tag::events[]
        XMLEventReader events = factory.createXMLEventReader(new ByteArrayInputStream(XML));
        ByteArrayOutputStream copy = new ByteArrayOutputStream();
        XMLEventWriter writer = new XmlEngineOutputFactory().createXMLEventWriter(copy, "UTF-8");
        int elements = 0;
        while (events.hasNext()) {
            XMLEvent e = events.nextEvent();      // immutable: stays valid after the reader advances
            if (e.isStartElement()) {
                elements++;
            }
            writer.add(e);                        // written through the native, well-formedness-checking writer
        }
        writer.close();
        events.close();
        // end::events[]
        check(elements == 5, "elements " + elements);
        String copied = copy.toString(StandardCharsets.UTF_8);
        check(copied.contains("<order id=\"1\">") && copied.contains("9.50"), "copied " + copied);

        // tag::writer[]
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        XMLOutputFactory outputs = new XmlEngineOutputFactory();
        XMLStreamWriter w = outputs.createXMLStreamWriter(out, "UTF-8");
        w.writeStartDocument("UTF-8", "1.0");
        w.writeStartElement("order");
        w.writeAttribute("id", "3");
        w.writeCharacters("a < b & c");                         // escaped by the native writer
        w.writeEndElement();
        w.writeEndDocument();
        w.close();                                               // flushes; the target stream stays open
        // end::writer[]
        String written = out.toString(StandardCharsets.UTF_8);
        check(written.contains("<order id=\"3\">a &lt; b &amp; c</order>"), "written " + written);

        // tag::secure[]
        try {
            XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream(
                    "<!DOCTYPE r [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><r>&x;</r>".getBytes(StandardCharsets.UTF_8)));
            while (r.hasNext()) {
                r.next();
            }
        } catch (XMLStreamException e) {
            // DOCTYPE_PROHIBITED: no DTD is read and no entity is resolved
        }
        try {
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        } catch (IllegalArgumentException e) {
            // only the secure value (false) is accepted
        }
        // end::secure[]
        boolean doctypeRejected = false;
        try {
            XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream("<!DOCTYPE r><r/>".getBytes(StandardCharsets.UTF_8)));
            while (r.hasNext()) {
                r.next();
            }
        } catch (XMLStreamException e) {
            Throwable cause = e.getNestedException() != null ? e.getNestedException() : e.getCause();
            doctypeRejected = cause instanceof io.github.xmlith.XmlException x && x.code() == io.github.xmlith.XmlErrorCode.DOCTYPE_PROHIBITED;
        }
        check(doctypeRejected, "DOCTYPE rejected");
        boolean dtdRefused = false;
        try {
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        } catch (IllegalArgumentException e) {
            dtdRefused = true;
        }
        check(dtdRefused, "supportDTD=true refused");
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);                     // the secure value is accepted
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        boolean allocatorRefused = false;
        try {
            factory.setProperty(XMLInputFactory.ALLOCATOR, null);
        } catch (IllegalArgumentException e) {
            allocatorRefused = true;
        }
        check(allocatorRefused, "allocator property refused");
        System.out.println("StaxExample OK");
    }
}
