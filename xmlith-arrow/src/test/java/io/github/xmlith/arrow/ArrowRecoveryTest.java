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
package io.github.xmlith.arrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.arrow.ArrowSupport.E;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.arrow.memory.RootAllocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;

/** BATCH publication into Arrow parts: crash injection and resume, content reconciliation, tampering, mapping binding, ownership. */
class ArrowRecoveryTest {
    /** Per-group crash points (crash in the second group) and completion points (crash at the first occurrence). */
    static final List<String> GROUP_POINTS = List.of("before-sink-commit", "part-staged", "part-published", "after-sink-commit",
            "after-checkpoint");
    static final List<String> COMPLETION_POINTS = List.of("before-complete", "complete-staged", "after-complete", "after-complete-checkpoint");

    static Path input(Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        if (!Files.exists(in)) {
            Files.write(in, TypedCorpus.feedBytes());
        }
        return in;
    }

    static BatchReport run(Path in, Path out) {
        return ArrowSupport.batches(in, ArrowTypedSink.batches(out, ArrowOptions.defaults()), out, TypedCorpus.schema(), 2);
    }

    /** Runs with a crash at the {@code nth} occurrence of {@code point}; returns whether the crash fired (the run never completes). */
    static boolean crash(Path in, Path out, String point, int nth) {
        AtomicInteger seen = new AtomicInteger();
        Checkpoint.crashHook = p -> {
            if (p.equals(point) && seen.incrementAndGet() == nth) {
                throw new IllegalStateException("injected crash at " + point);
            }
        };
        try {
            BatchReport r = run(in, out);
            assertFalse(r.complete(), "the run must not complete across a crash at " + point);
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains(point), e.getMessage());
        } finally {
            Checkpoint.crashHook = null;
        }
        return seen.get() >= nth;
    }

    static List<String> partDigests(Path out) throws Exception {
        List<String> d = new ArrayList<>();
        for (Path p : ArrowSupport.parts(out)) {
            d.add(p.getFileName() + ":" + ArrowTypedSink.fileSha256(p));
        }
        return d;
    }

    @Test
    void crashAtEveryPointThenResumeGivesIdenticalOutputWithoutDuplicates(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path clean = dir.resolve("clean");
        assertTrue(run(in, clean).complete());
        List<String> reference = partDigests(clean);
        assertEquals(3, reference.size());
        List<String> points = new ArrayList<>(GROUP_POINTS);
        points.addAll(COMPLETION_POINTS);
        for (String point : points) {
            Path out = dir.resolve("crash-" + point);
            boolean crashed = crash(in, out, point, GROUP_POINTS.contains(point) ? 2 : 1);
            assertTrue(crashed, "crash point reached: " + point);
            if (point.equals("part-staged")) {
                assertEquals(1, ArrowSupport.staging(out).size(), "a crash between staging and publication leaves a private staging file");
            }
            assertFalse(Files.exists(out.resolve(ArrowTypedSink.MANIFEST)) && !point.startsWith("after-complete"), point);
            ArrowTypedSink sink = ArrowTypedSink.batches(out, ArrowOptions.defaults());
            BatchReport r = ArrowSupport.batches(in, sink, out, TypedCorpus.schema(), 2);
            assertTrue(r.complete(), point + ": " + r.failure());
            assertTrue(r.resumed(), point);
            assertEquals(reference, partDigests(out), point + ": identical part files, no duplicates");
            assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(out), point);
            assertEquals(List.of(), ArrowSupport.staging(out), point);
            assertEquals(point.equals("part-staged") ? 1 : 0, sink.staleCleaned(), point);
            assertEquals(0, sink.leakedBytes(), point);
            BatchReport again = run(in, out);
            assertTrue(again.complete(), point + ": " + again.failure());
            assertEquals(0, again.batchesCommitted(), point + ": exactly once");
        }
    }

    @Test
    void staleStagingOfCrashedRunsIsRemovedOnResume(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        assertTrue(crash(in, out, "after-checkpoint", 1));
        Files.writeString(out.resolve(".part-00000001.arrow.12345.staging"), "partial");
        Files.writeString(out.resolve("." + ArrowTypedSink.MANIFEST + ".12345.staging"), "partial");
        ArrowTypedSink sink = ArrowTypedSink.batches(out, ArrowOptions.defaults());
        assertTrue(ArrowSupport.batches(in, sink, out, TypedCorpus.schema(), 2).complete());
        assertEquals(2, sink.staleCleaned());
        assertEquals(List.of(), ArrowSupport.staging(out));
        assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(out));
    }

    /** Two committed parts (crash after the second checkpoint) to tamper with. */
    static Path committedPrefix(Path dir, String name) throws Exception {
        Path out = dir.resolve(name);
        assertTrue(crash(input(dir), out, "after-checkpoint", 2));
        assertEquals(2, ArrowSupport.parts(out).size());
        return out;
    }

    @Test
    void tamperedTruncatedReplacedOrDeletedPartsAreRefused(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path truncated = committedPrefix(dir, "truncated");
        byte[] b = Files.readAllBytes(truncated.resolve("part-00000000.arrow"));
        Files.write(truncated.resolve("part-00000000.arrow"), java.util.Arrays.copyOf(b, b.length / 2));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, truncated)));

        Path replaced = committedPrefix(dir, "replaced");
        // a valid Arrow part with the same schema but other rows
        Files.copy(replaced.resolve("part-00000000.arrow"), replaced.resolve("part-00000001.arrow"), StandardCopyOption.REPLACE_EXISTING);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, replaced)));

        Path deleted = committedPrefix(dir, "deleted");
        Files.delete(deleted.resolve("part-00000001.arrow"));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, deleted)));

        Path garbage = committedPrefix(dir, "garbage");
        Files.writeString(garbage.resolve("part-00000000.arrow"), "not an arrow file at all");
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, garbage)));

        for (Path out : List.of(truncated, replaced, deleted, garbage)) {
            assertFalse(Files.exists(out.resolve(ArrowTypedSink.MANIFEST)), "never completed over tampered parts");
        }
    }

    @Test
    void tamperingAfterCompletionIsRefused(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path part = dir.resolve("part");
        assertTrue(run(in, part).complete());
        Files.copy(part.resolve("part-00000000.arrow"), part.resolve("part-00000002.arrow"), StandardCopyOption.REPLACE_EXISTING);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, part)));

        Path manifest = dir.resolve("manifest");
        assertTrue(run(in, manifest).complete());
        Path m = manifest.resolve(ArrowTypedSink.MANIFEST);
        Files.writeString(m, Files.readString(m).replace("\"rows\":2}", "\"rows\":3}"));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, manifest)));

        Path extra = dir.resolve("extra");
        assertTrue(run(in, extra).complete());
        Files.copy(extra.resolve("part-00000000.arrow"), extra.resolve("part-00000003.arrow"));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, extra)));

        Path longLine = dir.resolve("long");
        assertTrue(run(in, longLine).complete());
        Path lm = longLine.resolve(ArrowTypedSink.MANIFEST);
        Files.writeString(lm, Files.readString(lm).replace("\"parts\":[", "\"parts\":[" + " ".repeat(2000)));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, ArrowSupport.code(() -> run(in, longLine)));
    }

    @Test
    void aChangedMappingIsRefused(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        assertTrue(crash(in, out, "after-checkpoint", 1));
        BatchSchema millis = TypedCorpus.mapping(TypedCorpus.plan()).timestamps("ts", TimestampUnit.MILLIS).build();
        XmlException changed = assertThrows(XmlException.class, () -> ArrowSupport.batches(in, ArrowTypedSink.batches(out,
                ArrowOptions.defaults()), out, millis, 2));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, changed.code());
        assertTrue(changed.getMessage().contains("mapping"), changed.getMessage());
        assertEquals(1, ArrowSupport.parts(out).size(), "nothing written by the refused run");
        assertTrue(run(in, out).complete(), "the original mapping still resumes");
        assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(out));
    }

    /** The sink itself refuses a part whose Arrow schema differs even when its canonical lines are identical. */
    @Test
    void reconciliationChecksTheArrowSchemaAndTheContent(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        assertTrue(run(in, out).complete());
        String typed0;
        try (RootAllocator a = new RootAllocator(1 << 24)) {
            typed0 = ArrowTypedReader.readFile(out.resolve("part-00000000.arrow"), a, null).typedSha256();
        }
        BatchSink.BatchId id0 = new BatchSink.BatchId(0, 0, 2, "k0");
        try (ArrowTypedSink same = ArrowTypedSink.batches(out, ArrowOptions.defaults())) {
            same.open(TypedCorpus.schema(), new BatchSink.Run("r", "i", true));
            assertEquals(BatchSink.Committed.YES, same.committed(id0, typed0));
            assertEquals(BatchSink.Committed.NO, same.committed(new BatchSink.BatchId(7, 14, 2, "k7"), typed0));
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> same.committed(new BatchSink.BatchId(1, 2, 2,
                    "k1"), typed0)).code(), "other content");
            assertEquals(0, same.allocatedBytes(), "readback buffers released");
        }
        // bi as decimal256: identical canonical lines, different Arrow type
        BatchSchema wide = TypedCorpus.mapping(TypedCorpus.plan()).integer("bi", 76).build();
        try (ArrowTypedSink other = ArrowTypedSink.batches(out, ArrowOptions.defaults())) {
            other.open(wide, new BatchSink.Run("r", "i", true));
            XmlException x = assertThrows(XmlException.class, () -> other.committed(id0, typed0));
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, x.code());
            assertTrue(x.getMessage().contains("schema"), x.getMessage());
        }
    }

    @Test
    void aSecondRunOnTheSameDirectoryIsRefused(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        try (ArrowTypedSink owner = ArrowTypedSink.batches(out, ArrowOptions.defaults())) {
            owner.open(TypedCorpus.schema(), new BatchSink.Run("owner", "identity", false));
            assertEquals(XmlErrorCode.RUN_IN_PROGRESS, ArrowSupport.code(() -> run(in, out)));
            // also through another checkpoint directory
            assertEquals(XmlErrorCode.RUN_IN_PROGRESS, ArrowSupport.code(() -> Pipeline.runTypedBatches(E, TypedCorpus.plan(),
                    XmlSource.path(in), TypedCorpus.schema(), ArrowTypedSink.batches(out, ArrowOptions.defaults()), PipelineOptions.staged(),
                    BatchOptions.of(2, dir.resolve("other-checkpoint")), TypedOptions.defaults())));
        }
        BatchReport r = run(in, out);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        // a complete directory is never rewritten by a new run (another checkpoint directory)
        assertEquals(XmlErrorCode.OUTPUT_EXISTS, ArrowSupport.code(() -> Pipeline.runTypedBatches(E, TypedCorpus.plan(), XmlSource.path(in),
                TypedCorpus.schema(), ArrowTypedSink.batches(out, ArrowOptions.defaults()), PipelineOptions.staged(),
                BatchOptions.of(2, dir.resolve("fresh-checkpoint")), TypedOptions.defaults())));
        assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(out));
    }
}
