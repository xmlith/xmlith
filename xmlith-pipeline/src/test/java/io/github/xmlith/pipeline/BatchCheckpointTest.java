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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.ValidationOptions;

/**
 * BATCH publication, checkpoints and replay-from-start recovery: deterministic failure injection at every
 * crash point, identity and integrity mismatches, reconciliation of uncertain commits, at-least-once and idempotent
 * sinks. Real process kills are in {@code BatchProcessKillTest}.
 */
class BatchCheckpointTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.of("f", "urn:feed", "x", "urn:x");

    static TransformPlan plan() {
        return Transform.records("/f:feed/f:item", NS).variables(Variables.none().decimal("min")).filter("f:amount > $min")
                .required("id", "@id", FieldType.LONG).field("name", "f:name", FieldType.STRING).field("amount", "f:amount",
                        FieldType.DECIMAL).toNdjson();
    }

    static final Bindings B = Bindings.none().with("min", 100);

    static PipelineOptions opts() {
        return PipelineOptions.staged().withBindings(B);
    }

    @AfterEach
    void reset() {
        Checkpoint.crashHook = null;
    }

    static Path input(Path dir, int n) throws IOException {
        Path in = dir.resolve("in.xml");
        Files.writeString(in, ParallelTest.feed(n, 11));
        return in;
    }

    /** The uninterrupted reference output (one NDJSON stream). */
    static byte[] reference(Path in) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(E, plan(), XmlSource.path(in), OutputTarget.stream(bo), opts());
        assertTrue(r.committed());
        return bo.toByteArray();
    }

    static byte[] concat(Path out) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (Stream<Path> s = Files.list(out)) {
            for (Path p : s.filter(p -> p.getFileName().toString().startsWith("part-")).sorted().toList()) {
                bo.write(Files.readAllBytes(p));
            }
        }
        return bo.toByteArray();
    }

    static long count(Path dir, String glob) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileSystem().getPathMatcher("glob:" + glob).matches(p.getFileName())).count();
        }
    }

    static BatchReport batches(Path in, Path out, PipelineOptions o, long n) {
        return Pipeline.runBatches(E, plan(), XmlSource.path(in), new FileBatchSink(out, "ndjson"), o, BatchOptions.of(n,
                BatchOptions.sidecar(out)));
    }

    @Test
    void batchManifestFormatIdentifierIsUnchanged(@TempDir Path dir) throws Exception {
        // The persisted manifest format keeps its original identifier after the package rename.
        Path in = input(dir, 10);
        Path out = dir.resolve("out");
        assertTrue(batches(in, out, opts(), 300).complete());
        assertTrue(Files.readString(out.resolve(FileBatchSink.MANIFEST)).startsWith("{\"format\":\"xmlengine-batches\","));
    }

    @Test
    void completeRunEqualsTheSequentialOutput(@TempDir Path dir) throws Exception {
        Path in = input(dir, 2500);
        Path out = dir.resolve("out");
        BatchReport r = batches(in, out, opts(), 300);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertArrayEquals(reference(in), concat(out));
        long parts = (r.emitted() + 299) / 300;
        assertEquals(parts, r.batchesCommitted());
        assertEquals(parts, count(out, "part-*.ndjson"));
        assertTrue(Files.exists(out.resolve(FileBatchSink.MANIFEST)));
        assertEquals("COMPLETE", Checkpoint.read(BatchOptions.sidecar(out)).get("status"));
        assertEquals(BatchSink.Guarantee.IDEMPOTENT, r.guarantee());
        // duplicate replay of a complete run publishes nothing
        BatchReport again = batches(in, out, opts(), 300);
        assertTrue(again.complete());
        assertEquals(0, again.batchesCommitted());
        assertArrayEquals(reference(in), concat(out));
    }

    static final String[] POINTS = {"before-sink-commit", "part-staged", "part-published", "after-sink-commit", "checkpoint-temp-written",
        "checkpoint-renamed", "after-checkpoint", "before-complete", "complete-staged", "after-complete", "after-complete-checkpoint"};

    @Test
    void everyInjectedCrashPointRecoversWithoutLossOrDuplicates(@TempDir Path dir) throws Exception {
        Path in = input(dir, 1800);
        byte[] ref = reference(in);
        int scenarios = 0;
        for (String point : POINTS) {
            for (int nth : new int[] {1, 3}) {
                Path out = dir.resolve("o-" + point + "-" + nth);
                AtomicInteger seen = new AtomicInteger();
                Checkpoint.crashHook = p -> {
                    if (p.equals(point) && seen.incrementAndGet() == nth) {
                        throw new IllegalStateException("injected crash at " + p + " #" + nth);
                    }
                };
                BatchReport first;
                try {
                    first = batches(in, out, opts(), 250);
                } catch (RuntimeException e) {
                    first = null; // a crash outside the record traversal propagates like a process death would end it
                }
                Checkpoint.crashHook = null;
                if (first != null && first.complete() && seen.get() < nth) {
                    continue; // fewer occurrences than nth (for example the complete-phase points)
                }
                BatchReport second = batches(in, out, opts(), 250);
                assertTrue(second.complete(), point + "#" + nth + ": " + second.failure());
                assertArrayEquals(ref, concat(out), "no lost or duplicated record after " + point + "#" + nth);
                assertEquals(0, count(out, ".part-*.staging"), "no staging leftovers");
                assertTrue(Files.exists(out.resolve(FileBatchSink.MANIFEST)));
                scenarios++;
            }
        }
        assertTrue(scenarios >= 15, "crash scenarios exercised: " + scenarios);
    }

    @Test
    void mismatchesAreRejectedBeforeAnythingIsWritten(@TempDir Path dir) throws Exception {
        Path in = input(dir, 1200);
        Path out = dir.resolve("out");
        Path ck = BatchOptions.sidecar(out);
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                throw new IllegalStateException("stop after the first batch");
            }
        };
        assertFalse(batches(in, out, opts(), 200).complete());
        Checkpoint.crashHook = null;
        byte[] cp = Files.readAllBytes(ck.resolve(Checkpoint.FILE));
        long parts = count(out, "part-*");
        List<Runnable> changes = new ArrayList<>();
        // changed plan, bindings, schema/policy, batch size, sink
        changes.add(() -> Pipeline.runBatches(E, Transform.records("/f:feed/f:item", NS).required("id", "@id", FieldType.LONG).toNdjson(),
                XmlSource.path(in), new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), BatchOptions.of(200, ck)));
        changes.add(() -> Pipeline.runBatches(E, plan(), XmlSource.path(in), new FileBatchSink(out, "ndjson"), PipelineOptions.staged()
                .withBindings(Bindings.none().with("min", 101)), BatchOptions.of(200, ck)));
        changes.add(() -> Pipeline.runBatches(E, plan(), XmlSource.path(in), new FileBatchSink(out, "ndjson"), opts().validate(
                ParallelTest.SCHEMA, ValidationOptions.failFast()), BatchOptions.of(200, ck)));
        changes.add(() -> Pipeline.runBatches(E, plan(), XmlSource.path(in), new FileBatchSink(out, "ndjson"), opts(), BatchOptions.of(201,
                ck)));
        changes.add(() -> Pipeline.runBatches(E, plan(), XmlSource.path(in), new FileBatchSink(dir.resolve("other"), "ndjson"), opts(),
                BatchOptions.of(200, ck)));
        for (int ci = 0; ci < changes.size(); ci++) {
            Runnable c = changes.get(ci);
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, c::run, "change " + ci).code());
            assertEquals(parts, count(out, "part-*"));
            assertArrayEquals(cp, Files.readAllBytes(ck.resolve(Checkpoint.FILE)), "checkpoint untouched");
        }
        // changed source (same size, one byte)
        byte[] src = Files.readAllBytes(in);
        byte[] changed = src.clone();
        int k = new String(changed, StandardCharsets.ISO_8859_1).lastIndexOf("n1");
        changed[k + 1] = '2';
        Files.write(in, changed);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> batches(in, out, opts(), 200)).code());
        Files.write(in, src);
        // torn, corrupt, foreign and impossible checkpoints
        Path f = ck.resolve(Checkpoint.FILE);
        Files.write(f, java.util.Arrays.copyOf(cp, cp.length / 2));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> batches(in, out, opts(), 200)).code(), "torn");
        byte[] corrupt = cp.clone();
        corrupt[40] ^= 1;
        Files.write(f, corrupt);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> batches(in, out, opts(), 200)).code(), "corrupt");
        Files.writeString(f, "{\"format\":\"something-else\"}");
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> batches(in, out, opts(), 200)).code(), "foreign");
        Checkpoint imp = new Checkpoint();
        String text = new String(cp, StandardCharsets.US_ASCII);
        for (String field : List.of("source.path", "source.length", "source.sha256", "profile", "plan", "output", "bindings", "schema", "policy",
                "sink", "guarantee", "batchRecords", "runId")) {
            int a = text.indexOf("\"" + field + "\":\"") + field.length() + 4;
            imp.put(field, text.substring(a, text.indexOf('"', a)));
        }
        imp.put("status", "RUNNING").put("lastBatch", 99_999).put("committedRecords", 5).put("chain", "x").put("updated", "now");
        imp.write(ck);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> batches(in, out, opts(), 200)).code(),
                "impossible values with a valid checksum");
        // the original checkpoint resumes and completes
        Files.write(f, cp);
        BatchReport ok = batches(in, out, opts(), 200);
        assertTrue(ok.complete(), String.valueOf(ok.failure()));
        assertTrue(ok.resumed());
        assertArrayEquals(reference(in), concat(out));
    }

    @Test
    void tamperedOrStalePartialOutput(@TempDir Path dir) throws Exception {
        Path in = input(dir, 1500);
        Path out = dir.resolve("out");
        AtomicInteger n = new AtomicInteger();
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint") && n.incrementAndGet() == 3) {
                throw new IllegalStateException("stop");
            }
        };
        assertFalse(batches(in, out, opts(), 200).complete());
        Checkpoint.crashHook = null;
        Files.writeString(out.resolve(".part-00000003.ndjson.123.staging"), "half a part");
        // a committed (skipped) part was tampered with: completion verifies the chain and refuses
        Path p0 = out.resolve("part-00000000.ndjson");
        byte[] good = Files.readAllBytes(p0);
        Files.writeString(p0, "tampered\n");
        BatchReport t = batches(in, out, opts(), 200);
        assertFalse(t.complete());
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, t.failure().code());
        assertFalse(Files.exists(out.resolve(FileBatchSink.MANIFEST)), "never complete over tampered parts");
        assertEquals(0, count(out, ".part-*.staging"), "stale staging removed");
        Files.write(p0, good);
        BatchReport ok = batches(in, out, opts(), 200);
        assertTrue(ok.complete(), String.valueOf(ok.failure()));
        assertArrayEquals(reference(in), concat(out));
    }

    /** An in-memory sink (keys -> content) that can fail its acknowledgement and answer UNKNOWN. */
    static final class MemorySink implements BatchSink {
        final Guarantee g;
        final Map<String, String> committed = new ConcurrentHashMap<>();
        final List<String> commits = new ArrayList<>();
        int failAckAt = -1;
        boolean unknown;
        boolean complete;

        MemorySink(Guarantee g) {
            this.g = g;
        }

        public Guarantee guarantee() {
            return g;
        }

        public String identity() {
            return "memory:test";
        }

        public void open(OutputShape s, Run run) {
        }

        public java.io.OutputStream begin(BatchId id) {
            return java.io.OutputStream.nullOutputStream();
        }

        public void discard(BatchId id) {
        }

        public void close() {
        }

        public void commit(BatchId id, long len, String sha) {
            committed.put(id.key(), sha);
            commits.add(id.index() + ":" + id.key());
            if (commits.size() == failAckAt) {
                throw new IllegalStateException("acknowledgement lost after the commit");
            }
        }

        public Committed committed(BatchId id, String sha) {
            if (unknown) {
                return Committed.UNKNOWN;
            }
            String s = committed.get(id.key());
            return s == null ? Committed.NO : s.equals(sha) ? Committed.YES : Committed.UNKNOWN;
        }

        public void complete(long batches, long records, String chain) {
            complete = true;
        }

        public Committed completed(long batches, long records, String chain) {
            return complete ? Committed.YES : Committed.NO;
        }

        public void abort(XmlException e) {
        }
    }

    @Test
    void uncertainCommitsAreReconciledOrRefused(@TempDir Path dir) throws Exception {
        Path in = input(dir, 1500);
        // idempotent sink: the commit took effect but its acknowledgement failed: the resume adopts it (no duplicate)
        MemorySink idem = new MemorySink(BatchSink.Guarantee.IDEMPOTENT);
        idem.failAckAt = 2;
        Path ck1 = dir.resolve("ck1");
        BatchReport f = Pipeline.runBatches(E, plan(), XmlSource.path(in), idem, opts(), BatchOptions.of(200, ck1));
        assertFalse(f.complete());
        assertEquals(0, f.lastCommittedBatch(), "batch 1's commit was not acknowledged");
        BatchReport r = Pipeline.runBatches(E, plan(), XmlSource.path(in), idem, opts(), BatchOptions.of(200, ck1));
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(1, r.batchesReconciled());
        assertEquals(idem.committed.size(), idem.commits.size(), "every batch committed exactly once");
        // at-least-once sink that cannot tell: refused unless duplicates are accepted
        MemorySink alo = new MemorySink(BatchSink.Guarantee.AT_LEAST_ONCE);
        alo.failAckAt = 2;
        Path ck2 = dir.resolve("ck2");
        assertFalse(Pipeline.runBatches(E, plan(), XmlSource.path(in), alo, opts(), BatchOptions.of(200, ck2)).complete());
        alo.unknown = true;
        BatchReport refused = Pipeline.runBatches(E, plan(), XmlSource.path(in), alo, opts(), BatchOptions.of(200, ck2));
        assertEquals(XmlErrorCode.CHECKPOINT_UNCERTAIN, refused.failure().code());
        BatchReport dup = Pipeline.runBatches(E, plan(), XmlSource.path(in), alo, opts(), BatchOptions.of(200, ck2).acceptingDuplicates());
        assertTrue(dup.complete());
        assertEquals(BatchSink.Guarantee.AT_LEAST_ONCE, dup.guarantee());
        assertTrue(alo.commits.size() > alo.committed.size(), "at-least-once: the uncertain batch was delivered again");
    }

    @Test
    void validationAndSourceChangesNeverComplete(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.writeString(in, ParallelTest.feed(1500, 12, 900));
        Path out = dir.resolve("out");
        PipelineOptions v = opts().validate(ParallelTest.SCHEMA, ValidationOptions.failFast());
        BatchReport a = batches(in, out, v, 200);
        assertFalse(a.complete());
        assertEquals(XmlErrorCode.RECORD_INVALID, a.failure().code());
        assertTrue(a.lastCommittedBatch() >= 0, "batches before the invalid record are committed (BATCH semantics)");
        BatchReport b = batches(in, out, v, 200);
        assertFalse(b.complete(), "a resume replays and fails at the same record");
        assertFalse(Files.exists(out.resolve(FileBatchSink.MANIFEST)));
        // the source changes during the run: the run processes its acquired snapshot, so the output is exactly
        // that of the identified bytes; a resume against the changed file is refused by identity
        Path in2 = input(dir.resolve("x").toFile().mkdirs() ? dir.resolve("x") : dir.resolve("x"), 1500);
        byte[] ref2 = reference(in2);
        Path out2 = dir.resolve("out2");
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                try {
                    byte[] x = Files.readAllBytes(in2);
                    x[x.length - 3] = ' ';
                    Files.write(in2, x);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                Checkpoint.crashHook = null;
            }
        };
        BatchReport c = batches(in2, out2, opts(), 200);
        assertTrue(c.complete(), String.valueOf(c.failure()));
        assertArrayEquals(ref2, concat(out2), "the output is that of the acquired snapshot, not of the changed file");
        Files.delete(out2.resolve(FileBatchSink.MANIFEST));
        XmlException changed = assertThrows(XmlException.class, () -> batches(in2, out2, opts(), 200));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, changed.code());
    }
}
