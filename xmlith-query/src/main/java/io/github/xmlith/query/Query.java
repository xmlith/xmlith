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

import io.github.xmlith.project.Namespaces;

/**
 * Entry point of the native PathExpr v2 query language - a named DSL, not XPath. Grammar, semantics and the
 * support matrix: {@code docs/guides/queries.md}.
 *
 * <pre>{@code
 * QueryPlan q = Query.compile("/t:Transactions/t:Transaction[@currency = 'USD' and t:Amount > 100]/t:Id",
 *         Namespaces.of("t", "urn:example:tx"));
 * q.stream(engine, XmlSource.path(file), Bindings.none(), v -> System.out.println(v.asString()));
 * }</pre>
 */
public final class Query {
    private Query() {
    }

    public static QueryPlan compile(String path, Namespaces ns) {
        return QueryPlan.compile(path, ns, QueryOptions.defaults());
    }

    public static QueryPlan compile(String path, Namespaces ns, QueryOptions options) {
        return QueryPlan.compile(path, ns, options);
    }
}
