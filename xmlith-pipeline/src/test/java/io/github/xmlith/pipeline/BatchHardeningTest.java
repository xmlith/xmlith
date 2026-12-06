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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.internal.CanonicalId;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.RunLock;
import io.github.xmlith.transform.OutputShape;

/**
 * Hardening beyond the four reproductions: source mutation at every phase, the source spool bound and
 * cleanup, exclusive ownership (same JVM, other process, two checkpoints on one output, release after failure), per-batch
 * and cumulative byte bounds, manifest tampering and the canonical identity encoder.
 */
class BatchHardeningTest {
    @AfterEach
    void reset() {
        Checkpoint.crashHook = null;
    }

    static BatchReport run(Path in, Path out, PipelineOptions o, long n) {
        return BatchCheckpointTest.batches(in, out, o, n);
    }

    static void mutate(Path in) {
        try {
            Files.writeString(in, Files.readString(in).replace("</f:feed>", "<f:item id='999999'><f:amount>5000</f:amount></f:item></f:feed>"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static long spools(Path d) throws IOException {
        return BatchCheckpointTest.count(d, "xmlith-snapshot-*.spool");
    }


    @Test
    void mutationDuringAcquisitionIsRejected(@TempDir Path dir) throws Exception {
        for (int n : new int[] {300, 20000}) { // heap snapshot and spooled snapshot (> 1 MiB)
            Path in = BatchCheckpointTest.input(Files.createDirectories(dir.resolve("a" + n)), n);
            Path out = dir.resolve("o" + n);
            Checkpoint.crashHook = p -> {
                if (p.equals("source-acquiring")) {
                    mutate(in);
                }
            };
            XmlException e = assertThrows(XmlException.class, () -> run(in, out, BatchCheckpointTest.opts().withStagingDirectory(dir), 100));
            assertEquals(XmlErrorCode.SOURCE_CHANGED, e.code(), "n=" + n);
            Checkpoint.crashHook = null;
            assertFalse(Files.exists(out.resolve("part-00000000.ndjson")), "nothing committed");
            assertEquals(0, spools(dir), "the spool of a rejected acquisition is removed");
        }
    }

    /** Mutations after acquisition (sink initialization, parsing, commit) never reach the output. */
    @Test
    void mutationAfterAcquisitionNeverReachesTheOutput(@TempDir Path dir) throws Exception {
        for (int n : new int[] {300, 20000}) {
            for (String point : new String[] {"sink-open", "after-checkpoint", "part-published"}) {
                Path d = Files.createDirectories(dir.resolve(point + n));
                Path in = BatchCheckpointTest.input(d, n);
                byte[] ref = BatchCheckpointTest.reference(in);
                Path out = d.resolve("out");
                FileBatchSink file = new FileBatchSink(out, "ndjson");
                boolean[] done = {false};
                BatchSink sink = point.equals("sink-open") ? new Delegate(file) {
                    @Override
                    public void open(OutputShape s, Run r) {
                        mutate(in);
                        super.open(s, r);
                    }
                } : file;
                Checkpoint.crashHook = p -> {
                    if (p.equals(point) && !done[0]) {
                        done[0] = true;
                        mutate(in);
                    }
                };
                BatchReport r = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in), sink,
                        BatchCheckpointTest.opts().withStagingDirectory(d), BatchOptions.of(400, BatchOptions.sidecar(out)));
                Checkpoint.crashHook = null;
                assertTrue(r.complete(), point + " n=" + n + ": " + r.failure());
                assertArrayEquals(ref, BatchCheckpointTest.concat(out), point + " n=" + n + ": output of the acquired snapshot");
                assertEquals(0, spools(d), "spool removed after a normal run");
                // recovery against the mutated file is refused by identity, nothing is written
                Files.delete(out.resolve(FileBatchSink.MANIFEST));
                assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> run(in, out, BatchCheckpointTest.opts(),
                        400)).code());
            }
        }
    }

    /** The private spool itself is verified after the pass: tampering fails the run before completion. */
    @Test
    void tamperedSpoolFailsTheRun(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 20000);
        Path out = dir.resolve("out");
        Path spoolDir = Files.createDirectories(dir.resolve("spool"));
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                Checkpoint.crashHook = null;
                try (var s = Files.list(spoolDir)) {
                    Path sp = s.findFirst().orElseThrow();
                    try (var ch = java.nio.channels.FileChannel.open(sp, java.nio.file.StandardOpenOption.WRITE)) {
                        ch.write(java.nio.ByteBuffer.wrap(" ".getBytes()), ch.size() - 3);
                    }
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
        };
        BatchReport r = run(in, out, BatchCheckpointTest.opts().withStagingDirectory(spoolDir), 400);
        assertFalse(r.complete());
        assertTrue(r.failure().code() == XmlErrorCode.SOURCE_CHANGED || r.failure().category() == io.github.xmlith.XmlErrorCategory.MALFORMED_XML,
                String.valueOf(r.failure()));
        assertFalse(Files.exists(out.resolve(FileBatchSink.MANIFEST)));
        assertEquals(0, spools(spoolDir));
    }

    @Test
    void sourceSpoolIsBounded(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 20000); // > 1 MiB: spooled
        Path out = dir.resolve("out");
        long size = Files.size(in);
        XmlException e = assertThrows(XmlException.class, () -> run(in, out, BatchCheckpointTest.opts().withStagingDirectory(dir)
                .withMaxSourceSpoolBytes(size - 1), 400));
        assertEquals(XmlErrorCode.SOURCE_SPOOL_LIMIT, e.code());
        assertEquals(0, spools(dir));
        assertEquals(1L << 30, PipelineOptions.staged().maxSourceSpoolBytes(), "default 1 GiB");
        assertTrue(run(in, out, BatchCheckpointTest.opts().withStagingDirectory(dir).withMaxSourceSpoolBytes(size), 400).complete());
        // in-memory sources above the heap bound are spooled under the same bound
        byte[] data = Files.readAllBytes(in);
        XmlException e2 = assertThrows(XmlException.class, () -> Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(),
                XmlSource.bytes(data), new FileBatchSink(dir.resolve("o2"), "ndjson"), BatchCheckpointTest.opts().withStagingDirectory(dir)
                        .withMaxSnapshotBytes(1024).withMaxSourceSpoolBytes(1024), BatchOptions.of(400, dir.resolve("ck2"))));
        assertEquals(XmlErrorCode.SOURCE_SPOOL_LIMIT, e2.code());
    }

    /** A caller array mutated after the call never changes a run: the snapshot is a private copy. */
    @Test
    void callerArrayIsCopied(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 600);
        byte[] ref = BatchCheckpointTest.reference(in);
        byte[] data = Files.readAllBytes(in);
        Path out = dir.resolve("out");
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                java.util.Arrays.fill(data, (byte) ' ');
            }
        };
        BatchReport r = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.bytes(data), new FileBatchSink(out,
                "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(100, BatchOptions.sidecar(out)));
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertArrayEquals(ref, BatchCheckpointTest.concat(out));
    }


    @Test
    void sameJvmContentionOnCheckpointAndOutput(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 300);
        Path out = dir.resolve("out");
        try (RunLock held = RunLock.acquire(BatchOptions.sidecar(out), "test")) {
            assertEquals(XmlErrorCode.RUN_IN_PROGRESS, assertThrows(XmlException.class, () -> run(in, out, BatchCheckpointTest.opts(), 100))
                    .code());
        }
        try (RunLock held = RunLock.acquire(out, "test")) {
            BatchReport r = run(in, out, BatchCheckpointTest.opts(), 100);
            assertEquals(XmlErrorCode.RUN_IN_PROGRESS, r.failure().code());
        }
        assertTrue(run(in, out, BatchCheckpointTest.opts(), 100).complete(), "locks are released");
        assertTrue(Files.exists(out.resolve(RunLock.NAME)), "the lock file is stable (never deleted)");
    }

    /** Two runs with different checkpoint directories cannot write the same output concurrently. */
    @Test
    void twoCheckpointsOneOutputAreExclusive(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 1500);
        Path out = dir.resolve("out");
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint") && Thread.currentThread().getName().equals("run-a") && inside.getCount() == 1) {
                inside.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        AtomicReference<BatchReport> a = new AtomicReference<>();
        Thread t = new Thread(() -> a.set(Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in),
                new FileBatchSink(out, "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(200, dir.resolve("ckA")))), "run-a");
        t.start();
        assertTrue(inside.await(30, TimeUnit.SECONDS));
        BatchReport b = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in), new FileBatchSink(out,
                "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(200, dir.resolve("ckB")));
        assertEquals(XmlErrorCode.RUN_IN_PROGRESS, b.failure().code());
        release.countDown();
        t.join(60_000);
        assertTrue(a.get().complete(), String.valueOf(a.get().failure()));
        assertArrayEquals(BatchCheckpointTest.reference(in), BatchCheckpointTest.concat(out), "run B never touched A's output");
    }

    @Test
    void otherProcessOwnershipIsRespected(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 300);
        Path out = dir.resolve("out");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), LockHolderChild.class.getName(), out.toString())
                .redirectErrorStream(true).start();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8));
            assertEquals("LOCKED", r.readLine());
            BatchReport busy = run(in, out, BatchCheckpointTest.opts(), 100);
            assertEquals(XmlErrorCode.RUN_IN_PROGRESS, busy.failure().code());
            assertFalse(Files.exists(out.resolve("part-00000000.ndjson")));
        } finally {
            child.destroyForcibly().waitFor(30, TimeUnit.SECONDS); // a killed owner releases its lock
        }
        BatchReport ok = run(in, out, BatchCheckpointTest.opts(), 100);
        assertTrue(ok.complete(), String.valueOf(ok.failure()));
    }

    @Test
    void failureAndCancellationReleaseOwnership(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 1500);
        Path out = dir.resolve("out");
        Checkpoint.crashHook = p -> {
            if (p.equals("part-staged")) {
                throw new IllegalStateException("injected");
            }
        };
        try {
            assertFalse(run(in, out, BatchCheckpointTest.opts(), 200).complete());
        } catch (IllegalStateException expected) {
            // an injected crash may surface as the exception itself or as the run's failure
        }
        Checkpoint.crashHook = null;
        io.github.xmlith.transform.RunControl c = new io.github.xmlith.transform.RunControl();
        c.cancel();
        BatchReport cancelled = run(in, out, BatchCheckpointTest.opts().withControl(c), 200);
        assertEquals(XmlErrorCode.CANCELLED, cancelled.failure().code());
        BatchReport ok = run(in, out, BatchCheckpointTest.opts(), 200);
        assertTrue(ok.complete(), String.valueOf(ok.failure()));
        assertArrayEquals(BatchCheckpointTest.reference(in), BatchCheckpointTest.concat(out));
    }


    @Test
    void perBatchAndCumulativeBytesAreBounded(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 1500);
        byte[] ref = BatchCheckpointTest.reference(in);
        // per batch: a 200-record batch is larger than 1 KiB
        Path o1 = dir.resolve("o1");
        BatchReport r1 = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in), new FileBatchSink(o1,
                "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(200, BatchOptions.sidecar(o1)).withMaxBatchBytes(1024));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, r1.failure().code());
        assertEquals(-1, r1.lastCommittedBatch());
        assertEquals(0, BatchCheckpointTest.count(o1, "part-*") + BatchCheckpointTest.count(o1, ".part-*.staging"));
        // cumulative: room for about two batches; the committed prefix stays; a resume with a raised bound completes
        Path o2 = dir.resolve("o2");
        long two = (long) (ref.length * 0.4);
        BatchReport r2 = run(in, o2, BatchCheckpointTest.opts().withMaxOutputBytes(two), 200);
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, r2.failure().code());
        assertTrue(r2.lastCommittedBatch() >= 0);
        long committed;
        try (var s = Files.list(o2)) {
            committed = s.filter(p -> p.getFileName().toString().startsWith("part-")).mapToLong(p -> p.toFile().length()).sum();
        }
        assertTrue(committed <= two, "committed bytes " + committed + " within the cumulative bound " + two);
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, run(in, o2, BatchCheckpointTest.opts().withMaxOutputBytes(two), 200).failure().code(),
                "the bound counts the replayed committed prefix");
        BatchReport r3 = run(in, o2, BatchCheckpointTest.opts(), 200);
        assertTrue(r3.complete(), String.valueOf(r3.failure()));
        assertArrayEquals(ref, BatchCheckpointTest.concat(o2));
        // one oversized record: deterministic failure, also on a retry
        for (int i = 0; i < 2; i++) {
            Path o3 = dir.resolve("o3-" + i);
            BatchReport r4 = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in), new FileBatchSink(o3,
                    "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(1, BatchOptions.sidecar(o3)).withMaxBatchBytes(10));
            assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, r4.failure().code());
            assertEquals(-1, r4.lastCommittedBatch());
        }
    }


    @Test
    void tamperedOrForeignManifestIsRejected(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 1500);
        Path out = dir.resolve("out");
        assertTrue(run(in, out, BatchCheckpointTest.opts(), 200).complete());
        Path m = out.resolve(FileBatchSink.MANIFEST);
        String good = Files.readString(m);
        String[] bad = {good.replace("\"run\":\"", "\"run\":\"0"), good.replaceFirst("[0-9a-f]{64}", "0".repeat(64)),
            good.substring(0, good.length() / 2), good + "x", good.replace("\n", "")};
        for (String b : bad) {
            Files.writeString(m, b);
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, BatchRegressionTest.code(() -> run(in, out, BatchCheckpointTest.opts(), 200)), b);
        }
        Files.writeString(m, good);
        Files.writeString(out.resolve("part-00000099.ndjson"), "{}\n"); // an extra part
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, BatchRegressionTest.code(() -> run(in, out, BatchCheckpointTest.opts(), 200)));
        Files.delete(out.resolve("part-00000099.ndjson"));
        Path p1 = out.resolve("part-00000001.ndjson");
        Files.writeString(p1, Files.readString(p1).replaceFirst("\\{", "{ ")); // a replaced part
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, BatchRegressionTest.code(() -> run(in, out, BatchCheckpointTest.opts(), 200)));
    }


    @Test
    void canonicalIdentityIsUnambiguous() {
        assertNotEquals(id(Map.of("a", "X\nb=String:Y", "b", "Z")), id(Map.of("a", "X", "b", "Y\nb=String:Z")));
        assertNotEquals(id(Map.of("a", "1")), id(Map.of("a", 1L)), "type tags");
        assertNotEquals(id(Map.of("a", new BigDecimal("1.0"))), id(Map.of("a", new BigDecimal("1.00"))), "scale");
        assertNotEquals(id(Map.of("ab", "c")), id(Map.of("a", "bc")), "length prefixes");
        assertNotEquals(id(Map.of("a", "")), id(Map.of()), "empty vs absent");
        assertEquals(id(Map.of("a", "x", "b", 2L)), id(new java.util.LinkedHashMap<>(Map.of("b", 2L, "a", "x"))), "deterministic order");
        assertNotEquals(CanonicalId.of("d1").str("x").hex(), CanonicalId.of("d2").str("x").hex(), "domains");
        assertThrows(IllegalArgumentException.class, () -> CanonicalId.of("d").str("bad\uD800"));
        assertEquals(CanonicalId.of("d").str("😀").hex(), CanonicalId.of("d").str("😀").hex());
    }

    static String id(Map<String, ?> m) {
        return CanonicalId.of("bindings").map(m).hex();
    }

    /** A delegating sink (test helper). */
    static class Delegate implements BatchSink {
        final BatchSink d;

        Delegate(BatchSink d) {
            this.d = d;
        }

        public Guarantee guarantee() {
            return d.guarantee();
        }

        public String identity() {
            return d.identity();
        }

        public void open(OutputShape s, Run r) {
            d.open(s, r);
        }

        public OutputStream begin(BatchId id) {
            return d.begin(id);
        }

        public void commit(BatchId id, long length, String sha) {
            d.commit(id, length, sha);
        }

        public void discard(BatchId id) {
            d.discard(id);
        }

        public Committed committed(BatchId id, String sha) {
            return d.committed(id, sha);
        }

        public void complete(long batches, long records, String chain) {
            d.complete(batches, records, chain);
        }

        public Committed completed(long batches, long records, String chain) {
            return d.completed(batches, records, chain);
        }

        public void abort(XmlException e) {
            d.abort(e);
        }

        public void close() {
            d.close();
        }
    }
}
