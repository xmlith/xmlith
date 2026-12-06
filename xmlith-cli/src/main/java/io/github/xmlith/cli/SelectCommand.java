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

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.IndexOptions;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryLimits;
import io.github.xmlith.query.QueryOptions;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.QueryReport;
import io.github.xmlith.query.QuerySink;
import io.github.xmlith.query.QueryValue;
import io.github.xmlith.query.Strategy;
import io.github.xmlith.query.XmlIndex;

/**
 * {@code xmlith select}: a PathExpr v2 query, streamed or run on a structural index as the planner decides, with values
 * or NDJSON output published STAGED by default.
 */
final class SelectCommand implements Command {
    @Override
    public String name() {
        return "select";
    }

    @Override
    public String summary() {
        return "run a PathExpr v2 query (streaming or indexed, per the planner); values or NDJSON";
    }

    @Override
    public String help() {
        return """
                Usage: xmlith select --query EXPR --input FILE|- [--to values|ndjson] [options]

                Runs a PathExpr v2 query (Xmlith's native path language; not XPath: see docs/query/pathexpr-v2.md).
                The planner chooses the strategy: STREAMABLE and RECORD_BUFFERED plans stream in one pass;
                INDEX_REQUIRED plans build a bounded structural index (uncompressed input only). The whole input is
                checked for well-formedness; results are published only if it is (STAGED, default).

                Options:
                  -q, --query EXPR           the query (required), e.g. '/orders/order[amount > 100]/@id'
                  --to values|ndjson         values: one value per line (UTF-8, LF); ndjson: one JSON object per result
                                             with ordinal, kind, value, nil and complex (default values)
                  --strategy auto|stream|index
                                             auto (default): stream unless the plan is INDEX_REQUIRED
                  --ns PREFIX=URI            namespace binding (repeatable)
                  --var NAME[:TYPE]=VALUE    typed variable $NAME (TYPE string|decimal|boolean; default string)
                  --strict-types             type mismatches are errors (default: not satisfied, counted)
                  --outermost                under //, report only outermost element matches
                  --max-results N            fail (exit 4) beyond N results (default unbounded)
                  --max-index-memory SIZE    index memory bound (default 1G)
                %s%s%s
                Examples:
                  xmlith select -q '/orders/order/@id' -i orders.xml
                  xmlith select -q '/orders/order[amount > $min]/@id' --var min:decimal=100 -i orders.xml --to ndjson
                  xmlith select -q '//order[status = "open"]//sku' -i orders.xml -o skus.txt
                """.formatted(HelpText.INPUT, HelpText.OUTPUT, HelpText.LIMITS);
    }

    @Override
    public void options(Args.Spec s) {
        Io.inputOptions(s);
        Io.outputOptions(s);
        Io.limitOptions(s);
        Records.namespaceOptions(s);
        Records.variableOptions(s);
        s.value("--query", "-q").value("--to").value("--strategy").flag("--strict-types").flag("--outermost").value("--max-results")
                .value("--max-index-memory");
    }

    /** Compiles the query from options (shared with {@code explain}). */
    static QueryPlan compile(Args.Parsed p, Records.Vars vars) throws CliException {
        String q = p.require("--query", "the PathExpr v2 query");
        Namespaces ns = Records.namespaces(p);
        QueryLimits ql = QueryLimits.defaults();
        try {
            if (p.has("--max-results")) {
                ql = ql.withMaxResults(Args.number("--max-results", p.get("--max-results"), Long.MAX_VALUE));
            }
            QueryOptions qo = QueryOptions.defaults().withLimits(ql).withVariables(vars.declared());
            if (p.has("--strict-types")) {
                qo = qo.strictTypes();
            }
            if (p.has("--outermost")) {
                qo = qo.outermostOnly();
            }
            return Query.compile(q, ns, qo);
        } catch (IllegalArgumentException e) {
            throw CliException.usage(e.getMessage());
        } catch (XmlException e) {
            throw CliException.of(e);
        }
    }

    @Override
    public int run(Args.Parsed p, Context ctx) throws CliException {
        Records.Vars vars = Records.variables(p);
        QueryPlan plan = compile(p, vars);
        String to = Args.choice("--to", p.get("--to", "values"), "values", "ndjson");
        String strategy = Args.choice("--strategy", p.get("--strategy", "auto"), "auto", "stream", "index");
        boolean indexed = strategy.equals("index") || (strategy.equals("auto") && plan.strategy() == Strategy.INDEX_REQUIRED);
        if (strategy.equals("stream") && plan.strategy() == Strategy.INDEX_REQUIRED) {
            throw CliException.of(new XmlException(XmlErrorCode.QUERY_REQUIRES_INDEX, "the plan is INDEX_REQUIRED ("
                    + plan.reasons().get(0) + "); use --strategy auto or index", XmlLocation.UNKNOWN));
        }
        IndexOptions io = IndexOptions.defaults();
        if (p.has("--max-index-memory")) {
            try {
                io = io.withMaxMemoryBytes(Args.size("--max-index-memory", p.get("--max-index-memory")));
            } catch (IllegalArgumentException e) {
                throw CliException.usage("--max-index-memory: " + e.getMessage());
            }
        }
        XmlLimits limits = Io.limits(p);
        Io.Output out = Io.output(p);
        Io.Input in = Io.input(p, ctx.stdin);
        ctx.source = in.name;
        if (indexed && in.gzip) {
            throw CliException.usage("an indexed query (" + (strategy.equals("index") ? "--strategy index" : "INDEX_REQUIRED plan")
                    + ") needs uncompressed input; decompress first or use a streamable query");
        }
        XmlEngine engine = XmlEngine.builder().limits(limits).build();
        Publisher pub = Publisher.open(out, in, limits.maxOutputBytes(), ctx.stdout);
        try {
            OutputStream os = pub.stream();
            boolean ndjson = to.equals("ndjson");
            QuerySink sink = v -> {
                ctx.cancel.check();
                write(os, ndjson ? ndjson(v) : v.asString() + "\n");
            };
            QueryReport r;
            if (indexed) {
                IndexSource src = in.isStdin() ? IndexSource.copyOf(in.readAll(ctx.cancel, Math.min(limits.maxInputBytes(), io.maxSourceBytes())))
                        : IndexSource.file(in.path);
                try (XmlIndex index = XmlIndex.build(engine, src, io.withMaxSourceBytes(Math.min(io.maxSourceBytes(), limits.maxInputBytes())))) {
                    ctx.cancel.check();
                    r = plan.run(index, vars.values(), sink);
                }
            } else {
                r = plan.stream(engine, in.streamingSource(ctx.cancel), vars.values(), sink);
            }
            long bytes = pub.commit();
            ctx.diag.result("COMMITTED", ExitCodes.OK, new Json().put("source", in.name).put("output", out.name())
                    .put("strategy", r.strategy().name()).put("indexed", indexed).put("results", r.results())
                    .put("typeMismatches", r.typeMismatches()).put("bytesWritten", bytes),
                    in.name + ": " + r.results() + " result(s), " + r.strategy() + (indexed ? " on an index" : " streaming")
                            + (r.typeMismatches() > 0 ? ", " + r.typeMismatches() + " type mismatch(es)" : ""), false);
            return ExitCodes.OK;
        } catch (XmlException e) {
            pub.discard(e);
            throw CliException.of(e);
        } catch (CliException e) {
            pub.discard(null);
            throw e;
        } catch (RuntimeException | Error e) {
            pub.discard(null);
            throw e;
        }
    }

    private static void write(OutputStream os, String s) {
        try {
            os.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot write output: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    private static String ndjson(QueryValue v) {
        return new Json().put("ordinal", v.ordinal()).put("kind", v.kind().name()).put("value", v.asString()).put("nil", v.isNil())
                .put("complex", v.isComplex()) + "\n";
    }
}
