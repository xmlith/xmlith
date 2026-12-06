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
package io.github.xmlith.pipeline.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Regression tests on the repaired API: row accounting (zero-row groups, chunk and group boundaries, resume
 * after rejection and after a crash following a durable commit, partial statistics, checkpoint versioning, randomized
 * invariants) and (streaming digest equals the line encoding; every scratch reserved and released; oversized rows
 * rejected before they are encoded).
 */
class TypedBatchRegressionTest {
    static final XmlEngine E = XmlEngine.secure();
    static final TransformPlan PLAN = Transform.records("/r/i", Namespaces.none()).field("x", "x", FieldType.DECIMAL).toSink();
    static final BatchSchema SCHEMA = TypedMapping.of(PLAN).decimal("x", 2, 0).build();

    @AfterEach
    void reset() {
        Checkpoint.crashHook = null;
    }

    static String xml(int... xs) {
        StringBuilder b = new StringBuilder("<r>");
        for (int x : xs) {
            b.append("<i><x>").append(x).append("</x></i>");
        }
        return b.append("</r>").toString();
    }

    /** The expected canonical lines: values below 100 fit DECIMAL(2,0); the rest are rejected. */
    static String expected(int... xs) {
        StringBuilder b = new StringBuilder();
        for (int x : xs) {
            if (x < 100) {
                b.append('V').append(x).append('\n');
            }
        }
        return b.toString();
    }

    static long valid(int... xs) {
        return java.util.Arrays.stream(xs).filter(x -> x < 100).count();
    }

    /** Wraps the reference batch sink and checks the engine's BatchId accounting against what the sink received. */
    static final class Checking implements TypedBatchSink {
        final ReferenceTypedSink d;
        final long batchRecords;
        BatchMemory memory;
        long groupRows;
        long expectFirst;
        final List<long[]> commits = new ArrayList<>();

        Checking(Path out, long batchRecords) {
            this.d = ReferenceTypedSink.batches(out);
            this.batchRecords = batchRecords;
        }

        public java.util.Set<Capability> capabilities() {
            return d.capabilities();
        }

        public String identity() {
            return d.identity();
        }

        public void attach(BatchMemory m) {
            memory = m;
            d.attach(m);
        }

        public void open(BatchSchema s, BatchSink.Run r) {
            d.open(s, r);
        }

        public void beginBatch(BatchSink.BatchId id) {
            assertEquals(id.index() * batchRecords, id.firstRecord(), "segmentation by output records");
            groupRows = 0;
            d.beginBatch(id);
        }

        public void accept(TypedBatch b) {
            groupRows += b.rows();
            d.accept(b);
        }

        public void prepare(BatchSink.BatchId id) {
            d.prepare(id);
        }

        public void commit(BatchSink.BatchId id, long bytes, String sha) {
            assertEquals(groupRows, id.rows(), "BatchId.rows = rows the sink received");
            assertTrue(id.records() >= 1 && id.records() <= batchRecords, "records = the batch's output-record segment");
            commits.add(new long[] {id.index(), id.records(), id.rows()});
            d.commit(id, bytes, sha);
        }

        public void discard(BatchSink.BatchId id) {
            d.discard(id);
        }

        public BatchSink.Committed committed(BatchSink.BatchId id, String sha) {
            return d.committed(id, sha);
        }

        public void complete(long batches, long records, String chain) {
            d.complete(batches, records, chain);
        }

        public BatchSink.Committed completed(long batches, long records, String chain) {
            return d.completed(batches, records, chain);
        }

        public void abort(XmlException e) {
            d.abort(e);
        }

        public void close() {
            d.close();
        }
    }

    static BatchReport run(Path in, Path out, long batchRecords, TypedOptions t, Checking[] sink) {
        Checking c = new Checking(out, batchRecords);
        if (sink != null) {
            sink[0] = c;
        }
        return Pipeline.runTypedBatches(E, PLAN, XmlSource.path(in), SCHEMA, c, PipelineOptions.staged(),
                BatchOptions.of(batchRecords, BatchOptions.sidecar(out)), t);
    }

    static String published(Path out) throws Exception {
        StringBuilder b = new StringBuilder();
        try (Stream<Path> s = Files.list(out)) {
            for (Path p : s.filter(f -> f.getFileName().toString().endsWith(".typed")).sorted().toList()) {
                b.append(Files.readString(p));
            }
        }
        return b.toString();
    }

    static long manifestRecords(Path out) throws Exception {
        Matcher m = Pattern.compile("\"records\":(\\d+)").matcher(Files.readString(out.resolve("_MANIFEST.json")));
        assertTrue(m.find());
        return Long.parseLong(m.group(1));
    }

    /** Every count of a COMPLETE run agrees with the published rows. */
    static void assertConsistent(BatchReport r, Path out, int[] xs) throws Exception {
        assertTrue(r.complete(), String.valueOf(r.failure()));
        long rows = valid(xs);
        assertEquals(expected(xs), published(out), "published rows");
        assertEquals(xs.length, r.recordsSeen());
        assertEquals(xs.length, r.emitted());
        assertEquals(rows, r.committedRecords(), "committed rows");
        assertEquals(xs.length - rows, r.typed().rejected(), "conversion rejections");
        assertEquals(xs.length - rows, r.rejected(), "outer rejected = transform + conversion");
        assertEquals(r.emitted(), r.committedRecords() + r.typed().rejected());
        Checkpoint ck = Checkpoint.read(BatchOptions.sidecar(out));
        assertEquals(rows, ck.getLong("committedRecords"), "checkpoint rows");
        assertEquals(xs.length, ck.getLong("committedCandidates"), "checkpoint output records");
        assertEquals(rows, manifestRecords(out), "manifest rows");
    }


    @Test
    void groupOfOnlyRejectedRecordsCommitsZeroRowsAndResumes(@TempDir Path dir) throws Exception {
        int[] xs = {1, 2, 300, 400, 5};
        Path in = dir.resolve("in.xml");
        Files.writeString(in, xml(xs));
        Path out = dir.resolve("out");
        Checking[] c = new Checking[1];
        BatchReport r = run(in, out, 2, TypedOptions.defaults().rejectingRecords(), c);
        assertConsistent(r, out, xs);
        assertEquals(3, r.batchesCommitted());
        assertEquals(0, c[0].commits.get(1)[2], "batch 1 carries zero rows");
        assertEquals(2, c[0].commits.get(1)[1], "batch 1 still covers two output records");
        assertEquals(0, Files.size(out.resolve(String.format("part-%08d.typed", 1))));
        assertEquals(0, c[0].memory.used(), "every reservation released at completion");
        BatchReport again = run(in, out, 2, TypedOptions.defaults().rejectingRecords(), null);
        assertConsistent(again, out, xs);
        assertTrue(again.resumed());
        assertEquals(0, again.batchesCommitted());
        assertEquals(3, again.batchesSkipped(), "the zero-row batch is replayed and verified too");
    }

    @Test
    void rejectionAtChunkAndGroupBoundaries(@TempDir Path dir) throws Exception {
        int[][] inputs = {{500, 1, 2, 3}, {1, 2, 3, 500}, {1, 500, 2, 600, 3, 700}, {500, 600}, {1, 2, 500, 600, 3, 4}, {500}};
        int k = 0;
        for (int[] xs : inputs) {
            for (int batch = 1; batch <= 4; batch++) {
                for (int chunk = 1; chunk <= 3; chunk++) {
                    Path in = dir.resolve("in" + k + ".xml");
                    Files.writeString(in, xml(xs));
                    Path out = dir.resolve("out" + k++);
                    BatchReport r = run(in, out, batch, TypedOptions.defaults().rejectingRecords().withChunk(chunk, 1 << 20), null);
                    assertConsistent(r, out, xs);
                }
            }
        }
    }

    @Test
    void crashAfterDurableCommitResumesWithExactRows(@TempDir Path dir) throws Exception {
        int[] xs = {1, 300, 400, 500, 2, 3, 600};
        Path in = dir.resolve("in.xml");
        Files.writeString(in, xml(xs));
        int scenarios = 0;
        for (String point : List.of("before-sink-commit", "after-sink-commit", "after-checkpoint")) {
            for (int nth = 1; nth <= 4; nth++) {
                Path out = dir.resolve("o-" + point + nth);
                AtomicInteger seen = new AtomicInteger();
                int n = nth;
                Checkpoint.crashHook = p -> {
                    if (p.equals(point) && seen.incrementAndGet() == n) {
                        throw new IllegalStateException("injected crash at " + p + " #" + n);
                    }
                };
                try {
                    run(in, out, 2, TypedOptions.defaults().rejectingRecords(), null);
                } catch (RuntimeException e) {
                    // a crash outside the record traversal propagates like a process death
                }
                Checkpoint.crashHook = null;
                BatchReport second = run(in, out, 2, TypedOptions.defaults().rejectingRecords(), null);
                assertConsistent(second, out, xs);
                scenarios++;
            }
        }
        assertEquals(12, scenarios);
    }

    @Test
    void failureMidGroupReportsCommittedRowsOnly(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        // batches of 2: [1, 999->rejected] = 1 row, [2, 3] = 2 rows, [4, ...] open when the document turns out malformed
        Files.writeString(in, "<r><i><x>1</x></i><i><x>999</x></i><i><x>2</x></i><i><x>3</x></i><i><x>4</x></i><bad></r>");
        Path out = dir.resolve("out");
        Checking[] c = new Checking[1];
        BatchReport r = run(in, out, 2, TypedOptions.defaults().rejectingRecords(), c);
        assertFalse(r.complete());
        assertNotNull(r.failure());
        assertEquals(1, r.lastCommittedBatch());
        assertEquals(3, r.committedRecords(), "rows of the two committed batches");
        assertEquals(4, r.typed().rows(), "typed rows include the uncommitted open group");
        Checkpoint ck = Checkpoint.read(BatchOptions.sidecar(out));
        assertEquals(3, ck.getLong("committedRecords"));
        assertEquals(4, ck.getLong("committedCandidates"));
        assertEquals("V1\nV2\nV3\n", published(out));
        assertEquals(0, c[0].memory.used(), "every reservation released after the failure");
    }

    @Test
    void versionTwoCheckpointIsRejected(@TempDir Path dir) throws Exception {
        int[] xs = {1, 300, 2};
        Path in = dir.resolve("in.xml");
        Files.writeString(in, xml(xs));
        Path out = dir.resolve("out");
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                throw new IllegalStateException("stop after the first batch");
            }
        };
        try {
            run(in, out, 2, TypedOptions.defaults().rejectingRecords(), null);
        } catch (RuntimeException e) {
            // crash
        }
        Checkpoint.crashHook = null;
        Path f = BatchOptions.sidecar(out).resolve(Checkpoint.FILE);
        String t = Files.readString(f);
        // the same checkpoint as version 2 wrote it: no committedCandidates; committedRecords counted output records
        String body = t.substring(0, t.lastIndexOf(",\"checksum\":\"")).replace("\"version\":3", "\"version\":2")
                .replaceAll(",\"committedCandidates\":\"\\d+\"", "").replace("\"committedRecords\":\"1\"", "\"committedRecords\":\"2\"");
        String sum = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((body + "}")
                .getBytes(StandardCharsets.UTF_8)));
        Files.writeString(f, body + ",\"checksum\":\"" + sum + "\"}\n");
        long parts = Files.list(out).count();
        XmlException x = assertThrows(XmlException.class, () -> run(in, out, 2, TypedOptions.defaults().rejectingRecords(), null),
                "refused before anything is written");
        assertEquals(parts, Files.list(out).count());
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, x.code());
        assertTrue(x.getMessage().contains("version 2"), x.getMessage());
    }

    @Test
    void randomizedAccountingInvariants(@TempDir Path dir) throws Exception {
        Random rnd = new Random(32);
        for (int i = 0; i < 120; i++) {
            int[] xs = new int[rnd.nextInt(25)];
            double bad = rnd.nextDouble();
            for (int j = 0; j < xs.length; j++) {
                xs[j] = rnd.nextDouble() < bad ? 100 + rnd.nextInt(900) : rnd.nextInt(100);
            }
            Path in = dir.resolve("r" + i + ".xml");
            Files.writeString(in, xml(xs));
            Path out = dir.resolve("ro" + i);
            int batch = 1 + rnd.nextInt(5);
            TypedOptions t = TypedOptions.defaults().rejectingRecords().withChunk(1 + rnd.nextInt(4), 1 << 20);
            Checking[] c = new Checking[1];
            BatchReport r = run(in, out, batch, t, c);
            assertConsistent(r, out, xs);
            long sum = c[0].commits.stream().mapToLong(a -> a[2]).sum();
            assertEquals(r.committedRecords(), sum, "sum of BatchId.rows");
            BatchReport again = run(in, out, batch, t, null);
            assertConsistent(again, out, xs);
            assertEquals(0, again.batchesCommitted());
        }
    }


    /** Streaming and line encodings are byte-identical (the line encoding is the pre- algorithm). */
    @Test
    void streamingDigestEqualsLineEncoding() throws Exception {
        Random rnd = new Random(33);
        for (int it = 0; it < 400; it++) {
            TypedDigest line = new TypedDigest();
            TypedDigest stream = TypedDigest.streaming(null);
            ByteArrayOutputStream a = new ByteArrayOutputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int rows = 1 + rnd.nextInt(4);
            for (int r = 0; r < rows; r++) {
                line.beginRow();
                stream.beginRow(b);
                long computed = 0;
                int cells = 1 + rnd.nextInt(6);
                for (int c = 0; c < cells; c++) {
                    switch (rnd.nextInt(6)) {
                        case 0 -> {
                            line.nul();
                            stream.nul();
                            computed += 1;
                        }
                        case 1 -> {
                            long v = switch (rnd.nextInt(4)) {
                                case 0 -> Long.MIN_VALUE;
                                case 1 -> Long.MAX_VALUE;
                                case 2 -> 0;
                                default -> rnd.nextLong() >> rnd.nextInt(64);
                            };
                            line.integer(v);
                            stream.integer(v);
                            computed += TypedDigest.integerLength(v);
                        }
                        case 2 -> {
                            boolean v = rnd.nextBoolean();
                            line.bool(v);
                            stream.bool(v);
                            computed += 2;
                        }
                        case 3 -> {
                            double v = rnd.nextBoolean() ? Double.NaN : -0.0 * rnd.nextGaussian();
                            line.float64(v);
                            stream.float64(v);
                            computed += TypedDigest.FLOAT64_LENGTH;
                        }
                        case 4 -> {
                            BigInteger v = new BigInteger(1 + rnd.nextInt(250), rnd).multiply(BigInteger.valueOf(rnd.nextBoolean() ? 1 : -1));
                            line.unscaled(v);
                            stream.unscaled(v);
                            computed += TypedDigest.unscaledLength(v.toString());
                        }
                        default -> {
                            // straddle the scratch boundary: around 2,048 and 4,096 bytes, and empty strings
                            int l = switch (rnd.nextInt(4)) {
                                case 0 -> 0;
                                case 1 -> 2040 + rnd.nextInt(16);
                                case 2 -> 4090 + rnd.nextInt(12);
                                default -> rnd.nextInt(300);
                            };
                            byte[] s = new byte[l + 3];
                            rnd.nextBytes(s);
                            line.utf8(s, 1, l);
                            stream.utf8(s, 1, l);
                            computed += TypedDigest.utf8Length(l);
                        }
                    }
                }
                line.writeRow(a);
                stream.acceptRow();
                assertEquals(TypedDigest.rowLength(cells, computed), stream.lastRowBytes(), "computed row length");
                assertEquals(line.lastRowBytes(), stream.lastRowBytes());
            }
            assertEquals(line.bytes(), stream.bytes());
            assertEquals(line.rows(), stream.rows());
            assertEquals(line.hex(), stream.hex());
            assertTrue(java.util.Arrays.equals(a.toByteArray(), b.toByteArray()), "written encoding");
            assertEquals(TypedDigest.SCRATCH_BYTES, TypedAccountingRegressionTest.bufferBytes(stream), "the streaming scratch never grows");
        }
    }

    @Test
    void scratchIsReservedAndReleased() {
        BatchMemory m = new BatchMemory(TypedDigest.SCRATCH_BYTES);
        TypedDigest d = TypedDigest.streaming(m);
        assertEquals(TypedDigest.SCRATCH_BYTES, m.used());
        XmlException x = assertThrows(XmlException.class, () -> TypedDigest.encoder(m));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, x.code(), "reserved before allocation");
        assertEquals(TypedDigest.SCRATCH_BYTES, m.used());
        d.close();
        d.close(); // idempotent
        assertEquals(0, m.used());
        assertThrows(IllegalStateException.class, () -> TypedDigest.streaming(null).beginRow().pendingLine());
    }

    /** The configuration with a budget that fits the column buffers but not the scratches fails closed. */
    @Test
    void scratchCountsAgainstTheTypedBudget(@TempDir Path dir) throws Exception {
        byte[] xml = ("<r><i><s>" + "a".repeat(200_000) + "</s></i></r>").getBytes(StandardCharsets.US_ASCII);
        TransformPlan p = Transform.records("/r/i", Namespaces.none()).field("s", "s", FieldType.STRING).toSink();
        BatchSchema s = TypedMapping.of(p).build();
        TypedReport ok = Pipeline.runTyped(E, p, XmlSource.bytes(xml), s, ReferenceTypedSink.file(dir.resolve("a")), PipelineOptions.staged(),
                TypedOptions.defaults().withChunk(1, 1048576).withMaxMemoryBytes(300000).withDigest(true));
        assertTrue(ok.committed());
        assertTrue(ok.memoryHighWater() >= 200_284 + 2L * TypedDigest.SCRATCH_BYTES, "high-water " + ok.memoryHighWater());
        assertTrue(ok.memoryHighWater() <= 300_000);
        TypedReport tight = Pipeline.runTyped(E, p, XmlSource.bytes(xml), s, ReferenceTypedSink.file(dir.resolve("b")),
                PipelineOptions.staged(), TypedOptions.defaults().withChunk(1, 1048576).withMaxMemoryBytes(200_284 + 1000).withDigest(true));
        assertFalse(tight.committed());
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, tight.transform().failure().code());
        assertFalse(Files.exists(dir.resolve("b")));
    }

    /** A row whose canonical encoding exceeds the output bound is rejected from its computed length, never encoded. */
    @Test
    void oversizedRowRejectedBeforeEncoding(@TempDir Path dir) throws Exception {
        byte[] xml = ("<r><i><s>" + "a".repeat(200_000) + "</s></i></r>").getBytes(StandardCharsets.US_ASCII);
        TransformPlan p = Transform.records("/r/i", Namespaces.none()).field("s", "s", FieldType.STRING).toSink();
        BatchSchema s = TypedMapping.of(p).build();
        BatchMemory[] seen = new BatchMemory[1];
        TypedBatchSink sink = new SpySink(ReferenceTypedSink.file(dir.resolve("o")), seen);
        TypedReport r = Pipeline.runTyped(E, p, XmlSource.bytes(xml), s, sink, PipelineOptions.staged().withMaxOutputBytes(1000),
                TypedOptions.defaults().withDigest(true));
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, r.transform().failure().code());
        assertEquals(0, r.logicalBytes(), "nothing was digested");
        assertEquals(0, seen[0].used(), "every reservation released after the failure");
    }

    /** The group bound is exact: equal to the canonical size commits (exact-length path near the bound), one byte less fails. */
    @Test
    void outputBoundIsExactAtTheCanonicalSize(@TempDir Path dir) throws Exception {
        byte[] feed = TypedCorpus.feedBytes();
        TypedOptions t = TypedOptions.defaults().withDigest(true);
        TypedReport free = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(feed), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("a")), PipelineOptions.staged(), t);
        assertTrue(free.committed());
        long size = free.logicalBytes();
        TypedReport exact = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(feed), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("b")), PipelineOptions.staged().withMaxOutputBytes(size), t);
        assertTrue(exact.committed(), String.valueOf(exact.transform().failure()));
        assertEquals(free.sha256(), exact.sha256());
        TypedReport over = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(feed), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("c")), PipelineOptions.staged().withMaxOutputBytes(size - 1), t);
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, over.transform().failure().code());
    }

    /** Delegating sink that exposes the run's memory. */
    record SpySink(TypedBatchSink d, BatchMemory[] seen) implements TypedBatchSink {
        public java.util.Set<Capability> capabilities() {
            return d.capabilities();
        }

        public String identity() {
            return d.identity();
        }

        public void attach(BatchMemory m) {
            seen[0] = m;
            d.attach(m);
        }

        public void open(BatchSchema s, BatchSink.Run r) {
            d.open(s, r);
        }

        public void beginBatch(BatchSink.BatchId id) {
            d.beginBatch(id);
        }

        public void accept(TypedBatch b) {
            d.accept(b);
        }

        public void prepare(BatchSink.BatchId id) {
            d.prepare(id);
        }

        public void commit(BatchSink.BatchId id, long n, String sha) {
            d.commit(id, n, sha);
        }

        public void discard(BatchSink.BatchId id) {
            d.discard(id);
        }

        public BatchSink.Committed committed(BatchSink.BatchId id, String sha) {
            return d.committed(id, sha);
        }

        public void abort(XmlException e) {
            d.abort(e);
        }

        public void close() {
            d.close();
        }
    }
}
