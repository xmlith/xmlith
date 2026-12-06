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
package io.github.xmlith.examples.docs;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryOptions;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.QueryReport;
import io.github.xmlith.query.QueryValue;
import io.github.xmlith.query.Strategy;
import io.github.xmlith.query.Variables;
import io.github.xmlith.query.XmlIndex;

/** Documentation example: queries and structural indexing (docs/guides/queries.md). */
public final class QueriesExample {

    // tag::input[]
    static final byte[] XML = """
            <lib:library xmlns:lib="urn:example:library" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <lib:shelf floor="1">
                <lib:book lang="en"><lib:title>XML in practice</lib:title><lib:price>39.90</lib:price></lib:book>
                <lib:book lang="de"><lib:title>XML im Alltag</lib:title><lib:price>24.00</lib:price></lib:book>
              </lib:shelf>
              <lib:shelf floor="2">
                <lib:book lang="en"><lib:title>Streaming data</lib:title><lib:price>18.50</lib:price></lib:book>
                <lib:book lang="en"><lib:title>Unpriced</lib:title><lib:price xsi:nil="true"/></lib:book>
              </lib:shelf>
            </lib:library>
            """.getBytes(StandardCharsets.UTF_8);
    // end::input[]

    public static void main(String[] args) throws Exception {
        // tag::stream[]
        XmlEngine engine = XmlEngine.secure();
        Namespaces ns = Namespaces.of("l", "urn:example:library");

        QueryPlan english = Query.compile("/l:library/l:shelf/l:book[@lang = 'en']/l:title", ns);
        List<String> titles = new ArrayList<>();
        QueryReport report = english.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> titles.add(v.asString()));

        Strategy strategy = english.strategy();                       // STREAMABLE
        long results = report.results();                              // 3
        // end::stream[]
        check(List.of("XML in practice", "Streaming data", "Unpriced"), titles);
        check(Strategy.STREAMABLE, strategy);
        check(3L, results);

        // tag::predicates[]
        QueryPlan cheap = Query.compile("/l:library/l:shelf/l:book[l:price < 30.00 and startsWith(l:title, 'XML')]/l:title", ns);
        List<String> cheapTitles = new ArrayList<>();
        cheap.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> cheapTitles.add(v.asString()));

        Strategy buffered = cheap.strategy();                         // RECORD_BUFFERED: titles wait for the price
        String explain = cheap.explain();                             // human-readable plan, rules and limits
        // end::predicates[]
        check(List.of("XML im Alltag"), cheapTitles);
        check(Strategy.RECORD_BUFFERED, buffered);
        check(true, explain.contains("strategy: RECORD_BUFFERED"));

        // tag::variables[]
        QueryPlan underBudget = Query.compile("/l:library/l:shelf/l:book[l:price <= $max]/@lang", ns,
                QueryOptions.defaults().withVariables(Variables.none().decimal("max")));
        List<String> langs = new ArrayList<>();
        underBudget.stream(engine, XmlSource.bytes(XML), Bindings.none().with("max", new BigDecimal("25.00")),
                v -> langs.add(v.asString()));
        // end::variables[]
        check(List.of("de", "en"), langs);

        // tag::values[]
        QueryPlan prices = Query.compile("//l:book/l:price", ns);
        List<String> seen = new ArrayList<>();
        prices.stream(engine, XmlSource.bytes(XML), Bindings.none(), (QueryValue v) ->
                seen.add(v.isNil() ? "nil" : v.asString()));          // QueryValue is borrowed: copy what you keep
        // end::values[]
        check(List.of("39.90", "24.00", "18.50", "nil"), seen);

        // tag::index[]
        QueryPlan floorOne = Query.compile("/l:library/l:shelf[@floor = '1']//l:title", ns);
        Strategy needsIndex = floorOne.strategy();                    // INDEX_REQUIRED

        List<String> fromIndex = new ArrayList<>();
        List<String> again = new ArrayList<>();
        try (XmlIndex index = XmlIndex.build(engine, IndexSource.copyOf(XML))) {
            floorOne.run(index, Bindings.none(), v -> fromIndex.add(v.asString()));
            english.run(index, Bindings.none(), v -> again.add(v.asString()));   // any plan runs on an index, as often as needed
        }
        // end::index[]
        check(Strategy.INDEX_REQUIRED, needsIndex);
        check(List.of("XML in practice", "XML im Alltag"), fromIndex);
        check(titles, again);

        // tag::requires-index[]
        XmlErrorCode streamed;
        try {
            floorOne.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> { });
            streamed = null;
        } catch (XmlException e) {
            streamed = e.code();                                      // QUERY_REQUIRES_INDEX, before any input is read
        }
        // end::requires-index[]
        check(XmlErrorCode.QUERY_REQUIRES_INDEX, streamed);

        // tag::navigate[]
        List<String> described = new ArrayList<>();
        long memory;
        try (XmlIndex index = XmlIndex.build(engine, IndexSource.copyOf(XML))) {
            english.run(index, Bindings.none(), v -> {
                int title = index.node(v);                            // index node of an element result
                int book = index.parent(title);
                described.add(index.attribute(book, "", "lang") + ":" + index.value(title));
            });
            memory = index.memory().total();                          // bytes reserved by this index
        }
        // end::navigate[]
        check(true, memory > 0);
        check(List.of("en:XML in practice", "en:Streaming data", "en:Unpriced"), described);

        // tag::refused[]
        XmlErrorCode positional = compileFailure("/l:library/l:shelf/l:book[1]", ns);        // QUERY_UNSUPPORTED
        XmlErrorCode parentAxis = compileFailure("/l:library/l:shelf/l:book/..", ns);       // QUERY_UNSUPPORTED
        XmlErrorCode barePath = compileFailure("/l:library/l:shelf/l:book[l:price]", ns);   // QUERY_INVALID: use exists(l:price)
        // end::refused[]
        check(XmlErrorCode.QUERY_UNSUPPORTED, positional);
        check(XmlErrorCode.QUERY_UNSUPPORTED, parentAxis);
        check(XmlErrorCode.QUERY_INVALID, barePath);
    }

    // tag::compile-failure[]
    static XmlErrorCode compileFailure(String path, Namespaces ns) {
        try {
            Query.compile(path, ns);
            return null;
        } catch (XmlException e) {
            return e.code();
        }
    }
    // end::compile-failure[]

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
