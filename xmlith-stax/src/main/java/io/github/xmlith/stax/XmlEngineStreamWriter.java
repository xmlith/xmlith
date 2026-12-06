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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;

/**
 * {@link XMLStreamWriter} over the native {@link XmlWriter}. The native writer enforces
 * well-formedness (names, characters, nesting, one root, namespace consistency); violations are
 * {@link XMLStreamException}s. Non-repairing: prefixes must be bound (setPrefix / writeNamespace)
 * before use. {@code writeDTD} is rejected (secure profile); {@code writeEntityRef} accepts only the
 * five predefined entities. {@link #close()} never closes the underlying output.
 */
final class XmlEngineStreamWriter implements XMLStreamWriter {
    private final XmlWriter w;
    private final XmlWriterOptions options;
    private final boolean repairing;
    // prefix bindings per element (setPrefix / writeNamespace), innermost last
    private final List<String> prefixes = new ArrayList<>();
    private final List<String> uris = new ArrayList<>();
    private final List<Integer> marks = new ArrayList<>();
    private boolean emptyPending;
    private NamespaceContext root;

    XmlEngineStreamWriter(XmlWriter w, XmlWriterOptions options, boolean repairing) {
        this.w = w;
        this.options = options;
        this.repairing = repairing;
        marks.add(0);
    }

    private interface Op {
        void run() throws XmlException;
    }

    private void call(Op op) throws XMLStreamException {
        try {
            op.run();
        } catch (XmlException e) {
            throw Stax.translate(e);
        }
    }

    private void closeEmpty() throws XMLStreamException {
        if (emptyPending) {
            emptyPending = false;
            call(w::writeEndElement);
            pop();
        }
    }

    private void push() {
        marks.add(prefixes.size());
    }

    private void pop() {
        int m = marks.remove(marks.size() - 1);
        while (prefixes.size() > m) {
            prefixes.remove(prefixes.size() - 1);
            uris.remove(uris.size() - 1);
        }
    }

    private void bind(String prefix, String uri) {
        prefixes.add(prefix);
        uris.add(uri);
    }


    @Override
    public void writeStartElement(String localName) throws XMLStreamException {
        closeEmpty();
        String def = uriOf("");
        call(() -> w.writeStartElement(def == null ? "" : def, localName, ""));
        push();
    }

    @Override
    public void writeStartElement(String namespaceURI, String localName) throws XMLStreamException {
        closeEmpty();
        String p = prefixFor(namespaceURI);
        call(() -> w.writeStartElement(namespaceURI, localName, p));
        push();
    }

    @Override
    public void writeStartElement(String prefix, String localName, String namespaceURI) throws XMLStreamException {
        closeEmpty();
        call(() -> w.writeStartElement(namespaceURI == null ? "" : namespaceURI, localName, prefix == null ? "" : prefix));
        push();
    }

    @Override
    public void writeEmptyElement(String localName) throws XMLStreamException {
        writeStartElement(localName);
        emptyPending = true;
    }

    @Override
    public void writeEmptyElement(String namespaceURI, String localName) throws XMLStreamException {
        writeStartElement(namespaceURI, localName);
        emptyPending = true;
    }

    @Override
    public void writeEmptyElement(String prefix, String localName, String namespaceURI) throws XMLStreamException {
        writeStartElement(prefix, localName, namespaceURI);
        emptyPending = true;
    }

    @Override
    public void writeEndElement() throws XMLStreamException {
        closeEmpty();
        call(w::writeEndElement);
        pop();
    }

    @Override
    public void writeEndDocument() throws XMLStreamException {
        closeEmpty();
        call(w::writeEndDocument);
    }

    /** Flushes and releases the writer; the underlying output is not closed. */
    @Override
    public void close() throws XMLStreamException {
        closeEmpty();
        call(w::close);
    }

    @Override
    public void flush() throws XMLStreamException {
        call(w::flush);
    }


    @Override
    public void writeAttribute(String localName, String value) throws XMLStreamException {
        call(() -> w.writeAttribute(localName, value));
    }

    @Override
    public void writeAttribute(String prefix, String namespaceURI, String localName, String value) throws XMLStreamException {
        call(() -> w.writeAttribute(namespaceURI == null ? "" : namespaceURI, localName, prefix == null ? "" : prefix, value));
    }

    @Override
    public void writeAttribute(String namespaceURI, String localName, String value) throws XMLStreamException {
        String p = namespaceURI == null || namespaceURI.isEmpty() ? "" : attributePrefixFor(namespaceURI);
        call(() -> w.writeAttribute(namespaceURI == null ? "" : namespaceURI, localName, p, value));
    }

    @Override
    public void writeNamespace(String prefix, String namespaceURI) throws XMLStreamException {
        if (prefix == null || prefix.isEmpty() || prefix.equals(XMLConstants.XMLNS_ATTRIBUTE)) {
            writeDefaultNamespace(namespaceURI);
            return;
        }
        call(() -> w.writeNamespace(prefix, namespaceURI));
        bind(prefix, namespaceURI);
    }

    @Override
    public void writeDefaultNamespace(String namespaceURI) throws XMLStreamException {
        call(() -> w.writeNamespace("", namespaceURI == null ? "" : namespaceURI));
        bind("", namespaceURI == null ? "" : namespaceURI);
    }

    private String uriOf(String prefix) {
        for (int i = prefixes.size() - 1; i >= 0; i--) {
            if (prefixes.get(i).equals(prefix)) {
                return uris.get(i);
            }
        }
        if (root != null) {
            String u = root.getNamespaceURI(prefix);
            return u == null || u.isEmpty() ? null : u;
        }
        return null;
    }

    private String prefixFor(String uri) throws XMLStreamException {
        String p = getPrefix(uri);
        if (p != null) {
            return p;
        }
        if (uri == null || uri.isEmpty()) {
            return "";
        }
        if (repairing) {
            return ""; // the native writer repairs the binding
        }
        throw new XMLStreamException("namespace " + uri + " is not bound to a prefix (non-repairing writer)");
    }

    private String attributePrefixFor(String uri) throws XMLStreamException {
        for (int i = prefixes.size() - 1; i >= 0; i--) {
            if (uris.get(i).equals(uri) && !prefixes.get(i).isEmpty()) {
                return prefixes.get(i);
            }
        }
        if (repairing) {
            return "ns";
        }
        throw new XMLStreamException("namespace " + uri + " is not bound to a non-empty prefix (attributes need one)");
    }

    @Override
    public String getPrefix(String uri) {
        if (uri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }
        for (int i = prefixes.size() - 1; i >= 0; i--) {
            if (uris.get(i).equals(uri) && uri.equals(uriOfOrEmpty(prefixes.get(i)))) {
                return prefixes.get(i);
            }
        }
        return root == null ? null : root.getPrefix(uri);
    }

    private String uriOfOrEmpty(String prefix) {
        String u = uriOf(prefix);
        return u == null ? "" : u;
    }

    @Override
    public void setPrefix(String prefix, String uri) {
        bind(prefix == null ? "" : prefix, uri == null ? "" : uri);
    }

    @Override
    public void setDefaultNamespace(String uri) {
        bind("", uri == null ? "" : uri);
    }

    @Override
    public void setNamespaceContext(NamespaceContext context) throws XMLStreamException {
        if (root != null || prefixes.size() > 0) {
            throw new XMLStreamException("setNamespaceContext must be called before any output or binding");
        }
        root = context;
    }

    @Override
    public NamespaceContext getNamespaceContext() {
        List<String> p = new ArrayList<>(prefixes);
        List<String> u = new ArrayList<>(uris);
        NamespaceContext r = root;
        return new NamespaceContext() {
            @Override
            public String getNamespaceURI(String prefix) {
                for (int i = p.size() - 1; i >= 0; i--) {
                    if (p.get(i).equals(prefix)) {
                        return u.get(i);
                    }
                }
                return r != null ? r.getNamespaceURI(prefix) : XMLConstants.NULL_NS_URI;
            }

            @Override
            public String getPrefix(String namespaceURI) {
                for (int i = p.size() - 1; i >= 0; i--) {
                    if (u.get(i).equals(namespaceURI)) {
                        return p.get(i);
                    }
                }
                return r != null ? r.getPrefix(namespaceURI) : null;
            }

            @Override
            public Iterator<String> getPrefixes(String namespaceURI) {
                List<String> out = new ArrayList<>();
                for (int i = p.size() - 1; i >= 0; i--) {
                    if (u.get(i).equals(namespaceURI) && !out.contains(p.get(i))) {
                        out.add(p.get(i));
                    }
                }
                return out.iterator();
            }
        };
    }


    @Override
    public void writeCharacters(String text) throws XMLStreamException {
        closeEmpty();
        call(() -> w.writeText(text));
    }

    @Override
    public void writeCharacters(char[] text, int start, int len) throws XMLStreamException {
        closeEmpty();
        call(() -> w.writeText(text, start, len));
    }

    @Override
    public void writeCData(String data) throws XMLStreamException {
        closeEmpty();
        call(() -> w.writeCData(data));
    }

    @Override
    public void writeComment(String data) throws XMLStreamException {
        closeEmpty();
        call(() -> w.writeComment(data));
    }

    @Override
    public void writeProcessingInstruction(String target) throws XMLStreamException {
        writeProcessingInstruction(target, "");
    }

    @Override
    public void writeProcessingInstruction(String target, String data) throws XMLStreamException {
        closeEmpty();
        call(() -> w.writeProcessingInstruction(target, data == null ? "" : data));
    }

    @Override
    public void writeDTD(String dtd) throws XMLStreamException {
        throw new XMLStreamException("DTD output is not supported by the secure profile");
    }

    @Override
    public void writeEntityRef(String name) throws XMLStreamException {
        String v = switch (name) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "apos" -> "'";
            default -> throw new XMLStreamException("only the predefined entities can be written (no DTD): " + name);
        };
        writeCharacters(v); // the writer escapes it back as a predefined reference where required
    }

    @Override
    public void writeStartDocument() throws XMLStreamException {
        call(w::writeXmlDeclaration);
    }

    @Override
    public void writeStartDocument(String version) throws XMLStreamException {
        if (version != null && !version.equals("1.0")) {
            throw new XMLStreamException("only XML 1.0 can be written");
        }
        writeStartDocument();
    }

    @Override
    public void writeStartDocument(String encoding, String version) throws XMLStreamException {
        if (encoding != null && !encoding.equalsIgnoreCase(options.encoding())
                && !(encoding.equalsIgnoreCase("UTF-16") && options.encoding().startsWith("UTF-16"))) {
            throw new XMLStreamException("declared encoding " + encoding + " differs from the output encoding " + options.encoding());
        }
        writeStartDocument(version);
    }

    @Override
    public Object getProperty(String name) {
        if (XMLOutputFactory.IS_REPAIRING_NAMESPACES.equals(name)) {
            return repairing;
        }
        throw new IllegalArgumentException("unsupported property " + name);
    }
}
