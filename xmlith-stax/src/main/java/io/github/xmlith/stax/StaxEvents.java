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

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.namespace.QName;
import javax.xml.stream.Location;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.Characters;
import javax.xml.stream.events.Comment;
import javax.xml.stream.events.EndDocument;
import javax.xml.stream.events.EndElement;
import javax.xml.stream.events.Namespace;
import javax.xml.stream.events.ProcessingInstruction;
import javax.xml.stream.events.StartDocument;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;

/**
 * Immutable {@link XMLEvent} objects for the event reader, built from the current state of any
 * namespace-aware {@link XMLStreamReader} through its public interface.
 *
 * <p><b>Why own classes</b> rather than {@code XMLEventFactory.newDefaultFactory()}: the JDK's
 * {@code StartElementEvent} keeps attributes in a {@code HashMap} (document order is lost); its factory carries one
 * mutable "current location" shared by every event it creates; and its {@code StartDocument} cannot express
 * "standalone not declared" together with a version. These classes keep attribute and namespace order, copy every
 * value eagerly (events never call back into the reader, so they stay valid after the reader advances or closes  -
 * the kernel's value views expire on advance) and snapshot each event's location.
 *
 * <p>Event typing follows Woodstox: a CDATA section is a {@link Characters} event whose {@link #getEventType()} is
 * {@code CDATA} and whose {@code isCharacters()} is true (likewise {@code SPACE}).
 */
final class StaxEvents {
    private StaxEvents() {
    }


    /**
     * The event for the reader's current state. The reader is not advanced. Event kinds outside the secure profile
     * (DTD, entity reference, entity/notation declaration, stand-alone attribute/namespace) are rejected.
     */
    static XMLEvent allocate(XMLStreamReader r) throws XMLStreamException {
        int type = r.getEventType();
        Location loc = snapshot(r.getLocation());
        return switch (type) {
            case XMLStreamConstants.START_DOCUMENT -> {
                String version = r.getVersion();
                String declared = r.getCharacterEncodingScheme();
                String detected = r.getEncoding();
                String encoding = declared != null ? declared : detected != null ? detected : "UTF-8";
                String sys = loc.getSystemId();
                yield new StartDocumentEvent(loc, version == null ? "1.0" : version, encoding, declared != null,
                        r.isStandalone(), r.standaloneSet(), sys == null ? "" : sys);
            }
            case XMLStreamConstants.START_ELEMENT -> {
                int na = r.getAttributeCount();
                List<Attribute> atts = na == 0 ? List.of() : new ArrayList<>(na);
                for (int i = 0; i < na; i++) {
                    atts.add(new AttributeEvent(loc, name(r.getAttributeName(i)), r.getAttributeValue(i), r.getAttributeType(i),
                            r.isAttributeSpecified(i)));
                }
                yield new StartElementEvent(loc, name(r.getName()), list(atts), namespaces(r, loc), r.getNamespaceContext());
            }
            case XMLStreamConstants.END_ELEMENT -> new EndElementEvent(loc, name(r.getName()), namespaces(r, loc));
            case XMLStreamConstants.CHARACTERS -> new CharactersEvent(loc, r.getText(), false, false);
            case XMLStreamConstants.CDATA -> new CharactersEvent(loc, r.getText(), true, false);
            case XMLStreamConstants.SPACE -> new CharactersEvent(loc, r.getText(), false, true);
            case XMLStreamConstants.COMMENT -> new CommentEvent(loc, r.getText());
            case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                String data = r.getPIData();
                yield new PiEvent(loc, r.getPITarget(), data == null ? "" : data);
            }
            case XMLStreamConstants.END_DOCUMENT -> new EndDocumentEvent(loc);
            default -> throw new XMLStreamException("event type " + type
                    + " is outside the secure profile (no DTD, entity reference or stand-alone attribute/namespace events)", loc);
        };
    }

    private static <T> List<T> list(List<T> l) {
        return l.isEmpty() ? List.of() : Collections.unmodifiableList(l);
    }

    private static List<Namespace> namespaces(XMLStreamReader r, Location loc) {
        int n = r.getNamespaceCount();
        if (n == 0) {
            return List.of();
        }
        List<Namespace> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String p = r.getNamespacePrefix(i);
            String u = r.getNamespaceURI(i);
            out.add(new NamespaceEvent(loc, p == null ? "" : p, u == null ? "" : u));
        }
        return Collections.unmodifiableList(out);
    }

    /** The same name with {@code ""} (never null) for an absent namespace URI or prefix. */
    private static QName name(QName q) {
        String u = q.getNamespaceURI();
        String p = q.getPrefix();
        if (u != null && p != null) {
            return q;
        }
        return new QName(u == null ? "" : u, q.getLocalPart(), p == null ? "" : p);
    }

    /** Immutable copy of a location (a foreign reader may return a live object). */
    static Location snapshot(Location l) {
        if (l == null) {
            return UNKNOWN;
        }
        if (l instanceof Loc) {
            return l;
        }
        return new Loc(l.getLineNumber(), l.getColumnNumber(), l.getCharacterOffset(), l.getPublicId(), l.getSystemId());
    }

    static final Location UNKNOWN = new Loc(-1, -1, -1, null, null);

    record Loc(int line, int column, int offset, String publicId, String systemId) implements Location {
        @Override
        public int getLineNumber() {
            return line;
        }

        @Override
        public int getColumnNumber() {
            return column;
        }

        @Override
        public int getCharacterOffset() {
            return offset;
        }

        @Override
        public String getPublicId() {
            return publicId;
        }

        @Override
        public String getSystemId() {
            return systemId;
        }

        @Override
        public String toString() {
            return "[line " + line + ", column " + column + ", offset " + offset + "]";
        }
    }


    static String qname(QName n) {
        String p = n.getPrefix();
        return p == null || p.isEmpty() ? n.getLocalPart() : p + ":" + n.getLocalPart();
    }

    static void escapeAttribute(Writer w, String v) throws IOException {
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '&' -> w.write("&amp;");
                case '<' -> w.write("&lt;");
                case '"' -> w.write("&quot;");
                case '\t' -> w.write("&#9;");
                case '\n' -> w.write("&#10;");
                case '\r' -> w.write("&#13;");
                default -> w.write(c);
            }
        }
    }

    static void escapeText(Writer w, String v) throws IOException {
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '&' -> w.write("&amp;");
                case '<' -> w.write("&lt;");
                case '>' -> w.write("&gt;");
                case '\r' -> w.write("&#13;");
                default -> w.write(c);
            }
        }
    }


    abstract static class Base implements XMLEvent {
        private final Location location;

        Base(Location location) {
            this.location = location;
        }

        @Override
        public final Location getLocation() {
            return location;
        }

        @Override
        public boolean isStartElement() {
            return false;
        }

        @Override
        public boolean isAttribute() {
            return false;
        }

        @Override
        public boolean isNamespace() {
            return false;
        }

        @Override
        public boolean isEndElement() {
            return false;
        }

        @Override
        public boolean isEntityReference() {
            return false;
        }

        @Override
        public boolean isProcessingInstruction() {
            return false;
        }

        @Override
        public boolean isCharacters() {
            return false;
        }

        @Override
        public boolean isStartDocument() {
            return false;
        }

        @Override
        public boolean isEndDocument() {
            return false;
        }

        @Override
        public StartElement asStartElement() {
            throw new ClassCastException("event type " + getEventType() + " is not a StartElement");
        }

        @Override
        public EndElement asEndElement() {
            throw new ClassCastException("event type " + getEventType() + " is not an EndElement");
        }

        @Override
        public Characters asCharacters() {
            throw new ClassCastException("event type " + getEventType() + " is not Characters");
        }

        @Override
        public QName getSchemaType() {
            return null;
        }

        abstract void write(Writer w) throws IOException;

        @Override
        public final void writeAsEncodedUnicode(Writer w) throws XMLStreamException {
            try {
                write(w);
            } catch (IOException e) {
                throw new XMLStreamException(e);
            }
        }

        @Override
        public final String toString() {
            StringWriter w = new StringWriter();
            try {
                write(w);
            } catch (IOException e) {
                throw new IllegalStateException(e); // StringWriter does not fail
            }
            return w.toString();
        }
    }

    static final class StartDocumentEvent extends Base implements StartDocument {
        private final String version;
        private final String encoding;
        private final boolean encodingSet;
        private final boolean standalone;
        private final boolean standaloneSet;
        private final String systemId;

        StartDocumentEvent(Location l, String version, String encoding, boolean encodingSet, boolean standalone,
                boolean standaloneSet, String systemId) {
            super(l);
            this.version = version;
            this.encoding = encoding;
            this.encodingSet = encodingSet;
            this.standalone = standalone;
            this.standaloneSet = standaloneSet;
            this.systemId = systemId;
        }

        @Override
        public int getEventType() {
            return START_DOCUMENT;
        }

        @Override
        public boolean isStartDocument() {
            return true;
        }

        @Override
        public String getSystemId() {
            return systemId;
        }

        @Override
        public String getCharacterEncodingScheme() {
            return encoding;
        }

        @Override
        public boolean encodingSet() {
            return encodingSet;
        }

        @Override
        public boolean isStandalone() {
            return standalone;
        }

        @Override
        public boolean standaloneSet() {
            return standaloneSet;
        }

        @Override
        public String getVersion() {
            return version;
        }

        @Override
        void write(Writer w) throws IOException {
            w.write("<?xml version=\"" + version + "\"");
            if (encodingSet) {
                w.write(" encoding=\"" + encoding + "\"");
            }
            if (standaloneSet) {
                w.write(standalone ? " standalone=\"yes\"" : " standalone=\"no\"");
            }
            w.write("?>");
        }
    }

    static final class EndDocumentEvent extends Base implements EndDocument {
        EndDocumentEvent(Location l) {
            super(l);
        }

        @Override
        public int getEventType() {
            return END_DOCUMENT;
        }

        @Override
        public boolean isEndDocument() {
            return true;
        }

        @Override
        void write(Writer w) {
        }
    }

    static final class StartElementEvent extends Base implements StartElement {
        private final QName name;
        private final List<Attribute> attributes;
        private final List<Namespace> namespaces;
        private final NamespaceContext context;

        StartElementEvent(Location l, QName name, List<Attribute> attributes, List<Namespace> namespaces, NamespaceContext context) {
            super(l);
            this.name = name;
            this.attributes = attributes;
            this.namespaces = namespaces;
            this.context = context;
        }

        @Override
        public int getEventType() {
            return START_ELEMENT;
        }

        @Override
        public boolean isStartElement() {
            return true;
        }

        @Override
        public StartElement asStartElement() {
            return this;
        }

        @Override
        public QName getName() {
            return name;
        }

        @Override
        public Iterator<Attribute> getAttributes() {
            return attributes.iterator();
        }

        @Override
        public Iterator<Namespace> getNamespaces() {
            return namespaces.iterator();
        }

        /** By expanded name (namespace URI and local part; the prefix is ignored, as {@link QName#equals}). */
        @Override
        public Attribute getAttributeByName(QName n) {
            if (n == null) {
                return null;
            }
            for (Attribute a : attributes) {
                if (a.getName().equals(n)) {
                    return a;
                }
            }
            return null;
        }

        @Override
        public NamespaceContext getNamespaceContext() {
            return context;
        }

        /**
         * The URI bound to {@code prefix} in this element's scope; {@code null} for an unbound prefix. For the default
         * prefix {@code ""} without a default namespace the result is {@code ""} (the NamespaceContext convention; the
         * JDK does the same, Woodstox returns null unless {@code xmlns=""} was written).
         */
        @Override
        public String getNamespaceURI(String prefix) {
            if (prefix == null) {
                throw new IllegalArgumentException("prefix must not be null");
            }
            String u = context.getNamespaceURI(prefix);
            if (prefix.isEmpty()) {
                return u == null ? "" : u;
            }
            return u == null || u.isEmpty() ? null : u;
        }

        @Override
        void write(Writer w) throws IOException {
            w.write('<');
            w.write(qname(name));
            for (Namespace n : namespaces) {
                w.write(' ');
                ((NamespaceEvent) n).write(w);
            }
            for (Attribute a : attributes) {
                w.write(' ');
                ((AttributeEvent) a).write(w);
            }
            w.write('>');
        }
    }

    static final class EndElementEvent extends Base implements EndElement {
        private final QName name;
        private final List<Namespace> namespaces;

        EndElementEvent(Location l, QName name, List<Namespace> namespaces) {
            super(l);
            this.name = name;
            this.namespaces = namespaces;
        }

        @Override
        public int getEventType() {
            return END_ELEMENT;
        }

        @Override
        public boolean isEndElement() {
            return true;
        }

        @Override
        public EndElement asEndElement() {
            return this;
        }

        @Override
        public QName getName() {
            return name;
        }

        /** The namespace declarations of the matching start tag: they go out of scope here. */
        @Override
        public Iterator<Namespace> getNamespaces() {
            return namespaces.iterator();
        }

        @Override
        void write(Writer w) throws IOException {
            w.write("</");
            w.write(qname(name));
            w.write('>');
        }
    }

    static class AttributeEvent extends Base implements Attribute {
        private final QName name;
        private final String value;
        private final String type;
        private final boolean specified;

        AttributeEvent(Location l, QName name, String value, String type, boolean specified) {
            super(l);
            this.name = name;
            this.value = value;
            this.type = type == null ? "CDATA" : type;
            this.specified = specified;
        }

        @Override
        public int getEventType() {
            return ATTRIBUTE;
        }

        @Override
        public boolean isAttribute() {
            return true;
        }

        @Override
        public QName getName() {
            return name;
        }

        @Override
        public String getValue() {
            return value;
        }

        @Override
        public String getDTDType() {
            return type;
        }

        @Override
        public boolean isSpecified() {
            return specified;
        }

        @Override
        void write(Writer w) throws IOException {
            w.write(qname(name));
            w.write("=\"");
            escapeAttribute(w, value);
            w.write('"');
        }
    }

    static final class NamespaceEvent extends AttributeEvent implements Namespace {
        private final String prefix;
        private final String uri;

        NamespaceEvent(Location l, String prefix, String uri) {
            super(l, prefix.isEmpty()
                    ? new QName(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, XMLConstants.XMLNS_ATTRIBUTE, "")
                    : new QName(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, prefix, XMLConstants.XMLNS_ATTRIBUTE), uri, "CDATA", true);
            this.prefix = prefix;
            this.uri = uri;
        }

        @Override
        public int getEventType() {
            return NAMESPACE;
        }

        @Override
        public boolean isAttribute() {
            return false;
        }

        @Override
        public boolean isNamespace() {
            return true;
        }

        @Override
        public String getPrefix() {
            return prefix;
        }

        @Override
        public String getNamespaceURI() {
            return uri;
        }

        @Override
        public boolean isDefaultNamespaceDeclaration() {
            return prefix.isEmpty();
        }

        @Override
        void write(Writer w) throws IOException {
            w.write(prefix.isEmpty() ? "xmlns" : "xmlns:" + prefix);
            w.write("=\"");
            escapeAttribute(w, uri);
            w.write('"');
        }
    }

    static final class CharactersEvent extends Base implements Characters {
        private final String data;
        private final boolean cdata;
        private final boolean ignorable;

        CharactersEvent(Location l, String data, boolean cdata, boolean ignorable) {
            super(l);
            this.data = data;
            this.cdata = cdata;
            this.ignorable = ignorable;
        }

        @Override
        public int getEventType() {
            return cdata ? CDATA : ignorable ? SPACE : CHARACTERS;
        }

        @Override
        public boolean isCharacters() {
            return true;
        }

        @Override
        public Characters asCharacters() {
            return this;
        }

        @Override
        public String getData() {
            return data;
        }

        /** True if the data is empty or only XML whitespace (space, tab, line feed, carriage return). */
        @Override
        public boolean isWhiteSpace() {
            for (int i = 0; i < data.length(); i++) {
                char c = data.charAt(i);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean isCData() {
            return cdata;
        }

        /** Always false for kernel events: ignorable whitespace needs a DTD content model (none in the secure profile). */
        @Override
        public boolean isIgnorableWhiteSpace() {
            return ignorable;
        }

        @Override
        void write(Writer w) throws IOException {
            if (cdata) {
                w.write("<![CDATA[");
                w.write(data.replace("]]>", "]]]]><![CDATA[>"));
                w.write("]]>");
            } else {
                escapeText(w, data);
            }
        }
    }

    static final class CommentEvent extends Base implements Comment {
        private final String text;

        CommentEvent(Location l, String text) {
            super(l);
            this.text = text;
        }

        @Override
        public int getEventType() {
            return COMMENT;
        }

        @Override
        public String getText() {
            return text;
        }

        @Override
        void write(Writer w) throws IOException {
            w.write("<!--");
            w.write(text);
            w.write("-->");
        }
    }

    static final class PiEvent extends Base implements ProcessingInstruction {
        private final String target;
        private final String data;

        PiEvent(Location l, String target, String data) {
            super(l);
            this.target = target;
            this.data = data;
        }

        @Override
        public int getEventType() {
            return PROCESSING_INSTRUCTION;
        }

        @Override
        public boolean isProcessingInstruction() {
            return true;
        }

        @Override
        public String getTarget() {
            return target;
        }

        @Override
        public String getData() {
            return data;
        }

        @Override
        void write(Writer w) throws IOException {
            w.write("<?");
            w.write(target);
            if (!data.isEmpty()) {
                w.write(' ');
                w.write(data);
            }
            w.write("?>");
        }
    }
}
