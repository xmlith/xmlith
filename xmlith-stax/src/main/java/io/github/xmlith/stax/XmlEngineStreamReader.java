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
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.namespace.QName;
import javax.xml.stream.Location;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;

/**
 * {@link XMLStreamReader} over the native cursor. Events: START_DOCUMENT, START_ELEMENT,
 * END_ELEMENT, CHARACTERS (element-content whitespace included; {@link #isWhiteSpace()} tells),
 * CDATA (CHARACTERS when coalescing), COMMENT, PROCESSING_INSTRUCTION, END_DOCUMENT. Never DTD,
 * ENTITY_REFERENCE (predefined entities are always replaced) or ATTRIBUTE/NAMESPACE events.
 * Absent names follow the JDK's reader: {@code getPrefix()} returns "", {@code getNamespaceURI()} and
 * {@code getAttributeNamespace(i)} return null (Woodstox returns "" for both). Not thread-safe.
 */
final class XmlEngineStreamReader implements XMLStreamReader {
    private final XmlCursor c;
    private final boolean coalescing;
    private final String systemId;
    private final String inputEncoding;
    private final String version;
    private final String declaredEncoding;
    private final Boolean standalone;
    private int ev = START_DOCUMENT;
    private boolean closed;
    // text of the current event (coalesced, or materialized on demand)
    private String text;
    private char[] textChars;
    private Location textLocation;
    // a cursor event read ahead while coalescing
    private XmlEvent pending;
    // in-scope namespace declarations: (prefix, uri) pairs with per-element marks
    private String[] nsPrefix = new String[16];
    private String[] nsUri = new String[16];
    private int nsTop;
    private int[] marks = new int[16];
    private int depth;
    private boolean popOnNext;

    /**
     * Bound for text the adapter assembles from several events (coalescing, {@code getElementText()}), in UTF-8
     * bytes: the same {@code maxTextLength} that bounds one text event in the core (Audit).
     */
    private final int maxTextLength;
    /** UTF-8 length of the current coalesced text. */
    private long textUtf8;

    XmlEngineStreamReader(XmlCursor cursor, boolean coalescing, String systemId, int maxTextLength) throws XMLStreamException {
        this.c = cursor;
        this.maxTextLength = maxTextLength;
        this.coalescing = coalescing;
        this.systemId = systemId;
        try {
            if (cursor.next() != XmlEvent.START_DOCUMENT) {
                throw new IllegalStateException("cursor not at the document start");
            }
        } catch (XmlException e) {
            cursor.close();
            throw Stax.translate(e);
        }
        CursorImpl ci = (CursorImpl) cursor;
        inputEncoding = ci.parser().inputEncoding();
        version = ci.parser().declaredVersion();
        declaredEncoding = ci.parser().declaredEncoding();
        standalone = ci.parser().declaredStandalone();
    }


    @Override
    public boolean hasNext() {
        return ev != END_DOCUMENT;
    }

    @Override
    public int next() throws XMLStreamException {
        if (ev == END_DOCUMENT) {
            throw new NoSuchElementException("END_DOCUMENT reached");
        }
        if (closed) {
            throw new XMLStreamException("reader closed");
        }
        if (popOnNext) {
            popOnNext = false;
            depth--;
            nsTop = marks[depth];
        }
        text = null;
        textChars = null;
        textLocation = null;
        try {
            XmlEvent e = pending != null ? pending : c.next();
            pending = null;
            switch (e) {
                case START_ELEMENT -> {
                    push();
                    return ev = START_ELEMENT;
                }
                case END_ELEMENT -> {
                    popOnNext = true;
                    return ev = END_ELEMENT;
                }
                case TEXT, CDATA -> {
                    if (!coalescing) {
                        return ev = e == XmlEvent.TEXT ? CHARACTERS : XMLStreamConstants.CDATA;
                    }
                    textLocation = Stax.location(c.location(), systemId);
                    textUtf8 = c.text().utf8Length();
                    StringBuilder sb = new StringBuilder(c.text().asString());
                    for (XmlEvent n = c.next(); ; n = c.next()) {
                        if (n == XmlEvent.TEXT || n == XmlEvent.CDATA) {
                            textUtf8 = assembled(textUtf8, c.text().utf8Length(), "coalesced text");
                            sb.append(c.text().asString());
                        } else {
                            pending = n;
                            break;
                        }
                    }
                    text = sb.toString();
                    return ev = CHARACTERS;
                }
                case COMMENT -> {
                    return ev = COMMENT;
                }
                case PROCESSING_INSTRUCTION -> {
                    return ev = PROCESSING_INSTRUCTION;
                }
                case END_DOCUMENT -> {
                    return ev = END_DOCUMENT;
                }
                default -> throw new XMLStreamException("unexpected event " + e);
            }
        } catch (XmlException x) {
            throw Stax.translate(x);
        }
    }

    /** Adds {@code more} UTF-8 bytes to an assembled text of {@code sofar} bytes, enforcing {@link #maxTextLength}. */
    private long assembled(long sofar, long more, String what) throws XMLStreamException {
        long t = sofar + more;
        if (t > maxTextLength) {
            throw new XMLStreamException("TEXT_LENGTH_LIMIT: " + what + " exceeds maxTextLength " + maxTextLength
                    + " (UTF-8 bytes)", getLocation());
        }
        return t;
    }

    private void push() {
        if (depth == marks.length) {
            marks = Arrays.copyOf(marks, depth * 2);
        }
        marks[depth++] = nsTop;
        int n = c.namespaceDeclarationCount();
        for (int i = 0; i < n; i++) {
            if (nsTop == nsPrefix.length) {
                nsPrefix = Arrays.copyOf(nsPrefix, nsTop * 2);
                nsUri = Arrays.copyOf(nsUri, nsTop * 2);
            }
            nsPrefix[nsTop] = c.namespaceDeclarationPrefix(i);
            nsUri[nsTop] = c.namespaceDeclarationUri(i);
            nsTop++;
        }
    }

    @Override
    public int nextTag() throws XMLStreamException {
        int e = next();
        while ((e == CHARACTERS || e == XMLStreamConstants.CDATA || e == SPACE) && isWhiteSpace()
                || e == PROCESSING_INSTRUCTION || e == COMMENT) {
            e = next();
        }
        if (e != START_ELEMENT && e != END_ELEMENT) {
            throw new XMLStreamException("expected a start or end tag, found event " + e, getLocation());
        }
        return e;
    }

    @Override
    public String getElementText() throws XMLStreamException {
        if (ev != START_ELEMENT) {
            throw new XMLStreamException("getElementText() requires START_ELEMENT", getLocation());
        }
        String first = null; // a single text event (the common case) needs no builder
        StringBuilder sb = null;
        long total = 0;
        for (int e = next(); e != END_ELEMENT; e = next()) {
            switch (e) {
                case CHARACTERS, XMLStreamConstants.CDATA, SPACE -> {
                    total = assembled(total, coalescing ? textUtf8 : c.text().utf8Length(), "element text");
                    if (first == null) {
                        first = getText();
                    } else {
                        if (sb == null) {
                            sb = new StringBuilder(first);
                        }
                        sb.append(getText());
                    }
                }
                case PROCESSING_INSTRUCTION, COMMENT -> {
                }
                case START_ELEMENT -> throw new XMLStreamException("element text content may not contain START_ELEMENT",
                        getLocation());
                default -> throw new XMLStreamException("unexpected event " + e + " while reading element text", getLocation());
            }
        }
        return sb != null ? sb.toString() : first != null ? first : "";
    }

    @Override
    public void require(int type, String namespaceURI, String localName) throws XMLStreamException {
        if (type != ev) {
            throw new XMLStreamException("expected event " + type + " but current is " + ev, getLocation());
        }
        if (namespaceURI != null) {
            String u = hasName() ? nz(c.namespaceUri()) : null;
            if (!namespaceURI.equals(u)) {
                throw new XMLStreamException("expected namespace " + namespaceURI + " but found " + u, getLocation());
            }
        }
        if (localName != null) {
            if (!hasName() || !localName.equals(c.localName())) {
                throw new XMLStreamException("expected local name " + localName, getLocation());
            }
        }
    }

    @Override
    public void close() throws XMLStreamException {
        if (!closed) {
            closed = true;
            try {
                c.close(); // the factory never hands over ownership of caller streams: they stay open
            } catch (XmlException e) {
                throw Stax.translate(e);
            }
        }
    }


    @Override
    public int getEventType() {
        return ev;
    }

    @Override
    public boolean isStartElement() {
        return ev == START_ELEMENT;
    }

    @Override
    public boolean isEndElement() {
        return ev == END_ELEMENT;
    }

    @Override
    public boolean isCharacters() {
        return ev == CHARACTERS;
    }

    @Override
    public boolean isWhiteSpace() {
        if (ev != CHARACTERS && ev != XMLStreamConstants.CDATA && ev != SPACE) {
            return false;
        }
        if (text == null) { // scan the decoded UTF-8 in place: no String for ignorable whitespace
            CursorImpl ci = (CursorImpl) c;
            byte[] b = ci.valueArray(-1);
            for (int i = ci.valueOffset(-1), e = i + ci.valueLength(-1); i < e; i++) {
                byte ch = b[i];
                if (ch != ' ' && ch != '\t' && ch != '\n' && ch != '\r') {
                    return false;
                }
            }
            return true;
        }
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch != ' ' && ch != '\t' && ch != '\n' && ch != '\r') {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean hasName() {
        return ev == START_ELEMENT || ev == END_ELEMENT;
    }

    @Override
    public boolean hasText() {
        return ev == CHARACTERS || ev == XMLStreamConstants.CDATA || ev == COMMENT || ev == SPACE;
    }

    private void name(String op) {
        if (!hasName()) {
            throw new IllegalStateException(op + " requires START_ELEMENT or END_ELEMENT (current event " + ev + ")");
        }
    }

    private void start(String op) {
        if (ev != START_ELEMENT) {
            throw new IllegalStateException(op + " requires START_ELEMENT (current event " + ev + ")");
        }
    }

    private static String nz(String s) {
        return s == null || s.isEmpty() ? null : s;
    }


    @Override
    public QName getName() {
        name("getName()");
        String p = c.prefix();
        return new QName(c.namespaceUri(), c.localName(), p);
    }

    @Override
    public String getLocalName() {
        name("getLocalName()");
        return c.localName();
    }

    @Override
    public String getNamespaceURI() {
        name("getNamespaceURI()");
        return nz(c.namespaceUri());
    }

    @Override
    public String getPrefix() {
        name("getPrefix()");
        return c.prefix(); // "" when absent (JDK behaviour)
    }


    @Override
    public int getAttributeCount() {
        start("getAttributeCount()");
        return c.attributeCount();
    }

    @Override
    public QName getAttributeName(int index) {
        start("getAttributeName()");
        return new QName(c.attributeNamespaceUri(index), c.attributeLocalName(index), c.attributePrefix(index));
    }

    @Override
    public String getAttributeNamespace(int index) {
        start("getAttributeNamespace()");
        return nz(c.attributeNamespaceUri(index));
    }

    @Override
    public String getAttributeLocalName(int index) {
        start("getAttributeLocalName()");
        return c.attributeLocalName(index);
    }

    @Override
    public String getAttributePrefix(int index) {
        start("getAttributePrefix()");
        return c.attributePrefix(index);
    }

    @Override
    public String getAttributeType(int index) {
        start("getAttributeType()");
        c.attributeLocalName(index); // index check
        return "CDATA";
    }

    @Override
    public String getAttributeValue(int index) {
        start("getAttributeValue()");
        return c.attributeValue(index).asString();
    }

    @Override
    public boolean isAttributeSpecified(int index) {
        start("isAttributeSpecified()");
        c.attributeLocalName(index);
        return true;
    }

    @Override
    public String getAttributeValue(String namespaceURI, String localName) {
        start("getAttributeValue()");
        for (int i = 0, n = c.attributeCount(); i < n; i++) {
            if (c.attributeLocalName(i).equals(localName)
                    && (namespaceURI == null || namespaceURI.equals(c.attributeNamespaceUri(i)))) {
                return c.attributeValue(i).asString();
            }
        }
        return null;
    }


    private int nsBase() {
        return marks[depth - 1];
    }

    @Override
    public int getNamespaceCount() {
        name("getNamespaceCount()");
        return nsTop - nsBase();
    }

    @Override
    public String getNamespacePrefix(int index) {
        name("getNamespacePrefix()");
        String p = nsPrefix[nsIndex(index)];
        return p.isEmpty() ? null : p;
    }

    @Override
    public String getNamespaceURI(int index) {
        name("getNamespaceURI()");
        return nsUri[nsIndex(index)];
    }

    private int nsIndex(int index) {
        int i = nsBase() + index;
        if (index < 0 || i >= nsTop) {
            throw new IndexOutOfBoundsException("namespace index " + index);
        }
        return i;
    }

    @Override
    public String getNamespaceURI(String prefix) {
        if (prefix == null) {
            throw new IllegalArgumentException("prefix must not be null");
        }
        return lookup(prefix);
    }

    private String lookup(String prefix) {
        if (prefix.equals(XMLConstants.XML_NS_PREFIX)) {
            return XMLConstants.XML_NS_URI;
        }
        if (prefix.equals(XMLConstants.XMLNS_ATTRIBUTE)) {
            return XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
        }
        for (int i = nsTop - 1; i >= 0; i--) {
            if (nsPrefix[i].equals(prefix)) {
                return nsUri[i].isEmpty() ? null : nsUri[i];
            }
        }
        return null;
    }

    /** Snapshot of the bindings in scope at the current event. */
    @Override
    public NamespaceContext getNamespaceContext() {
        String[] p = Arrays.copyOf(nsPrefix, nsTop);
        String[] u = Arrays.copyOf(nsUri, nsTop);
        return new NamespaceContext() {
            @Override
            public String getNamespaceURI(String prefix) {
                if (prefix == null) {
                    throw new IllegalArgumentException("prefix must not be null");
                }
                if (prefix.equals(XMLConstants.XML_NS_PREFIX)) {
                    return XMLConstants.XML_NS_URI;
                }
                if (prefix.equals(XMLConstants.XMLNS_ATTRIBUTE)) {
                    return XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
                }
                for (int i = p.length - 1; i >= 0; i--) {
                    if (p[i].equals(prefix)) {
                        return u[i];
                    }
                }
                return XMLConstants.NULL_NS_URI;
            }

            @Override
            public String getPrefix(String namespaceURI) {
                Iterator<String> it = getPrefixes(namespaceURI);
                return it.hasNext() ? it.next() : null;
            }

            @Override
            public Iterator<String> getPrefixes(String namespaceURI) {
                if (namespaceURI == null) {
                    throw new IllegalArgumentException("namespace URI must not be null");
                }
                List<String> out = new ArrayList<>();
                if (namespaceURI.equals(XMLConstants.XML_NS_URI)) {
                    out.add(XMLConstants.XML_NS_PREFIX);
                } else if (namespaceURI.equals(XMLConstants.XMLNS_ATTRIBUTE_NS_URI)) {
                    out.add(XMLConstants.XMLNS_ATTRIBUTE);
                } else {
                    for (int i = p.length - 1; i >= 0; i--) {
                        if (u[i].equals(namespaceURI) && !out.contains(p[i]) && getNamespaceURI(p[i]).equals(namespaceURI)) {
                            out.add(p[i]);
                        }
                    }
                }
                return out.iterator();
            }
        };
    }


    @Override
    public String getText() {
        if (!hasText()) {
            throw new IllegalStateException("getText() is not valid for event " + ev);
        }
        if (text == null) {
            text = c.text().asString();
        }
        return text;
    }

    @Override
    public char[] getTextCharacters() {
        if (textChars == null) {
            textChars = getText().toCharArray();
        }
        return textChars;
    }

    @Override
    public int getTextCharacters(int sourceStart, char[] target, int targetStart, int length) throws XMLStreamException {
        char[] t = getTextCharacters();
        if (sourceStart < 0 || sourceStart > t.length) {
            throw new IndexOutOfBoundsException("sourceStart " + sourceStart);
        }
        int n = Math.min(length, t.length - sourceStart);
        System.arraycopy(t, sourceStart, target, targetStart, n);
        return n;
    }

    @Override
    public int getTextStart() {
        getTextCharacters();
        return 0;
    }

    @Override
    public int getTextLength() {
        return getTextCharacters().length;
    }

    @Override
    public String getPITarget() {
        if (ev != PROCESSING_INSTRUCTION) {
            throw new IllegalStateException("getPITarget() requires PROCESSING_INSTRUCTION");
        }
        return c.piTarget();
    }

    @Override
    public String getPIData() {
        if (ev != PROCESSING_INSTRUCTION) {
            throw new IllegalStateException("getPIData() requires PROCESSING_INSTRUCTION");
        }
        return c.text().asString();
    }


    @Override
    public Location getLocation() {
        if (textLocation != null) {
            return textLocation;
        }
        if (closed || ev == START_DOCUMENT) {
            return Stax.location(new XmlLocation(0, 1, 1), systemId);
        }
        return Stax.location(c.location(), systemId);
    }

    @Override
    public String getEncoding() {
        return inputEncoding;
    }

    @Override
    public String getCharacterEncodingScheme() {
        return declaredEncoding;
    }

    @Override
    public String getVersion() {
        return version;
    }

    @Override
    public boolean isStandalone() {
        return Boolean.TRUE.equals(standalone);
    }

    @Override
    public boolean standaloneSet() {
        return standalone != null;
    }

    @Override
    public Object getProperty(String name) {
        if (name == null) {
            throw new IllegalArgumentException("name must not be null");
        }
        return switch (name) {
            case XMLInputFactory.IS_NAMESPACE_AWARE, XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES -> Boolean.TRUE;
            case XMLInputFactory.IS_VALIDATING, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, XMLInputFactory.SUPPORT_DTD ->
                    Boolean.FALSE;
            case XMLInputFactory.IS_COALESCING -> coalescing;
            default -> null;
        };
    }
}
