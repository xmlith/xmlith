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
import static io.github.xmlith.saxon.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderCapabilities;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderFeature;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.project.Namespaces;

/** Functional contract of the Saxon HE provider: XPath 3.1, XSLT 3.0, typed parameters, results, output, limits. */
class SaxonProviderTest {
    static final SaxonProvider SAXON = SaxonProvider.create(ProviderPolicy.secureDefaults());
    static final String DOC = "<t:Transactions xmlns:t='urn:tx'>"
            + "<t:Transaction id='1' currency='USD'><t:Amount>150.5</t:Amount><t:Id>A</t:Id><!--c--></t:Transaction>"
            + "<t:Transaction id='2' currency='EUR'><t:Amount>99</t:Amount><t:Id>B</t:Id><?pi x?></t:Transaction>"
            + "<t:Transaction id='3' currency='USD'><t:Amount>12</t:Amount><t:Id>C</t:Id></t:Transaction>"
            + "</t:Transactions>";
    static final XPathOptions NS = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).build();
    static final String XSL3 = "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='3.0'"
            + " xmlns:xs='http://www.w3.org/2001/XMLSchema' exclude-result-prefixes='xs'>";

    static ProviderDocument doc() {
        return SAXON.load(XmlSource.bytes(b(DOC)));
    }

    @Test
    void capabilities() {
        ProviderCapabilities c = SAXON.capabilities();
        assertEquals("saxon-he", c.name());
        assertTrue(c.version().startsWith("12.9"), c.version());
        assertEquals("3.1", c.xpathVersion());
        assertEquals("3.0", c.xsltVersion());
        assertEquals(ProviderCapabilities.MATERIALIZED_PROVIDER, c.execution());
        assertTrue(c.supports(ProviderFeature.RECURSION_GUARD));
        for (ProviderFeature never : new ProviderFeature[] {ProviderFeature.STREAMING, ProviderFeature.SCHEMA_AWARE,
                ProviderFeature.EXTENSION_FUNCTIONS, ProviderFeature.EXTERNAL_RESOURCES,
                ProviderFeature.EXPRESSION_OPERATOR_LIMITS, ProviderFeature.STYLESHEET_OPERATOR_LIMIT}) {
            assertFalse(c.supports(never), never.name());
        }
    }

    @Test
    void xpath31ResultTypesAndTypedVariables() {
        ProviderDocument d = doc();
        assertEquals(3.0, SAXON.compileXPath("count(//t:Transaction)", NS).evaluateNumber(d, Params.none()));
        assertEquals("A,B,C", SAXON.compileXPath("string-join(//t:Id, ',')", NS).evaluateString(d, Params.none()));
        assertTrue(SAXON.compileXPath("every $a in //t:Amount satisfies $a > 10", NS).evaluateBoolean(d, Params.none()));
        assertEquals("USD", SAXON.compileXPath("map{'a':'USD'}?a", NS).evaluateString(d, Params.none()));
        List<NodeValue> ids = SAXON.compileXPath("//t:Transaction[t:Amount > 50]/@id", NS).evaluateNodes(d, Params.none());
        assertEquals(List.of(new NodeValue(NodeValue.Kind.ATTRIBUTE, "", "id", "1"),
                new NodeValue(NodeValue.Kind.ATTRIBUTE, "", "id", "2")), ids);
        XPathOptions o = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).variable("cur", ParamType.STRING)
                .variable("min", ParamType.NUMBER).variable("n", ParamType.INTEGER).variable("on", ParamType.BOOLEAN).build();
        CompiledXPath x = SAXON.compileXPath("count(//t:Transaction[@currency = $cur and t:Amount > $min]) + $n"
                + " + (if ($on) then 1 else 0)", o);
        assertEquals(1 + 10 + 1, x.evaluateNumber(d, Params.none().with("cur", "USD").with("min", 100.0).with("n", 10L)
                .with("on", true)));
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> x.evaluateNumber(d, Params.none().with("cur", "USD"))).code());
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> SAXON.compileXPath("$undeclared", XPathOptions.none())).code(), "XPST0008 at compile time");
        assertEquals(ProviderErrorCode.XPATH_INVALID, assertThrows(ProviderException.class,
                () -> SAXON.compileXPath("/a/[", XPathOptions.none())).code());
        assertEquals(ProviderErrorCode.XPATH_INVALID, assertThrows(ProviderException.class,
                () -> SAXON.compileXPath("/u:a", XPathOptions.none())).code());
        assertEquals(ProviderErrorCode.XPATH_DYNAMIC, assertThrows(ProviderException.class,
                () -> SAXON.compileXPath("1 div 0", XPathOptions.none()).evaluateNumber(d, Params.none())).code(),
                "xs:integer division by zero (FOAR0001)");
        assertEquals(ProviderErrorCode.RESULT_TYPE, assertThrows(ProviderException.class,
                () -> SAXON.compileXPath("(1, 2)", XPathOptions.none()).evaluateNodes(d, Params.none())).code());
    }

    @Test
    void documentsArePerProvider() {
        ProviderDocument jdkDoc = JdkProvider.create(ProviderPolicy.secureDefaults()).load(XmlSource.bytes(b("<r/>")));
        assertEquals(ProviderErrorCode.DOCUMENT_MISMATCH, assertThrows(ProviderException.class,
                () -> SAXON.compileXPath("1", XPathOptions.none()).evaluateNumber(jdkDoc, Params.none())).code());
    }

    @Test
    void inputComesFromTheNativeParserOrAScreenedDom() throws Exception {
        ProviderException e = assertThrows(ProviderException.class,
                () -> SAXON.load(XmlSource.bytes(b("<!DOCTYPE r [<!ENTITY e 'x'>]><r>&e;</r>"))));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code());
        assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, e.nativeCode());
        SaxonProvider small = SaxonProvider.create(ProviderPolicy.builder().maxNodes(3).build());
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class,
                () -> small.load(XmlSource.bytes(b("<r><a/><b/><c/></r>")))).code());

        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        Document dom = f.newDocumentBuilder().newDocument();
        Element r = dom.createElementNS("urn:a", "p:r");
        r.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:p", "urn:a");
        r.appendChild(dom.createTextNode("x"));
        r.appendChild(dom.createCDATASection("y"));
        Element undeclared = dom.createElementNS("urn:b", "q:c"); // no xmlns:q attribute: the builder must declare it
        r.appendChild(undeclared);
        dom.appendChild(r);
        ProviderDocument d = SAXON.load(dom);
        XPathOptions o = XPathOptions.builder().namespaces(Namespaces.of("a", "urn:a", "b", "urn:b")).build();
        assertEquals("xy", SAXON.compileXPath("string(/a:r)", o).evaluateString(d, Params.none()));
        assertEquals(1.0, SAXON.compileXPath("count(/a:r/text())", o).evaluateNumber(d, Params.none()), "merged text node");
        assertEquals(1.0, SAXON.compileXPath("count(/a:r/b:c)", o).evaluateNumber(d, Params.none()));
        Document level1 = f.newDocumentBuilder().newDocument();
        level1.appendChild(level1.createElement("r"));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> SAXON.load(level1)).code());
    }

    @Test
    void xslt30WithTypedParametersAndMessages() {
        CompiledStylesheet s = SAXON.compileStylesheet(XmlSource.bytes(b(XSL3 + "<xsl:output method='xml' omit-xml-declaration='yes'/>"
                + "<xsl:param name='factor' as='xs:integer' select='1'/><xsl:param name='label' as='xs:string' required='yes'/>"
                + "<xsl:template match='/'><out label='{$label}'><xsl:for-each select='//*:Amount'>"
                + "<a><xsl:value-of select='xs:decimal(.) * $factor'/></a></xsl:for-each>"
                + "<xsl:message select=\"'n=' || count(//*:Amount)\"/></out></xsl:template></xsl:stylesheet>")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformResult r = s.transform(doc(), Params.none().with("factor", 2L).with("label", "L"), OutputTarget.stream(out));
        assertEquals("<out label=\"L\"><a>301</a><a>198</a><a>24</a></out>", out.toString(StandardCharsets.UTF_8));
        assertEquals(List.of("n=3"), r.messages());
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> s.transform(doc(), Params.none(), OutputTarget.stream(new ByteArrayOutputStream()))).code(),
                "required parameter missing (XTDE0050)");
        ProviderException mistyped = assertThrows(ProviderException.class,
                () -> s.transform(doc(), Params.none().with("label", "L").with("factor", "two"),
                        OutputTarget.stream(new ByteArrayOutputStream())));
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, mistyped.code(), mistyped.getMessage());
    }

    @Test
    void staticAndDynamicXsltErrors() {
        assertEquals(ProviderErrorCode.XSLT_INVALID, assertThrows(ProviderException.class,
                () -> SAXON.compileStylesheet(XmlSource.bytes(b(XSL3 + "<xsl:template match='/'><xsl:value-of select='1+'/>"
                        + "</xsl:template></xsl:stylesheet>")))).code());
        CompiledStylesheet terminate = SAXON.compileStylesheet(XmlSource.bytes(b(XSL3 + "<xsl:template match='/'>partial"
                + "<xsl:message terminate='yes'>stop</xsl:message></xsl:template></xsl:stylesheet>")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(ProviderErrorCode.XSLT_DYNAMIC, assertThrows(ProviderException.class,
                () -> terminate.transform(doc(), Params.none(), OutputTarget.stream(out))).code());
        assertEquals(0, out.size());
        CompiledStylesheet loop = SAXON.compileStylesheet(XmlSource.bytes(b(XSL3 + "<xsl:template match='/'>"
                + "<xsl:call-template name='r'/></xsl:template><xsl:template name='r'><xsl:call-template name='r'/>x"
                + "</xsl:template></xsl:stylesheet>")));
        assertEquals(ProviderErrorCode.EXECUTION_LIMIT, assertThrows(ProviderException.class,
                () -> loop.transform(doc(), Params.none(), OutputTarget.stream(out))).code());
        assertEquals(0, out.size());
    }

    @Test
    void stagedFileOutputAndOutputLimit(@TempDir Path dir) throws Exception {
        String text = XSL3 + "<xsl:output method='text'/><xsl:template match='/'><xsl:for-each select='1 to 20'>0123456789"
                + "</xsl:for-each></xsl:template></xsl:stylesheet>";
        SaxonProvider exact = SaxonProvider.create(ProviderPolicy.builder().maxOutputBytes(200).build());
        Path ok = dir.resolve("ok.txt");
        TransformResult r = exact.compileStylesheet(XmlSource.bytes(b(text))).transform(exact.load(XmlSource.bytes(b("<r/>"))),
                Params.none(), OutputTarget.file(ok));
        assertEquals(ok, r.published());
        assertEquals(200, Files.size(ok));
        SaxonProvider p = SaxonProvider.create(ProviderPolicy.builder().maxOutputBytes(199).build());
        CompiledStylesheet s = p.compileStylesheet(XmlSource.bytes(b(text)));
        Path f = dir.resolve("big.txt");
        assertEquals(ProviderErrorCode.OUTPUT_LIMIT, assertThrows(ProviderException.class,
                () -> s.transform(p.load(XmlSource.bytes(b("<r/>"))), Params.none(), OutputTarget.file(f))).code());
        assertFalse(Files.exists(f));
        try (var l = Files.list(dir)) {
            assertEquals(List.of(ok), l.toList(), "no staging file left behind");
        }
        assertEquals(ProviderErrorCode.OUTPUT_EXISTS, assertThrows(ProviderException.class,
                () -> exact.compileStylesheet(XmlSource.bytes(b(text))).transform(exact.load(XmlSource.bytes(b("<r/>"))),
                        Params.none(), OutputTarget.file(ok))).code());
    }

    @Test
    void identityTransformAtNativeMaximumDepth() {
        int depth = XmlLimits.secureDefaults().maxDepth();
        String deep = "<e>".repeat(depth) + "</e>".repeat(depth);
        CompiledStylesheet id = SAXON.compileStylesheet(XmlSource.bytes(b(XSL3 + "<xsl:output omit-xml-declaration='yes'/>"
                + "<xsl:mode on-no-match='shallow-copy'/></xsl:stylesheet>")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        id.transform(SAXON.load(XmlSource.bytes(b(deep))), Params.none(), OutputTarget.stream(out));
        assertEquals(deep.replace("<e></e>", "<e/>"), out.toString(StandardCharsets.UTF_8));
    }

    @Test
    void compiledArtifactsAreThreadSafe() throws Exception {
        XPathOptions o = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).variable("cur", ParamType.STRING).build();
        CompiledXPath x = SAXON.compileXPath("count(//t:Transaction[@currency = $cur])", o);
        CompiledStylesheet s = SAXON.compileStylesheet(XmlSource.bytes(b(XSL3 + "<xsl:output method='text'/>"
                + "<xsl:param name='p' as='xs:integer'/><xsl:template match='/'><xsl:value-of select='$p * 2'/></xsl:template>"
                + "</xsl:stylesheet>")));
        ProviderDocument shared = doc();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> fs = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                final int k = i;
                fs.add(pool.submit(() -> {
                    if (k % 2 == 0) {
                        return x.evaluateNumber(shared, Params.none().with("cur", k % 4 == 0 ? "USD" : "EUR")) == (k % 4 == 0 ? 2.0 : 1.0);
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    s.transform(shared, Params.none().with("p", (long) k), OutputTarget.stream(out));
                    return out.toString(StandardCharsets.UTF_8).equals(Long.toString(2L * k));
                }));
            }
            for (Future<Boolean> f : fs) {
                assertTrue(f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
