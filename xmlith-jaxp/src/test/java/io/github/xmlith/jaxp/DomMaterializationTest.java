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
package io.github.xmlith.jaxp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.jaxp.Canaries.b;

import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;

/** Native secure parser -> W3C DOM, and screened caller DOM input. */
class DomMaterializationTest {
    static final JdkProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());

    static Document emptyDom() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        return f.newDocumentBuilder().newDocument();
    }

    @Test
    void nativeEventsBecomeNamespaceAwareDom() {
        Document d = JDK.toDom(XmlSource.bytes(b("<?xml version='1.0'?><!--c0--><r xmlns='urn:d' xmlns:p='urn:p' p:a='1' b='2'"
                + " xml:lang='en'><?pi data?><p:x>t1<![CDATA[<cd>]]>t2</p:x><y xmlns=''><!--c--></y></r><!--tail-->")));
        Element r = d.getDocumentElement();
        assertEquals("urn:d", r.getNamespaceURI());
        assertEquals("r", r.getLocalName());
        assertEquals("1", r.getAttributeNS("urn:p", "a"));
        assertEquals("2", r.getAttributeNS(null, "b"));
        assertEquals("en", r.getAttributeNS(XMLConstants.XML_NS_URI, "lang"));
        assertEquals("urn:p", r.getAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "p"));
        assertEquals(Node.COMMENT_NODE, d.getFirstChild().getNodeType());
        assertEquals(Node.COMMENT_NODE, d.getLastChild().getNodeType());
        Node pi = r.getFirstChild();
        assertEquals(Node.PROCESSING_INSTRUCTION_NODE, pi.getNodeType());
        Element x = (Element) pi.getNextSibling();
        assertEquals("urn:p", x.getNamespaceURI());
        assertEquals("p", x.getPrefix());
        // adjacent text and CDATA are one Text node (XPath data model)
        assertEquals(1, x.getChildNodes().getLength());
        assertEquals(Node.TEXT_NODE, x.getFirstChild().getNodeType());
        assertEquals("t1<cd>t2", x.getFirstChild().getNodeValue());
        Element y = (Element) x.getNextSibling();
        assertNull(y.getNamespaceURI());
        assertEquals("", y.getAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns"));
    }

    @Test
    void doctypeAndExternalEntitiesInInputAreRejectedBeforeAnyAccess(@TempDir Path dir) throws Exception {
        try (Canaries c = new Canaries(dir)) {
            for (String doc : new String[] {
                    "<!DOCTYPE r SYSTEM '" + c.httpBase + "x.dtd'><r>&x;</r>",
                    "<!DOCTYPE r [<!ENTITY e SYSTEM '" + c.fileUri + "'>]><r>&e;</r>",
                    "<!DOCTYPE r [<!ENTITY a 'aaaa'><!ENTITY b '&a;&a;&a;&a;'>]><r>&b;</r>"}) {
                ProviderException e = assertThrows(ProviderException.class, () -> JDK.load(XmlSource.bytes(b(doc))));
                assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code());
                assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, e.nativeCode());
                c.assertUntouched(e.getMessage());
            }
        }
    }

    @Test
    void malformedInputIsRejectedWithNativeCode() {
        ProviderException e = assertThrows(ProviderException.class, () -> JDK.load(XmlSource.bytes(b("<r><a></r>"))));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code());
        assertTrue(e.nativeCode() != null);
    }

    @Test
    void materializationLimits() {
        String doc = "<r a='1'>" + "<x>t</x>".repeat(50) + "</r>";
        // r + a + 50 x + 50 text = 102 nodes
        assertEquals(102, JDK.load(XmlSource.bytes(b(doc))).nodeCount());
        JdkProvider exact = JdkProvider.create(ProviderPolicy.builder().maxNodes(102).build());
        assertEquals(102, exact.load(XmlSource.bytes(b(doc))).nodeCount());
        JdkProvider small = JdkProvider.create(ProviderPolicy.builder().maxNodes(101).build());
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class,
                () -> small.load(XmlSource.bytes(b(doc)))).code());
        JdkProvider chars = JdkProvider.create(ProviderPolicy.builder().maxChars(50).build());
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class,
                () -> chars.load(XmlSource.bytes(b(doc)))).code());
        JdkProvider bytes = JdkProvider.create(ProviderPolicy.builder()
                .inputLimits(XmlLimits.builder().maxInputBytes(64).build()).build());
        ProviderException e = assertThrows(ProviderException.class, () -> bytes.load(XmlSource.bytes(b(doc))));
        assertEquals(ProviderErrorCode.INPUT_LIMIT, e.code());
        assertTrue(e.nativeCode() != null);
        JdkProvider depth = JdkProvider.create(ProviderPolicy.builder()
                .inputLimits(XmlLimits.builder().maxDepth(3).build()).build());
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class,
                () -> depth.load(XmlSource.bytes(b("<a><b><c><d/></c></b></a>")))).code());
    }

    @Test
    void callerDomIsScreenedAndCopied() throws Exception {
        Document d = emptyDom();
        Element r = d.createElementNS("urn:a", "p:r");
        r.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:p", "urn:a");
        r.setAttributeNS(null, "k", "v");
        r.appendChild(d.createTextNode("a"));
        r.appendChild(d.createCDATASection("b"));
        d.appendChild(r);
        ProviderDocument doc = JDK.load(d);
        assertEquals(4, doc.nodeCount()); // element, xmlns:p, k, merged text
        CompiledXPath x = JDK.compileXPath("string(/q:r)", XPathOptions.builder()
                .namespaces(io.github.xmlith.project.Namespaces.of("q", "urn:a")).build());
        r.appendChild(d.createTextNode("MUTATED"));
        assertEquals("ab", x.evaluateString(doc, Params.none()), "caller DOM is copied, later mutation is invisible");
        // an Element root is accepted too
        assertEquals("abMUTATED", x.evaluateString(JDK.load(r), Params.none()));
    }

    @Test
    void callerDomWithDtdNodesOrWithoutNamespacesIsRejected() throws Exception {
        Document withType = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().getDOMImplementation()
                .createDocument(null, "r", DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().getDOMImplementation()
                        .createDocumentType("r", null, "http://example.invalid/r.dtd"));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> JDK.load(withType)).code());

        Document entityRef = emptyDom();
        Element r = entityRef.createElementNS(null, "r");
        r.appendChild(entityRef.createEntityReference("ext"));
        entityRef.appendChild(r);
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> JDK.load(entityRef)).code());

        Document level1 = emptyDom();
        level1.appendChild(level1.createElement("r"));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> JDK.load(level1)).code());

        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> JDK.load(emptyDom())).code());
        Document attrRoot = emptyDom();
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class,
                () -> JDK.load(attrRoot.createAttributeNS(null, "a"))).code());
    }

    /** Regression: the DOM's O(depth) ancestor check on every append made a 200,000-deep copy take ~70 s. */
    @Test
    @org.junit.jupiter.api.Timeout(20)
    void deepCallerDomIsBoundedWithoutRecursion() throws Exception {
        Document d = emptyDom();
        d.setStrictErrorChecking(false); // fast construction of the test tree only
        Node cur = d;
        for (int i = 0; i < 200_000; i++) {
            Element e = d.createElementNS(null, "e");
            cur.appendChild(e);
            cur = e;
        }
        ProviderException e = assertThrows(ProviderException.class, () -> JDK.load(d));
        assertEquals(ProviderErrorCode.INPUT_LIMIT, e.code());
        JdkProvider deep = JdkProvider.create(ProviderPolicy.builder().maxDomDepth(300_000).build());
        assertEquals(200_000, deep.load(d).nodeCount(), "iterative walk: no StackOverflowError at depth 200,000");
    }

    @Test
    void callerDomLimits() throws Exception {
        Document d = emptyDom();
        Element r = d.createElementNS(null, "r");
        d.appendChild(r);
        for (int i = 0; i < 10; i++) {
            r.appendChild(d.createElementNS(null, "x")).appendChild(d.createTextNode("0123456789"));
        }
        JdkProvider nodes = JdkProvider.create(ProviderPolicy.builder().maxNodes(20).build());
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class, () -> nodes.load(d)).code());
        JdkProvider chars = JdkProvider.create(ProviderPolicy.builder().maxChars(99).build());
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class, () -> chars.load(d)).code());
        assertEquals(21, JdkProvider.create(ProviderPolicy.builder().maxNodes(21).maxChars(100).build()).load(d).nodeCount());
    }
}
