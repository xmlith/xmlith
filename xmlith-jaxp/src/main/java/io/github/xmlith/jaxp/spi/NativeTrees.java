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
package io.github.xmlith.jaxp.spi;

import javax.xml.XMLConstants;
import org.w3c.dom.Attr;
import org.w3c.dom.CharacterData;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.ProcessingInstruction;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;

/**
 * The only two ways a document or stylesheet reaches a provider: events of the native secure parser (no DTD, native
 * limits), or a screened walk of a caller DOM. Both walks are iterative (no recursion on input depth) and count nodes
 * and characters against {@link ProviderPolicy#maxNodes()} and {@link ProviderPolicy#maxChars()} before the sink
 * allocates them.
 */
public final class NativeTrees {
    /** Which input a walk materializes; selects the error codes. */
    public enum Origin {
        INPUT(ProviderErrorCode.INPUT_REJECTED, ProviderErrorCode.INPUT_LIMIT),
        STYLESHEET(ProviderErrorCode.STYLESHEET_REJECTED, ProviderErrorCode.STYLESHEET_LIMIT);

        final ProviderErrorCode rejected;
        final ProviderErrorCode limit;

        Origin(ProviderErrorCode rejected, ProviderErrorCode limit) {
            this.rejected = rejected;
            this.limit = limit;
        }
    }

    private NativeTrees() {
    }

    /** Native engine for {@code origin}: input limits, or input limits with maxInputBytes = maxStylesheetBytes. */
    public static XmlEngine engine(ProviderPolicy policy, Origin origin) {
        XmlLimits l = policy.inputLimits();
        if (origin == Origin.STYLESHEET) {
            l = l.toBuilder().maxInputBytes(Math.min(l.maxInputBytes(), policy.maxStylesheetBytes())).build();
        }
        return XmlEngine.builder().limits(l).build();
    }

    /** Parses {@code source} with the native secure parser and replays it into {@code sink}; returns the node count. */
    public static long read(XmlSource source, ProviderPolicy policy, Origin origin, TreeSink sink, String provider) {
        Counter n = new Counter(policy, origin, provider);
        XmlCursor c = null;
        try {
            c = engine(policy, origin).open(source);
            int open = 0;
            for (;;) {
                XmlEvent e = c.next();
                switch (e) {
                    case START_DOCUMENT -> {
                    }
                    case START_ELEMENT -> {
                        n.flush(sink);
                        int nd = c.namespaceDeclarationCount();
                        int na = c.attributeCount();
                        n.nodes(1L + nd + na);
                        sink.startElement(c.namespaceUri(), c.localName(), c.prefix());
                        for (int i = 0; i < nd; i++) {
                            String uri = c.namespaceDeclarationUri(i);
                            n.chars(uri.length());
                            sink.namespace(c.namespaceDeclarationPrefix(i), uri);
                        }
                        for (int i = 0; i < na; i++) {
                            String v = c.attributeValue(i).asString();
                            n.chars(v.length());
                            sink.attribute(c.attributeNamespaceUri(i), c.attributeLocalName(i), c.attributePrefix(i), v);
                        }
                        open++;
                    }
                    case TEXT, CDATA -> {
                        if (open > 0) {
                            n.text(c.text().asString());
                        }
                    }
                    case COMMENT -> {
                        n.flush(sink);
                        String t = c.text().asString();
                        n.nodes(1);
                        n.chars(t.length());
                        sink.comment(t);
                    }
                    case PROCESSING_INSTRUCTION -> {
                        n.flush(sink);
                        String t = c.text().asString();
                        n.nodes(1);
                        n.chars(t.length());
                        sink.processingInstruction(c.piTarget(), t);
                    }
                    case END_ELEMENT -> {
                        n.flush(sink);
                        open--;
                        sink.endElement();
                    }
                    case END_DOCUMENT -> {
                        n.flush(sink);
                        sink.endDocument();
                        return n.nodes;
                    }
                }
            }
        } catch (XmlException x) {
            ProviderErrorCode code = x.category() == XmlErrorCategory.LIMIT_EXCEEDED ? origin.limit : origin.rejected;
            throw new ProviderException(code, provider, "native secure parser rejected the " + origin.name().toLowerCase()
                    + ": " + x.code() + " at " + x.location(), x.code(), x);
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (XmlException ignored) {
                    // the primary outcome is already decided
                }
            }
        }
    }

    /**
     * Screens a caller DOM and replays it into {@code sink}. Accepts a namespace-aware Document or Element; rejects
     * DocumentType, Entity, EntityReference, Notation and namespace-unaware nodes; enforces
     * {@link ProviderPolicy#maxDomDepth()}, nodes and characters. Returns the node count.
     * <p>
     * Content is validated in the same walk, before the sink sees it (no second representation is built): every
     * name is an NCName (element and attribute local names and prefixes, namespace-declaration prefixes, PI targets,
     * which are also not {@code xml} in any case); text, attribute values, namespace URIs, comments and PI data consist of
     * XML 1.0 characters with paired surrogates (adjacent Text/CDATA nodes are checked as the one merged text node the
     * provider receives, so a surrogate pair split across two adjacent Text nodes is accepted); comments contain no
     * {@code --} and do not end with {@code -}; PI data contains no {@code ?>}; namespace bindings that no XML 1.0
     * namespace-well-formed document can express are refused ({@code xmlns} as a prefix or namespace, {@code xml} bound
     * elsewhere or another prefix bound to its URI, undeclared prefixes {@code xmlns:p=""}, a prefixed name without a
     * namespace, an unprefixed attribute in a namespace, one prefix bound to two URIs or a declaration contradicting the
     * name on the same element). Prefixes without an {@code xmlns} attribute are legitimate in a programmatic DOM (DOM
     * namespace fixup) and accepted. The rules are the XML 1.0 rules whatever {@code getXmlVersion()} says: a DOM need
     * not come from a parser, but its content must be expressible as an XML 1.0 document.
     */
    public static long replay(Node root, ProviderPolicy policy, Origin origin, TreeSink sink, String provider) {
        if (root == null) {
            throw new NullPointerException("dom");
        }
        boolean document = root.getNodeType() == Node.DOCUMENT_NODE;
        if (!document && root.getNodeType() != Node.ELEMENT_NODE) {
            throw reject(origin, provider, "caller DOM input must be a Document or an Element node");
        }
        Counter n = new Counter(policy, origin, provider);
        n.callerDom = true;
        int depth = 0;
        Node cur = document ? root.getFirstChild() : root;
        boolean sawElement = false;
        while (cur != null) {
            boolean descend = false;
            switch (cur.getNodeType()) {
                case Node.ELEMENT_NODE -> {
                    n.flush(sink);
                    if (depth + 1 > policy.maxDomDepth()) {
                        throw new ProviderException(origin.limit, provider, "caller DOM depth exceeds maxDomDepth "
                                + policy.maxDomDepth());
                    }
                    sawElement = true;
                    startElement(cur, n, sink, origin, provider);
                    if (cur.hasChildNodes()) {
                        descend = true;
                    } else {
                        sink.endElement();
                    }
                }
                case Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    if (depth > 0) {
                        n.text(((CharacterData) cur).getData());
                    }
                }
                case Node.COMMENT_NODE -> {
                    n.flush(sink);
                    String t = nz(((CharacterData) cur).getData());
                    n.nodes(1);
                    n.chars(t.length());
                    checkText(t, "comment", origin, provider);
                    if (t.contains("--") || t.endsWith("-")) {
                        throw reject(origin, provider, "caller DOM comment contains '--' or ends with '-'");
                    }
                    sink.comment(t);
                }
                case Node.PROCESSING_INSTRUCTION_NODE -> {
                    n.flush(sink);
                    ProcessingInstruction pi = (ProcessingInstruction) cur;
                    String t = pi.getData() == null ? "" : pi.getData();
                    n.nodes(1);
                    n.chars(t.length());
                    String target = pi.getTarget();
                    if (!XmlText.isNcName(target) || target.equalsIgnoreCase("xml")) {
                        throw reject(origin, provider, "caller DOM processing-instruction target is not an NCName other than 'xml'");
                    }
                    checkText(t, "processing-instruction data", origin, provider);
                    if (t.contains("?>")) {
                        throw reject(origin, provider, "caller DOM processing-instruction data contains '?>'");
                    }
                    sink.processingInstruction(target, t);
                }
                case Node.DOCUMENT_TYPE_NODE, Node.ENTITY_NODE, Node.ENTITY_REFERENCE_NODE, Node.NOTATION_NODE ->
                        throw reject(origin, provider, "caller DOM contains a DocumentType, entity or notation node "
                                + "(DTD-free profile)");
                default -> throw reject(origin, provider, "caller DOM contains an unsupported node type "
                        + cur.getNodeType());
            }
            if (descend) {
                depth++;
                cur = cur.getFirstChild();
                continue;
            }
            for (;;) {
                if (cur == root) {
                    cur = null;
                    break;
                }
                Node sib = cur.getNextSibling();
                if (sib != null) {
                    cur = sib;
                    break;
                }
                Node parent = cur.getParentNode();
                if (parent == null || (document && parent == root)) {
                    cur = null;
                    break;
                }
                n.flush(sink);
                sink.endElement();
                depth--;
                cur = parent;
            }
        }
        if (!sawElement) {
            throw reject(origin, provider, "caller DOM has no document element");
        }
        n.flush(sink);
        sink.endDocument();
        return n.nodes;
    }

    private static void startElement(Node el, Counter n, TreeSink sink, Origin origin, String provider) {
        String local = el.getLocalName();
        if (local == null) {
            throw reject(origin, provider, "caller DOM is not namespace-aware (DOM Level 1 node)");
        }
        String ns = nz(el.getNamespaceURI());
        String prefix = nz(el.getPrefix());
        name(local, prefix, ns, false, "element", origin, provider);
        NamedNodeMap atts = el.getAttributes();
        int na = atts == null ? 0 : atts.getLength();
        n.nodes(1L + na);
        // prefix -> URI on this element: its declarations, then its name and attribute names (DOM fixup binds those)
        java.util.Map<String, String> bound = null;
        for (int i = 0; i < na; i++) {
            Attr a = (Attr) atts.item(i);
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(a.getNamespaceURI())) {
                String declared = declaration(a, origin, provider);
                bound = bind(bound, declared, nz(a.getValue()), origin, provider);
            }
        }
        bound = bind(bound, prefix, ns, origin, provider);
        for (int i = 0; i < na; i++) {
            Attr a = (Attr) atts.item(i);
            if (!XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(a.getNamespaceURI())) {
                if (a.getLocalName() == null) {
                    throw reject(origin, provider, "caller DOM is not namespace-aware (DOM Level 1 attribute)");
                }
                String ap = nz(a.getPrefix());
                String an = nz(a.getNamespaceURI());
                name(a.getLocalName(), ap, an, true, "attribute", origin, provider);
                if (!ap.isEmpty()) {
                    bound = bind(bound, ap, an, origin, provider);
                }
                checkText(nz(a.getValue()), "attribute value", origin, provider);
            }
        }
        sink.startElement(ns, local, prefix);
        for (int i = 0; i < na; i++) {
            Attr a = (Attr) atts.item(i);
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(a.getNamespaceURI())) {
                String prefixDeclared = a.getPrefix() == null ? "" : a.getLocalName();
                n.chars(a.getValue().length());
                sink.namespace(prefixDeclared, a.getValue());
            }
        }
        for (int i = 0; i < na; i++) {
            Attr a = (Attr) atts.item(i);
            if (!XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(a.getNamespaceURI())) {
                n.chars(a.getValue().length());
                sink.attribute(nz(a.getNamespaceURI()), a.getLocalName(), nz(a.getPrefix()), a.getValue());
            }
        }
    }

    /** Checks an element or attribute name and its namespace against the XML 1.0 namespace constraints. */
    private static void name(String local, String prefix, String ns, boolean attribute, String what, Origin origin,
            String provider) {
        if (!XmlText.isNcName(local) || (!prefix.isEmpty() && !XmlText.isNcName(prefix))) {
            throw reject(origin, provider, "caller DOM " + what + " name is not an XML 1.0 NCName/QName");
        }
        checkText(ns, what + " namespace URI", origin, provider);
        if (XMLConstants.XMLNS_ATTRIBUTE.equals(prefix) || XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(ns)) {
            throw reject(origin, provider, "caller DOM " + what + " uses the reserved xmlns prefix or namespace");
        }
        if (XMLConstants.XML_NS_PREFIX.equals(prefix) != XMLConstants.XML_NS_URI.equals(ns)) {
            throw reject(origin, provider, "caller DOM " + what + " binds the reserved xml prefix or namespace elsewhere");
        }
        if (!prefix.isEmpty() && ns.isEmpty()) {
            throw reject(origin, provider, "caller DOM " + what + " has a prefix but no namespace");
        }
        if (attribute && prefix.isEmpty() && !ns.isEmpty()) {
            throw reject(origin, provider, "caller DOM attribute is in a namespace but has no prefix");
        }
    }

    /** Checks an xmlns attribute and returns the declared prefix ("" for the default namespace). */
    private static String declaration(Attr a, Origin origin, String provider) {
        String uri = nz(a.getValue());
        checkText(uri, "namespace URI", origin, provider);
        if (a.getPrefix() == null || a.getPrefix().isEmpty()) {
            if (!XMLConstants.XMLNS_ATTRIBUTE.equals(a.getLocalName())) {
                throw reject(origin, provider, "caller DOM namespace declaration is malformed");
            }
            if (XMLConstants.XML_NS_URI.equals(uri) || XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(uri)) {
                throw reject(origin, provider, "caller DOM binds the default namespace to a reserved namespace");
            }
            return "";
        }
        String p = a.getLocalName();
        if (!XMLConstants.XMLNS_ATTRIBUTE.equals(a.getPrefix()) || !XmlText.isNcName(p)) {
            throw reject(origin, provider, "caller DOM namespace declaration is malformed");
        }
        if (XMLConstants.XMLNS_ATTRIBUTE.equals(p) || XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(uri)
                || XMLConstants.XML_NS_PREFIX.equals(p) != XMLConstants.XML_NS_URI.equals(uri)) {
            throw reject(origin, provider, "caller DOM declares a reserved namespace binding");
        }
        if (uri.isEmpty()) {
            throw reject(origin, provider, "caller DOM undeclares a prefix (xmlns:p=\"\" is not XML 1.0 namespace-well-formed)");
        }
        return p;
    }

    /** Records prefix -> uri for one element; a second, different URI for the same prefix is refused. */
    private static java.util.Map<String, String> bind(java.util.Map<String, String> bound, String prefix, String uri,
            Origin origin, String provider) {
        if (bound == null) {
            bound = new java.util.HashMap<>(4);
        }
        String was = bound.putIfAbsent(prefix, uri);
        if (was != null && !was.equals(uri)) {
            throw reject(origin, provider, "caller DOM binds one prefix to two namespaces on the same element");
        }
        return bound;
    }

    /** Rejects text with a non-XML-1.0 character or an unpaired surrogate (the diagnostic names the unit, not the value). */
    private static void checkText(String t, String what, Origin origin, String provider) {
        if (XmlText.firstInvalid(t) >= 0) {
            throw reject(origin, provider, "caller DOM " + what + ": " + XmlText.describeInvalid(t));
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static ProviderException reject(Origin origin, String provider, String msg) {
        return new ProviderException(origin.rejected, provider, msg);
    }

    /** Node/character accounting and adjacent-text merging. */
    private static final class Counter {
        final ProviderPolicy policy;
        final Origin origin;
        final String provider;
        long nodes;
        long chars;
        StringBuilder pending;
        /** Text comes from a caller DOM and is validated at flush (merged adjacent nodes). */
        boolean callerDom;

        Counter(ProviderPolicy policy, Origin origin, String provider) {
            this.policy = policy;
            this.origin = origin;
            this.provider = provider;
        }

        void nodes(long k) {
            nodes += k;
            if (nodes > policy.maxNodes()) {
                throw new ProviderException(origin.limit, provider, "materialized nodes exceed maxNodes " + policy.maxNodes());
            }
        }

        void chars(long k) {
            chars += k;
            if (chars > policy.maxChars()) {
                throw new ProviderException(origin.limit, provider, "materialized characters exceed maxChars "
                        + policy.maxChars());
            }
        }

        void text(String t) {
            chars(t.length());
            if (pending == null) {
                pending = new StringBuilder(t);
            } else {
                pending.append(t);
            }
        }

        void flush(TreeSink sink) {
            if (pending != null) {
                String t = pending.toString();
                pending = null;
                if (callerDom) {
                    checkText(t, "text", origin, provider); // native parser events are valid already
                }
                if (!t.isEmpty()) {
                    nodes(1);
                    sink.text(t);
                }
            }
        }
    }
}
