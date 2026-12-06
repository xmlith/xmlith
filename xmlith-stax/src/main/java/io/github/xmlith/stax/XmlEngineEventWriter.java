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

import java.util.ArrayDeque;
import java.util.Iterator;
import javax.xml.namespace.NamespaceContext;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLEventWriter;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.Characters;
import javax.xml.stream.events.Comment;
import javax.xml.stream.events.EntityReference;
import javax.xml.stream.events.Namespace;
import javax.xml.stream.events.ProcessingInstruction;
import javax.xml.stream.events.StartDocument;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;

/**
 * {@link XMLEventWriter} over the adapter's native stream writer. Accepts events from any implementation
 * (this adapter's reader, the JDK's or Woodstox's reader, any {@code XMLEventFactory}); every event goes through the
 * native writer, which enforces well-formedness. Mapping:
 * <ul>
 * <li>StartDocument: an XML declaration naming the writer's <em>actual</em> output encoding (the event's encoding
 *     describes its source); version must be 1.0; {@code standalone} is not written (the native writer has no
 *     standalone support, and it has no effect without a DTD).</li>
 * <li>StartElement: start tag, then its namespace declarations, then its attributes, in iteration order.</li>
 * <li>EndElement: must match the open element's expanded name, else {@link XMLStreamException}.</li>
 * <li>Characters: {@code isCData()} -> CDATA section, otherwise escaped text (also SPACE).</li>
 * <li>Attribute / Namespace events: written on the current start tag.</li>
 * <li>EntityReference: only the five predefined entities (written as the escaped character).</li>
 * <li>DTD, entity and notation declarations: {@link XMLStreamException} (secure profile).</li>
 * </ul>
 * {@link #close()} flushes and releases the writer; the target stream or {@link java.io.Writer} is never closed.
 */
final class XmlEngineEventWriter implements XMLEventWriter {
    private final XMLStreamWriter w;
    /** Expanded names of the open elements, innermost first. */
    private final ArrayDeque<QName> open = new ArrayDeque<>();

    XmlEngineEventWriter(XMLStreamWriter w) {
        this.w = w;
    }

    @Override
    public void add(XMLEvent e) throws XMLStreamException {
        switch (e.getEventType()) {
            case XMLStreamConstants.START_DOCUMENT -> {
                String v = ((StartDocument) e).getVersion();
                w.writeStartDocument(v == null ? "1.0" : v);
            }
            case XMLStreamConstants.END_DOCUMENT -> w.writeEndDocument();
            case XMLStreamConstants.START_ELEMENT -> startElement(e.asStartElement());
            case XMLStreamConstants.END_ELEMENT -> {
                QName n = e.asEndElement().getName();
                QName o = open.peek();
                if (o == null || !nz(o.getNamespaceURI()).equals(nz(n.getNamespaceURI())) || !o.getLocalPart().equals(n.getLocalPart())) {
                    throw new XMLStreamException("end element " + n + " does not match the open element " + o, e.getLocation());
                }
                w.writeEndElement();
                open.pop();
            }
            case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> characters(e.asCharacters());
            case XMLStreamConstants.COMMENT -> w.writeComment(((Comment) e).getText());
            case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                ProcessingInstruction pi = (ProcessingInstruction) e;
                w.writeProcessingInstruction(pi.getTarget(), pi.getData() == null ? "" : pi.getData());
            }
            case XMLStreamConstants.ATTRIBUTE -> attribute((Attribute) e);
            case XMLStreamConstants.NAMESPACE -> namespace((Namespace) e);
            case XMLStreamConstants.ENTITY_REFERENCE -> w.writeEntityRef(((EntityReference) e).getName());
            case XMLStreamConstants.DTD -> throw new XMLStreamException("DTD events cannot be written (secure profile)", e.getLocation());
            default -> throw new XMLStreamException("event type " + e.getEventType() + " cannot be written (secure profile)",
                    e.getLocation());
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private void startElement(StartElement se) throws XMLStreamException {
        QName n = se.getName();
        w.writeStartElement(nz(n.getPrefix()), n.getLocalPart(), nz(n.getNamespaceURI()));
        open.push(n);
        for (Iterator<Namespace> it = se.getNamespaces(); it.hasNext(); ) {
            namespace(it.next());
        }
        for (Iterator<Attribute> it = se.getAttributes(); it.hasNext(); ) {
            attribute(it.next());
        }
    }

    private void namespace(Namespace ns) throws XMLStreamException {
        String p = ns.getPrefix();
        if (p == null || p.isEmpty()) {
            w.writeDefaultNamespace(nz(ns.getNamespaceURI()));
        } else {
            w.writeNamespace(p, nz(ns.getNamespaceURI()));
        }
    }

    private void attribute(Attribute a) throws XMLStreamException {
        QName n = a.getName();
        String uri = nz(n.getNamespaceURI());
        if (uri.isEmpty()) {
            w.writeAttribute(n.getLocalPart(), a.getValue());
        } else {
            w.writeAttribute(nz(n.getPrefix()), uri, n.getLocalPart(), a.getValue());
        }
    }

    private void characters(Characters c) throws XMLStreamException {
        if (c.isCData()) {
            w.writeCData(c.getData());
        } else {
            w.writeCharacters(c.getData());
        }
    }

    /** Adds every remaining event of {@code reader} (it is not closed). */
    @Override
    public void add(XMLEventReader reader) throws XMLStreamException {
        while (reader.hasNext()) {
            add(reader.nextEvent());
        }
    }

    @Override
    public void flush() throws XMLStreamException {
        w.flush();
    }

    @Override
    public void close() throws XMLStreamException {
        w.close();
    }

    @Override
    public String getPrefix(String uri) throws XMLStreamException {
        return w.getPrefix(uri);
    }

    @Override
    public void setPrefix(String prefix, String uri) throws XMLStreamException {
        w.setPrefix(prefix, uri);
    }

    @Override
    public void setDefaultNamespace(String uri) throws XMLStreamException {
        w.setDefaultNamespace(uri);
    }

    @Override
    public void setNamespaceContext(NamespaceContext context) throws XMLStreamException {
        w.setNamespaceContext(context);
    }

    @Override
    public NamespaceContext getNamespaceContext() {
        return w.getNamespaceContext();
    }
}
