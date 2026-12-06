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
package io.github.xmlith.cli;

import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.TransformPlan;

/** {@code xmlith explain}: the library's deterministic plan explanation of a query or a record transform. */
final class ExplainCommand implements Command {
    @Override
    public String name() {
        return "explain";
    }

    @Override
    public String summary() {
        return "print the plan of a query or a record transform (no input is read)";
    }

    @Override
    public String help() {
        return """
                Usage: xmlith explain --query EXPR [--ns PREFIX=URI ...] [--var NAME[:TYPE]=VALUE ...] [--to text|json]
                       xmlith explain --record PATH --field NAME[:TYPE]=PATH ... [--output-format FORMAT] [--to text|json]

                Compiles the query (as 'select' would) or the record transform (as 'transform' would) and prints the
                library's plan explanation: strategy and the rules that chose it, steps, predicates, pushdown,
                validation, materialization and limits. No input is read.

                Options:
                  -q, --query EXPR           explain a PathExpr v2 query
                  --strict-types, --outermost, --max-results N   (query options, as for select)
                  --record PATH ...          explain a record transform (record options as for transform)
                  --output-format ndjson|json|csv|xml
                                             output format of the explained transform (default ndjson)
                  --to text|json             text: the explanation as printed by the library (default);
                                             json: {kind, strategy, reasons, cacheKey, explain}
                %s%s
                Examples:
                  xmlith explain -q '/orders/order[amount > 100]/@id'
                  xmlith explain --record /orders/order --required id:long=@id --field amount:decimal=amount --to json
                """.formatted(HelpText.RECORDS, HelpText.CSV_XML);
    }

    @Override
    public void options(Args.Spec s) {
        Records.namespaceOptions(s);
        Records.variableOptions(s);
        Records.recordOptions(s);
        Records.csvOptions(s);
        Records.xmlOptions(s);
        s.value("--query", "-q").flag("--strict-types").flag("--outermost").value("--max-results").value("--output-format").value("--to");
    }

    @Override
    public int run(Args.Parsed p, Context ctx) throws CliException {
        String to = Args.choice("--to", p.get("--to", "text"), "text", "json");
        boolean query = p.has("--query");
        if (query == p.has("--record")) {
            throw CliException.usage("give either --query (a query) or --record (a record transform)");
        }
        Records.Vars vars = Records.variables(p);
        String kind;
        String strategy;
        java.util.List<String> reasons;
        String cacheKey;
        String explain;
        if (query) {
            p.refuse("with --query", "--field", "--required", "--derive", "--constant", "--filter", "--on-error", "--output-format",
                    "--csv-delimiter", "--csv-no-header", "--csv-lf", "--csv-neutralize-formulas", "--xml-root", "--xml-record");
            QueryPlan plan = SelectCommand.compile(p, vars);
            kind = "query";
            strategy = plan.strategy().name();
            reasons = plan.reasons();
            cacheKey = plan.cacheKey();
            explain = plan.explain();
        } else {
            p.refuse("with --record", "--strict-types", "--outermost", "--max-results");
            String format = Args.choice("--output-format", p.get("--output-format", "ndjson"), "ndjson", "json", "csv", "xml");
            RecordTransform t = Records.transform(p, Records.namespaces(p), vars);
            TransformPlan plan = Records.compile(t, format, p);
            kind = "transform";
            strategy = plan.strategy().name();
            reasons = java.util.List.of();
            cacheKey = plan.cacheKey();
            explain = plan.explain();
        }
        if (to.equals("json")) {
            ctx.print(new Json().put("kind", kind).put("strategy", strategy).raw("reasons", Json.stringArray(reasons)).put("cacheKey", cacheKey)
                    .put("explain", explain) + "\n");
        } else {
            ctx.print(explain.endsWith("\n") ? explain : explain + "\n");
        }
        ctx.diag.result("OK", ExitCodes.OK, new Json().put("kind", kind).put("strategy", strategy), kind + " plan: " + strategy, false);
        return ExitCodes.OK;
    }
}
