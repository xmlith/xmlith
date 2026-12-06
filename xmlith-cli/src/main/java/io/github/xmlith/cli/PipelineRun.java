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

import java.nio.file.Path;

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;

/**
 * Runs a compiled record transform through {@link Pipeline} (STAGED by default; PROVISIONAL with {@code --provisional})
 * and turns the report into diagnostics and an exit code. The pipeline reports data, validation and I/O failures in
 * the report (it does not throw them): FAILED and COMMIT_UNKNOWN are never exit 0.
 */
final class PipelineRun {
    private PipelineRun() {
    }

    static void pipelineOptions(Args.Spec s) {
        Schemas.schemaOptions(s);
        s.value("--validation").value("--workers");
    }

    /** Options shared by the serialized and the typed runs. */
    static PipelineOptions options(Args.Parsed p, Io.Output out, XmlLimits limits, Records.Vars vars, Context ctx) throws CliException {
        PipelineOptions o = out.provisional() ? PipelineOptions.provisional() : PipelineOptions.staged();
        try {
            o = o.withMaxStagedBytes(out.maxStagedBytes()).withMaxOutputBytes(limits.maxOutputBytes()).withBindings(vars.values())
                    .withControl(ctx.cancel.control());
            if (out.stagingDir() != null) {
                o = o.withStagingDirectory(out.stagingDir());
            }
            if (p.has("--workers")) {
                int w = Args.intValue("--workers", p.get("--workers"));
                if (w < 1 || w > 1024) {
                    throw CliException.usage("--workers: 1..1024");
                }
                o = o.parallel(ParallelOptions.workers(w));
            }
        } catch (IllegalArgumentException e) {
            throw CliException.usage(e.getMessage());
        }
        Path xsd = Schemas.schemaPath(p);
        if (xsd == null) {
            p.refuse("without --schema", "--validation", "--max-errors", "--schema-root");
            return o;
        }
        String policy = Args.choice("--validation", p.get("--validation", "fail-fast"), "fail-fast", "collect", "quarantine");
        int maxErrors = Schemas.maxErrors(p);
        ValidationOptions v = switch (policy) {
            case "collect" -> ValidationOptions.collect(maxErrors);
            case "quarantine" -> ValidationOptions.quarantine(maxErrors);
            default -> ValidationOptions.failFast();
        };
        RecordSchema schema = Schemas.nativeSchema(xsd, Schemas.resolver(p), ctx);
        return o.validate(schema, v);
    }

    static OutputTarget target(Io.Output out, Context ctx) {
        if (out.isStdout()) {
            return OutputTarget.stream(ctx.stdout);
        }
        OutputTarget.File f = OutputTarget.path(out.path());
        return out.overwrite() ? f.replaceExisting() : f;
    }

    /** Serialized output (NDJSON, JSON, CSV, XML records). */
    static int run(String command, TransformPlan plan, Io.Input in, Io.Output out, XmlLimits limits, PipelineOptions o, Context ctx)
            throws CliException {
        Io.refuseExisting(out, in);
        XmlEngine engine = XmlEngine.builder().limits(limits).build();
        TransformReport r;
        try {
            r = Pipeline.run(engine, plan, in.pipelineSource(ctx.cancel), target(out, ctx), o);
        } catch (IllegalArgumentException e) {
            throw CliException.usage(e.getMessage());
        }
        return finish(command, r, null, in, out, ctx);
    }

    /** Typed output through an optional adapter sink (STAGED_DOCUMENT, file only). */
    static int runTyped(String command, TransformPlan plan, BatchSchema schema, TypedBatchSink sink, TypedOptions t, Io.Input in, Io.Output out,
            XmlLimits limits, PipelineOptions o, Context ctx) throws CliException {
        XmlEngine engine = XmlEngine.builder().limits(limits).build();
        TypedReport r;
        try {
            r = Pipeline.runTyped(engine, plan, in.pipelineSource(ctx.cancel), schema, sink, o, t);
        } catch (IllegalArgumentException e) {
            throw CliException.usage(e.getMessage());
        } finally {
            sink.close();
        }
        return finish(command, r.transform(), r, in, out, ctx);
    }

    private static int finish(String command, TransformReport r, TypedReport typed, Io.Input in, Io.Output out, Context ctx)
            throws CliException {
        report(r.validation(), in, ctx);
        if (r.firstRejection() != null) {
            ctx.diag.note("first rejected record: " + Diagnostics.rawMessage(r.firstRejection()) + " " + r.firstRejection().location(),
                    new Json().put("code", r.firstRejection().code().name()));
        }
        if (r.status() == TransformReport.Status.COMMIT_UNKNOWN) {
            XmlException f = r.failure() != null ? r.failure()
                    : new XmlException(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, "the output may or may not be published", XmlLocation.UNKNOWN);
            throw CliException.of(f);
        }
        if (r.status() == TransformReport.Status.FAILED) {
            if (r.publication() == io.github.xmlith.pipeline.Publication.PROVISIONAL && r.output().delivered() != 0) {
                ctx.diag.warning("provisional output was written before the failure: discard " + out.name());
            }
            if (r.failure() == null) {
                throw CliException.internal("the run failed without a reported failure", null);
            }
            throw CliException.of(r.failure());
        }
        long rows = typed != null ? typed.rows() : r.emitted();
        long rejected = typed != null ? r.rejected() + typed.rejected() : r.rejected();
        if (typed != null && typed.firstRejection() != null) {
            ctx.diag.note("first rejected row: " + Diagnostics.rawMessage(typed.firstRejection()),
                    new Json().put("code", typed.firstRejection().code().name()));
        }
        Json j = new Json().put("source", in.name).put("output", out.name()).put("publication", r.publication().name())
                .put("recordsSeen", r.recordsSeen()).put("emitted", rows).put("filtered", r.filtered()).put("rejected", rejected)
                .put("bytesWritten", r.bytesWritten()).put("execution", r.execution());
        if (typed != null) {
            j.put("typedLogicalBytes", typed.logicalBytes());
        }
        ctx.diag.result("COMMITTED", ExitCodes.OK, j, in.name + " -> " + out.name() + ": " + rows + " records written ("
                + r.recordsSeen() + " seen, " + r.filtered() + " filtered, " + rejected + " rejected; " + r.publication() + ", "
                + r.execution() + ")", false);
        return ExitCodes.OK;
    }

    private static void report(ValidationReport v, Io.Input in, Context ctx) {
        if (v == null) {
            return;
        }
        for (ValidationError e : v.errors()) {
            ctx.diag.validationError(e, in.name);
        }
        if (v.recordsQuarantined() > 0) {
            ctx.diag.warning(v.recordsQuarantined() + " invalid record(s) quarantined (excluded from the output)");
        }
    }
}
