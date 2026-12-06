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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** The sink SPI driven directly and edge cases of the BATCH form: null STAGED digest, lifecycle misuse, footer failure on a part, empty runs, names. */
class ParquetSpiContractTest {
    static final BatchSink.BatchId ID0 = new BatchSink.BatchId(0, 0, 0, "key-0");

    /** STAGED groups may be committed with a null digest (TypedOptions.digest off): the sink never needs it. */
    @Test
    void stagedCommitToleratesANullDigest(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("n.parquet");
        try (ParquetTypedSink sink = ParquetTypedSink.file(out, ParquetOptions.defaults())) {
            assertEquals(java.util.Set.of(TypedBatchSink.Capability.STAGED_DOCUMENT), sink.capabilities());
            sink.open(TypedCorpus.schema(), new BatchSink.Run("run", "identity", false));
            sink.beginBatch(ID0);
            assertFalse(Files.exists(out), "nothing published while staged");
            sink.prepare(ID0);
            assertFalse(Files.exists(out), "the footer is finalized in staging; nothing published by prepare");
            sink.commit(ID0, 0, null);
            assertEquals(BatchSink.Committed.UNKNOWN, sink.committed(ID0, null));
        }
        ParquetReadback.Result rb = ParquetReadback.read(out, null);
        assertEquals(0, rb.rows());
        assertEquals(ParquetCorpusTest.CORPUS_COLUMNS, rb.columns());
        assertEquals(List.of(), Support.staging(dir));
    }

    @Test
    void lifecycleMisuseIsRejectedAndReleaseIsIdempotent(@TempDir Path dir) throws Exception {
        ParquetTypedSink sink = ParquetTypedSink.file(dir.resolve("m.parquet"), ParquetOptions.defaults());
        assertThrows(IllegalStateException.class, () -> sink.beginBatch(ID0), "not open");
        sink.open(TypedCorpus.schema(), new BatchSink.Run("run", "identity", false));
        assertThrows(IllegalStateException.class, () -> sink.open(TypedCorpus.schema(), new BatchSink.Run("run", "identity", false)));
        assertThrows(IllegalStateException.class, () -> sink.prepare(ID0), "no group staged");
        assertThrows(IllegalStateException.class, () -> sink.commit(ID0, 0, null), "no group staged");
        sink.beginBatch(ID0);
        assertThrows(IllegalStateException.class, () -> sink.beginBatch(ID0), "one group at a time");
        sink.discard(ID0);
        sink.discard(ID0);
        sink.abort(new XmlException(XmlErrorCode.CANCELLED, "x", io.github.xmlith.XmlLocation.UNKNOWN));
        sink.close();
        sink.close();
        assertFalse(Files.exists(dir.resolve("m.parquet")));
        assertEquals(List.of(), Support.staging(dir));
        assertThrows(IllegalArgumentException.class, () -> new ParquetOptions(ParquetOptions.Codec.GZIP, 3, 1, 1, 1, 1, 64, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> ParquetOptions.defaults().withWriterThreads(-1));
    }

    /** BATCH: the footer of the second part fails; nothing of it is published, the first part stays, the resume completes. */
    @Test
    void batchFooterFailureThenResume(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path probe = dir.resolve("probe");
        assertTrue(Support.batches(in, probe, TypedCorpus.schema(), ParquetOptions.defaults()).complete());
        long partSize = Files.size(probe.resolve("part-00000001.parquet"));
        Path out = dir.resolve("out");
        int[] n = {0};
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint") && ++n[0] == 1) {
                Stage.testFaultAfterBytes = partSize - 1; // the trailing magic of the next part
            }
        };
        XmlException failure;
        try {
            BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
            assertFalse(r.complete());
            failure = r.failure();
        } catch (XmlException e) {
            failure = e;
        } finally {
            Checkpoint.crashHook = null;
            Stage.testFaultAfterBytes = -1;
        }
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_FAILED, failure.code(), String.valueOf(failure));
        assertTrue(String.valueOf(failure.getMessage()).contains("cannot finalize the Parquet footer"), failure.getMessage());
        assertEquals(1, Support.parts(out).size());
        assertEquals(List.of(), Support.staging(out));
        BatchReport resumed = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(resumed.complete(), String.valueOf(resumed.failure()));
        assertEquals(TypedCorpus.expected(), Support.partsText(out));
        assertEquals(3, Support.parts(out).size());
    }

    /** BATCH: a document without records completes with zero parts and a manifest; a re-run verifies it. */
    @Test
    void emptyDocumentBatches(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("empty.xml");
        Files.writeString(in, "<feed/>");
        Path out = dir.resolve("out");
        BatchReport r = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(List.of(), Support.parts(out));
        List<String> m = Files.readAllLines(out.resolve(ParquetTypedSink.MANIFEST), StandardCharsets.UTF_8);
        assertEquals(2, m.size());
        assertTrue(m.get(0).endsWith("\"batches\":0,\"records\":0,\"parts\":["), m.get(0));
        assertEquals("],\"chain\":\"\"}", m.get(1));
        BatchReport again = Support.batches(in, out, TypedCorpus.schema(), ParquetOptions.defaults());
        assertTrue(again.complete(), String.valueOf(again.failure()));
    }

    /** Column names with dots, spaces and non-ASCII letters are single flat leaf columns, read back by name by pyarrow. */
    @Test
    void columnNamesWithDotsSpacesAndUnicode(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field("a.b", "a", FieldType.INT).field("c d", "c", FieldType.STRING)
                .field("é名", "e", FieldType.LONG).toSink();
        BatchSchema s = TypedMapping.of(p).build();
        Path out = dir.resolve("names.parquet");
        assertTrue(Support.staged(p, s, out, "<feed><r><a>1</a><c>x</c><e>2</e></r></feed>".getBytes(StandardCharsets.UTF_8),
                ParquetOptions.defaults(), TypedOptions.defaults()).committed());
        assertEquals(List.of("a.b|INT32|OPTIONAL|-|-", "c d|BYTE_ARRAY|OPTIONAL|-|STRING", "é名|INT64|OPTIONAL|-|-"), ParquetReadback.read(out,
                null).columns());
        assertEquals(List.of("V1;V78;V2"), ParquetReadback.lines(out));
        PyArrowReadback.Result py = PyArrowReadback.read(out);
        assertEquals("# rows=1 schema=a.b:int32,c d:string,é名:int64", py.header());
        assertEquals(List.of("V1;V78;V2"), py.rows());
    }
}
