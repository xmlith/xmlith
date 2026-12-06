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
package io.github.xmlith.validate.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Element tree of one schema document, read with the engine's secure parser using an explicit stack (no recursion
 * on input depth). Only elements, attributes, in-scope namespaces, positions and a non-whitespace-text flag are
 * kept; text is not retained.
 */
final class XsdNode {
    static final String XS = "http://www.w3.org/2001/XMLSchema";

    final String ns;
    final String local;
    final SchemaLoader.Doc doc;
    final long line;
    final long column;
    final String[] attrNs;
    final String[] attrLocal;
    final String[] attrValue;
    final Map<String, String> scope;
    final List<XsdNode> children = new ArrayList<>();
    XsdNode parent;
    boolean text;
    final int depth;

    private XsdNode(XmlCursor c, SchemaLoader.Doc doc, Map<String, String> scope, int depth) {
        this.ns = c.namespaceUri();
        this.local = c.localName();
        this.doc = doc;
        this.line = c.location().line();
        this.column = c.location().column();
        int n = c.attributeCount();
        attrNs = new String[n];
        attrLocal = new String[n];
        attrValue = new String[n];
        for (int i = 0; i < n; i++) {
            attrNs[i] = c.attributeNamespaceUri(i);
            attrLocal[i] = c.attributeLocalName(i);
            String v = c.attributeValue(i).asString();
            // schema-for-schemas attribute types (NCName, QName, anyURI, token, boolean, integers...) collapse whitespace;
            // facet values and value constraints are normalized later by the governing simple type
            attrValue[i] = XS.equals(ns) && attrNs[i].isEmpty() && !attrLocal[i].equals("value") && !attrLocal[i].equals("default")
                    && !attrLocal[i].equals("fixed") ? collapse(v) : v;
        }
        this.scope = scope;
        this.depth = depth;
    }

    static String collapse(String v) {
        StringBuilder b = new StringBuilder(v.length());
        boolean space = false;
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            if (isWs(ch)) {
                space = b.length() > 0;
            } else {
                if (space) {
                    b.append(' ');
                    space = false;
                }
                b.append(ch);
            }
        }
        return b.length() == v.length() ? v : b.toString();
    }

    private static boolean isWs(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    boolean isXs(String name) {
        return XS.equals(ns) && local.equals(name);
    }

    boolean isXs() {
        return XS.equals(ns);
    }

    /** No-namespace attribute value, or null. */
    String attr(String name) {
        for (int i = 0; i < attrLocal.length; i++) {
            if (attrNs[i].isEmpty() && attrLocal[i].equals(name)) {
                return attrValue[i];
            }
        }
        return null;
    }

    boolean has(String name) {
        return attr(name) != null;
    }

    String where() {
        return local + (attr("name") != null ? " '" + attr("name") + "'" : attr("ref") != null ? " ref '" + attr("ref") + "'" : "");
    }

    static XsdNode parse(SchemaLoader.Doc doc, XmlEngine engine) {
        Map<String, String> base = new HashMap<>();
        base.put("xml", "http://www.w3.org/XML/1998/namespace");
        XsdNode root = null;
        List<XsdNode> stack = new ArrayList<>();
        try (XmlCursor c = engine.open(XmlSource.bytes(doc.bytes()))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                switch (e) {
                    case START_ELEMENT -> {
                        XsdNode parent = stack.isEmpty() ? null : stack.get(stack.size() - 1);
                        Map<String, String> scope = parent == null ? base : parent.scope;
                        int nd = c.namespaceDeclarationCount();
                        if (nd > 0) {
                            scope = new HashMap<>(scope);
                            for (int i = 0; i < nd; i++) {
                                String u = c.namespaceDeclarationUri(i);
                                if (u.isEmpty()) {
                                    scope.remove(c.namespaceDeclarationPrefix(i));
                                } else {
                                    scope.put(c.namespaceDeclarationPrefix(i), u);
                                }
                            }
                        }
                        XsdNode n = new XsdNode(c, doc, scope, stack.size());
                        if (parent == null) {
                            root = n;
                        } else {
                            n.parent = parent;
                            parent.children.add(n);
                        }
                        stack.add(n);
                    }
                    case END_ELEMENT -> stack.remove(stack.size() - 1);
                    case TEXT, CDATA -> {
                        if (!stack.isEmpty() && !blank(c)) {
                            stack.get(stack.size() - 1).text = true;
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        return root;
    }

    private static boolean blank(XmlCursor c) {
        String s = c.text().asString();
        for (int i = 0; i < s.length(); i++) {
            char x = s.charAt(i);
            if (x != ' ' && x != '\t' && x != '\n' && x != '\r') {
                return false;
            }
        }
        return true;
    }
}
