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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import io.github.xmlith.jaxp.spi.TreeSink;

/** Builds a namespace-aware W3C DOM through the JDK DOM implementation (no parsing involved). */
final class DomSink implements TreeSink {
    private final Document doc;
    private Node current;

    DomSink(Document doc) {
        this.doc = doc;
        this.current = doc;
    }

    /**
     * Appends a freshly created node. Names were validated by {@code create*NS} under strict error checking; the
     * append itself skips the DOM's ancestor walk (O(depth) per insertion), which cannot fail for a new node.
     */
    private void append(Node child) {
        doc.setStrictErrorChecking(false);
        try {
            current.appendChild(child);
        } finally {
            doc.setStrictErrorChecking(true);
        }
    }

    private static String qname(String prefix, String local) {
        return prefix.isEmpty() ? local : prefix + ':' + local;
    }

    @Override
    public void startElement(String namespaceUri, String localName, String prefix) {
        Element e = doc.createElementNS(namespaceUri.isEmpty() ? null : namespaceUri, qname(prefix, localName));
        append(e);
        current = e;
    }

    @Override
    public void namespace(String prefix, String namespaceUri) {
        ((Element) current).setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,
                prefix.isEmpty() ? XMLConstants.XMLNS_ATTRIBUTE : XMLConstants.XMLNS_ATTRIBUTE + ':' + prefix, namespaceUri);
    }

    @Override
    public void attribute(String namespaceUri, String localName, String prefix, String value) {
        ((Element) current).setAttributeNS(namespaceUri.isEmpty() ? null : namespaceUri, qname(prefix, localName), value);
    }

    @Override
    public void text(String text) {
        append(doc.createTextNode(text));
    }

    @Override
    public void comment(String text) {
        append(doc.createComment(text));
    }

    @Override
    public void processingInstruction(String target, String data) {
        append(doc.createProcessingInstruction(target, data));
    }

    @Override
    public void endElement() {
        current = current.getParentNode();
    }

    @Override
    public void endDocument() {
        current = null;
    }
}
