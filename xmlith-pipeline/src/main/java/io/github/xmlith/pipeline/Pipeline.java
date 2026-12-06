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
package io.github.xmlith.pipeline;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.internal.BatchRun;
import io.github.xmlith.pipeline.internal.BatchTarget;
import io.github.xmlith.pipeline.internal.CanonicalId;
import io.github.xmlith.pipeline.internal.RunLock;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.ParallelValidation;
import io.github.xmlith.pipeline.internal.SourceSnapshot;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.pipeline.internal.ValidationHook;
import io.github.xmlith.transform.TransactionalSink;
import io.github.xmlith.transform.RunProgress;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.TransformStats;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;
import io.github.xmlith.validate.ValidationReport;
import io.github.xmlith.validate.internal.RecordValidator;

/**
 * Runs a compiled transform as one fused traversal with explicit publication: parse,
 * native validation (optional, every record, including filtered ones), selection, filter, conversion and output in a
 * single pass; STAGED output is committed only after complete success, PROVISIONAL output is labelled provisional
 * until the report says COMMITTED. Data, validation and I/O failures are reported (FAILED), never thrown; invalid
 * arguments and impossible guarantees are rejected before any input is read.
 */
public final class Pipeline {
    private Pipeline() {
    }

    public static TransformReport run(XmlEngine engine, TransformPlan plan, XmlSource source, OutputTarget target, PipelineOptions o) {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(o, "options");
        Path srcPath = source instanceof XmlSource.PathSource ps ? ps.path() : null;
        Object srcKey = srcPath == null ? null : Stage.fileKey(srcPath);
        preflight(plan, source, target, o, srcPath, srcKey, engine.limits());
        Run r = new Run(o);
        try {
            return r.execute(engine, plan, source, target, srcPath, srcKey);
        } finally {
            if (r.snap != null) {
                r.snap.close();
            }
        }
    }

    /** State of one run, so that every terminal path reports the same complete accounting. */
    private static final class Run {
        final PipelineOptions o;
        final RunProgress prog = new RunProgress();
        SourceSnapshot snap;
        ValidationReport provider;
        Stage stage;
        ValidationHook hook;
        ParallelValidation parallel;
        TransformStats stats;

        Run(PipelineOptions o) {
            this.o = o;
            prog.control(o.control());
        }

        TransformReport execute(XmlEngine engine, TransformPlan plan, XmlSource source, OutputTarget target, Path srcPath, Object srcKey) {
            XmlSource input = source;
            try {
                if (o.documentValidator() != null) {
                    // one immutable engine-owned copy feeds both passes, bounded by the engine's input limit
                    snap = SourceSnapshot.take(source, engine.limits().maxInputBytes(), o.maxSnapshotBytes(), o.stagingDirectory());
                    provider = o.documentValidator().validateWithProvider(snap.open(), ValidationOptions.collect(100), engine.limits());
                    snap.verifyLastPass();
                    if (provider.status() != ValidationReport.Status.VALID) {
                        return report(provider.failure() != null ? provider.failure() : new XmlException(XmlErrorCode.DOCUMENT_INVALID,
                                "provider pre-pass: document is not valid (" + provider.errors().size() + " errors)", XmlLocation.UNKNOWN), null);
                    }
                    input = snap.open();
                } else if (srcPath != null) {
                    input = openBound((XmlSource.PathSource) source, srcKey);
                }
            } catch (XmlException e) {
                return report(e, null);
            }
            try {
                stage = open(target, o, srcKey, srcPath);
            } catch (XmlException e) {
                closeQuietly(input, e);
                return report(e, null);
            }
            XmlException failure = null;
            try (XmlCursor cur = engine.open(input)) {
                String why = parallelFallback(plan, cur);
                if (why == null) {
                    ParallelValidation pv = o.schema() == null ? null : new ParallelValidation(o.schema(), o.validation(),
                            (int) Math.min(Integer.MAX_VALUE, engine.limits().maxTextLength()), o.parallel().workerMemoryBytes() / 2);
                    parallel = pv;
                    stats = plan.executeParallel(cur, o.bindings(), pv, stage.stream(), o.maxOutputBytes(), o.parallel(), engine.limits(),
                            o.control(), prog);
                } else {
                    if (o.parallel().workers() > 1) {
                        prog.execution("sequential (fallback: " + why + ")");
                    }
                    sequential(engine, plan, cur);
                }
            } catch (RecordValidator.Stop stop) {
                failure = new XmlException(XmlErrorCode.RECORD_INVALID, "validation stopped the run (" + o.validation().policy() + ")",
                        XmlLocation.UNKNOWN);
            } catch (XmlException e) {
                failure = e;
            } catch (RuntimeException | Error e) {
                stage.discard(null);
                throw e;
            }
            if (failure == null && snap != null) {
                try {
                    snap.verifyLastPass(); // the native pass read exactly the validated bytes
                } catch (XmlException e) {
                    failure = e;
                }
            }
            ValidationReport vr = hook == null && parallel == null ? null : validation(failure);
            if (failure == null && vr != null && invalid() > 0) {
                failure = new XmlException(XmlErrorCode.RECORD_INVALID, invalid() + " invalid records (" + o.validation().policy()
                        + "): STAGED output is not committed", XmlLocation.UNKNOWN);
            }
            if (failure == null && vr != null && plan.kind() == TransformPlan.Kind.REWRITE && quarantined() > 0) {
                failure = new XmlException(XmlErrorCode.DOCUMENT_INVALID, "the document is not valid", XmlLocation.UNKNOWN);
            }
            if (failure == null && o.control() != null && o.control().cancelled()) {
                // the commit point: a cancellation requested before it publishes nothing
                failure = new XmlException(XmlErrorCode.CANCELLED, "run cancelled before publication", XmlLocation.UNKNOWN);
            }
            if (failure != null) {
                stage.discard(failure);
                return report(failure, vr);
            }
            stage.finished();
            try {
                stage.commit();
                return report(null, vr);
            } catch (XmlException e) {
                stage.discard(e);
                return report(e, vr);
            }
        }

        /** The sequential fused traversal. */
        private void sequential(XmlEngine engine, TransformPlan plan, XmlCursor cur) {
            if (o.schema() != null) {

                RecordSchema.Session s = o.schema().session(cur, o.validation(), (int) Math.min(Integer.MAX_VALUE,
                        engine.limits().maxTextLength()));
                hook = new ValidationHook(s, plan.kind() == TransformPlan.Kind.REWRITE);
            }
            try {
                if (stage.records() != null) {
                    stats = plan.execute(cur, o.bindings(), hook, stage.records(), prog);
                } else {
                    stats = plan.execute(cur, o.bindings(), hook, stage.stream(), o.maxOutputBytes(), prog);
                }
            } finally {
                if (hook != null) {
                    hook.session().memory().release();
                }
            }
        }

        /** Null when the run executes on parallel record workers, else why it runs sequentially. */
        private String parallelFallback(TransformPlan plan, XmlCursor cur) {
            if (o.parallel().workers() <= 1) {
                return "workers = 1";
            }
            String why = plan.parallelIneligibility();
            if (why != null) {
                return why;
            }
            if (o.documentValidator() != null) {
                return "a provider pre-pass validates the whole document first";
            }
            if (stage.records() != null) {
                return "a caller RecordSink is called in order on one thread";
            }
            if (!(cur instanceof io.github.xmlith.core.internal.CursorImpl ci) || !ci.utf8Input()) {
                return "transcoded (non-UTF-8) input";
            }
            return null;
        }

        private long invalid() {
            return parallel != null ? parallel.invalid : hook.invalid;
        }

        private long quarantined() {
            return parallel != null ? parallel.quarantined : hook.quarantined;
        }

        private ValidationReport validation(XmlException failure) {
            var sink = parallel != null ? parallel.sink() : hook.session().sink();
            long seen = parallel != null ? parallel.seen : hook.seen;
            long valid = parallel != null ? parallel.valid : hook.valid;
            boolean complete = failure == null;
            ValidationReport.Status st;
            if (failure != null && failure.code() != XmlErrorCode.RECORD_INVALID) {
                st = ValidationReport.Status.FAILED;
            } else if (!sink.errors().isEmpty() && (invalid() > 0 || failure != null)) {
                st = ValidationReport.Status.INVALID;
            } else if (quarantined() > 0) {
                st = ValidationReport.Status.VALID_WITH_REJECTS;
            } else {
                st = ValidationReport.Status.VALID;
            }
            return new ValidationReport(st, ValidationReport.DocumentValidation.NOT_ASSESSED, complete, seen, valid, quarantined(),
                    sink.errors(), sink.limitReached(), "native:NP-1+transform", failure, prog.managedHighWater());
        }

        /** The complete report of any terminal path. */
        TransformReport report(XmlException failure, ValidationReport vr) {
            TransformReport.Status status = failure == null ? TransformReport.Status.COMMITTED
                    : failure.code() == XmlErrorCode.OUTPUT_COMMIT_UNKNOWN ? TransformReport.Status.COMMIT_UNKNOWN : TransformReport.Status.FAILED;
            boolean staged = o.publication() == Publication.STAGED;
            boolean ok = status == TransformReport.Status.COMMITTED;
            boolean sink = stage != null && stage.records() != null;
            long produced = prog.emitted();
            long delivered;
            long bytesDelivered;
            boolean exact = prog.bytesExact();
            if (stage == null) {
                delivered = 0;
                bytesDelivered = 0;
            } else if (sink) {
                delivered = staged ? (ok ? produced : status == TransformReport.Status.COMMIT_UNKNOWN ? -1 : 0) : prog.delivered();
                bytesDelivered = 0;
            } else {
                bytesDelivered = stage.delivered();
                exact &= stage.exact();
                if (staged) {
                    delivered = ok ? produced : bytesDelivered > 0 ? -1 : 0; // a partial stream copy is not a record count
                } else {
                    delivered = exact ? prog.delivered() : -1;
                }
            }
            long committed = ok ? produced : status == TransformReport.Status.COMMIT_UNKNOWN ? -1 : 0;
            long bytesCommitted = ok ? bytesDelivered : 0;
            long buffered = delivered < 0 ? -1 : Math.max(0, produced - delivered);
            TransformReport.Output out = new TransformReport.Output(produced, buffered, delivered, committed, prog.bytesProduced(),
                    bytesDelivered, bytesCommitted, exact, ok && stage != null && stage.durable());
            TransformReport.Resources res = new TransformReport.Resources(snap == null ? 0 : snap.heapBytes(), snap == null ? 0
                    : snap.spoolBytes(), stage == null ? 0 : stage.stagingHeapHighWater(), stage == null ? 0 : stage.stagingDiskBytes());
            long written = staged ? bytesCommitted : bytesDelivered;
            return new TransformReport(status, o.publication(), prog.recordsSeen(), prog.filtered(), prog.rejected(), produced, prog.removed(),
                    written, vr, provider, failure, stats == null ? null : stats.firstRejection(), prog.managedHighWater(), out,
                    stage == null ? null : stage.transaction(), res, prog.execution());
        }
    }

    /**
     * Opens a path source and binds its identity at open time: the file key read before and after the open
     * must agree, so the file the engine reads is the one the alias checks compared against.
     */
    private static XmlSource openBound(XmlSource.PathSource ps, Object keyBefore) {
        FileChannel ch;
        try {
            ch = FileChannel.open(ps.path(), StandardOpenOption.READ);
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot open source: " + e.getClass().getSimpleName(), XmlLocation.UNKNOWN, -1,
                    e);
        }
        Object after = Stage.fileKey(ps.path());
        if (keyBefore != null && !keyBefore.equals(after)) {
            try {
                ch.close();
            } catch (IOException ignored) {
                // not read
            }
            throw new XmlException(XmlErrorCode.SOURCE_CHANGED, ps.path() + " was replaced while it was opened", XmlLocation.UNKNOWN);
        }
        return new XmlSource.Channel(ch, true, ps.systemId());
    }

    private static void closeQuietly(XmlSource s, XmlException primary) {
        try {
            if (s instanceof XmlSource.Channel c && c.closeWithCursor()) {
                c.channel().close();
            } else if (s instanceof XmlSource.Stream st && st.closeWithCursor()) {
                st.in().close();
            }
        } catch (IOException e) {
            primary.addSuppressed(e);
        }
    }

    private static void preflight(TransformPlan plan, XmlSource source, OutputTarget target, PipelineOptions o, Path srcPath,
            Object srcKey, io.github.xmlith.XmlLimits limits) {
        plan.checkBindings(o.bindings());
        if (o.parallel().workers() > 1) {
            long need = TransformPlan.parallelRequiredBytes(o.parallel(), limits);
            if (need > o.parallel().executionBudgetBytes()) {
                throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "the parallel configuration needs " + need + " bytes (coordinator, "
                        + o.parallel().workers() + " workers, credits) but the execution budget is " + o.parallel().executionBudgetBytes(),
                        XmlLocation.UNKNOWN, o.parallel().executionBudgetBytes(), null);
            }
        }
        if (target instanceof OutputTarget.Sink s) {
            if (plan.kind() == TransformPlan.Kind.REWRITE) {
                throw new IllegalArgumentException("a rewrite produces XML: use a file or stream target");
            }
            if (o.publication() == Publication.STAGED && !(s.sink() instanceof TransactionalSink)) {
                throw new XmlException(XmlErrorCode.OUTPUT_ATOMIC_UNAVAILABLE, "STAGED publication to a RecordSink needs a TransactionalSink "
                        + "(prepare/commit/rollback); use PROVISIONAL for a plain sink", XmlLocation.UNKNOWN);
            }
        } else if (plan.format() == TransformPlan.Format.SINK) {
            throw new IllegalArgumentException("plan compiled with toSink(): use OutputTarget.sink(...)");
        }
        if (o.documentValidator() != null) {
            if (o.publication() != Publication.STAGED) {
                throw new IllegalArgumentException("provider document validation is a pre-pass: STAGED publication only");
            }
            if (!(source instanceof XmlSource.Bytes) && !(source instanceof XmlSource.Buffer) && !(source instanceof XmlSource.PathSource)) {
                throw new IllegalArgumentException("the provider pre-pass reads the source twice: use bytes, a buffer or a path");
            }
        }
        if (o.schema() != null && o.validation().policy() == ValidationPolicy.RECORD_QUARANTINE
                && plan.kind() == TransformPlan.Kind.REWRITE) {
            throw new IllegalArgumentException("a rewrite validates the whole document: RECORD_QUARANTINE does not apply");
        }
        if (target instanceof OutputTarget.File f) {
            Path dir = f.file().toAbsolutePath().getParent();
            if (dir == null || !Files.isDirectory(dir)) {
                throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "no directory for " + f.file(), XmlLocation.UNKNOWN);
            }
            if (!f.replace() && Files.exists(f.file())) {
                throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, f.file() + " exists (use OutputTarget.path(p).replaceExisting())",
                        XmlLocation.UNKNOWN);
            }
            // reject every known alias of the input (same path, equivalent paths, symbolic and hard links) before anything
            // is opened or truncated; the check is repeated against the bound identity when the target is opened
            // and before publication
            if (srcPath != null && Stage.aliases(f.file(), srcKey, srcPath)) {
                throw new XmlException(XmlErrorCode.OUTPUT_ALIASES_INPUT, f.file() + " is the input file (or a link to it): in-place "
                        + "output is not supported; write to another path", XmlLocation.UNKNOWN);
            }
        }
    }

    private static Stage open(OutputTarget target, PipelineOptions o, Object srcKey, Path srcPath) {
        boolean staged = o.publication() == Publication.STAGED;
        return switch (target) {
            case OutputTarget.File f -> staged ? Stage.stagedFile(f.file(), f.replace(), srcKey, srcPath)
                    : Stage.directFile(f.file(), f.replace(), srcKey, srcPath);
            case OutputTarget.Stream s -> staged ? Stage.stagedStream(s.out(), o.maxStagedBytes(), o.stagingDirectory())
                    : Stage.directStream(s.out());
            case OutputTarget.Sink s -> staged ? Stage.transactional((TransactionalSink) s.sink()) : Stage.directSink(s.sink());
        };
    }



    /**
     * Runs a record transform into a {@link io.github.xmlith.pipeline.typed.TypedBatchSink} with STAGED (the whole document
     * is published atomically by the sink only after complete parsing and validation; sink capability STAGED_DOCUMENT)
     * or PROVISIONAL publication (capability PROVISIONAL). {@code maxOutputBytes} bounds the logical typed bytes.
     * Sequential execution (a caller sink is called in order on one thread). Unsupported modes and mappings are rejected
     * before any output.
     */
    public static io.github.xmlith.pipeline.typed.TypedReport runTyped(XmlEngine engine, TransformPlan plan, XmlSource source,
            io.github.xmlith.pipeline.typed.BatchSchema schema, io.github.xmlith.pipeline.typed.TypedBatchSink sink, PipelineOptions o,
            io.github.xmlith.pipeline.typed.TypedOptions t) {
        Objects.requireNonNull(sink, "sink");
        checkTyped(plan, schema);
        var cap = o.publication() == Publication.STAGED ? io.github.xmlith.pipeline.typed.TypedBatchSink.Capability.STAGED_DOCUMENT
                : io.github.xmlith.pipeline.typed.TypedBatchSink.Capability.PROVISIONAL;
        if (!sink.capabilities().contains(cap)) {
            throw new IllegalArgumentException(sink.identity() + " does not support " + o.publication() + " publication (needs " + cap + ")");
        }
        try (io.github.xmlith.pipeline.internal.TypedRecordSink a = new io.github.xmlith.pipeline.internal.TypedRecordSink(schema, sink,
                Objects.requireNonNull(t, "typed options"), o.publication() == Publication.STAGED, o.maxOutputBytes())) {
            TransformReport r = run(engine, plan, source, OutputTarget.sink(a), o);
            return new io.github.xmlith.pipeline.typed.TypedReport(r, a.rows(), a.rejected(), a.firstRejection(), a.logicalBytes(), a.sha256(),
                    a.memoryHighWater());
        }
    }

    /**
     * BATCH publication of typed batches with checkpoints and recovery: the same core as
     * {@link #runBatches}; each batch of {@code b.batchRecords()} records is one durable group of the sink, digested with
     * the canonical typed-value digest; the mapping identity is part of the checkpoint identity. The sink needs the
     * DURABLE_BATCHES capability; exactly-once only with IDEMPOTENT.
     */
    public static BatchReport runTypedBatches(XmlEngine engine, TransformPlan plan, XmlSource source,
            io.github.xmlith.pipeline.typed.BatchSchema schema, io.github.xmlith.pipeline.typed.TypedBatchSink sink, PipelineOptions o,
            BatchOptions b, io.github.xmlith.pipeline.typed.TypedOptions t) {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(o, "options");
        Objects.requireNonNull(b, "batch options");
        checkTyped(plan, schema);
        io.github.xmlith.pipeline.internal.TypedTarget target = new io.github.xmlith.pipeline.internal.TypedTarget(schema, Objects.requireNonNull(sink,
                "sink"), Objects.requireNonNull(t, "typed options"));
        try {
            return batches(engine, plan, source, target, o, b, target::stats);
        } finally {
            target.close(); // idempotent: also when acquisition failed before the sink was opened
        }
    }

    private static void checkTyped(TransformPlan plan, io.github.xmlith.pipeline.typed.BatchSchema schema) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(schema, "schema");
        if (plan.kind() != TransformPlan.Kind.RECORD) {
            throw new IllegalArgumentException("typed batches need a record transform");
        }
        if (!schema.source().columns().equals(plan.shape().columns())) {
            throw new IllegalArgumentException("the typed schema was built for another transform's output shape");
        }
    }


    /**
     * Runs a record transform with BATCH publication: the source (an immutable file or bytes) is identified
     * by its full SHA-256 before the run; output records are grouped into batches of {@code b.batchRecords()}, each
     * committed to {@code sink} with an idempotency key and recorded in the checkpoint of
     * {@code b.checkpointDirectory()}. If a checkpoint exists the run resumes: every identity field must match
     * (otherwise CHECKPOINT_MISMATCH, nothing written), the document is replayed from the start (all records parsed and
     * validated again), committed batches are skipped and the first uncommitted one is reconciled with the sink. The
     * final manifest is published only after the whole document was parsed and validated and the parsed bytes equal the
     * identified bytes. Sequential execution.
     */
    public static BatchReport runBatches(XmlEngine engine, TransformPlan plan, XmlSource source, BatchSink sink, PipelineOptions o,
            BatchOptions b) {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sink, "sink");
        Objects.requireNonNull(o, "options");
        Objects.requireNonNull(b, "batch options");
        if (plan.kind() != TransformPlan.Kind.RECORD || plan.format() == TransformPlan.Format.SINK) {
            throw new IllegalArgumentException("BATCH publication needs a serialized record transform (NDJSON, JSON, CSV or XML records)");
        }
        return batches(engine, plan, source, BatchTarget.serialized(plan, sink), o, b, null);
    }

    /** The one BATCH core (serialized, typed targets). */
    static BatchReport batches(XmlEngine engine, TransformPlan plan, XmlSource source, BatchTarget sink, PipelineOptions o, BatchOptions b,
            java.util.function.Supplier<BatchReport.Typed> typed) {
        if (o.documentValidator() != null) {
            throw new IllegalArgumentException("a provider pre-pass is not supported with BATCH publication; use native record validation");
        }
        plan.checkBindings(o.bindings());
        Path dir = b.checkpointDirectory();
        // 0. exclusive ownership of the checkpoint (stable lock file; released by the OS if the process dies)
        try (RunLock ckLock = RunLock.acquire(dir, "checkpoint directory")) {
            // 1. acquire the authoritative immutable snapshot and identify exactly those bytes
            long t0 = System.nanoTime();
            XmlSource raw = source instanceof XmlSource.Gzip g ? g.compressed() : source;
            Path path = raw instanceof XmlSource.PathSource p ? p.path().toAbsolutePath().normalize() : null;
            if (!(raw instanceof XmlSource.PathSource || raw instanceof XmlSource.Bytes || raw instanceof XmlSource.Buffer)) {
                throw new IllegalArgumentException("BATCH publication needs a file, byte array or buffer source (gzip-compressed or not)");
            }
            long heap = path == null ? o.maxSnapshotBytes() : Math.min(o.maxSnapshotBytes(), BATCH_FILE_HEAP_BYTES);
            Checkpoint.point("before-source-acquire");
            try (SourceSnapshot snap = SourceSnapshot.take(raw, engine.limits().maxInputBytes(), heap, o.maxSourceSpoolBytes(),
                    o.stagingDirectory())) {
                Checkpoint.point("after-source-digest");
                try {
                    return runBatches(engine, plan, source, snap, path, sink, o, b, dir, System.nanoTime() - t0, typed);
                } finally {
                    sink.close(); // releases the destination's ownership on every path
                }
            }
        }
    }

    /** Files up to this size are held on the heap as the BATCH snapshot; larger ones are spooled. */
    static final long BATCH_FILE_HEAP_BYTES = 1L << 20;

    private static BatchReport runBatches(XmlEngine engine, TransformPlan plan, XmlSource source, SourceSnapshot snap, Path path,
            BatchTarget sink, PipelineOptions o, BatchOptions b, Path dir, long digestNs, java.util.function.Supplier<BatchReport.Typed> typed) {
        String sha = snap.sha256Hex();
        // 2. canonical identity: every component is a typed, length-prefixed encoding; no toString(), no delimiters
        java.util.LinkedHashMap<String, String> id = new java.util.LinkedHashMap<>();
        id.put("source", CanonicalId.of("source").field("kind").str(source instanceof XmlSource.Gzip ? "gzip" : "plain")
                .field("path").str(path == null ? null : path.toString()).field("length").num(snap.length()).field("sha256").str(sha)
                .field("gzip").value(source instanceof XmlSource.Gzip g ? gzipLimits(g.limits()) : null).hex());
        id.put("source.sha256", sha);
        id.put("profile", profile(engine.limits()));
        id.put("plan", CanonicalId.of("plan").field("cacheKey").str(plan.cacheKey()).field("explain").str(plan.explain())
                .field("format").str(plan.format().name()).hex());
        id.put("bindings", CanonicalId.of("bindings").map(o.bindings().values()).hex());
        id.put("schema", CanonicalId.of("schema").str(o.schema() == null ? null : o.schema().describe()).hex());
        id.put("validation", o.schema() == null ? CanonicalId.of("validation").nul().hex() : CanonicalId.of("validation").field("policy")
                .str(o.validation().policy().name()).field("maxErrors").num(o.validation().maxErrors()).field("maxDiagnosticLength")
                .num(o.validation().maxDiagnosticLength()).field("maxQuarantinedRecords").num(o.validation().maxQuarantinedRecords()).hex());
        id.put("mapping", sink.mapping());
        id.put("sink", CanonicalId.of("sink").field("identity").str(sink.identity()).field("guarantee").str(sink.guarantee().name()).hex());
        id.put("segmentation", CanonicalId.of("segmentation").field("batchRecords").num(b.batchRecords()).hex());
        // The destination's markers are the recovery authority; the checkpoint file is a run record written once
        boolean markers = sink.destinationRecovery();
        if (markers) {
            id.put("recovery", "destination-markers");
        }
        CanonicalId all = CanonicalId.of("batch-run");
        id.forEach((k, v) -> all.field(k).str(v));
        String identity = all.hex();
        id.put("identity", identity);
        Checkpoint prev = Checkpoint.read(dir);
        boolean resumed = prev != null;
        if (resumed) {
            for (var e : id.entrySet()) {
                if (!e.getValue().equals(prev.get(e.getKey()))) {
                    throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "the checkpoint in " + dir + " belongs to a different run: "
                            + e.getKey() + " differs (nothing was written)", XmlLocation.UNKNOWN);
                }
            }
        }
        long lastCommitted = resumed ? prev.getLong("lastBatch") : -1;
        long committedCandidates = resumed ? prev.getLong("committedCandidates") : 0;
        long committedRows = resumed ? prev.getLong("committedRecords") : 0;
        long committedBytes = resumed ? prev.getLong("committedBytes") : 0;
        String chain = resumed ? prev.get("chain") : "";
        boolean wasComplete = resumed && "COMPLETE".equals(prev.get("status"));
        // batches 0..last-1 are full; the last committed one holds 1..batchRecords output records; destination rows are at
        // most the output records (typed mappings may reject records); the chain is a SHA-256
        boolean sane = lastCommitted == -1 ? committedCandidates == 0 && committedRows == 0 && committedBytes == 0 && chain != null
                && chain.isEmpty()
                : lastCommitted >= 0 && chain != null && chain.matches("[0-9a-f]{64}") && committedBytes >= 0
                        && committedCandidates >= lastCommitted * b.batchRecords() + 1
                        && committedCandidates <= (lastCommitted + 1) * b.batchRecords() && committedRows >= 0
                        && committedRows <= committedCandidates;
        if (!sane) {
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "the checkpoint holds impossible values", XmlLocation.UNKNOWN);
        }
        String runId = resumed ? prev.get("runId") : java.util.UUID.randomUUID().toString();
        if (runId == null || !runId.matches("[0-9a-f-]{36}")) {
            throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "the checkpoint holds an invalid run id", XmlLocation.UNKNOWN);
        }
        Checkpoint cp = new Checkpoint();
        id.forEach(cp::put);
        cp.put("runId", runId).put("status", wasComplete ? "COMPLETE" : "RUNNING").put("lastBatch", lastCommitted)
                .put("committedCandidates", committedCandidates).put("committedRecords", committedRows).put("committedBytes", committedBytes)
                .put("chain", chain)
                .put("updated", java.time.Instant.now().toString());
        // 3. the run: the whole snapshot is replayed; committed batches are verified by content, later ones committed
        RunProgress prog = new RunProgress().control(o.control());
        BatchRun br = new BatchRun(sink, b, cp, dir, identity, resumed, o.maxOutputBytes(), lastCommitted, committedCandidates,
                committedRows, committedBytes, chain, wasComplete);
        ValidationHook hook = null;
        XmlException failure = null;
        boolean fromDestination = false;
        try {
            sink.open(plan.shape(), new BatchSink.Run(runId, identity, resumed));
            if (markers) {
                // The committed prefix comes from the destination, read before the first batch on every run
                io.github.xmlith.pipeline.typed.TypedBatchSink.CommittedPrefix px = sink.committedPrefix();
                long n = px.batches();
                if (n > 0 && (px.records() < (n - 1) * b.batchRecords() + 1 || px.records() > n * b.batchRecords())) {
                    throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "the destination's markers record " + n + " batches of "
                            + px.records() + " output records, impossible with batchRecords " + b.batchRecords() + ": resume refused",
                            XmlLocation.UNKNOWN);
                }
                br.fromDestination(n - 1, px.records(), px.rows(), px.chainSha256(), px.completed() || wasComplete);
                fromDestination = n > 0;
            }
            if (!resumed) {
                // written only after the sink accepted the run (G-JDBC-1): a mapping rejected at open binds no checkpoint
                cp.write(dir);
                if (markers) {
                    Checkpoint.point("after-run-record");
                }
            }
            XmlSource input = snap.open();
            if (source instanceof XmlSource.Gzip g) {
                input = new XmlSource.Gzip(input, g.limits(), g.stats(), source.systemId());
            }
            try (XmlCursor cur = engine.open(input)) {
                if (o.schema() != null) {
                    hook = new ValidationHook(o.schema().session(cur, o.validation(), (int) Math.min(Integer.MAX_VALUE,
                            engine.limits().maxTextLength())), false);
                }
                try {
                    plan.execute(cur, o.bindings(), hook, br, prog);
                } finally {
                    if (hook != null) {
                        hook.session().memory().release();
                    }
                }
            }
        } catch (RecordValidator.Stop stop) {
            failure = new XmlException(XmlErrorCode.RECORD_INVALID, "validation stopped the run (" + o.validation().policy() + ")",
                    XmlLocation.UNKNOWN);
        } catch (XmlException e) {
            failure = e;
        } catch (RuntimeException e) {
            br.discardOpen();
            sink.abort(new XmlException(XmlErrorCode.SINK_CALLBACK_FAILED, String.valueOf(e), XmlLocation.UNKNOWN));
            throw e;
        }
        if (failure == null && hook != null && hook.invalid > 0) {
            failure = new XmlException(XmlErrorCode.RECORD_INVALID, hook.invalid + " invalid records (" + o.validation().policy()
                    + "): the document is not complete", XmlLocation.UNKNOWN);
        }
        if (failure == null) {
            try {
                snap.verifyLastPass(); // the private spool was read exactly as acquired
                br.verifyReplayComplete();
            } catch (XmlException e) {
                failure = e;
            }
        }
        if (failure == null && o.control() != null && o.control().cancelled()) {
            failure = new XmlException(XmlErrorCode.CANCELLED, "run cancelled before completion (committed batches stay; resume to finish)",
                    XmlLocation.UNKNOWN);
        }
        if (failure == null) {
            try {
                // 4. completion is decided by the destination, never by the checkpoint alone
                BatchSink.Committed done = sink.completed(br.lastCommitted + 1, br.committedRows, br.chain);
                if (done == BatchSink.Committed.NO && wasComplete) {
                    throw new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, "the checkpoint records a completed run but the destination ("
                            + sink.identity() + ") holds no matching final manifest; durable output is not recreated", XmlLocation.UNKNOWN);
                }
                if (done != BatchSink.Committed.YES) {
                    if (markers) {
                        Checkpoint.point("before-sink-complete");
                    }
                    sink.complete(br.lastCommitted + 1, br.committedRows, br.chain);
                    if (markers) {
                        Checkpoint.point("after-sink-complete");
                    }
                }
                if (!wasComplete) {
                    cp.put("status", "COMPLETE").put("updated", java.time.Instant.now().toString());
                    cp.write(dir);
                }
                Checkpoint.point("after-complete-checkpoint");
            } catch (XmlException e) {
                failure = e;
            }
        }
        if (failure != null) {
            br.discardOpen();
            sink.abort(failure);
        }
        ValidationReport vr = null;
        if (hook != null) {
            var es = hook.session().sink();
            vr = new ValidationReport(failure == null ? ValidationReport.Status.VALID : es.errors().isEmpty() ? ValidationReport.Status.FAILED
                    : ValidationReport.Status.INVALID, ValidationReport.DocumentValidation.NOT_ASSESSED, failure == null, hook.seen, hook.valid,
                    hook.quarantined, es.errors(), es.limitReached(), "native:NP-1+batch", failure, prog.managedHighWater());
        }
        BatchReport.Typed ts = typed == null ? null : typed.get();
        // rejected: every rejected record, the transform's and the typed mapping's (ts.rejected() is the mapping's subset)
        return new BatchReport(failure == null ? BatchReport.Status.COMPLETE : BatchReport.Status.FAILED, resumed || fromDestination, prog.recordsSeen(),
                prog.emitted(), prog.filtered(), prog.rejected() + (ts == null ? 0 : ts.rejected()), br.committedThisRun, br.verified,
                br.reconciled, br.lastCommitted, br.committedRows, sha, digestNs, sink.guarantee(), vr, failure, ts);
    }

    /** Canonical parser profile: the profile name and every configured limit as typed fields (never toString()). */
    static String profile(io.github.xmlith.XmlLimits l) {
        return CanonicalId.of("parser-profile").field("profile").str("SECURE_XML10").field("maxInputBytes").num(l.maxInputBytes())
                .field("maxWorkingMemoryBytes").num(l.maxWorkingMemoryBytes()).field("maxDepth").num(l.maxDepth()).field("maxAttributes")
                .num(l.maxAttributes()).field("maxNameLength").num(l.maxNameLength()).field("maxAttributeValueLength")
                .num(l.maxAttributeValueLength()).field("maxTextLength").num(l.maxTextLength()).field("maxDistinctNames")
                .num(l.maxDistinctNames()).field("maxOutputBytes").num(l.maxOutputBytes()).field("maxRecordBytes").num(l.maxRecordBytes())
                .hex();
    }

    static java.util.Map<String, Object> gzipLimits(io.github.xmlith.GzipLimits g) {
        return java.util.Map.of("maxCompressedBytes", g.maxCompressedBytes(), "maxDecompressedBytes", g.maxDecompressedBytes(),
                "maxExpansionRatio", (long) g.maxExpansionRatio(), "maxMembers", (long) g.maxMembers(), "maxHeaderFieldBytes",
                (long) g.maxHeaderFieldBytes());
    }

    static String sha256(String s) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(
                    s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

}
