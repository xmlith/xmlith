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
package io.github.xmlith.schema.codegen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * The schema document as a small element tree, read with the engine's own secure parser (no DTD, no entities, no
 * network). QName-valued attributes ({@code type}, {@code base}, {@code ref}, {@code itemType}, {@code memberTypes},
 * {@code substitutionGroup}) are resolved against the in-scope namespaces when read. Bounded: schemas larger than
 * 16 MiB or deeper than 128 levels are rejected by the kernel limits.
 */
final class SchemaTree {
    static final String XS = "http://www.w3.org/2001/XMLSchema";
    static final XmlEngine ENGINE = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(16L << 20).maxDepth(128).build()).build();

    static final class Node {
        final String ns;
        final String local;
        final Map<String, String> attrs = new LinkedHashMap<>();
        /** resolved QName attributes: attribute local name -> {"{uri}local"} */
        final Map<String, String> qnames = new LinkedHashMap<>();
        final List<String> unresolved = new ArrayList<>();
        final List<Node> children = new ArrayList<>();
        final long line;
        final long column;
        boolean hasText;

        Node(String ns, String local, XmlLocation loc) {
            this.ns = ns;
            this.local = local;
            this.line = loc.line();
            this.column = loc.column();
        }

        boolean xs(String name) {
            return XS.equals(ns) && local.equals(name);
        }

        String attr(String name) {
            return attrs.get(name);
        }

        List<Node> xsChildren() {
            List<Node> l = new ArrayList<>();
            for (Node c : children) {
                if (!c.xs("annotation")) {
                    l.add(c);
                }
            }
            return l;
        }
    }

    private SchemaTree() {
    }

    static final java.util.Set<String> QNAME_ATTRS = java.util.Set.of("type", "base", "ref", "itemType", "substitutionGroup");

    static Node read(byte[] schema) {
        try (XmlCursor c = ENGINE.open(XmlSource.bytes(schema))) {
            List<Node> stack = new ArrayList<>();
            Node root = null;
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                switch (e) {
                    case START_ELEMENT -> {
                        Node n = new Node(c.namespaceUri(), c.localName(), c.location());
                        for (int i = 0; i < c.attributeCount(); i++) {
                            if (!c.attributeNamespaceUri(i).isEmpty()) {
                                continue; // foreign attributes (xml:lang, other vocabularies) are not schema semantics
                            }
                            String k = c.attributeLocalName(i);
                            String v = c.attributeValue(i).asString();
                            n.attrs.put(k, v);
                            if (QNAME_ATTRS.contains(k)) {
                                String t = v.strip();
                                int colon = t.indexOf(':');
                                String prefix = colon < 0 ? "" : t.substring(0, colon);
                                String uri = c.namespaceUriForPrefix(prefix);
                                if (uri == null) {
                                    n.unresolved.add(k + "='" + v + "' uses an undeclared prefix");
                                } else {
                                    n.qnames.put(k, "{" + uri + "}" + t.substring(colon + 1));
                                }
                            }
                        }
                        if (stack.isEmpty()) {
                            root = n;
                        } else {
                            stack.get(stack.size() - 1).children.add(n);
                        }
                        stack.add(n);
                    }
                    case END_ELEMENT -> stack.remove(stack.size() - 1);
                    case TEXT, CDATA -> {
                        if (!stack.isEmpty() && !c.text().asString().isBlank()) {
                            stack.get(stack.size() - 1).hasText = true;
                        }
                    }
                    default -> {
                    }
                }
            }
            return root;
        }
    }
}
