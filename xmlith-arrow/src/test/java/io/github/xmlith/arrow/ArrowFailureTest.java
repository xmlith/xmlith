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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.arrow.ArrowSupport.E;
import static io.github.xmlith.arrow.ArrowSupport.text;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.transform.RunControl;

/** Failure paths: allocator exhaustion, sink I/O failure, cancellation, conversion errors, existing targets, provisional streams. */
class ArrowFailureTest {

    @Test
    void allocatorExhaustionIsWorkingMemoryLimitPublishesNothingAndLeaksNothing(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("tiny.arrow");
        ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults().withAllocatorLimit(64));
        XmlErrorCode code = ArrowSupport.code(() -> ArrowSupport.file(sink, TypedCorpus.feedBytes(), TypedCorpus.schema(),
                TypedOptions.defaults()));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, code);
        assertFalse(Files.exists(out), "nothing published");
        assertEquals(List.of(), ArrowSupport.staging(dir), "staging removed");
        assertEquals(0, sink.leakedBytes());
        assertTrue(sink.peakAllocatedBytes() <= 64);

        // BATCH: the first group fails; no part is published, the run can be resumed with a larger limit
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path parts = dir.resolve("parts");
        ArrowTypedSink small = ArrowTypedSink.batches(parts, ArrowOptions.defaults().withAllocatorLimit(64));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, ArrowSupport.code(() -> ArrowSupport.batches(in, small, parts, TypedCorpus.schema(), 2)));
        assertEquals(List.of(), ArrowSupport.parts(parts));
        assertEquals(List.of(), ArrowSupport.staging(parts));
        assertEquals(0, small.leakedBytes());
        ArrowTypedSink big = ArrowTypedSink.batches(parts, ArrowOptions.defaults());
        BatchReport r = ArrowSupport.batches(in, big, parts, TypedCorpus.schema(), 2);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(parts));
    }

    /** The allocator bounds one chunk's vectors: a limit between one small and one large chunk separates them. */
    @Test
    void theAllocatorLimitBoundsOneChunk(@TempDir Path dir) throws Exception {
        ArrowTypedSink probe = ArrowTypedSink.file(dir.resolve("probe.arrow"), ArrowOptions.defaults());
        assertTrue(ArrowSupport.file(probe, TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults().withChunk(1, 1L << 20))
                .committed());
        long onePerChunk = probe.peakAllocatedBytes();
        ArrowTypedSink all = ArrowTypedSink.file(dir.resolve("all.arrow"), ArrowOptions.defaults());
        assertTrue(ArrowSupport.file(all, TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults()).committed());
        long sixPerChunk = all.peakAllocatedBytes();
        assertTrue(onePerChunk > 0 && onePerChunk < sixPerChunk, onePerChunk + " < " + sixPerChunk);
        // a limit that fits a one-row chunk but not a six-row chunk
        ArrowOptions bounded = ArrowOptions.defaults().withAllocatorLimit(onePerChunk);
        ArrowTypedSink ok = ArrowTypedSink.file(dir.resolve("ok.arrow"), bounded);
        assertTrue(ArrowSupport.file(ok, TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults().withChunk(1, 1L << 20))
                .committed());
        assertEquals(TypedCorpus.expected(), text(ArrowTypedReader.fileLines(dir.resolve("ok.arrow"))));
        ArrowTypedSink tooSmall = ArrowTypedSink.file(dir.resolve("big.arrow"), bounded);
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, ArrowSupport.code(() -> ArrowSupport.file(tooSmall, TypedCorpus.feedBytes(),
                TypedCorpus.schema(), TypedOptions.defaults())));
        assertFalse(Files.exists(dir.resolve("big.arrow")));
        for (ArrowTypedSink s : List.of(probe, all, ok, tooSmall)) {
            assertEquals(0, s.leakedBytes());
            assertEquals(0, s.allocatedBytes());
        }
    }

    @Test
    void sinkFailureMidDocumentPublishesNothingAndRemovesStaging(@TempDir Path dir) throws Exception {
        for (long after : new long[] {0, 100, 2000}) {
            Path out = dir.resolve("fail-" + after + ".arrow");
            ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults());
            Stage.testFaultAfterBytes = after;
            XmlErrorCode code;
            try {
                code = ArrowSupport.code(() -> ArrowSupport.file(sink, TypedCorpus.feedBytes(), TypedCorpus.schema(),
                        TypedOptions.defaults().withChunk(1, 1L << 20)));
            } finally {
                Stage.testFaultAfterBytes = -1;
            }
            assertEquals(XmlErrorCode.SINK_IO_ERROR, code, "fault after " + after + " bytes");
            assertFalse(Files.exists(out));
            assertEquals(List.of(), ArrowSupport.staging(dir));
            assertEquals(0, sink.leakedBytes());
        }
    }

    @Test
    void cancellationPublishesNothingStagedAndKeepsTheCommittedPrefixInBatches(@TempDir Path dir) throws Exception {
        RunControl rc = new RunControl();
        Path out = dir.resolve("cancelled.arrow");
        ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults());
        TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                new CancelOnFirstChunk(sink, rc), PipelineOptions.staged().withControl(rc), TypedOptions.defaults().withChunk(1, 1L << 20));
        assertEquals(XmlErrorCode.CANCELLED, r.transform().failure().code());
        assertFalse(Files.exists(out));
        assertEquals(List.of(), ArrowSupport.staging(dir));
        assertEquals(0, sink.leakedBytes());

        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path parts = dir.resolve("parts");
        RunControl brc = new RunControl();
        ArrowTypedSink bs = ArrowTypedSink.batches(parts, ArrowOptions.defaults());
        BatchReport cancelled = Pipeline.runTypedBatches(E, TypedCorpus.plan(), XmlSource.path(in), TypedCorpus.schema(),
                new CancelOnFirstChunk(bs, brc), PipelineOptions.staged().withControl(brc), BatchOptions.of(2, BatchOptions.sidecar(parts)),
                TypedOptions.defaults().withChunk(1, 1L << 20));
        assertFalse(cancelled.complete());
        assertEquals(XmlErrorCode.CANCELLED, cancelled.failure().code());
        assertFalse(Files.exists(parts.resolve(ArrowTypedSink.MANIFEST)));
        int kept = ArrowSupport.parts(parts).size();
        assertTrue(kept <= 1, "committed prefix only: " + kept);
        BatchReport resumed = ArrowSupport.batches(in, ArrowTypedSink.batches(parts, ArrowOptions.defaults()), parts, TypedCorpus.schema(), 2);
        assertTrue(resumed.complete(), String.valueOf(resumed.failure()));
        assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(parts));
        assertEquals(0, bs.leakedBytes());
    }

    @Test
    void everyCorpusErrorCaseFailsWithItsCodeAndPublishesNothing(@TempDir Path dir) throws Exception {
        for (TypedCorpus.Bad b : TypedCorpus.ERRORS) {
            Path out = dir.resolve(b.name().replace(' ', '-') + ".arrow");
            ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults());
            TypedReport r = ArrowSupport.file(sink, TypedCorpus.bad(b).getBytes(StandardCharsets.UTF_8), TypedCorpus.schema(),
                    TypedOptions.defaults());
            assertFalse(r.committed(), b.name());
            assertEquals(b.code(), r.transform().failure().code(), b.name());
            assertFalse(Files.exists(out), b.name());
            assertEquals(0, sink.leakedBytes());
        }
        assertEquals(List.of(), ArrowSupport.staging(dir));
    }

    @Test
    void anExistingTargetIsNeverReplaced(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("exists.arrow");
        Files.writeString(out, "not arrow");
        assertEquals(XmlErrorCode.OUTPUT_EXISTS, ArrowSupport.code(() -> ArrowSupport.file(ArrowTypedSink.file(out, ArrowOptions.defaults()),
                TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults())));
        assertEquals("not arrow", Files.readString(out));
        // appearing during the run: the no-clobber publication refuses it
        Path late = dir.resolve("late.arrow");
        Stage.testBeforePublish = () -> {
            try {
                Files.writeString(late, "someone else");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        };
        try {
            // the engine reports any failed STAGED sink commit as COMMIT_UNKNOWN; the cause is the refusal
            TypedReport r = ArrowSupport.file(ArrowTypedSink.file(late, ArrowOptions.defaults()), TypedCorpus.feedBytes(), TypedCorpus.schema(),
                    TypedOptions.defaults());
            assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, r.transform().failure().code());
            assertEquals(XmlErrorCode.OUTPUT_EXISTS, ((XmlException) r.transform().failure().getCause()).code());
        } finally {
            Stage.testBeforePublish = null;
        }
        assertEquals("someone else", Files.readString(late));
        assertEquals(List.of(), ArrowSupport.staging(dir));
    }

    /** PROVISIONAL is not atomic: rows written before a failure have left; there is no end-of-stream marker. */
    @Test
    void aProvisionalStreamKeepsTheRowsWrittenBeforeAFailure() throws Exception {
        String feed = TypedCorpus.feed(TypedCorpus.ROWS).replace("</feed>", "<r id='9'><i>2147483648</i></r></feed>");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ArrowTypedSink sink = ArrowTypedSink.stream(bytes, ArrowOptions.defaults());
        TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(feed.getBytes(StandardCharsets.UTF_8)), TypedCorpus.schema(),
                sink, PipelineOptions.provisional(), TypedOptions.defaults().withChunk(1, 1L << 20));
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, r.transform().failure().code());
        byte[] b = bytes.toByteArray();
        String delivered = text(ArrowTypedReader.streamLines(new ByteArrayInputStream(b)));
        // chunks are handed over when full (or at the end): the rows of every handed-over chunk have left
        assertTrue(!delivered.isEmpty() && TypedCorpus.expected().startsWith(delivered), "delivered rows stay: " + delivered);
        assertEquals(sink.recordBatches(), delivered.lines().count(), "one row per record batch at chunk size 1");
        // a complete stream ends with the end-of-stream marker (continuation + zero length); this one does not
        byte[] eos = {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0, 0, 0, 0};
        byte[] tail = java.util.Arrays.copyOfRange(b, b.length - 8, b.length);
        assertFalse(java.util.Arrays.equals(eos, tail), "no end-of-stream marker after a failure");
        assertEquals(0, sink.leakedBytes());
        // and a stream sink serves exactly one document
        assertTrue(sink.capabilities().equals(Set.of(TypedBatchSink.Capability.PROVISIONAL)));
    }

    @Test
    void unsupportedPublicationModesAreRejectedBeforeOutput(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("x.arrow");
        IllegalArgumentException staged = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> Pipeline.runTyped(
                E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                ArrowTypedSink.stream(new ByteArrayOutputStream(), ArrowOptions.defaults()), PipelineOptions.staged(), TypedOptions.defaults()));
        assertTrue(staged.getMessage().contains("STAGED"), staged.getMessage());
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> ArrowSupport.batches(in,
                ArrowTypedSink.file(out, ArrowOptions.defaults()), dir.resolve("b"), TypedCorpus.schema(), 2));
        assertFalse(Files.exists(out));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> ArrowOptions.defaults().withAllocatorLimit(0));
    }

    /** Cancels the run when the first chunk arrives (the coordinator checks between records). */
    static final class CancelOnFirstChunk extends ArrowSupport.Delegating {
        final RunControl rc;

        CancelOnFirstChunk(TypedBatchSink d, RunControl rc) {
            super(d);
            this.rc = rc;
        }

        @Override
        public void accept(TypedBatch b) {
            d.accept(b);
            rc.cancel();
        }
    }

    /** STAGED/PROVISIONAL commits may carry no canonical digest (TypedOptions.digest off): the sink never needs it. */
    @Test
    void stagedAndProvisionalCommitsAcceptANullDigest(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("null-digest.arrow");
        ArrowTypedSink f = ArrowTypedSink.file(out, ArrowOptions.defaults());
        TypedReport r = ArrowSupport.file(new NullDigest(f), TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults().withChunk(4,
                1L << 20));
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(TypedCorpus.expected(), text(ArrowTypedReader.fileLines(out)));
        assertEquals(0, f.leakedBytes());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ArrowTypedSink s = ArrowTypedSink.stream(bytes, ArrowOptions.defaults());
        assertTrue(Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(), new NullDigest(s),
                PipelineOptions.provisional(), TypedOptions.defaults()).committed());
        assertEquals(TypedCorpus.expected(), text(ArrowTypedReader.streamLines(new ByteArrayInputStream(bytes.toByteArray()))));
        assertEquals(0, s.leakedBytes());
        // direct SPI: an empty document committed without a digest
        BatchSink.BatchId id = new BatchSink.BatchId(0, 0, 0, "k");
        Path empty = dir.resolve("empty.arrow");
        try (ArrowTypedSink e = ArrowTypedSink.file(empty, ArrowOptions.defaults())) {
            e.open(TypedCorpus.schema(), new BatchSink.Run("r", "i", false));
            e.beginBatch(id);
            e.prepare(id);
            e.commit(id, 0, null);
        }
        assertEquals(List.of(), ArrowTypedReader.fileLines(empty));
        assertEquals(ArrowSchemas.toArrow(TypedCorpus.schema()), ArrowSupport.fileSchema(empty));
    }

    /** Passes {@code null} as the group digest of a STAGED/PROVISIONAL commit. */
    static final class NullDigest extends ArrowSupport.Delegating {
        NullDigest(TypedBatchSink d) {
            super(d);
        }

        @Override
        public void commit(BatchSink.BatchId id, long bytes, String sha) {
            d.commit(id, bytes, null);
        }
    }
}
