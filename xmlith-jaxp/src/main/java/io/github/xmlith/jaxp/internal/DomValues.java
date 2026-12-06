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
package io.github.xmlith.jaxp.internal;

import javax.xml.XMLConstants;
import org.w3c.dom.CharacterData;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.ProcessingInstruction;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.spi.Checks;

/** Copies DOM nodes of an XPath result into owned {@link NodeValue}s with XPath string values. */
final class DomValues {
    private DomValues() {
    }

    static NodeValue of(Node n, Checks.ResultBudget budget) {
        budget.item();
        NodeValue v = switch (n.getNodeType()) {
            case Node.DOCUMENT_NODE -> {
                Node root = ((Document) n).getDocumentElement();
                yield new NodeValue(NodeValue.Kind.DOCUMENT, "", "", root == null ? "" : text(root));
            }
            case Node.ELEMENT_NODE -> new NodeValue(NodeValue.Kind.ELEMENT, nz(n.getNamespaceURI()), nz(n.getLocalName()), text(n));
            case Node.ATTRIBUTE_NODE -> {
                if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(n.getNamespaceURI())) {
                    String name = n.getNodeName();
                    String prefix = name.equals(XMLConstants.XMLNS_ATTRIBUTE) ? "" : name.substring(name.indexOf(':') + 1);
                    yield new NodeValue(NodeValue.Kind.NAMESPACE, "", prefix, nz(n.getNodeValue()));
                }
                yield new NodeValue(NodeValue.Kind.ATTRIBUTE, nz(n.getNamespaceURI()), nz(n.getLocalName()), nz(n.getNodeValue()));
            }
            case Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> new NodeValue(NodeValue.Kind.TEXT, "", "", logicalText(n));
            case Node.COMMENT_NODE -> new NodeValue(NodeValue.Kind.COMMENT, "", "", nz(((CharacterData) n).getData()));
            case Node.PROCESSING_INSTRUCTION_NODE -> {
                ProcessingInstruction pi = (ProcessingInstruction) n;
                yield new NodeValue(NodeValue.Kind.PROCESSING_INSTRUCTION, "", pi.getTarget(), nz(pi.getData()));
            }
            default -> throw new IllegalStateException("unexpected DOM node type " + n.getNodeType());
        };
        budget.chars(v.value().length());
        return v;
    }

    /** XPath string value of an element: concatenated descendant text (DOM textContent excludes comments and PIs). */
    private static String text(Node n) {
        String s = n.getTextContent();
        return s == null ? "" : s;
    }

    /** XPath text node = maximal run of adjacent DOM Text/CDATA siblings, starting at {@code n}. */
    private static String logicalText(Node n) {
        StringBuilder b = new StringBuilder(((CharacterData) n).getData());
        for (Node s = n.getNextSibling(); s != null; s = s.getNextSibling()) {
            short t = s.getNodeType();
            if (t != Node.TEXT_NODE && t != Node.CDATA_SECTION_NODE) {
                break;
            }
            b.append(((CharacterData) s).getData());
        }
        return b.toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
