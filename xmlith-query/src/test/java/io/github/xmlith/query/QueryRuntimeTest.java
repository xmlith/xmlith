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
package io.github.xmlith.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.w3c.dom.NodeList;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;

/** Strategies and explain, run-time limits, memory, malformed input, and the P6 query set against JDK XPath. */
class QueryRuntimeTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NONE = Namespaces.none();

    static List<String> stream(QueryPlan p, String xml) {
        List<String> out = new ArrayList<>();
        p.stream(E, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), Bindings.none(), v -> out.add(v.asString()));
        return out;
    }

    @Test
    void strategiesFollowTheRules() {
        assertEquals(Strategy.STREAMABLE, Query.compile("/r/a/@k", NONE).strategy());
        assertEquals(Strategy.STREAMABLE, Query.compile("/r/a[@k = 1]/b", NONE).strategy());
        assertEquals(Strategy.STREAMABLE, Query.compile("//a[@k = 1]/@v", NONE).strategy());
        assertEquals(Strategy.STREAMABLE, Query.compile("/r/a[b > 1]", NONE).strategy()); // rule S2
        assertEquals(Strategy.RECORD_BUFFERED, Query.compile("/r/a[b > 1]/c", NONE).strategy()); // rule B1
        assertEquals(Strategy.RECORD_BUFFERED, Query.compile("//a", NONE).strategy()); // rule B2
        assertEquals(Strategy.STREAMABLE, Query.compile("//a", NONE, QueryOptions.defaults().outermostOnly()).strategy());
        QueryPlan ir = Query.compile("/r/a[@k = 1]//b", NONE);
        assertEquals(Strategy.INDEX_REQUIRED, ir.strategy()); // rule I1
        String xml = "<r><a k='1'><x><b>1</b></x><b>2</b></a><a k='2'><b>3</b></a></r>";
        assertEquals(XmlErrorCode.QUERY_REQUIRES_INDEX, assertThrows(XmlException.class, () -> stream(ir, xml)).code());
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(xml.getBytes(StandardCharsets.UTF_8)))) {
            List<String> out = new ArrayList<>();
            ir.run(ix, Bindings.none(), v -> out.add(v.asString()));
            assertEquals(List.of("1", "2"), out);
        }
        // outermost: nested matches are not reported
        assertEquals(List.of("", "3"), stream(Query.compile("//a", NONE, QueryOptions.defaults().outermostOnly()),
                "<r><a><a>1</a><x/></a><a>3</a></r>"));
        assertEquals(List.of("", "1", "3"), stream(Query.compile("//a", NONE), "<r><a><a>1</a><x/></a><a>3</a></r>"));
    }

    @Test
    void explainIsDeterministicAndComplete() {
        QueryPlan p = Query.compile("/t:Transactions/t:Transaction[@currency = 'USD' and t:Amount > 100]/t:Id",
                Namespaces.of("t", "urn:example:tx"));
        String golden = """
                PathExpr v2 query plan (native DSL; not XPath)
                  path: /{urn:example:tx}Transactions/{urn:example:tx}Transaction[@currency = 'USD' and {urn:example:tx}Amount > 100]/{urn:example:tx}Id
                  strategy: RECORD_BUFFERED
                  reasons:
                    - rule B1: results inside elements whose predicate reads child values are deferred until it is decided (decided early on the first satisfying value of an existential comparison)
                  steps:
                    1. child {urn:example:tx}Transactions
                    2. child {urn:example:tx}Transaction
                       predicate [@currency = 'USD' and {urn:example:tx}Amount > 100]
                       evaluated at: as soon as decided (three-valued), at the latest at the end tag
                       required values: @currency, {urn:example:tx}Amount
                    3. child {urn:example:tx}Id
                  result: element simple values (nil and complex flagged), document order
                  pushdown: subtrees that no step, predicate value or result can use are skipped by the parser with full well-formedness checking
                  validation: well-formedness of the whole document, always (to END_DOCUMENT)
                  materialization: deferred results only (≤ 1048576 results, ≤ 67108864 bytes); never the whole record or document
                  index: not required (also runs on XmlIndex)
                  limits: values/predicate 64, decimal digits 1000, results unbounded
                  types: lenient (mismatch = not satisfied, counted)
                """;
        assertEquals(golden, p.explain());
        assertEquals(p.explain(), Query.compile("/t:Transactions/t:Transaction[@currency = 'USD' and t:Amount > 100]/t:Id",
                Namespaces.of("t", "urn:example:tx")).explain());
    }

    @Test
    void runtimeLimits() {
        StringBuilder many = new StringBuilder("<r><a>");
        for (int i = 0; i < 70; i++) {
            many.append("<b>x</b>");
        }
        String xml = many.append("<c>1</c></a></r>").toString();
        assertEquals(XmlErrorCode.QUERY_LIMIT, assertThrows(XmlException.class, () -> stream(Query.compile("/r/a[b = 'y']/c", NONE), xml))
                .code());
        QueryOptions small = QueryOptions.defaults().withLimits(QueryLimits.defaults().withMaxDeferred(2, 1 << 20));
        assertEquals(XmlErrorCode.QUERY_LIMIT, assertThrows(XmlException.class,
                () -> stream(Query.compile("/r/a[c = 1]/b", NONE, small), xml)).code());
        QueryOptions results = QueryOptions.defaults().withLimits(QueryLimits.defaults().withMaxResults(5));
        assertEquals(XmlErrorCode.QUERY_LIMIT, assertThrows(XmlException.class,
                () -> stream(Query.compile("/r/a/b", NONE, results), xml)).code());
    }

    @Test
    void workingMemoryIsBudgeted() {
        XmlEngine tiny = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(96 * 1024).build()).build();
        StringBuilder b = new StringBuilder("<r><a>");
        for (int i = 0; i < 20_000; i++) {
            b.append("<b>value-").append(i).append("</b>");
        }
        byte[] x = b.append("<c>1</c></a></r>").toString().getBytes(StandardCharsets.UTF_8);
        QueryPlan p = Query.compile("/r/a[c = 1]/b", NONE, QueryOptions.defaults().withLimits(QueryLimits.defaults()
                .withMaxDeferred(1 << 20, 1L << 30)));
        XmlException e = assertThrows(XmlException.class, () -> p.stream(tiny, XmlSource.bytes(x), Bindings.none(), v -> { }));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, e.code());
        long[] n = {0};
        QueryReport r = p.stream(E, XmlSource.bytes(x), Bindings.none(), v -> n[0]++);
        assertEquals(20_000, n[0]);
        assertTrue(r.managedHighWater() > 0 && r.deferredHighWater() == 20_000, r.toString());
    }

    @Test
    void malformedInputFailsAfterResults() {
        QueryPlan p = Query.compile("/r/a/@k", NONE);
        List<String> seen = new ArrayList<>();
        for (String bad : new String[] {"<r><a k='1'/><a k='2'/></r>trailing", "<r><a k='1'/><a k='2'/><b>", "<r><a k='1'/><x></y></r>"}) {
            seen.clear();
            XmlException e = assertThrows(XmlException.class,
                    () -> p.stream(E, XmlSource.bytes(bad.getBytes(StandardCharsets.UTF_8)), Bindings.none(), v -> seen.add(v.asString())));
            assertTrue(e.code().category() == io.github.xmlith.XmlErrorCategory.MALFORMED_XML, bad + " " + e.code());
        }
        // a skipped subtree is still fully checked
        assertThrows(XmlException.class, () -> stream(Query.compile("/r/a/@k", NONE), "<r><z><q></z></r>"));
    }


    static final String[][] C03 = {
        {"//t:Transaction[@currency = 'EUR']/t:Id", "//t:Transaction[@currency = 'EUR']/t:Id"},
        {"/t:Transactions/t:Transaction[t:Amount > 900]/t:Reference", "/t:Transactions/t:Transaction[t:Amount > 900]/t:Reference"},
        {"//t:Merchant[t:Country = 'DE' and t:Category > 5000]/t:City", "//t:Merchant[t:Country = 'DE' and t:Category > 5000]/t:City"},
        {"//t:Tags/t:Tag", "//t:Tags/t:Tag"},
    };

    @Test
    void p6QueriesAgreeWithJdkXPathOnC03() throws Exception {
        Path f = Path.of("../testdata/generated/m0-v1/C03-1M.xml");
        Assumptions.assumeTrue(Files.isRegularFile(f), "corpus not generated (tools/generate-fixtures.sh)");
        byte[] x = Files.readAllBytes(f);
        Namespaces ns = Namespaces.of("t", "urn:example:tx");
        var dbf = DocumentBuilderFactory.newDefaultInstance();
        dbf.setNamespaceAware(true);
        var doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(x));
        var xp = XPathFactory.newDefaultInstance().newXPath();
        xp.setNamespaceContext(new NamespaceContext() {
            public String getNamespaceURI(String p) {
                return p.equals("t") ? "urn:example:tx" : null;
            }

            public String getPrefix(String u) {
                return null;
            }

            public java.util.Iterator<String> getPrefixes(String u) {
                return null;
            }
        });
        try (XmlIndex ix = XmlIndex.build(E, IndexSource.copyOf(x))) {
            for (String[] q : C03) {
                NodeList nl = (NodeList) xp.evaluate(q[1], doc, XPathConstants.NODESET);
                List<String> want = new ArrayList<>();
                for (int i = 0; i < nl.getLength(); i++) {
                    want.add(nl.item(i).getTextContent());
                }
                QueryPlan p = Query.compile(q[0], ns);
                List<String> got = new ArrayList<>();
                p.run(ix, Bindings.none(), v -> got.add(v.asString()));
                List<String> st = new ArrayList<>();
                p.stream(E, XmlSource.bytes(x), Bindings.none(), v -> st.add(v.asString()));
                assertEquals(want, got, q[0]);
                assertEquals(want, st, q[0]);
                assertTrue(!want.isEmpty(), q[0]);
            }
        }
    }
}
