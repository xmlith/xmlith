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
package io.github.xmlith.transform;

import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Strategy;
import io.github.xmlith.query.Variables;
import io.github.xmlith.query.internal.RunMemory;
import io.github.xmlith.transform.internal.CsvSink;
import io.github.xmlith.transform.internal.JsonSink;
import io.github.xmlith.transform.internal.RProgram;
import io.github.xmlith.transform.internal.RecordRun;
import io.github.xmlith.transform.internal.RewriteCompiler;
import io.github.xmlith.transform.internal.RewriteRun;
import io.github.xmlith.transform.internal.Serializer;
import io.github.xmlith.transform.internal.XmlRecordSink;

/**
 * An immutable compiled transform: a record transform or an XML rewrite, with its strategy, output
 * shape, deterministic explain and cache key. Shareable across threads; each {@code execute} owns its run state.
 *
 * <p>{@code execute} is the single-pass engine used by {@code xmlith-pipeline}: it writes <em>provisionally</em> to the
 * given output (no publication semantics). Use {@code Pipeline.run} for STAGED or PROVISIONAL publication.
 */
public final class TransformPlan {
    /** Transform kinds. */
    public enum Kind { RECORD, REWRITE }

    /** Output formats. */
    public enum Format { JSON, CSV, XML, SINK }

    static final String ENGINE = "xmlith/0.9.0-SNAPSHOT transform-v1";

    private final Kind kind;
    private final Format format;
    private final Object options;
    private final RProgram program;
    private final List<RewriteCompiler.Rule> rules;
    private final RewriteTransform rewrite;
    private final RecordTransform record;
    private final Strategy strategy;
    private final String explain;
    private final String cacheKey;

    private TransformPlan(Kind kind, Format format, Object options, RProgram program, List<RewriteCompiler.Rule> rules,
            RecordTransform record, RewriteTransform rewrite) {
        this.kind = kind;
        this.format = format;
        this.options = options;
        this.program = program;
        this.rules = rules;
        this.record = record;
        this.rewrite = rewrite;
        this.strategy = kind == Kind.REWRITE ? Strategy.STREAMABLE : Strategy.RECORD_BUFFERED;
        this.explain = render();
        this.cacheKey = ENGINE + "|" + explain.hashCode() + "|" + explain.length() + "|" + canonical();
    }

    /** Internal factory (record compiler). */
    public static TransformPlan record(RecordTransform t, RProgram p, Format f, Object options) {
        return new TransformPlan(Kind.RECORD, f, options, p, null, t, null);
    }

    /** Internal factory (rewrite compiler). */
    public static TransformPlan rewrite(RewriteTransform t, List<RewriteCompiler.Rule> rules) {
        return new TransformPlan(Kind.REWRITE, Format.XML, null, null, List.copyOf(rules), null, t);
    }

    public Kind kind() {
        return kind;
    }

    public Format format() {
        return format;
    }

    public Strategy strategy() {
        return strategy;
    }

    /** Output shape of a record transform (null for a rewrite). */
    public OutputShape shape() {
        return program == null ? null : program.shape;
    }

    public String explain() {
        return explain;
    }

    public String cacheKey() {
        return cacheKey;
    }

    public Variables variables() {
        return record == null ? Variables.none() : record.declaredVariables();
    }

    /** Record path of a record transform (validation obligations select these records). */
    public String recordPath() {
        return record == null ? null : record.recordPath();
    }

    public io.github.xmlith.project.Namespaces namespaces() {
        return record != null ? record.namespaces() : rewrite.namespaces();
    }

    private String canonical() {
        return record != null ? "ns=" + new TreeMap<>(record.namespaces().bindings()) : "ns=" + new TreeMap<>(rewrite.namespaces().bindings());
    }


    /** Serialized formats: writes provisionally to {@code out} (not closed). */
    public TransformStats execute(XmlCursor cursor, Bindings bindings, RecordHook hook, OutputStream out, long maxOutputBytes) {
        return execute(cursor, bindings, hook, out, maxOutputBytes, new RunProgress());
    }

    /**
     * As {@link #execute(XmlCursor, Bindings, RecordHook, OutputStream, long)}, filling {@code progress} on every
     * terminal path, including when this method throws.
     */
    public TransformStats execute(XmlCursor cursor, Bindings bindings, RecordHook hook, OutputStream out, long maxOutputBytes,
            RunProgress progress) {
        Objects.requireNonNull(out, "out");
        Objects.requireNonNull(progress, "progress");
        if (maxOutputBytes <= 0) {
            throw new IllegalArgumentException("maxOutputBytes must be positive");
        }
        Map<String, Object> vars = check(bindings);
        if (kind == Kind.REWRITE) {
            CursorImpl ci = engine(cursor);
            RunMemory mem = RunMemory.attach(cursor, true);
            RewriteRun r = null;
            try {
                r = new RewriteRun(rules, rewrite.droppingComments(), rewrite.droppingProcessingInstructions(), ci, hook, mem, out,
                        maxOutputBytes, vars);
                r.control = progress.control;
                r.run();
                progress.complete = true;
            } finally {
                progress.seen = 1;
                if (r != null) {
                    progress.rejected = r.rejected ? 1 : 0;
                    progress.emitted = r.kept;
                    progress.removed = r.removed;
                    progress.bytesProduced = r.bytesWritten();
                    progress.bytesDelivered = r.bytesDelivered();
                    progress.bytesExact = !r.ioFailed();
                    progress.delivered = progress.complete ? 1 : 0;
                }
                progress.managedHighWater = mem.highWater();
            }
            return new TransformStats(1, 0, r.rejected ? 1 : 0, r.kept, r.removed, null, 0, r.bytesWritten(), mem.highWater());
        }
        RecordSink sink = newSink(out, maxOutputBytes);
        return records(cursor, vars, hook, sink, false, progress);
    }

    /**
     * A new writer of this record plan's serialized format and options, for records produced outside the plan's own
     * traversal (views must report this plan's {@link #shape()} and its nested group shapes, by identity). The writer
     * enforces {@code maxOutputBytes} on every byte it produces; its buffers are caller-owned memory.
     */
    public RecordSink newSink(OutputStream out, long maxOutputBytes) {
        if (kind == Kind.REWRITE || format == Format.SINK) {
            throw new IllegalStateException("only serialized record plans have a writer");
        }
        Objects.requireNonNull(out, "out");
        if (maxOutputBytes <= 0) {
            throw new IllegalArgumentException("maxOutputBytes must be positive");
        }
        return switch (format) {
            case JSON -> new JsonSink(out, (JsonOptions) options, maxOutputBytes);
            case CSV -> new CsvSink(out, (CsvOptions) options, program, maxOutputBytes);
            default -> new XmlRecordSink(out, (XmlRecordOptions) options, maxOutputBytes);
        };
    }

    /**
     * Record transforms to a caller sink (any format plan; serialization options are ignored). The engine cannot bound
     * the bytes a caller sink produces; it counts records. A {@code RuntimeException} thrown by a sink callback is
     * reported as {@code SINK_CALLBACK_FAILED} with the original as its cause.
     */
    public TransformStats execute(XmlCursor cursor, Bindings bindings, RecordHook hook, RecordSink sink) {
        return execute(cursor, bindings, hook, sink, new RunProgress());
    }

    /** As {@link #execute(XmlCursor, Bindings, RecordHook, RecordSink)}, filling {@code progress} on every path. */
    public TransformStats execute(XmlCursor cursor, Bindings bindings, RecordHook hook, RecordSink sink, RunProgress progress) {
        if (kind == Kind.REWRITE) {
            throw new IllegalStateException("a rewrite produces XML: execute with an OutputStream");
        }
        Objects.requireNonNull(progress, "progress");
        return records(cursor, check(bindings), hook, Objects.requireNonNull(sink, "sink"), true, progress);
    }

    private TransformStats records(XmlCursor cursor, Map<String, Object> vars, RecordHook hook, RecordSink target, boolean caller,
            RunProgress progress) {
        CursorImpl ci = engine(cursor);
        RunMemory mem = RunMemory.attach(cursor, hook == null);
        // caller sinks get the guard (callback failures, accept counting); engine writers count themselves (no extra hop)
        Guard guard = target instanceof Serializer ? null : new Guard(target, caller);
        RecordSink sink = guard != null ? guard : target;
        RecordRun r = null;
        try {
            if (target instanceof Serializer s) {
                s.attach(mem);
            }
            r = new RecordRun(program, ci, hook, sink, mem, vars);
            r.control = progress.control;
            r.run();
            sink.finish();
            progress.complete = true;
        } catch (RuntimeException e) {
            if (guard != null) {
                guard.abort(e);
            } else {
                try {
                    target.abort(e instanceof XmlException x ? x : null);
                } catch (RuntimeException | Error a) {
                    e.addSuppressed(a);
                }
            }
            throw e;
        } finally {
            if (r != null) {
                progress.seen = r.seen;
                progress.filtered = r.filtered;
                progress.rejected = r.rejected;
                progress.emitted = r.emitted;
                progress.typeMismatches = r.typeMismatches;
            }
            if (target instanceof Serializer s) {
                progress.bytesProduced = s.bytesProduced();
                progress.bytesDelivered = s.bytesDelivered();
                progress.bytesExact = !s.ioFailed();
                // a writer's records are delivered when all of its bytes are; otherwise the count is unknown (-1)
                progress.delivered = !s.ioFailed() && s.bytesDelivered() == s.bytesProduced() ? s.recordsWritten() : -1;
            } else {
                progress.delivered = guard.accepted;
            }
            progress.managedHighWater = mem.highWater();
            if (hook != null) {
                mem.release();
            }
        }
        return new TransformStats(r.seen, r.filtered, r.rejected, r.emitted, 0, r.firstRejection, r.typeMismatches,
                progress.bytesProduced, mem.highWater());
    }


    /** Null if this plan can run on parallel record workers, else the reason it runs sequentially. */
    public String parallelIneligibility() {
        if (kind == Kind.REWRITE) {
            return "a rewrite is one whole-document stream";
        }
        if (format == Format.SINK) {
            return "a caller RecordSink is called in order on one thread";
        }
        if (format == Format.XML) {
            return "XML record output needs one namespace-repair context";
        }
        return null;
    }

    /**
     * Runs this record plan with {@code options.workers()} workers over the coordinator cursor: the calling
     * thread parses the whole document and seals records; workers run the plan on owned record fragments; output is
     * merged in document order (or completion order when unordered) into one writer bounded by {@code maxOutputBytes}.
     * {@code progress} is filled on every path; the first failure in document order is thrown. The caller has checked
     * {@link #parallelIneligibility()}, a UTF-8 input and the memory budget ({@link #parallelRequiredBytes}).
     */
    public TransformStats executeParallel(XmlCursor cursor, Bindings bindings, ParallelHooks hooks, OutputStream out, long maxOutputBytes,
            ParallelOptions options, io.github.xmlith.XmlLimits limits, RunControl control, RunProgress progress) {
        Objects.requireNonNull(out, "out");
        Objects.requireNonNull(options, "options");
        if (parallelIneligibility() != null) {
            throw new IllegalStateException(parallelIneligibility());
        }
        CursorImpl ci = engine(cursor);
        Map<String, Object> vars = check(bindings);
        RunMemory mem = RunMemory.attach(cursor, true);
        Serializer merger = (Serializer) newSink(out, maxOutputBytes);
        RecordSink msink = (RecordSink) merger;
        io.github.xmlith.transform.internal.ParallelRun r = null;
        try {
            merger.attach(mem);
            msink.open(program.shape);
            r = new io.github.xmlith.transform.internal.ParallelRun(program, ci, vars, merger, hooks, options, limits, control,
                    o -> newSink(o, Long.MAX_VALUE));
            r.run();
            msink.finish();
            progress.complete = true;
        } catch (RuntimeException e) {
            try {
                msink.abort(e instanceof XmlException x ? x : null);
            } catch (RuntimeException | Error a) {
                e.addSuppressed(a);
            }
            throw e;
        } finally {
            if (r != null) {
                progress.seen = r.seen;
                progress.filtered = r.filtered;
                progress.rejected = r.rejected;
                progress.emitted = r.emitted;
                progress.typeMismatches = r.typeMismatches;
                progress.execution = "parallel(" + options.workers() + (options.ordered() ? ", ordered" : ", unordered") + "): " + r.batches
                        + " batches, credit high-water " + r.creditHighWater() + " B, reorder high-water " + r.reorderHighWater
                        + " B, coordinator backpressure wait " + r.coordinatorWaitNanos / 1_000_000 + " ms";
            }
            progress.bytesProduced = merger.bytesProduced();
            progress.bytesDelivered = merger.bytesDelivered();
            progress.bytesExact = !merger.ioFailed();
            progress.delivered = !merger.ioFailed() && merger.bytesDelivered() == merger.bytesProduced() ? merger.recordsWritten() : -1;
            progress.managedHighWater = mem.highWater() + (r == null ? 0 : r.workerHighWater + r.creditHighWater());
        }
        return new TransformStats(r.seen, r.filtered, r.rejected, r.emitted, 0, r.firstRejection, r.typeMismatches, progress.bytesProduced,
                progress.managedHighWater);
    }

    /** Memory the parallel configuration may use (coordinator + workers + credits), checked before start. */
    public static long parallelRequiredBytes(ParallelOptions o, io.github.xmlith.XmlLimits limits) {
        return io.github.xmlith.transform.internal.ParallelRun.requiredBytes(o, limits);
    }

    /**
     * Counts completed {@code accept} calls and, for caller sinks, turns a {@code RuntimeException} thrown by a callback
     * into {@code SINK_CALLBACK_FAILED} (cause preserved); {@code abort} never throws (its failure is suppressed into
     * the primary one).
     */
    private static final class Guard implements RecordSink {
        final RecordSink s;
        final boolean caller;
        long accepted;

        Guard(RecordSink s, boolean caller) {
            this.s = s;
            this.caller = caller;
        }

        private RuntimeException wrap(String what, RuntimeException e) {
            if (!caller || e instanceof XmlException) {
                return e;
            }
            return new XmlException(XmlErrorCode.SINK_CALLBACK_FAILED, "sink " + what + " failed: " + e, XmlLocation.UNKNOWN, -1, e);
        }

        @Override
        public void open(OutputShape shape) {
            try {
                s.open(shape);
            } catch (RuntimeException e) {
                throw wrap("open", e);
            }
        }

        @Override
        public void accept(RecordView record) {
            try {
                s.accept(record);
            } catch (RuntimeException e) {
                throw wrap("accept", e);
            }
            accepted++;
        }

        @Override
        public void finish() {
            try {
                s.finish();
            } catch (RuntimeException e) {
                throw wrap("finish", e);
            }
        }

        void abort(RuntimeException primary) {
            try {
                s.abort(primary instanceof XmlException x ? x : null);
            } catch (RuntimeException | Error e) {
                primary.addSuppressed(e);
            }
        }

        @Override
        public void abort(XmlException cause) {
            if (cause != null) {
                abort((RuntimeException) cause);
                return;
            }
            try {
                s.abort(null);
            } catch (RuntimeException | Error ignored) {
                // abort never throws
            }
        }
    }

    private static CursorImpl engine(XmlCursor c) {
        if (!(c instanceof CursorImpl ci)) {
            throw new IllegalArgumentException("transforms run on engine cursors (XmlEngine.open)");
        }
        return ci;
    }

    /**
     * Checks variable bindings against this plan before any input is read (the shared query/transform/rewrite contract):
     * throws {@code QUERY_VARIABLE} or {@code QUERY_LIMIT}.
     */
    public void checkBindings(Bindings b) {
        check(b);
    }

    private Map<String, Object> check(Bindings b) {
        return io.github.xmlith.query.internal.VariableCheck.check(variables(), b, record != null ? record.queryLimits()
                : io.github.xmlith.query.QueryLimits.defaults());
    }


    private String render() {
        StringBuilder b = new StringBuilder("Native transform plan (transform DSL; not XSLT)\n");
        b.append("  kind: ").append(kind).append(kind == Kind.RECORD ? " -> " + format : " -> XML").append('\n');
        b.append("  strategy: ").append(strategy).append('\n');
        if (kind == Kind.REWRITE) {
            b.append("  reasons:\n    - rule S1: one forward pass; rules decided at each start tag (attribute-only filters)\n");
            b.append("  rules:\n");
            for (RewriteCompiler.Rule r : rules) {
                b.append("    - ").append(r.text).append('\n');
            }
            b.append("  copied: elements, attributes, namespace declarations, text, CDATA")
                    .append(rewrite.droppingComments() ? "" : ", comments").append(rewrite.droppingProcessingInstructions() ? "" : ", PIs")
                    .append(" (document order; mixed content preserved)\n");
            b.append("  removed subtrees: consumed by the parser with full well-formedness checking (observed event by event when "
                    + "validated)\n");
        } else {
            b.append("  reasons:\n    - rule B3: each record's captured values (not the record) are held until its end tag, where "
                    + "validation, structural checks and the filter decide it\n");
            b.append("  records: ").append(record.recordPath()).append('\n');
            if (program.filter != null) {
                b.append("  filter: [").append(program.filter.canonical).append("] (after validation and the record's structural checks; "
                        + "never ahead of validation)\n");
            }
            b.append("  output shape: ").append(program.shape).append('\n');
            b.append("  required values: ");
            boolean first = true;
            for (RProgram.Slot s : program.slots) {
                b.append(first ? "" : ", ").append(s.output ? s.name + "=" : "(expr) ").append(s.path);
                first = false;
            }
            b.append('\n');
            b.append("  conversion: converter profile v2 per FieldType; on error ").append(program.onError).append('\n');
            b.append("  lossy rules: ").append(program.lossyRules.isEmpty() ? "none" : String.join("; ", program.lossyRules)).append('\n');
            if (format == Format.CSV) {
                b.append("  csv: ").append(options).append(program.explodeGroup >= 0 ? ", exploded group " + program.groups.get(
                        program.explodeGroup).name : "").append('\n');
            } else if (options != null) {
                b.append("  ").append(format.name().toLowerCase()).append(": ").append(options).append('\n');
            }
            b.append("  pushdown: subtrees with no captured value are skipped by the parser with full checking (consumed event by "
                    + "event when validated)\n");
        }
        b.append("  validation: well-formedness of the whole document, always; schema obligations attached by the pipeline\n");
        b.append("  index: not required\n");
        return b.toString();
    }
}
