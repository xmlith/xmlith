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
package io.github.xmlith.transform.internal;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.function.Function;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.query.internal.NameTest;
import io.github.xmlith.query.internal.RunMemory;
import io.github.xmlith.transform.ParallelHooks;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RunControl;

/**
 * Parallel record execution. The calling thread is the single structural authority: it parses the whole
 * document with the blocking cursor, seals every record matched by the plan's record path as an owned fragment (bytes,
 * ordinal, absolute offset, line/column, in-scope namespaces) into bounded batches and dispatches them under byte
 * credits. A fixed pool of workers re-parses each fragment with its own parser workspace and runs the unchanged
 * {@link RecordRun} with its own hook and fragment writer. Results are merged under one lock: in document order
 * (default, reorder buffer bounded by the same credits) or in completion order. Workers never block on output, so the
 * batch the merger waits for is always queued, running or done (no reorder deadlock). The first failure in document
 * order wins; nothing after it is written.
 */
public final class ParallelRun {
    private static final Batch POISON = new Batch(-1, 0);
    /** Test hooks: a worker throws on this record ordinal / sleeps this many ms on this ordinal (-1 = off). */
    public static volatile long testFailOrdinal = -1;
    public static volatile long testDelayOrdinal = -1;
    public static volatile long testDelayMillis;
    /** Benchmark hook (P8 scanner ceiling): the coordinator seals and drops records; no worker runs. */
    public static volatile boolean benchCoordinatorOnly;

    private final RProgram p;
    private final CursorImpl coord;
    private final Map<String, Object> vars;
    private final Serializer merger;
    private final ParallelHooks hooks;
    private final ParallelOptions o;
    private final XmlLimits workerLimits;
    private final long workerRunBytes;
    private final RunControl control;
    private final Function<OutputStream, RecordSink> workerSinks;
    private final Credit credit;
    private final BlockingQueue<Batch> queue;
    private final Object lock = new Object();
    private final TreeMap<Long, Result> pending = new TreeMap<>();
    private long nextSeq;
    private volatile boolean stopped;
    /** The open record's bytes copied at the coordinator's failure (before the window was released). */
    private byte[] captured;
    private XmlException failure;
    private Throwable fatal;
    // merged counters
    public long seen;
    public long filtered;
    public long rejected;
    public long emitted;
    public long typeMismatches;
    public long batches;
    public XmlException firstRejection;
    public long workerHighWater;
    public long reorderHighWater;
    private long lastRejectionSeq = Long.MAX_VALUE;
    /** Nanoseconds the coordinator spent waiting for credits (backpressure evidence). */
    public long coordinatorWaitNanos;

    public ParallelRun(RProgram p, CursorImpl coord, Map<String, Object> vars, Serializer merger, ParallelHooks hooks, ParallelOptions o,
            XmlLimits limits, RunControl control, Function<OutputStream, RecordSink> workerSinks) {
        this.p = p;
        this.coord = coord;
        this.vars = vars;
        this.merger = merger;
        this.hooks = hooks;
        this.o = o;
        this.workerLimits = limits.toBuilder().maxWorkingMemoryBytes(Math.max(64 * 1024, o.workerMemoryBytes() / 2)).build();
        this.workerRunBytes = o.workerMemoryBytes() - workerLimits.maxWorkingMemoryBytes();
        this.control = control;
        this.workerSinks = workerSinks;
        this.credit = new Credit(o.creditBytes());
        this.queue = new ArrayBlockingQueue<>(2 * o.workers() + 2);
    }

    /** The configuration's total memory bound (checked against the execution budget before start). */
    public static long requiredBytes(ParallelOptions o, XmlLimits limits) {
        return limits.maxWorkingMemoryBytes() + (long) o.workers() * o.workerMemoryBytes() + o.creditBytes() + 2L * ByteOut.CAPACITY;
    }

    public long creditHighWater() {
        return credit.hw;
    }


    static final class Batch {
        final long seq;
        byte[] arena;
        int used;
        int n;
        int[] off;
        int[] len;
        long[] ordinal;
        long[] abs;
        long[] line;
        long[] col;
        String[][] ns;
        boolean partial;

        Batch(long seq, int cap) {
            this.seq = seq;
            this.arena = new byte[Math.max(16, cap)];
            this.off = new int[8];
            this.len = new int[8];
            this.ordinal = new long[8];
            this.abs = new long[8];
            this.line = new long[8];
            this.col = new long[8];
            this.ns = new String[8][];
        }

        void add(Parser cp, long from, long to, long ord, XmlLocation l, String[] context) {
            int length = (int) (to - from);
            if (used + length > arena.length) {
                arena = Arrays.copyOf(arena, Math.max(used + length, arena.length * 2));
            }
            if (n == off.length) {
                int c = n * 2;
                off = Arrays.copyOf(off, c);
                len = Arrays.copyOf(len, c);
                ordinal = Arrays.copyOf(ordinal, c);
                abs = Arrays.copyOf(abs, c);
                line = Arrays.copyOf(line, c);
                col = Arrays.copyOf(col, c);
                ns = Arrays.copyOf(ns, c);
            }
            cp.copyWindow(from, to, arena, used);
            off[n] = used;
            len[n] = length;
            ordinal[n] = ord;
            abs[n] = from;
            line[n] = l.line();
            col[n] = l.column();
            ns[n] = context;
            used += length;
            n++;
        }

        long creditBytes() {
            return arena.length + 64L * off.length;
        }

        void addCopy(byte[] src, int length, long from, long ord, XmlLocation l, String[] context) {
            if (used + length > arena.length) {
                arena = Arrays.copyOf(arena, Math.max(used + length, arena.length * 2));
            }
            System.arraycopy(src, 0, arena, used, length);
            off[n] = used;
            len[n] = length;
            ordinal[n] = ord;
            abs[n] = from;
            line[n] = l.line();
            col[n] = l.column();
            ns[n] = context;
            used += length;
            n++;
        }
    }

    static final class Result {
        final long seq;
        byte[] bytes;
        long seen;
        long filtered;
        long rejected;
        long emitted;
        long mismatches;
        XmlException firstRejection;
        Object[] outcomes;
        long[] ordinals;
        int processed;
        XmlException failure;
        long credit;
        // cumulative per-record counters relative to the batch start (cut points for an in-batch stop)
        long[] seenAt;
        long[] filteredAt;
        long[] rejectedAt;
        long[] emittedAt;
        long[] mismatchAt;
        long[] bytesAt;
        /** The batch is the partial record at a structural failure: only a validation stop may win over it. */
        boolean partial;

        Result(long seq) {
            this.seq = seq;
        }
    }

    /** Byte credits: queued record bytes plus result bytes not yet written. */
    static final class Credit {
        final long cap;
        long used;
        long hw;
        boolean stop;

        Credit(long cap) {
            this.cap = cap;
        }

        synchronized void acquire(long n) throws InterruptedException {
            while (!stop && used > 0 && used + n > cap) {
                wait();
            }
            used += n;
            hw = Math.max(hw, used);
        }

        synchronized void add(long n) {
            used += n;
            hw = Math.max(hw, used);
        }

        synchronized void release(long n) {
            used -= n;
            notifyAll();
        }

        synchronized void stop() {
            stop = true;
            notifyAll();
        }
    }

    private void cancelled() {
        synchronized (lock) {
            if (fatal == null) {
                fatal = new XmlException(XmlErrorCode.CANCELLED, "run cancelled", XmlLocation.UNKNOWN);
            }
        }
        stopped = true;
        credit.stop();
    }


    /** Runs the coordinator on the calling thread; throws the run's failure (first in document order). */
    public void run() {
        List<Thread> workers = new ArrayList<>();
        Worker[] ws = new Worker[o.workers()];
        for (int i = 0; i < ws.length; i++) {
            ws[i] = new Worker();
            Thread t = new Thread(ws[i], "xmlith-worker-" + i);
            t.setDaemon(true);
            workers.add(t);
        }
        for (Thread t : workers) {
            t.start();
        }
        XmlException coordFailure = null;
        RuntimeException unexpected = null;
        boolean interrupted = false;
        try {
            coordinate();
        } catch (XmlException e) {
            coordFailure = e;
        } catch (InterruptedException e) {
            interrupted = true;
            coordFailure = new XmlException(XmlErrorCode.CANCELLED, "coordinator interrupted", XmlLocation.UNKNOWN);
        } catch (RuntimeException e) {
            unexpected = e;
        } finally {
            // a structural failure stops dispatch only: every dispatched record precedes it and is still processed and
            // merged (the sequential run processed them too); cancellation and unexpected failures stop the workers
            if (unexpected != null || coordFailure != null && coordFailure.code() == XmlErrorCode.CANCELLED) {
                stopped = true;
                credit.stop();
            }
            for (int i = 0; i < ws.length; i++) {
                boolean put = false;
                while (!put) {
                    try {
                        queue.put(POISON);
                        put = true;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            }
            for (Thread t : workers) {
                boolean joined = false;
                while (!joined) {
                    try {
                        t.join();
                        joined = true;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            }
            for (Worker w : ws) {
                workerHighWater += w.highWater;
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (fatal == null && unexpected == null && control != null && control.cancelled()) {
            // requested while the workers drained after the parse: nothing may be published
            fatal = new XmlException(XmlErrorCode.CANCELLED, "run cancelled", XmlLocation.UNKNOWN);
        }
        if (fatal instanceof Error err) {
            throw err;
        }
        if (fatal instanceof RuntimeException re) {
            throw re;
        }
        if (unexpected != null) {
            throw unexpected;
        }
        synchronized (lock) {
            // every dispatched record precedes the coordinator's failure: a record failure among them wins
            if (failure != null) {
                throw failure;
            }
        }
        if (coordFailure != null) {
            throw coordFailure;
        }
    }

    private void coordinate() throws InterruptedException {
        CursorImpl c = coord;
        Parser cp = c.parser();
        NameTest[] steps = p.recordSteps;
        int depth = 0;
        int matched = 0;
        long ordinal = 0;
        long seq = 0;
        long epoch = Long.MIN_VALUE;
        String[] context = null;
        Batch b = new Batch(seq, Math.min(o.batchBytes(), 64 * 1024));
        long maxRecord = c.maxRecordBytes();
        long openFrom = -1;
        XmlLocation openAt = null;
        long[] open = {-1};
        c.onLeaseEndCapture(() -> {
            if (open[0] >= 0 && cp.windowEndOffset() > open[0]) {
                long end = cp.windowEndOffset();
                byte[] t = new byte[(int) Math.min(Integer.MAX_VALUE - 16, end - open[0])];
                cp.copyWindow(open[0], open[0] + t.length, t, 0);
                captured = t;
            }
        });
        try {
        for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
            if (stopped) {
                return;
            }
            if (control != null && control.cancelled()) {
                throw new XmlException(XmlErrorCode.CANCELLED, "run cancelled", c.location());
            }
            if (e == XmlEvent.START_ELEMENT) {
                if (depth == matched && matched < steps.length && is(steps[matched], c)) {
                    matched++;
                    depth++;
                    if (matched == steps.length) {
                        long from = c.eventStartOffset();
                        XmlLocation l = c.location();
                        if (cp.scopeEpoch() != epoch) {
                            epoch = cp.scopeEpoch();
                            context = cp.inScopeNamespaces();
                        }
                        cp.pin(from);
                        openFrom = from;
                        openAt = l;
                        open[0] = from;
                        try {
                            c.skipSubtree(); // the authoritative parse of the whole record (well-formedness, namespaces, limits)
                            long to = cp.consumedOffset();
                            if (to - from > maxRecord) {
                                throw new XmlException(XmlErrorCode.RECORD_SIZE_LIMIT, "record " + ordinal + " exceeds maxRecordBytes "
                                        + maxRecord, l, maxRecord, null);
                            }
                            b.add(cp, from, to, ordinal++, l, context);
                        } finally {
                            cp.unpin();
                        }
                        openFrom = -1;
                        open[0] = -1;
                        matched--;
                        depth--;
                        if (b.n >= o.batchRecords() || b.used >= o.batchBytes()) {
                            dispatch(b);
                            b = new Batch(++seq, Math.min(o.batchBytes(), 64 * 1024));
                        }
                    }
                } else {
                    c.skipSubtree(); // not on the record path: checked by the parser
                }
            } else if (e == XmlEvent.END_ELEMENT) {
                if (matched == depth) {
                    matched--;
                }
                depth--;
            }
        }
        } catch (XmlException x) {
            // records sealed before the failure are processed and merged as in the sequential run; a record open at the
            // failure is dispatched as a partial record so that a validation error earlier in it still wins
            if (x.code() != XmlErrorCode.CANCELLED && x.code() != XmlErrorCode.RECORD_SIZE_LIMIT) {
                if (b.n > 0) {
                    dispatch(b);
                    b = new Batch(++seq, 1024);
                }
                long at = x.location().byteOffset();
                byte[] tail = captured;
                if (openFrom >= 0 && tail != null && at > openFrom && at - openFrom <= tail.length) {
                    b.addCopy(tail, (int) (at - openFrom), openFrom, ordinal, openAt, context);
                    b.partial = true;
                    dispatch(b);
                }
            }
            throw x;
        }
        if (b.n > 0) {
            dispatch(b);
        }
    }

    private static boolean is(NameTest t, CursorImpl c) {
        return (t.local == null || t.local.equals(c.localName())) && (t.uri == null || t.uri.equals(c.namespaceUri()));
    }

    private void dispatch(Batch b) throws InterruptedException {
        if (benchCoordinatorOnly) {
            batches++;
            return;
        }
        long t0 = System.nanoTime();
        credit.acquire(b.creditBytes());
        if (stopped) {
            coordinatorWaitNanos += System.nanoTime() - t0;
            credit.release(b.creditBytes());
            return;
        }
        queue.put(b); // a full hand-off queue (workers stalled by a slow sink) is backpressure too
        coordinatorWaitNanos += System.nanoTime() - t0;
        batches++;
    }


    private final class Worker implements Runnable, CursorImpl.LeaseOwner {
        Parser workspace;
        RecordRun run;
        Serializer sink;
        final ChunkBuffer out = new ChunkBuffer();
        ParallelHooks.WorkerHook hook;
        RunMemory mem;
        long highWater;

        @Override
        public void leaseEnded(Parser parser, boolean poisoned) {
            try {
                parser.endLease();
            } catch (RuntimeException e) {
                poisoned = true;
            }
            workspace = poisoned ? null : parser;
        }

        @Override
        public void run() {
            try {
                for (;;) {
                    Batch b = queue.take();
                    if (b == POISON) {
                        return;
                    }
                    if (!stopped && control != null && control.cancelled()) {
                        cancelled(); // workers observe cancellation between batches
                    }
                    if (stopped) {
                        credit.release(b.creditBytes());
                        continue;
                    }
                    Result r = process(b);
                    submit(r);
                }
            } catch (Throwable t) {
                synchronized (lock) {
                    if (fatal == null) {
                        fatal = t;
                    }
                }
                stopped = true;
                credit.stop();
                drain();
            } finally {
                if (hook != null) {
                    highWater = Math.max(highWater, hook.memoryHighWater());
                    hook.close();
                }
                if (mem != null) {
                    highWater += mem.highWater();
                    mem.release();
                }
            }
        }

        private void drain() {
            for (;;) {
                Batch b;
                try {
                    b = queue.take();
                } catch (InterruptedException e) {
                    return;
                }
                if (b == POISON) {
                    return;
                }
                credit.release(b.creditBytes());
            }
        }

        private CursorImpl cursor(Batch b, int i) {
            Parser w = workspace;
            workspace = null;
            if (w == null) {
                w = Parser.fragment(workerLimits, b.arena, b.off[i], b.len[i], b.abs[i], b.line[i], b.col[i], b.ns[i]);
                if (run != null) {
                    run.resetResolution(); // a replaced workspace has fresh name tables
                }
            } else {
                w.resetFragment(b.arena, b.off[i], b.len[i], b.abs[i], b.line[i], b.col[i], b.ns[i]);
            }
            return new CursorImpl(w, this);
        }

        private Result process(Batch b) {
            Result r = new Result(b.seq);
            r.partial = b.partial;
            r.seenAt = new long[b.n];
            r.filteredAt = new long[b.n];
            r.rejectedAt = new long[b.n];
            r.emittedAt = new long[b.n];
            r.mismatchAt = new long[b.n];
            r.bytesAt = new long[b.n];
            long p0 = -1;
            r.credit = b.creditBytes();
            r.outcomes = hooks == null ? null : new Object[b.n];
            r.ordinals = Arrays.copyOf(b.ordinal, b.n);
            long s0 = -1;
            long f0 = 0;
            long j0 = 0;
            long e0 = 0;
            long m0 = 0;
            for (int i = 0; i < b.n; i++) {
                if (stopped) {
                    break;
                }
                CursorImpl fc = cursor(b, i);
                try {
                    if (run == null) {
                        mem = RunMemory.of(new MemoryBudget(workerRunBytes));
                        if (hooks != null) {
                            hook = hooks.newWorker();
                        }
                        sink = (Serializer) workerSinks.apply(out);
                        sink.fragmentMode();
                        sink.attach(mem);
                        run = new RecordRun(p, fc, hook, (RecordSink) sink, mem, vars);
                        run.openWorker();
                    }
                    if (s0 < 0) {
                        s0 = run.seen;
                        f0 = run.filtered;
                        j0 = run.rejected;
                        e0 = run.emitted;
                        m0 = run.typeMismatches;
                        p0 = sink.bytesProduced();
                        sink.beginBatch();
                    }
                    if (hook != null) {
                        hook.bind(fc);
                    }
                    if (b.ordinal[i] == testFailOrdinal) {
                        throw new IllegalStateException("injected worker failure at record " + b.ordinal[i]);
                    }
                    if (b.ordinal[i] == testDelayOrdinal) {
                        try {
                            Thread.sleep(testDelayMillis);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    run.runFragment(fc, b.ordinal[i]);
                    if (hook != null) {
                        r.outcomes[i] = hook.takeOutcome();
                    }
                    r.seenAt[i] = run.seen - s0;
                    r.filteredAt[i] = run.filtered - f0;
                    r.rejectedAt[i] = run.rejected - j0;
                    r.emittedAt[i] = run.emitted - e0;
                    r.mismatchAt[i] = run.typeMismatches - m0;
                    r.bytesAt[i] = sink.bytesProduced() - p0;
                    r.processed = i + 1;
                } catch (XmlException x) {
                    r.failure = x;
                    r.processed = i;
                    if (hook != null) {
                        r.outcomes[i] = hook.takeOutcome();
                    }
                    break;
                } catch (RuntimeException e) {
                    XmlException x = hook == null ? null : hook.stopped(e);
                    if (x == null) {
                        throw e;
                    }
                    r.failure = x;
                    r.processed = i;
                    r.outcomes[i] = hook.takeOutcome();
                    break;
                } finally {
                    fc.close();
                }
            }
            if (run != null && s0 >= 0) {
                sink.flushOutput();
                r.seen = run.seen - s0;
                r.filtered = run.filtered - f0;
                r.rejected = run.rejected - j0;
                r.emitted = run.emitted - e0;
                r.mismatches = run.typeMismatches - m0;
                r.firstRejection = run.firstRejection;
            }
            r.bytes = out.take();
            return r;
        }
    }

    /** A growable in-memory output for one batch fragment. */
    static final class ChunkBuffer extends ByteArrayOutputStream {
        ChunkBuffer() {
            super(64 * 1024);
        }

        byte[] take() {
            byte[] b = toByteArray();
            reset();
            return b;
        }
    }


    private void submit(Result r) {
        credit.add(r.bytes.length);
        synchronized (lock) {
            if (o.ordered()) {
                pending.put(r.seq, r);
                long held = 0;
                for (Result x : pending.values()) {
                    held += x.bytes.length;
                }
                reorderHighWater = Math.max(reorderHighWater, held);
                Result next;
                while ((next = pending.remove(nextSeq)) != null) {
                    write(next);
                    nextSeq++;
                }
            } else {
                write(r);
            }
        }
    }

    /** Writes one batch result (under the lock). */
    private void write(Result r) {
        try {
            if (failure != null || fatal != null) {
                return;
            }
            if (r.partial) {
                // the record open at a structural failure: its validation errors count; a validation stop wins over the
                // structural failure (the sequential validator saw those events first); its own parse error does not
                if (hooks != null && r.outcomes[0] != null) {
                    XmlException stop = hooks.merge(r.ordinals[0], r.outcomes[0]);
                    if (stop != null) {
                        fail(stop);
                    }
                }
                seen++;
                return;
            }
            int n = r.processed;
            int last = r.failure != null ? n : n - 1; // the failing record also merges its outcome
            int stopAt = -1;
            XmlException stop = null;
            for (int i = 0; i <= last && hooks != null; i++) {
                stop = hooks.merge(r.ordinals[i], r.outcomes[i]);
                if (stop != null) {
                    stopAt = i;
                    break;
                }
            }
            if (stopAt >= 0 && stopAt < n) {
                // a stop inside the batch (error limit, fail-fast decided by the merged order): the sequential run stopped
                // in record stopAt: it was seen, nothing of it or after it was written
                int k = stopAt;
                long cutBytes = k == 0 ? 0 : r.bytesAt[k - 1];
                long cutEmitted = k == 0 ? 0 : r.emittedAt[k - 1];
                appendCut(r, (int) cutBytes, cutEmitted);
                seen += (k == 0 ? 0 : r.seenAt[k - 1]) + 1;
                filtered += k == 0 ? 0 : r.filteredAt[k - 1];
                rejected += k == 0 ? 0 : r.rejectedAt[k - 1];
                emitted += cutEmitted;
                typeMismatches += k == 0 ? 0 : r.mismatchAt[k - 1];
                fail(stop);
                return;
            }
            appendCut(r, r.bytes.length, r.emitted);
            batches(r);
            if (stop != null) {
                fail(stop);
            }
            if (r.failure != null) {
                fail(r.failure);
            }
        } finally {
            credit.release(r.credit + r.bytes.length);
        }
    }

    private void appendCut(Result r, int len, long records) {
        if (failure != null) {
            return;
        }
        try {
            merger.appendFragment(r.bytes, 0, len, records);
        } catch (XmlException x) {
            fail(x);
        }
    }

    private void batches(Result r) {
        seen += r.seen;
        filtered += r.filtered;
        rejected += r.rejected;
        emitted += r.emitted;
        typeMismatches += r.mismatches;
        if (r.firstRejection != null && (firstRejection == null || r.seq < lastRejectionSeq)) {
            if (firstRejection == null) {
                firstRejection = r.firstRejection;
                lastRejectionSeq = r.seq;
            }
        }
    }

    private void fail(XmlException x) {
        if (failure == null) {
            failure = x;
        }
        stopped = true;
        credit.stop();
    }
}
