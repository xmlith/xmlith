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

import java.math.RoundingMode;
import java.nio.file.Files;
import java.util.Locale;

import io.github.xmlith.XmlLimits;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.OffsetPolicy;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.TransformPlan;

/**
 * {@code xmlith convert}: record format conversion. XML records to NDJSON, JSON or CSV through the native record
 * transform; typed Arrow IPC / Parquet files through the optional adapters, discovered on the classpath
 * ({@link TypedAdapters}); exit 6 when an adapter is not installed.
 */
final class ConvertCommand implements Command {
    @Override
    public String name() {
        return "convert";
    }

    @Override
    public String summary() {
        return "convert XML records to NDJSON/JSON/CSV, or typed Arrow/Parquet (optional adapters)";
    }

    @Override
    public String help() {
        return """
                Usage: xmlith convert --input FILE|- --record PATH --field NAME[:TYPE]=PATH ... [--to FORMAT] [options]

                Converts the selected records. FORMAT: ndjson, json, csv (always available), arrow or parquet (typed
                outputs; need the optional adapter modules on the classpath, otherwise exit 6). Without --to the
                format follows the --output extension (.ndjson/.jsonl, .json, .csv, .arrow, .parquet), else ndjson.
                Typed outputs are written to a file only, STAGED and no-clobber (the adapters never replace a file:
                --overwrite is refused for them).

                Typed mapping (arrow, parquet; columns are the record's fields):
                  --decimal COL=P,S          DECIMAL column as fixed-point decimal(P,S) (required for each decimal
                                             column unless --text COL)
                  --integer COL=P            BIG_INTEGER column as decimal(P,0)
                  --text COL                 DECIMAL/BIG_INTEGER column as text
                  --rounding MODE            rounding of --decimal rescaling (default: inexact rescaling is rejected)
                  --timestamp-unit millis|micros|nanos   (default micros)
                  --allow-temporal-truncation
                  --offsets instant-only|instant-with-offset
                                             required for offset-date-time columns
                  --presence COL|all         add a presence column (lossless MISSING vs NIL)
                  --collapse-nil COL|all     treat MISSING and NIL alike (lossy, explicit)
                  --reject-non-finite COL|all
                %s%s%s%s
                Examples:
                  xmlith convert -i orders.xml --record /orders/order --required id:long=@id \\
                      --field amount:decimal=amount -o orders.csv
                  xmlith convert -i orders.xml --record /orders/order --required id:long=@id \\
                      --field amount:decimal=amount --decimal amount=18,2 -o orders.arrow
                """.formatted(HelpText.RECORDS + HelpText.PIPELINE, HelpText.CSV, HelpText.INPUT + HelpText.OUTPUT, HelpText.LIMITS);
    }

    @Override
    public void options(Args.Spec s) {
        Io.inputOptions(s);
        Io.outputOptions(s);
        Io.limitOptions(s);
        Records.namespaceOptions(s);
        Records.variableOptions(s);
        Records.recordOptions(s);
        Records.csvOptions(s);
        PipelineRun.pipelineOptions(s);
        s.value("--to").repeated("--decimal").repeated("--integer").repeated("--text").value("--rounding").value("--timestamp-unit")
                .flag("--allow-temporal-truncation").value("--offsets").repeated("--presence").repeated("--collapse-nil")
                .repeated("--reject-non-finite");
    }

    private static final String[] TYPED_OPTIONS = {"--decimal", "--integer", "--text", "--rounding", "--timestamp-unit",
            "--allow-temporal-truncation", "--offsets", "--presence", "--collapse-nil", "--reject-non-finite"};

    @Override
    public int run(Args.Parsed p, Context ctx) throws CliException {
        Io.Output out = Io.output(p);
        String to = format(p, out, ctx);
        boolean typed = ctx.adapters.isTyped(to);
        if (!to.equals("csv")) {
            p.refuse("without --to csv", "--csv-delimiter", "--csv-no-header", "--csv-lf", "--csv-neutralize-formulas");
        }
        Namespaces ns = Records.namespaces(p);
        Records.Vars vars = Records.variables(p);
        RecordTransform t = Records.transform(p, ns, vars);
        XmlLimits limits = Io.limits(p);
        if (!typed) {
            p.refuse("with --to " + to + " (typed mapping options apply to arrow and parquet)", TYPED_OPTIONS);
            TransformPlan plan = Records.compile(t, to, p);
            PipelineOptions o = PipelineRun.options(p, out, limits, vars, ctx);
            Io.Input in = Io.input(p, ctx.stdin);
            ctx.source = in.name;
            return PipelineRun.run(name(), plan, in, out, limits, o, ctx);
        }
        if (out.isStdout()) {
            throw CliException.usage("--to " + to + " writes a file: give --output FILE");
        }
        if (out.provisional()) {
            throw CliException.usage("--provisional is not available for --to " + to + " (STAGED file publication only)");
        }
        if (p.has("--workers")) {
            throw CliException.usage("--workers is not available for typed outputs (sequential sink)");
        }
        if (out.overwrite() && Files.exists(out.path())) {
            throw CliException.usage("--overwrite is not supported for --to " + to + ": the adapter publishes without replacement "
                    + "(no-clobber); remove " + out.name() + " first");
        }
        TransformPlan plan = Records.compile(t, "sink", p);
        BatchSchema schema = mapping(plan, p);
        TypedOptions topts = t.errorPolicy() == OnError.REJECT_RECORD ? TypedOptions.defaults().rejectingRecords() : TypedOptions.defaults();
        PipelineOptions o = PipelineRun.options(p, out, limits, vars, ctx);
        Io.Input in = Io.input(p, ctx.stdin);
        ctx.source = in.name;
        Io.refuseExisting(out, in, false);
        TypedBatchSink sink = ctx.adapters.openFile(to, out.path());
        return PipelineRun.runTyped(name(), plan, schema, sink, topts, in, out, limits, o, ctx);
    }

    private static String format(Args.Parsed p, Io.Output out, Context ctx) throws CliException {
        if (p.has("--to")) {
            return Args.choice("--to", p.get("--to"), "ndjson", "json", "csv", "arrow", "parquet");
        }
        if (out.isStdout()) {
            return "ndjson";
        }
        String n = out.path().getFileName() == null ? "" : out.path().getFileName().toString().toLowerCase(Locale.ROOT);
        TypedAdapters.Adapter a = ctx.adapters.byExtension(n);
        if (a != null) {
            return a.format();
        }
        if (n.endsWith(".csv")) {
            return "csv";
        }
        if (n.endsWith(".json")) {
            return "json";
        }
        return "ndjson";
    }

    private static BatchSchema mapping(TransformPlan plan, Args.Parsed p) throws CliException {
        try {
            TypedMapping m = TypedMapping.of(plan);
            RoundingMode rounding = null;
            if (p.has("--rounding")) {
                try {
                    rounding = RoundingMode.valueOf(p.get("--rounding").toUpperCase(Locale.ROOT).replace('-', '_'));
                } catch (IllegalArgumentException e) {
                    throw CliException.usage("--rounding: one of half-up, half-even, half-down, up, down, ceiling, floor");
                }
            }
            for (String v : p.all("--decimal")) {
                Records.Named n = Records.named("--decimal", v, false);
                String[] ps = n.value().split(",", -1);
                if (ps.length != 2) {
                    throw CliException.usage("--decimal: expected COL=PRECISION,SCALE");
                }
                m.decimal(n.name(), Args.intValue("--decimal", ps[0]), Args.intValue("--decimal", ps[1]), rounding);
            }
            for (String v : p.all("--integer")) {
                Records.Named n = Records.named("--integer", v, false);
                m.integer(n.name(), Args.intValue("--integer", n.value()));
            }
            for (String c : p.all("--text")) {
                m.text(c);
            }
            if (p.has("--timestamp-unit")) {
                String u = Args.choice("--timestamp-unit", p.get("--timestamp-unit"), "millis", "micros", "nanos");
                m.timestamps(TimestampUnit.valueOf(u.toUpperCase(Locale.ROOT)));
            }
            if (p.has("--allow-temporal-truncation")) {
                m.allowTemporalTruncation();
            }
            if (p.has("--offsets")) {
                String o = Args.choice("--offsets", p.get("--offsets"), "instant-only", "instant-with-offset");
                m.offsets(o.equals("instant-only") ? OffsetPolicy.INSTANT_ONLY : OffsetPolicy.INSTANT_WITH_OFFSET);
            }
            for (String c : p.all("--presence")) {
                if (c.equals("all")) {
                    m.presenceColumns();
                } else {
                    m.presenceColumn(c);
                }
            }
            for (String c : p.all("--collapse-nil")) {
                if (c.equals("all")) {
                    m.collapseMissingAndNil();
                } else {
                    m.collapseMissingAndNil(c);
                }
            }
            for (String c : p.all("--reject-non-finite")) {
                if (c.equals("all")) {
                    m.rejectNonFinite();
                } else {
                    m.rejectNonFinite(c);
                }
            }
            return m.build();
        } catch (IllegalArgumentException e) {
            throw CliException.usage("typed mapping: " + e.getMessage() + " (options: --decimal COL=P,S, --integer COL=P, --text COL, "
                    + "--offsets instant-only|instant-with-offset, --presence COL|all, --collapse-nil COL|all)");
        }
    }
}
