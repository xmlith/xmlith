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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.jaxp.Canaries.b;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlSource;
import io.github.xmlith.project.Namespaces;

class JdkXPathTest {
    static final JdkProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());
    static final String DOC = "<t:Transactions xmlns:t='urn:tx'>"
            + "<t:Transaction id='1' currency='USD'><t:Amount>150.5</t:Amount><t:Id>A</t:Id><!--c--></t:Transaction>"
            + "<t:Transaction id='2' currency='EUR'><t:Amount>99</t:Amount><t:Id>B</t:Id><?pi x?></t:Transaction>"
            + "<t:Transaction id='3' currency='USD'><t:Amount>12</t:Amount><t:Id>C</t:Id></t:Transaction>"
            + "</t:Transactions>";
    static final XPathOptions NS = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).build();

    static ProviderDocument doc() {
        return JDK.load(XmlSource.bytes(b(DOC)));
    }

    @Test
    void resultTypes() {
        ProviderDocument d = doc();
        assertEquals(3.0, JDK.compileXPath("count(//t:Transaction)", NS).evaluateNumber(d, Params.none()));
        assertEquals(261.5, JDK.compileXPath("sum(//t:Amount)", NS).evaluateNumber(d, Params.none()));
        assertTrue(JDK.compileXPath("//t:Transaction[@currency='EUR']", NS).evaluateBoolean(d, Params.none()));
        assertFalse(JDK.compileXPath("//t:Transaction[@currency='GBP']", NS).evaluateBoolean(d, Params.none()));
        assertEquals("A", JDK.compileXPath("//t:Id", NS).evaluateString(d, Params.none()));
        assertTrue(Double.isNaN(JDK.compileXPath("number(//t:Id)", NS).evaluateNumber(d, Params.none())));
        List<NodeValue> ids = JDK.compileXPath("//t:Transaction[t:Amount > 50]/@id", NS).evaluateNodes(d, Params.none());
        assertEquals(List.of(new NodeValue(NodeValue.Kind.ATTRIBUTE, "", "id", "1"),
                new NodeValue(NodeValue.Kind.ATTRIBUTE, "", "id", "2")), ids);
        List<NodeValue> mixed = JDK.compileXPath("/t:Transactions/t:Transaction[1]/node() | //processing-instruction()",
                NS).evaluateNodes(d, Params.none());
        assertEquals(List.of(new NodeValue(NodeValue.Kind.ELEMENT, "urn:tx", "Amount", "150.5"),
                new NodeValue(NodeValue.Kind.ELEMENT, "urn:tx", "Id", "A"),
                new NodeValue(NodeValue.Kind.COMMENT, "", "", "c"),
                new NodeValue(NodeValue.Kind.PROCESSING_INSTRUCTION, "", "pi", "x")), mixed);
        assertEquals(List.of(new NodeValue(NodeValue.Kind.DOCUMENT, "", "", "150.5A99B12C")),
                JDK.compileXPath("/", NS).evaluateNodes(d, Params.none()));
        assertEquals(List.of(new NodeValue(NodeValue.Kind.TEXT, "", "", "A")),
                JDK.compileXPath("(//t:Id)[1]/text()", NS).evaluateNodes(d, Params.none()));
        List<NodeValue> nsNodes = JDK.compileXPath("/*/namespace::t", NS).evaluateNodes(d, Params.none());
        assertEquals(List.of(new NodeValue(NodeValue.Kind.NAMESPACE, "", "t", "urn:tx")), nsNodes);
    }

    @Test
    void typedVariables() {
        XPathOptions o = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx"))
                .variable("cur", ParamType.STRING).variable("min", ParamType.NUMBER).variable("n", ParamType.INTEGER)
                .variable("flag", ParamType.BOOLEAN).build();
        CompiledXPath x = JDK.compileXPath("count(//t:Transaction[@currency = $cur and t:Amount > $min]) + $n"
                + " + number($flag)", o);
        ProviderDocument d = doc();
        assertEquals(1 + 10 + 1, x.evaluateNumber(d, Params.none().with("cur", "USD").with("min", 100.0).with("n", 10L)
                .with("flag", true)));
        assertEquals(2 + 0 + 0, x.evaluateNumber(d, Params.none().with("cur", "USD").with("min", 1.0).with("n", 0L)
                .with("flag", false)));
        // missing, undeclared, wrongly typed: rejected before evaluation
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> x.evaluateNumber(d, Params.none().with("cur", "USD"))).code());
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> x.evaluateNumber(d, Params.none().with("cur", "USD").with("min", 1.0).with("n", 0L).with("flag", true)
                        .with("extra", 1L))).code());
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> x.evaluateNumber(d, Params.none().with("cur", 1L).with("min", 1.0).with("n", 0L).with("flag", true))).code());
        // a variable referenced but not declared is reported by the provider at evaluation
        CompiledXPath undeclared = JDK.compileXPath("$nope", XPathOptions.none());
        assertEquals(ProviderErrorCode.PARAMETER_INVALID, assertThrows(ProviderException.class,
                () -> undeclared.evaluateString(d, Params.none())).code());
        assertThrows(IllegalArgumentException.class, () -> Params.none().with("p:x", 1L));
        assertThrows(IllegalArgumentException.class, () -> XPathOptions.builder().variable("1x", ParamType.STRING));
    }

    @Test
    void staticErrorsAreDeterministic() {
        assertEquals(ProviderErrorCode.XPATH_INVALID, assertThrows(ProviderException.class,
                () -> JDK.compileXPath("/a/[", XPathOptions.none())).code());
        assertEquals(ProviderErrorCode.XPATH_INVALID, assertThrows(ProviderException.class,
                () -> JDK.compileXPath("/u:a", XPathOptions.none())).code(), "unbound prefix");
        assertEquals(ProviderErrorCode.XPATH_INVALID, assertThrows(ProviderException.class,
                () -> JDK.compileXPath("nosuch(1)", XPathOptions.none())).code());
        assertThrows(IllegalArgumentException.class,
                () -> XPathOptions.builder().namespaces(Namespaces.of("xml", "urn:not-xml")));
        assertThrows(IllegalArgumentException.class,
                () -> XPathOptions.builder().namespaces(Namespaces.of("xmlns", "urn:x")));
    }

    @Test
    void resultTypeAndResultLimits() {
        ProviderDocument d = doc();
        assertEquals(ProviderErrorCode.RESULT_TYPE, assertThrows(ProviderException.class,
                () -> JDK.compileXPath("count(//*)", NS).evaluateNodes(d, Params.none())).code());
        JdkProvider items = JdkProvider.create(ProviderPolicy.builder().maxResultItems(2).build());
        ProviderDocument d2 = items.load(XmlSource.bytes(b(DOC)));
        assertEquals(2, items.compileXPath("//t:Id[. != 'C']", NS).evaluateNodes(d2, Params.none()).size());
        assertEquals(ProviderErrorCode.RESULT_LIMIT, assertThrows(ProviderException.class,
                () -> items.compileXPath("//t:Id", NS).evaluateNodes(d2, Params.none())).code());
        JdkProvider chars = JdkProvider.create(ProviderPolicy.builder().maxResultChars(5).build());
        ProviderDocument d3 = chars.load(XmlSource.bytes(b(DOC)));
        assertEquals(ProviderErrorCode.RESULT_LIMIT, assertThrows(ProviderException.class,
                () -> chars.compileXPath("string(/)", NS).evaluateString(d3, Params.none())).code());
    }

    @Test
    void expressionSizeNestingAndOperatorLimits() {
        JdkProvider small = JdkProvider.create(ProviderPolicy.builder().maxExpressionChars(10).maxExpressionNesting(3).build());
        assertEquals("1", small.compileXPath("string(1)", XPathOptions.none()).expression().substring(7, 8));
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> small.compileXPath("1+1+1+1+1+1", XPathOptions.none())).code(), "length 11 > 10");
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> small.compileXPath("((((1))))", XPathOptions.none())).code(), "nesting 4 > 3");
        small.compileXPath("'(((((('", XPathOptions.none()); // brackets inside a string literal do not nest
        // provider-enforced operator and group limits (jdk.xml.xpathExprOpLimit / GrpLimit on the factory instance)
        String ops = "1" + "+1".repeat(101);
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> JDK.compileXPath(ops, XPathOptions.none())).code(), "101 operators > 100");
        JDK.compileXPath("1" + "+1".repeat(100), XPathOptions.none()); // exactly 100
        String groups = "(1)+".repeat(10) + "(1)";
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> JDK.compileXPath(groups, XPathOptions.none())).code(), "11 groups > 10");
        JdkProvider wide = JdkProvider.create(ProviderPolicy.builder().xpathGroupLimit(20).xpathOperatorLimit(200).build());
        assertEquals(11.0, wide.compileXPath(groups, XPathOptions.none()).evaluateNumber(wide.load(XmlSource.bytes(b("<r/>"))),
                Params.none()));
    }

    @Test
    void documentFromAnotherProviderIsRejected() {
        ProviderDocument foreign = new ProviderDocument() {
            @Override
            public String provider() {
                return "other";
            }

            @Override
            public long nodeCount() {
                return 0;
            }
        };
        assertEquals(ProviderErrorCode.DOCUMENT_MISMATCH, assertThrows(ProviderException.class,
                () -> JDK.compileXPath("1", XPathOptions.none()).evaluateNumber(foreign, Params.none())).code());
    }

    @Test
    void compiledExpressionsAreThreadSafe() throws Exception {
        XPathOptions o = XPathOptions.builder().namespaces(Namespaces.of("t", "urn:tx")).variable("cur", ParamType.STRING).build();
        CompiledXPath x = JDK.compileXPath("count(//t:Transaction[@currency = $cur])", o);
        ProviderDocument shared = doc();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> fs = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                final boolean usd = i % 2 == 0;
                final ProviderDocument d = i % 3 == 0 ? doc() : shared;
                fs.add(pool.submit(() -> x.evaluateNumber(d, Params.none().with("cur", usd ? "USD" : "EUR")) == (usd ? 2.0 : 1.0)));
            }
            for (Future<Boolean> f : fs) {
                assertTrue(f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void capabilitiesAreExplicit() {
        ProviderCapabilities c = JDK.capabilities();
        assertEquals("jdk", c.name());
        assertEquals("1.0", c.xpathVersion());
        assertEquals("1.0", c.xsltVersion());
        assertEquals(ProviderCapabilities.MATERIALIZED_PROVIDER, c.execution());
        assertTrue(c.supports(ProviderFeature.EXPRESSION_OPERATOR_LIMITS));
        for (ProviderFeature never : new ProviderFeature[] {ProviderFeature.STREAMING, ProviderFeature.SCHEMA_AWARE,
                ProviderFeature.EXTENSION_FUNCTIONS, ProviderFeature.EXTERNAL_RESOURCES, ProviderFeature.RECURSION_GUARD}) {
            assertFalse(c.supports(never), never.name());
        }
        assertFalse(c.limitations().isEmpty());
    }
}
