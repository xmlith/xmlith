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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.parquet.Support.E;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.transform.RunControl;

/**
 * Failure paths of the staged Parquet file: footer finalization and writer failures (injected through the engine's
 * staging fault hook), part and scratch limits, an existing target, conversion errors and cancellation. In every case
 * nothing is published and no staging file remains.
 */
class ParquetFailureTest {

    static XmlException cause(TypedReport r) {
        return r.transform().failure();
    }

    static boolean mentions(Throwable t, String s) {
        for (; t != null; t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains(s)) {
                return true;
            }
        }
        return false;
    }

    static void assertNothingPublished(Path dir, Path out) throws Exception {
        assertFalse(Files.exists(out), out + " must not be published");
        assertEquals(List.of(), Support.staging(dir), "staging removed");
    }

    /** Fails the write of the trailing magic, the footer length and bytes inside the footer: nothing is published. */
    @ParameterizedTest
    @EnumSource(ParquetOptions.Codec.class)
    void footerFinalizationFailurePublishesNothing(ParquetOptions.Codec codec, @TempDir Path dir) throws Exception {
        ParquetOptions po = ParquetOptions.defaults().withCodec(codec);
        Path good = dir.resolve("good.parquet");
        assertTrue(Support.staged(good, TypedCorpus.feedBytes(), po, TypedOptions.defaults()).committed());
        long size = Files.size(good);
        for (long cut : new long[] {size - 1, size - 6, size - 40, 4}) {
            Path out = dir.resolve("cut-" + cut + ".parquet");
            TypedReport r;
            Stage.testFaultAfterBytes = cut;
            try {
                r = Support.staged(out, TypedCorpus.feedBytes(), po, TypedOptions.defaults());
            } finally {
                Stage.testFaultAfterBytes = -1;
            }
            assertFalse(r.committed(), "cut at " + cut);
            assertTrue(mentions(cause(r), "cannot finalize the Parquet footer") && mentions(cause(r), "injected"), String.valueOf(cause(r)));
            assertNothingPublished(dir, out);
        }
    }

    /** Row groups flushed while chunks arrive: a write failure inside {@code accept} fails the run, nothing is published. */
    @Test
    void writerFailureDuringAcceptPublishesNothing(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("w.parquet");
        TypedReport r;
        Stage.testFaultAfterBytes = 300;
        try {
            r = Support.staged(out, TypedCorpus.feedBytes(), ParquetOptions.defaults().withRowGroupTarget(1L << 20, 1), TypedOptions.defaults()
                    .withChunk(1, 1L << 20));
        } finally {
            Stage.testFaultAfterBytes = -1;
        }
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, cause(r).code(), String.valueOf(cause(r)));
        assertTrue(mentions(cause(r), "the Parquet writer failed on a chunk"), String.valueOf(cause(r)));
        assertNothingPublished(dir, out);
    }

    @Test
    void partLimitsFailBeforePublication(@TempDir Path dir) throws Exception {
        Path rows = dir.resolve("rows.parquet");
        TypedReport r = Support.staged(rows, TypedCorpus.feedBytes(), ParquetOptions.defaults().withMaxPart(5, 1L << 30), TypedOptions.defaults()
                .withChunk(2, 1L << 20));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, cause(r).code(), String.valueOf(cause(r)));
        assertTrue(mentions(cause(r), "maxPartRows"));
        assertNothingPublished(dir, rows);
        // the byte limit while row groups are flushed during accept, and while the footer is finalized
        for (ParquetOptions po : List.of(ParquetOptions.defaults().withMaxPart(1L << 20, 400).withRowGroupTarget(1L << 20, 1),
                ParquetOptions.defaults().withMaxPart(1L << 20, 2_000))) {
            Path bytes = dir.resolve("bytes-" + po.rowGroupTargetRows() + ".parquet");
            r = Support.staged(bytes, TypedCorpus.feedBytes(), po, TypedOptions.defaults().withChunk(1, 1L << 20));
            assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, cause(r).code(), String.valueOf(cause(r)));
            assertTrue(mentions(cause(r), "maxPartBytes"));
            assertNothingPublished(dir, bytes);
        }
    }

    @Test
    void scratchLimitIsEnforcedBeforeAllocation(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("s.parquet");
        TypedReport r = Support.staged(out, TypedCorpus.feedBytes(), ParquetOptions.defaults().withMaxScratchBytes(64), TypedOptions.defaults()
                .withChunk(4, 1L << 20));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, cause(r).code(), String.valueOf(cause(r)));
        assertTrue(mentions(cause(r), "maxScratchBytes"));
        assertNothingPublished(dir, out);
        // the same rows fit a realistic bound; the sink reports its peak
        ParquetTypedSink sink = ParquetTypedSink.file(dir.resolve("ok.parquet"), ParquetOptions.defaults());
        TypedReport ok = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(), sink,
                PipelineOptions.staged(), TypedOptions.defaults().withChunk(4, 1L << 20));
        assertTrue(ok.committed());
        assertTrue(sink.scratchHighWater() > 0 && sink.scratchHighWater() < 4096, "scratch peak " + sink.scratchHighWater());
    }

    @Test
    void anExistingTargetIsNeverReplaced(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("exists.parquet");
        Files.writeString(out, "keep");
        XmlException e;
        try {
            TypedReport r = Support.staged(out, TypedCorpus.feedBytes(), ParquetOptions.defaults(), TypedOptions.defaults());
            assertFalse(r.committed());
            e = cause(r);
        } catch (XmlException thrown) {
            e = thrown;
        }
        assertEquals(XmlErrorCode.OUTPUT_EXISTS, e.code(), String.valueOf(e));
        assertEquals("keep", Files.readString(out));
        assertEquals(List.of(), Support.staging(dir));
        // a target created while the run writes (after open) is not replaced either: no-clobber publication in commit
        Path late = dir.resolve("late.parquet");
        Stage.testBeforePublish = () -> {
            try {
                Files.writeString(late, "raced");
            } catch (java.io.IOException x) {
                throw new java.io.UncheckedIOException(x);
            }
        };
        TypedReport r;
        try {
            r = Support.staged(late, TypedCorpus.feedBytes(), ParquetOptions.defaults(), TypedOptions.defaults());
        } finally {
            Stage.testBeforePublish = null;
        }
        assertFalse(r.committed());
        assertEquals("raced", Files.readString(late));
        assertEquals(List.of(), Support.staging(dir));
    }

    /** Every conversion error of the corpus, after a valid row, publishes nothing (STAGED). */
    @Test
    void conversionErrorsPublishNothing(@TempDir Path dir) throws Exception {
        for (TypedCorpus.Bad b : TypedCorpus.ERRORS) {
            String xml = TypedCorpus.feed(List.of(TypedCorpus.ROWS.get(0), new TypedCorpus.Row(9, b.xml(), null)));
            Path out = dir.resolve("e-" + b.name().replace(' ', '-') + ".parquet");
            TypedReport r = Support.staged(out, xml.getBytes(StandardCharsets.UTF_8), ParquetOptions.defaults(), TypedOptions.defaults()
                    .withChunk(1, 1L << 20));
            assertFalse(r.committed(), b.name());
            assertEquals(b.code(), cause(r).code(), b.name());
            assertNothingPublished(dir, out);
        }
    }

    /** Cancellation requested when every record has been read (before prepare/commit) and before the run starts. */
    @Test
    void cancelledStagedRunPublishesNothing(@TempDir Path dir) throws Exception {
        RunControl rc = new RunControl();
        InputStream in = new ByteArrayInputStream(TypedCorpus.feedBytes()) {
            @Override
            public synchronized int read(byte[] b, int o, int l) {
                int n = super.read(b, o, l);
                if (n < 0) {
                    rc.cancel();
                }
                return n;
            }
        };
        Path out = dir.resolve("c.parquet");
        TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.inputStream(in, true), TypedCorpus.schema(), ParquetTypedSink.file(
                out, ParquetOptions.defaults()), PipelineOptions.staged().withControl(rc), TypedOptions.defaults().withChunk(2, 1L << 20));
        assertEquals(XmlErrorCode.CANCELLED, cause(r).code(), String.valueOf(cause(r)));
        assertNothingPublished(dir, out);
        RunControl before = new RunControl();
        before.cancel();
        Path out2 = dir.resolve("c2.parquet");
        TypedReport r2 = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(), ParquetTypedSink
                .file(out2, ParquetOptions.defaults()), PipelineOptions.staged().withControl(before), TypedOptions.defaults());
        assertEquals(XmlErrorCode.CANCELLED, cause(r2).code());
        assertNothingPublished(dir, out2);
    }

    /** BATCH: cancellation after the first committed part keeps it; the resumed run completes with identical output. */
    @Test
    void cancelledBatchRunResumes(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path out = dir.resolve("out");
        RunControl rc = new RunControl();
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                rc.cancel();
            }
        };
        BatchReport first;
        try {
            first = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults(), PipelineOptions.staged().withControl(rc));
        } catch (XmlException e) {
            assertEquals(XmlErrorCode.CANCELLED, e.code());
            first = null;
        } finally {
            Checkpoint.crashHook = null;
        }
        if (first != null) {
            assertFalse(first.complete());
            assertEquals(XmlErrorCode.CANCELLED, first.failure().code(), String.valueOf(first.failure()));
        }
        assertEquals(1, Support.parts(out).size());
        assertFalse(Files.exists(out.resolve(ParquetTypedSink.MANIFEST)));
        BatchReport second = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(second.complete(), String.valueOf(second.failure()));
        assertEquals(1, second.batchesSkipped());
        assertEquals(3, Support.parts(out).size());
        assertEquals(TypedCorpus.expected(), Support.partsText(out));
        assertEquals(List.of(), Support.staging(out));
    }
}
