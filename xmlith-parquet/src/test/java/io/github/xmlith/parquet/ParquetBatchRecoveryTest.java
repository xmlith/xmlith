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
package io.github.xmlith.parquet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.RunLock;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedCorpus;

/**
 * BATCH publication through the Parquet parts: crash injection at every publication point then resume (identical
 * output, no duplicate parts), reconciliation by content (tampered, swapped, re-encoded or deleted parts are
 * CHECKPOINT_MISMATCH), changed mapping or codec, ownership and re-runs.
 */
class ParquetBatchRecoveryTest {

    static Path input(Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        return in;
    }

    /** Runs with a crash injected at the {@code nth} occurrence of {@code point}; returns normally when the crash fired. */
    static void crash(Path in, Path out, String point, int nth) {
        int[] n = {0};
        Checkpoint.crashHook = p -> {
            if (p.equals(point) && ++n[0] == nth) {
                throw new IllegalStateException("crash at " + point);
            }
        };
        try {
            BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
            assertFalse(r.complete(), "the crash at " + point + " must stop the run");
        } catch (IllegalStateException expected) {
            // the injected crash
        } finally {
            Checkpoint.crashHook = null;
        }
        assertEquals(nth, n[0], "crash point " + point + " reached");
    }

    static void assertCompleteAndIdentical(Path out) throws Exception {
        assertEquals(3, Support.parts(out).size(), "no duplicate or extra parts");
        assertEquals(TypedCorpus.expected(), Support.partsText(out));
        assertTrue(Files.exists(out.resolve(ParquetTypedSink.MANIFEST)));
        assertEquals(List.of(), Support.staging(out));
    }

    @ParameterizedTest
    @ValueSource(strings = {"part-staged:2", "part-published:2", "after-sink-commit:2", "after-checkpoint:2", "part-published:3",
            "before-complete:1", "complete-staged:1", "after-complete:1"})
    void crashThenResumeGivesIdenticalOutput(String spec, @TempDir Path dir) throws Exception {
        String point = spec.substring(0, spec.indexOf(':'));
        int nth = Integer.parseInt(spec.substring(spec.indexOf(':') + 1));
        Path in = input(dir);
        Path out = dir.resolve("out");
        crash(in, out, point, nth);
        BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(r.complete(), spec + ": " + r.failure());
        assertEquals(3, r.batchesSkipped() + r.batchesReconciled() + r.batchesCommitted(), spec + ": " + r);
        assertCompleteAndIdentical(out);
        // a further re-run verifies every part by content and the manifest, committing nothing
        BatchReport again = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(again.complete(), String.valueOf(again.failure()));
        assertEquals(0, again.batchesCommitted());
        assertCompleteAndIdentical(out);
    }

    /** A part published but not checkpointed (crash right after publication) is reconciled by content, not rewritten. */
    @Test
    void publishedButUncheckpointedPartIsReconciled(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        crash(in, out, "part-published", 2);
        Path p1 = out.resolve("part-00000001.parquet");
        long before = Files.getLastModifiedTime(p1).toMillis();
        Object key = Files.readAttributes(p1, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
        BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(1, r.batchesReconciled(), String.valueOf(r));
        assertEquals(key, Files.readAttributes(p1, java.nio.file.attribute.BasicFileAttributes.class).fileKey(), "never replaced");
        assertEquals(before, Files.getLastModifiedTime(p1).toMillis());
        assertCompleteAndIdentical(out);
    }

    /** Parts written by a resumed run are byte-identical to an uninterrupted run's (same rows, same options). */
    @Test
    void resumedPartsAreByteIdenticalToAnUninterruptedRun(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path clean = dir.resolve("clean");
        assertTrue(Support.batches(in, clean, TypedCorpus.schema(), ParquetOptions.defaults()).complete());
        Path out = dir.resolve("out");
        crash(in, out, "part-published", 2);
        assertTrue(Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults()).complete());
        for (int i = 0; i < 3; i++) {
            String name = String.format("part-%08d.parquet", i);
            assertEquals(ParquetTypedSink.fileDigest(clean.resolve(name)), ParquetTypedSink.fileDigest(out.resolve(name)), name);
        }
    }

    /** Stale staging of a crashed run is removed by the next open. */
    @Test
    void staleStagingIsCleaned(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        crash(in, out, "after-checkpoint", 1);
        Files.writeString(out.resolve(".part-00000001.parquet.123.staging"), "partial");
        Files.writeString(out.resolve("._MANIFEST.json.456.staging"), "partial");
        ParquetTypedSink sink = ParquetTypedSink.batches(out, ParquetOptions.defaults());
        BatchReport r = io.github.xmlith.pipeline.Pipeline.runTypedBatches(Support.E, TypedCorpus.plan(), io.github.xmlith.XmlSource.path(in),
                TypedCorpus.schema(), sink, io.github.xmlith.pipeline.PipelineOptions.staged(), BatchOptions.of(2, BatchOptions.sidecar(out)),
                io.github.xmlith.pipeline.typed.TypedOptions.defaults());
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(2, sink.staleCleaned());
        assertCompleteAndIdentical(out);
    }

    static void tamperAndExpectMismatch(Path dir, String name, String reason, Consumer<Path> tamper) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out-" + name);
        crash(in, out, "after-checkpoint", 2); // parts 0 and 1 committed and checkpointed
        tamper.accept(out);
        XmlException e = assertThrows(XmlException.class, () -> {
            BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
            if (r.failure() != null) {
                throw r.failure();
            }
        }, name);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, e.code(), name + ": " + e);
        assertTrue(e.getMessage().contains(reason), name + ": " + e.getMessage());
        assertFalse(Files.exists(out.resolve(ParquetTypedSink.MANIFEST)), name + ": never completed");
    }

    @Test
    void tamperedPartsAreCheckpointMismatch(@TempDir Path dir) throws Exception {
        tamperAndExpectMismatch(dir, "truncated", "is not a readable Parquet part", out -> io(() -> {
            Path p = out.resolve("part-00000000.parquet");
            byte[] b = Files.readAllBytes(p);
            Files.write(p, java.util.Arrays.copyOf(b, b.length - 9));
        }));
        tamperAndExpectMismatch(dir, "garbage", "is not a readable Parquet part", out -> io(() -> Files.writeString(out.resolve("part-00000000.parquet"), "not parquet at all")));
        // a valid Parquet part of the same mapping holding other rows (part 1 copied over part 0)
        tamperAndExpectMismatch(dir, "swapped", "differs from the replayed batch", out -> io(() -> Files.copy(out.resolve("part-00000001.parquet"), out.resolve(
                "part-00000000.parquet"), StandardCopyOption.REPLACE_EXISTING)));
        tamperAndExpectMismatch(dir, "deleted", "is missing from the destination", out -> io(() -> Files.delete(out.resolve("part-00000001.parquet"))));
        tamperAndExpectMismatch(dir, "empty", "is not a readable Parquet part", out -> io(() -> Files.write(out.resolve("part-00000000.parquet"), new byte[0])));
    }

    /** The same rows re-encoded with another codec: the typed digest is equal, the part is still refused (layout by content). */
    @Test
    void reEncodedPartIsCheckpointMismatch(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path gz = dir.resolve("gz");
        BatchReport g = Support.batches(in, gz, TypedCorpus.schema(), ParquetOptions.defaults().withCodec(ParquetOptions.Codec.GZIP));
        assertTrue(g.complete());
        Path plain = dir.resolve("plain");
        assertTrue(Support.batches(in, plain, TypedCorpus.schema(), ParquetOptions.defaults()).complete());
        Path a = gz.resolve("part-00000000.parquet");
        Path b = plain.resolve("part-00000000.parquet");
        assertEquals(ParquetReadback.read(a, null).typedSha256(), ParquetReadback.read(b, null).typedSha256(), "same typed content");
        assertFalse(ParquetTypedSink.fileDigest(a).equals(ParquetTypedSink.fileDigest(b)), "different bytes");
        tamperAndExpectMismatch(dir, "re-encoded", "another mapping or writer layout", out -> io(() -> Files.copy(a, out.resolve("part-00000000.parquet"),
                StandardCopyOption.REPLACE_EXISTING)));
    }

    /** Tampering after completion is detected by the content replay of the next run. */
    @Test
    void tamperingAfterCompletionIsDetected(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        assertTrue(Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults()).complete());
        Files.copy(out.resolve("part-00000002.parquet"), out.resolve("part-00000001.parquet"), StandardCopyOption.REPLACE_EXISTING);
        XmlException e = assertThrows(XmlException.class, () -> {
            BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
            if (r.failure() != null) {
                throw r.failure();
            }
        });
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, e.code(), String.valueOf(e));
    }

    @Test
    void changedMappingOrCodecIsCheckpointMismatch(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        crash(in, out, "after-checkpoint", 2);
        XmlException mapping = assertThrows(XmlException.class, () -> Support.batches(in, out, TypedCorpus.mapping(TypedCorpus.plan()).timestamps(
                "ts", TimestampUnit.MILLIS).build(), ParquetOptions.defaults()));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, mapping.code());
        assertTrue(mapping.getMessage().contains("mapping"), mapping.getMessage());
        XmlException codec = assertThrows(XmlException.class, () -> Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults()
                .withCodec(ParquetOptions.Codec.GZIP)));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, codec.code(), codec.getMessage());
        XmlException layout = assertThrows(XmlException.class, () -> Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults()
                .withRowGroupTarget(1L << 20, 7)));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, layout.code(), layout.getMessage());
        // limits are not part of the identity: a resume may change them
        BatchReport ok = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults().withMaxPart(1000, 1L << 20)
                .withMaxScratchBytes(1L << 20));
        assertTrue(ok.complete(), String.valueOf(ok.failure()));
        assertCompleteAndIdentical(out);
    }

    @Test
    void ownershipAndExistingOutput(@TempDir Path dir) throws Exception {
        Path in = input(dir);
        Path out = dir.resolve("out");
        try (RunLock held = RunLock.acquire(out, "test")) {
            XmlException e = assertThrows(XmlException.class, () -> {
                BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
                if (r.failure() != null) {
                    throw r.failure();
                }
            });
            assertEquals(XmlErrorCode.RUN_IN_PROGRESS, e.code(), String.valueOf(e));
        }
        assertTrue(Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults()).complete());
        // a fresh run (no checkpoint) into a completed directory is refused; durable output is never recreated
        deleteTree(BatchOptions.sidecar(out));
        XmlException exists = assertThrows(XmlException.class, () -> {
            BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
            if (r.failure() != null) {
                throw r.failure();
            }
        });
        assertEquals(XmlErrorCode.OUTPUT_EXISTS, exists.code(), String.valueOf(exists));
        assertCompleteAndIdentical(out);
    }

    static void deleteTree(Path p) throws Exception {
        if (!Files.exists(p)) {
            return;
        }
        try (var s = Files.walk(p)) {
            for (Path x : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(x);
            }
        }
    }

    interface IoAction {
        void run() throws Exception;
    }

    static void io(IoAction a) {
        try {
            a.run();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
