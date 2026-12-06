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

/**
 * Compile and run-time bounds of PathExpr v2 queries (Defaults).
 *
 * @param maxExpressionBytes UTF-8 length of the expression text
 * @param maxSteps element steps of one path (main path or value path)
 * @param maxAstDepth nesting depth of the expression tree
 * @param maxAstNodes nodes of the compiled expression program (all predicates)
 * @param maxLiteralBytes UTF-8 length of one string literal
 * @param maxDecimalDigits precision of decimal literals and intermediate arithmetic results
 * @param maxPredicateValues captured occurrences per value path per predicated element
 * @param maxDeferredResults results held while predicates are unresolved
 * @param maxDeferredBytes value bytes held while predicates are unresolved
 * @param maxResults results per run (0 = unbounded)
 */
public record QueryLimits(int maxExpressionBytes, int maxSteps, int maxAstDepth, int maxAstNodes, int maxLiteralBytes,
        int maxDecimalDigits, int maxPredicateValues, int maxDeferredResults, long maxDeferredBytes, long maxResults) {

    public QueryLimits {
        if (maxExpressionBytes < 1 || maxSteps < 1 || maxAstDepth < 1 || maxAstNodes < 1 || maxLiteralBytes < 0
                || maxDecimalDigits < 1 || maxPredicateValues < 1 || maxDeferredResults < 1 || maxDeferredBytes < 1
                || maxResults < 0) {
            throw new IllegalArgumentException("query limits must be positive");
        }
    }

    public static QueryLimits defaults() {
        return new QueryLimits(64 * 1024, 128, 128, 4096, 64 * 1024, 1000, 64, 1 << 20, 64L << 20, 0);
    }

    public QueryLimits withMaxPredicateValues(int v) {
        return new QueryLimits(maxExpressionBytes, maxSteps, maxAstDepth, maxAstNodes, maxLiteralBytes, maxDecimalDigits, v,
                maxDeferredResults, maxDeferredBytes, maxResults);
    }

    public QueryLimits withMaxDeferred(int results, long bytes) {
        return new QueryLimits(maxExpressionBytes, maxSteps, maxAstDepth, maxAstNodes, maxLiteralBytes, maxDecimalDigits,
                maxPredicateValues, results, bytes, maxResults);
    }

    public QueryLimits withMaxResults(long v) {
        return new QueryLimits(maxExpressionBytes, maxSteps, maxAstDepth, maxAstNodes, maxLiteralBytes, maxDecimalDigits,
                maxPredicateValues, maxDeferredResults, maxDeferredBytes, v);
    }

    public QueryLimits withCompile(int expressionBytes, int steps, int astDepth, int astNodes) {
        return new QueryLimits(expressionBytes, steps, astDepth, astNodes, maxLiteralBytes, maxDecimalDigits, maxPredicateValues,
                maxDeferredResults, maxDeferredBytes, maxResults);
    }
}
