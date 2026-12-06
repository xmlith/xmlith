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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static io.github.xmlith.saxon.Canaries.b;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jaxp.JdkProvider;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryOptions;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.Strategy;
import io.github.xmlith.query.Variables;
import io.github.xmlith.query.XmlIndex;

/**
 * Provider XPath against the native PathExpr v2 (xmlith-query) on their overlapping subset. Each case runs as native
 * streaming execution (when the plan is streamable or record-buffered), native indexed execution, and materialized
 * provider execution on both providers; the value lists must be equal. The native strategy of each case is asserted, so
 * the execution-path table in {@code docs/interop/xpath-xslt.md} stays true. Documented divergences are asserted
 * to differ.
 */
class PathExprEquivalenceTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final XmlProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());
    static final XmlProvider SAXON = SaxonProvider.create(ProviderPolicy.secureDefaults());
    static final Namespaces NS = Namespaces.of("t", "urn:tx");

    static final String DOC = "<t:Transactions xmlns:t='urn:tx'>"
            + "<t:Transaction id='1' currency='USD'><t:Amount>150.5</t:Amount><t:Id>A</t:Id><t:Note>first <t:b>bold</t:b> note</t:Note>"
            + "</t:Transaction>"
            + "<t:Transaction id='2' currency='EUR'><t:Amount>99</t:Amount><t:Id>B</t:Id></t:Transaction>"
            + "<t:Transaction id='3' currency='USD'><t:Amount>12</t:Amount><t:Id>C</t:Id><t:Note>x<![CDATA[<y>]]>z</t:Note>"
            + "</t:Transaction>"
            + "<t:Transaction id='4' currency='GBP'><t:Amount>1000</t:Amount><t:Id>D</t:Id><t:Note>n<t:b>deep</t:b></t:Note>"
            + "</t:Transaction>"
            + "</t:Transactions>";

    /** native PathExpr, equivalent XPath, native strategy. */
    record Case(String pathExpr, String xpath, Strategy strategy) {
    }

    static final String T = "/t:Transactions/t:Transaction";

    static final List<Case> CASES = List.of(
            new Case(T + "/t:Id", T + "/t:Id", Strategy.STREAMABLE),
            new Case(T + "/@id", T + "/@id", Strategy.STREAMABLE),
            new Case(T + "[@currency = 'USD']/t:Id", T + "[@currency = 'USD']/t:Id", Strategy.STREAMABLE),
            new Case(T + "[t:Amount > 100]/t:Id", T + "[t:Amount > 100]/t:Id", Strategy.RECORD_BUFFERED),
            new Case(T + "[@currency = 'USD' and t:Amount > 10]/@id", T + "[@currency = 'USD' and t:Amount > 10]/@id",
                    Strategy.RECORD_BUFFERED),
            new Case(T + "[startsWith(t:Id, 'A')]/@id", T + "[starts-with(t:Id, 'A')]/@id", Strategy.RECORD_BUFFERED),
            new Case(T + "[contains(t:Id, 'B')]/t:Amount", T + "[contains(t:Id, 'B')]/t:Amount", Strategy.RECORD_BUFFERED),
            new Case(T + "[exists(t:Note)]/t:Id", T + "[t:Note]/t:Id", Strategy.RECORD_BUFFERED),
            new Case(T + "/t:Id/text()", T + "/t:Id/text()", Strategy.STREAMABLE),
            new Case("//t:Amount", "//t:Amount", Strategy.RECORD_BUFFERED), // B2: element results under // may nest
            new Case("//t:b", "//t:b", Strategy.RECORD_BUFFERED),
            new Case(T + "[@currency = 'USD']//t:b", T + "[@currency = 'USD']//t:b", Strategy.INDEX_REQUIRED), // I1
            new Case(T + "[t:Amount > 100]//t:b", T + "[t:Amount > 100]//t:b", Strategy.INDEX_REQUIRED));

    /** Cases where native PathExpr and XPath semantics differ by design (pathexpr-v2.md), asserted to differ. */
    static final List<Case> DIVERGENT = List.of(
            // D3: PathExpr text() reports each text and CDATA node as the parser reports it; XPath merges adjacent text
            new Case(T + "/t:Note/text()", T + "/t:Note/text()", Strategy.STREAMABLE),
            // D4: a PathExpr element result with element children has no simple value (empty); XPath gives the string value
            new Case(T + "/t:Note", T + "/t:Note", Strategy.STREAMABLE));

    static List<String> stream(QueryPlan plan, Bindings bindings) {
        List<String> out = new ArrayList<>();
        plan.stream(ENGINE, XmlSource.bytes(b(DOC)), bindings, v -> out.add(v.asString()));
        return out;
    }

    static List<String> indexed(QueryPlan plan, Bindings bindings) {
        List<String> out = new ArrayList<>();
        try (XmlIndex idx = XmlIndex.build(ENGINE, IndexSource.copyOf(b(DOC)))) {
            plan.run(idx, bindings, v -> out.add(v.asString()));
        }
        return out;
    }

    static List<String> provider(XmlProvider p, String xpath, XPathOptions o, Params params) {
        return p.compileXPath(xpath, o).evaluateNodes(p.load(XmlSource.bytes(b(DOC))), params).stream().map(NodeValue::value).toList();
    }

    @Test
    void overlappingSubsetGivesEqualValuesOnEveryExecutionPath() {
        XPathOptions o = XPathOptions.builder().namespaces(NS).build();
        Map<String, String> strategies = new LinkedHashMap<>();
        for (Case c : CASES) {
            QueryPlan plan = Query.compile(c.pathExpr(), NS);
            strategies.put(c.pathExpr(), plan.strategy().name());
            List<String> expected = provider(JDK, c.xpath(), o, Params.none());
            assertEquals(expected, provider(SAXON, c.xpath(), o, Params.none()), "saxon " + c.xpath());
            assertEquals(expected, indexed(plan, Bindings.none()), "native indexed " + c.pathExpr());
            if (plan.strategy() != Strategy.INDEX_REQUIRED) {
                assertEquals(expected, stream(plan, Bindings.none()), "native streaming " + c.pathExpr());
            }
        }
        Map<String, String> expectedStrategies = new LinkedHashMap<>();
        CASES.forEach(c -> expectedStrategies.put(c.pathExpr(), c.strategy().name()));
        assertEquals(expectedStrategies, strategies);
    }

    @Test
    void typedVariablesMapAcrossLanguages() {
        QueryPlan plan = Query.compile(T + "[t:Amount >= $min]/t:Id", NS,
                QueryOptions.defaults().withVariables(Variables.none().decimal("min")));
        XPathOptions o = XPathOptions.builder().namespaces(NS).variable("min", ParamType.NUMBER).build();
        for (String min : new String[] {"0", "99", "99.5", "1000", "5000"}) {
            Bindings bind = Bindings.none().with("min", new BigDecimal(min));
            Params params = Params.none().with("min", Double.parseDouble(min));
            List<String> expected = provider(JDK, T + "[t:Amount >= $min]/t:Id", o, params);
            assertEquals(expected, provider(SAXON, T + "[t:Amount >= $min]/t:Id", o, params), min);
            assertEquals(expected, stream(plan, bind), min);
            assertEquals(expected, indexed(plan, bind), min);
        }
    }

    @Test
    void documentedDivergencesStillDiffer() {
        XPathOptions o = XPathOptions.builder().namespaces(NS).build();
        for (Case c : DIVERGENT) {
            QueryPlan plan = Query.compile(c.pathExpr(), NS);
            assertEquals(c.strategy(), plan.strategy(), c.pathExpr());
            List<String> xpath = provider(JDK, c.xpath(), o, Params.none());
            assertEquals(xpath, provider(SAXON, c.xpath(), o, Params.none()), "the providers agree with each other");
            assertNotEquals(xpath, stream(plan, Bindings.none()), c.pathExpr());
        }
        assertEquals(List.of("first ", " note", "x<y>z", "n"), provider(JDK, T + "/t:Note/text()", o, Params.none()));
        assertEquals(List.of("first ", " note", "x", "<y>", "z", "n"), stream(Query.compile(T + "/t:Note/text()", NS), Bindings.none()));
    }
}
