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
package io.github.xmlith.saxon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.project.Namespaces;

/**
 * Regressions on both provider routes (JDK and Saxon): caller DOM validation, parameter, expression
 * and result Unicode plus parameter limits, bounded diagnostics, document ownership.
 */
class ProviderHardeningTest {
    static final List<XmlProvider> BOTH = List.of(JdkProvider.create(ProviderPolicy.secureDefaults()),
            SaxonProvider.create(ProviderPolicy.secureDefaults()));
    static final String EMOJI = "😀";

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static Document dom(boolean strict) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        Document d = f.newDocumentBuilder().newDocument();
        d.setStrictErrorChecking(strict);
        return d;
    }

    /** A document whose root element {@code r} (no namespace) is shaped by {@code shape}. */
    static Document doc(boolean strict, Consumer<Element> shape) throws Exception {
        Document d = dom(strict);
        Element r = d.createElementNS(null, "r");
        d.appendChild(r);
        shape.accept(r);
        return d;
    }

    static void rejected(Document d, String what) {
        for (XmlProvider p : BOTH) {
            ProviderException e = assertThrows(ProviderException.class, () -> p.load(d), p.capabilities().name() + ": " + what);
            assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code(), p.capabilities().name() + ": " + what);
        }
    }

    static String string(XmlProvider p, ProviderDocument d, String xpath) {
        return p.compileXPath(xpath, XPathOptions.none()).evaluateString(d, Params.none());
    }


    @Test
    void prohibitedCharactersInEveryCallerDomPositionAreRejected() throws Exception {
        for (String bad : List.of("\u0000", "\u0001", "￾", "￿", "\uD800", "\uDC00", "x\uDBFFy")) {
            rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createTextNode("a" + bad))), "text " + hex(bad));
            rejected(doc(true, r -> r.setAttributeNS(null, "a", bad)), "attribute " + hex(bad));
            rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createComment(bad))), "comment " + hex(bad));
            rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createProcessingInstruction("pi", bad))), "PI " + hex(bad));
            rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createCDATASection(bad))), "CDATA " + hex(bad));
            rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createElementNS("urn:" + bad, "x"))), "namespace " + hex(bad));
            rejected(doc(true, r -> r.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:p", "urn:" + bad)),
                    "namespace declaration " + hex(bad));
        }
    }

    static String hex(String s) {
        return s.chars().mapToObj(Integer::toHexString).toList().toString();
    }

    @Test
    void surrogatePairSplitAcrossAdjacentTextNodesIsOneValidTextNode() throws Exception {
        Document d = doc(true, r -> {
            r.appendChild(r.getOwnerDocument().createTextNode("a\uD83D"));
            r.appendChild(r.getOwnerDocument().createTextNode("\uDE00b"));
        });
        for (XmlProvider p : BOTH) {
            assertEquals("a" + EMOJI + "b", string(p, p.load(d), "string(/r)"), p.capabilities().name());
        }
        // but not when a comment separates them: two text nodes, each with an unpaired surrogate
        rejected(doc(true, r -> {
            r.appendChild(r.getOwnerDocument().createTextNode("a\uD83D"));
            r.appendChild(r.getOwnerDocument().createComment("c"));
            r.appendChild(r.getOwnerDocument().createTextNode("\uDE00b"));
        }), "split pair separated by a comment");
    }

    @Test
    void commentsAndProcessingInstructionsMustBeSerializableXml10() throws Exception {
        rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createComment("a--b"))), "comment --");
        rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createComment("a-"))), "comment ending -");
        rejected(doc(true, r -> r.appendChild(r.getOwnerDocument().createProcessingInstruction("pi", "x?>y"))), "PI ?>");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createProcessingInstruction("XmL", "x"))), "PI target xml");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createProcessingInstruction("a:b", "x"))), "PI target colon");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createProcessingInstruction("1a", "x"))), "PI target name");
    }

    @Test
    void invalidNamesAreRejectedNotThrownAsDomExceptions() throws Exception {
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createElementNS(null, "1a"))), "element name");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createElementNS(null, "ªa"))),
                "U+00AA starts no XML name (Character.isLetter would accept it)");
        rejected(doc(false, r -> r.setAttributeNS(null, "a b", "v")), "attribute name");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createElementNS("urn:x", "1p:a"))), "element prefix");
    }

    @Test
    void reservedAndContradictoryNamespaceBindingsAreRejected() throws Exception {
        String ns = XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
        rejected(doc(false, r -> r.setAttributeNS(ns, "xmlns:p", "")), "xmlns:p=\"\" (undeclaring a prefix)");
        rejected(doc(false, r -> r.setAttributeNS(ns, "xmlns:xml", "urn:other")), "xml bound elsewhere");
        rejected(doc(false, r -> r.setAttributeNS(ns, "xmlns:p", XMLConstants.XML_NS_URI)), "another prefix bound to the xml URI");
        rejected(doc(false, r -> r.setAttributeNS(ns, "xmlns:p", ns)), "a prefix bound to the xmlns URI");
        rejected(doc(false, r -> r.setAttributeNS(ns, "xmlns", XMLConstants.XML_NS_URI)), "default namespace = xml URI");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createElementNS("urn:a", "xml:x"))), "xml prefix elsewhere");
        rejected(doc(false, r -> r.appendChild(r.getOwnerDocument().createElementNS(XMLConstants.XML_NS_URI, "p:x"))),
                "xml URI with another prefix");
        rejected(doc(false, r -> r.setAttributeNS("urn:x", "a", "v")), "unprefixed attribute in a namespace");
        rejected(doc(false, r -> {
            Element x = r.getOwnerDocument().createElementNS("urn:a", "p:x");
            x.setAttributeNS(ns, "xmlns:p", "urn:b");
            r.appendChild(x);
        }), "declaration contradicts the element name on the same element");
        rejected(doc(false, r -> {
            Element x = r.getOwnerDocument().createElementNS("urn:a", "p:x");
            x.setAttributeNS("urn:b", "p:y", "v");
            r.appendChild(x);
        }), "one prefix, two namespaces on the same element");
    }

    @Test
    void xml11DomContentIsCheckedAgainstXml10() throws Exception {
        Document d = dom(true);
        d.setXmlVersion("1.1");
        Element r = d.createElementNS(null, "r");
        r.appendChild(d.createTextNode("a\u0001b"));
        d.appendChild(r);
        rejected(d, "XML 1.1 document with a C0 character");
        r.getFirstChild().setNodeValue("ab"); // XML 1.0 content: accepted, whatever the declared version
        for (XmlProvider p : BOTH) {
            assertEquals("ab", string(p, p.load(d), "string(/r)"));
        }
    }

    @Test
    void programmaticDomsAndSubtreesKeepNamespaceSemanticsOnBothProviders() throws Exception {
        Document d = dom(true);
        Element a = d.createElementNS("urn:a", "a");
        a.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:p", "urn:p");
        d.appendChild(a);
        Element pb = d.createElementNS("urn:p", "p:b"); // prefix declared on an ancestor outside the subtree
        pb.setAttributeNS("urn:q", "q:c", "v"); // undeclared prefix: legitimate in a programmatic DOM (fixup)
        pb.appendChild(d.createTextNode("t" + EMOJI));
        a.appendChild(pb);
        for (XmlProvider p : BOTH) {
            ProviderDocument sub = p.load(pb);
            String n = p.capabilities().name();
            assertEquals("urn:p", string(p, sub, "namespace-uri(/*)"), n);
            assertEquals("p:b", string(p, sub, "name(/*)"), n);
            assertEquals("urn:q|v", string(p, sub, "concat(namespace-uri(/*/@*), '|', /*/@*)"), n);
            assertEquals("t" + EMOJI, string(p, sub, "string(/*)"), n);
        }
    }


    @Test
    void parameterValuesAreStrictUnicodeAndNeverEchoed() {
        for (String bad : List.of("\uD800", "\uDFFF", "a\u0000", "￿", "x\uDBFF")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Params.none().with("v", "secret" + bad));
            assertFalse(e.getMessage().contains("secret"), "the value is not echoed");
        }
        assertThrows(IllegalArgumentException.class, () -> Params.none().with("ªv", "x"), "XML 1.0 name rules");
        Params ok = Params.none().with("s", "a" + EMOJI).with("n", Double.NaN).with("i", Double.POSITIVE_INFINITY).with("l", 3L);
        XPathOptions o = XPathOptions.builder().variable("s", ParamType.STRING).variable("n", ParamType.NUMBER)
                .variable("i", ParamType.NUMBER).variable("l", ParamType.INTEGER).build();
        for (XmlProvider p : BOTH) {
            ProviderDocument d = p.load(XmlSource.bytes(b("<r/>")));
            assertEquals("a" + EMOJI, p.compileXPath("$s", o).evaluateString(d, ok));
            assertTrue(Double.isNaN(p.compileXPath("$n", o).evaluateNumber(d, ok)), "NaN keeps XPath number semantics");
            assertEquals(Double.POSITIVE_INFINITY, p.compileXPath("$i", o).evaluateNumber(d, ok));
            assertEquals(3.0, p.compileXPath("$l", o).evaluateNumber(d, ok));
        }
    }

    @Test
    void parameterCountAndSizeAreBoundedAtEveryEntryPoint() {
        ProviderPolicy tight = ProviderPolicy.builder().maxParameters(2).maxParameterChars(10).build();
        List<XmlProvider> providers = List.of(JdkProvider.create(tight), SaxonProvider.create(tight));
        Params three = Params.none().with("a", 1L).with("b", 2L).with("c", 3L);
        Params big = Params.none().with("a", "0123456789");
        Params fits = Params.none().with("a", "012345678");
        String xsl = "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/>"
                + "<xsl:param name='a'/><xsl:param name='b'/><xsl:param name='c'/><xsl:template match='/'>"
                + "<xsl:value-of select='$a'/></xsl:template></xsl:stylesheet>";
        for (XmlProvider p : providers) {
            ProviderDocument d = p.load(XmlSource.bytes(b("<r/>")));
            CompiledStylesheet s = p.compileStylesheet(XmlSource.bytes(b(xsl)));
            XPathOptions abc = XPathOptions.builder().variable("a", ParamType.INTEGER).variable("b", ParamType.INTEGER)
                    .variable("c", ParamType.INTEGER).build();
            XPathOptions a = XPathOptions.builder().variable("a", ParamType.STRING).build();
            String n = p.capabilities().name();
            assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                    () -> p.compileXPath("$a", abc).evaluateNumber(d, three), n).code());
            assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                    () -> p.compileXPath("$a", a).evaluateString(d, big), n).code());
            assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                    () -> s.transform(d, three, OutputTarget.stream(new ByteArrayOutputStream())), n).code());
            assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                    () -> s.transform(d, big, OutputTarget.stream(new ByteArrayOutputStream())), n).code());
            assertEquals("012345678", p.compileXPath("$a", a).evaluateString(d, fits), n);
        }
    }

    @Test
    void expressionsAndNamespaceBindingsAreStrictUnicode() {
        for (XmlProvider p : BOTH) {
            for (String bad : List.of("'\uD800'", "'a\u0000'", "'￾'")) {
                assertEquals(ProviderErrorCode.XPATH_INVALID, assertThrows(ProviderException.class,
                        () -> p.compileXPath(bad, XPathOptions.none())).code(), p.capabilities().name() + " " + hex(bad));
            }
        }
        assertThrows(IllegalArgumentException.class, () -> Namespaces.of("p", "urn:\uD800"), "binding URI");
    }

    /**
     * XPath 1.0 {@code substring} in the JDK counts UTF-16 units and can split a surrogate pair; the bridge refuses such a
     * computed string instead of returning malformed Unicode. Saxon counts code points.
     */
    @Test
    void computedStringResultsNeverExposeUnpairedSurrogates() {
        for (XmlProvider p : BOTH) {
            ProviderDocument d = p.load(XmlSource.bytes(b("<r>" + EMOJI + "</r>")));
            String r;
            try {
                r = string(p, d, "substring(/r, 1, 1)");
            } catch (ProviderException e) {
                assertEquals(ProviderErrorCode.XPATH_DYNAMIC, e.code());
                assertTrue(p instanceof JdkProvider, "only the JDK (UTF-16 unit) substring splits pairs");
                continue;
            }
            assertTrue(p instanceof SaxonProvider, "the JDK splits the pair: the bridge must refuse the result");
            assertEquals(EMOJI, r, p.capabilities().name() + " returned a well-formed result");
        }
    }


    static TransformResult messages(XmlProvider p, String... texts) {
        StringBuilder xsl = new StringBuilder("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:output method='text'/>");
        for (int i = 0; i < texts.length; i++) {
            xsl.append("<xsl:param name='m").append(i).append("'/>");
        }
        xsl.append("<xsl:template match='/'>ok");
        Params ps = Params.none();
        for (int i = 0; i < texts.length; i++) {
            xsl.append("<xsl:message><xsl:value-of select='$m").append(i).append("'/></xsl:message>");
            ps = ps.with("m" + i, texts[i]);
        }
        xsl.append("</xsl:template></xsl:stylesheet>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformResult r = p.compileStylesheet(XmlSource.bytes(b(xsl.toString())))
                .transform(p.load(XmlSource.bytes(b("<r/>"))), ps, OutputTarget.stream(out));
        assertEquals("ok", out.toString(StandardCharsets.UTF_8), "principal output is unaffected");
        return r;
    }

    @Test
    void retainedMessagesAreBoundedPerMessageInTotalAndByCount() {
        ProviderPolicy pol = ProviderPolicy.builder().maxMessages(3).maxMessageChars(5).maxRetainedMessageChars(9).build();
        for (XmlProvider p : List.<XmlProvider>of(JdkProvider.create(pol), SaxonProvider.create(pol))) {
            String n = p.capabilities().name();
            TransformResult small = messages(p, "abc");
            assertEquals(List.of("abc"), small.messages(), n);
            assertFalse(small.messagesTruncated(), n);
            // per message: cut to 5 units
            TransformResult cut = messages(p, "abcdefg", "123");
            assertEquals(List.of("abcde", "123"), cut.messages(), n);
            assertTrue(cut.messagesTruncated(), n);
            if (p instanceof SaxonProvider) {
                // never inside a surrogate pair (abcd + half an emoji -> abcd). XSLTC (JDK) delivers xsl:message as
                // serialized text with non-ASCII characters as character references, so the cut differs there.
                assertEquals(List.of("abcd"), messages(p, "abcd" + EMOJI + "zz").messages(), n);
            }
            // total: 9 characters over all kept messages, then counted only; count: at most 3 kept
            TransformResult total = messages(p, "aaaa", "bbbb", "cccc", "dddd");
            assertEquals(List.of("aaaa", "bbbb", "c"), total.messages(), n);
            assertEquals(4, total.messageCount(), n);
            assertTrue(total.messagesTruncated(), n);
            TransformResult count = messages(p, "a", "b", "c", "d", "e");
            assertEquals(List.of("a", "b", "c"), count.messages(), n);
            assertEquals(5, count.messageCount(), n);
        }
        ProviderPolicy none = ProviderPolicy.builder().maxMessages(0).build();
        for (XmlProvider p : List.<XmlProvider>of(JdkProvider.create(none), SaxonProvider.create(none))) {
            TransformResult r = messages(p, "x");
            assertEquals(List.of(), r.messages());
            assertEquals(1, r.messageCount());
            assertTrue(r.messagesTruncated());
        }
    }


    @Test
    void documentsAreBoundToTheLoadingInstance() {
        SaxonProvider a = SaxonProvider.create(ProviderPolicy.secureDefaults());
        SaxonProvider b = SaxonProvider.create(ProviderPolicy.secureDefaults());
        ProviderDocument d = a.load(XmlSource.bytes(b("<r>x</r>")));
        assertEquals("x", string(a, d, "string(/r)"));
        assertEquals(ProviderErrorCode.DOCUMENT_MISMATCH, assertThrows(ProviderException.class, () -> string(b, d, "string(/r)")).code());
        assertEquals(ProviderErrorCode.DOCUMENT_MISMATCH, assertThrows(ProviderException.class, () -> b.compileStylesheet(
                XmlSource.bytes(b("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'/>")))
                .transform(d, Params.none(), OutputTarget.stream(new ByteArrayOutputStream()))).code());
        JdkProvider j = JdkProvider.create(ProviderPolicy.secureDefaults());
        assertEquals(ProviderErrorCode.DOCUMENT_MISMATCH, assertThrows(ProviderException.class, () -> string(j, d, "string(/r)")).code());
    }
}
