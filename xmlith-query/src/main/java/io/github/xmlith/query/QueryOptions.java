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

import java.util.Objects;

/**
 * Compile options of a query (immutable).
 *
 * @param limits compile and run-time limits
 * @param variables declared typed variables
 * @param strict type mismatches are errors ({@code QUERY_TYPE_ERROR}) instead of non-satisfying values
 * @param outermost element results under {@code //} report only outermost matches, making nested matches impossible
 *        (changes results only when matches nest)
 */
public record QueryOptions(QueryLimits limits, Variables variables, boolean strict, boolean outermost) {
    public QueryOptions {
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(variables, "variables");
    }

    public static QueryOptions defaults() {
        return new QueryOptions(QueryLimits.defaults(), Variables.none(), false, false);
    }

    public QueryOptions withLimits(QueryLimits l) {
        return new QueryOptions(l, variables, strict, outermost);
    }

    public QueryOptions withVariables(Variables v) {
        return new QueryOptions(limits, v, strict, outermost);
    }

    public QueryOptions strictTypes() {
        return new QueryOptions(limits, variables, true, outermost);
    }

    public QueryOptions outermostOnly() {
        return new QueryOptions(limits, variables, strict, true);
    }
}
