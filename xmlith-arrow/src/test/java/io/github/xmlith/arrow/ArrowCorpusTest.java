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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.arrow.ArrowSupport.E;
import static io.github.xmlith.arrow.ArrowSupport.text;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.BitVector;
import org.apache.arrow.vector.DecimalVector;
import org.apache.arrow.vector.Float8Vector;
import org.apache.arrow.vector.IntVector;
import org.apache.arrow.vector.TinyIntVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.ipc.ArrowFileReader;
import org.apache.arrow.vector.ipc.message.IpcOption;
import org.apache.arrow.vector.types.MetadataVersion;
import org.apache.arrow.vector.types.pojo.Field;
import org.apache.arrow.vector.types.pojo.Schema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.OffsetPolicy;
import io.github.xmlith.pipeline.typed.Presence;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** The shared semantic corpus through the three Arrow forms, read back by Arrow Java and pinned pyarrow. */
class ArrowCorpusTest {
    /** Arrow types of the corpus mapping as pyarrow prints them (independent reader's view of the schema). */
    static final String PYARROW_SCHEMA = "id:int64,s:string,s__presence:int8,s2:string,i:int32,l:int64,bi:decimal128(38, 0),"
            + "d:decimal128(20, 4),dr:decimal128(10, 2),dt:string,f:double,b:bool,dd:date32[day],ts:timestamp[us],"
            + "ot:timestamp[us, tz=UTC],ot__offset:int32,df:int64";

    @Test
    void corpusThroughTheFileSinkAtEveryChunkSize(@TempDir Path dir) throws Exception {
        for (int rows : new int[] {1, 4, 8192}) {
            Path out = dir.resolve("corpus-" + rows + ".arrow");
            ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults());
            TypedReport r = ArrowSupport.file(sink, TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults().withChunk(rows, 1L << 20));
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            assertEquals(TypedCorpus.expected(), text(ArrowTypedReader.fileLines(out)), "chunk rows " + rows);
            int n = TypedCorpus.ROWS.size();
            assertEquals((n + rows - 1) / rows, sink.recordBatches(), "one record batch per chunk (partial last batch)");
            assertEquals(0, sink.leakedBytes());
            assertEquals(0, sink.allocatedBytes());
            assertTrue(sink.peakAllocatedBytes() > 0 && sink.peakAllocatedBytes() <= ArrowOptions.DEFAULT_ALLOCATOR_LIMIT);
            assertEquals(List.of(), ArrowSupport.staging(dir));
        }
    }

    /** 1,000 rows (the corpus rows cycled, new ids): validity and boolean bitmaps across many 64-bit words and partial bytes. */
    @Test
    void manyRowsAcrossBitmapWordsAndPartialBatches(@TempDir Path dir) throws Exception {
        List<TypedCorpus.Row> rows = ArrowSupport.cycledRows(1000);
        String expected = ArrowSupport.expected(rows);
        byte[] xml = TypedCorpus.feed(rows).getBytes(StandardCharsets.UTF_8);
        for (int chunk : new int[] {64, 100, 8192}) {
            Path out = dir.resolve("many-" + chunk + ".arrow");
            ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults());
            TypedReport r = ArrowSupport.file(sink, xml, TypedCorpus.schema(), TypedOptions.defaults().withChunk(chunk, 1L << 20));
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            assertEquals(expected, text(ArrowTypedReader.fileLines(out)), "chunk " + chunk);
            assertEquals((1000 + chunk - 1) / chunk, sink.recordBatches());
            assertEquals(0, sink.leakedBytes());
            if (chunk == 100) {
                PyArrowReadback.Result py = ArrowSupport.pyarrow(out, "many-rows");
                assertEquals("# rows=1000 schema=" + PYARROW_SCHEMA, py.header());
                assertEquals(expected, py.text());
            }
        }
    }

    @Test
    void theArrowSchemaRecordsTypesNullabilityAndRoles(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("corpus.arrow");
        assertTrue(ArrowSupport.file(ArrowTypedSink.file(out, ArrowOptions.defaults()), TypedCorpus.feedBytes(), TypedCorpus.schema(),
                TypedOptions.defaults()).committed());
        Schema s;
        try (RootAllocator a = new RootAllocator(1 << 24); FileChannel ch = FileChannel.open(out, StandardOpenOption.READ);
                ArrowFileReader r = new ArrowFileReader(ch, a)) {
            s = r.getVectorSchemaRoot().getSchema();
        }
        assertEquals(ArrowSchemas.toArrow(TypedCorpus.schema()), s);
        assertEquals(TypedCorpus.COLUMNS, s.getFields().stream().map(Field::getName).toList());
        Map<String, String> types = new LinkedHashMap<>();
        for (Field f : s.getFields()) {
            types.put(f.getName(), f.getType() + (f.isNullable() ? "?" : "") + "/" + f.getMetadata().get(ArrowSchemas.ROLE) + "/"
                    + f.getMetadata().get(ArrowSchemas.SOURCE_TYPE));
        }
        assertEquals("Int(64, true)/value/LONG", types.get("id"), "required: not nullable");
        assertEquals("Utf8?/value/STRING", types.get("s"));
        assertEquals("Int(8, true)/presence/STRING", types.get("s__presence"), "presence companion is never null");
        assertEquals("Int(32, true)?/value/INT", types.get("i"));
        assertEquals("Decimal(38, 0, 128)?/value/BIG_INTEGER", types.get("bi"));
        assertEquals("Decimal(20, 4, 128)?/value/DECIMAL", types.get("d"));
        assertEquals("Decimal(10, 2, 128)?/value/DECIMAL", types.get("dr"));
        assertEquals("Utf8?/value/DECIMAL", types.get("dt"), "text() mapping of a decimal");
        assertEquals("FloatingPoint(DOUBLE)?/value/DOUBLE", types.get("f"));
        assertEquals("Bool?/value/BOOLEAN", types.get("b"));
        assertEquals("Date(DAY)?/value/DATE", types.get("dd"));
        assertEquals("Timestamp(MICROSECOND, null)?/value/DATE_TIME", types.get("ts"), "local timestamps carry no time zone");
        assertEquals("Timestamp(MICROSECOND, UTC)?/value/OFFSET_DATE_TIME", types.get("ot"), "instants are UTC");
        assertEquals("Int(32, true)?/offset/OFFSET_DATE_TIME", types.get("ot__offset"));
        assertEquals(TypedCorpus.schema().identity(), s.getCustomMetadata().get(ArrowSchemas.MAPPING));
        assertEquals(ArrowSchemas.FORMAT_VALUE, s.getCustomMetadata().get(ArrowSchemas.FORMAT));
    }

    /** Null vs empty, MISSING vs NIL (presence column), zero/false, whitespace, Unicode and exact decimals, cell by cell. */
    @Test
    void presenceNullsEmptyStringsZerosUnicodeAndDecimalsCellByCell(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("corpus.arrow");
        assertTrue(ArrowSupport.file(ArrowTypedSink.file(out, ArrowOptions.defaults()), TypedCorpus.feedBytes(), TypedCorpus.schema(),
                TypedOptions.defaults().withChunk(4, 1L << 20)).committed());
        Map<Long, Map<String, Object>> rows = new LinkedHashMap<>();
        try (RootAllocator a = new RootAllocator(1 << 24); FileChannel ch = FileChannel.open(out, StandardOpenOption.READ);
                ArrowFileReader r = new ArrowFileReader(ch, a)) {
            VectorSchemaRoot root = r.getVectorSchemaRoot();
            while (r.loadNextBatch()) {
                for (int i = 0; i < root.getRowCount(); i++) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (Field f : root.getSchema().getFields()) {
                        row.put(f.getName(), root.getVector(f.getName()).getObject(i));
                    }
                    row.put("f.bits", root.getVector("f").isNull(i) ? null : Double.doubleToRawLongBits(((Float8Vector) root.getVector("f")).get(i)));
                    row.put("s.null", ((VarCharVector) root.getVector("s")).isNull(i));
                    row.put("presence", (int) ((TinyIntVector) root.getVector("s__presence")).get(i));
                    row.put("i.null", ((IntVector) root.getVector("i")).isNull(i));
                    row.put("b.null", ((BitVector) root.getVector("b")).isNull(i));
                    row.put("l.null", ((BigIntVector) root.getVector("l")).isNull(i));
                    row.put("d.decimal", ((DecimalVector) root.getVector("d")).getObject(i));
                    rows.put(((BigIntVector) root.getVector("id")).get(i), row);
                }
            }
        }
        // MISSING vs NIL: both null in the value column, distinguished by the presence companion
        assertEquals(true, rows.get(2L).get("s.null"));
        assertEquals(Presence.MISSING.code(), rows.get(2L).get("presence"));
        assertEquals(true, rows.get(3L).get("s.null"));
        assertEquals(Presence.NIL.code(), rows.get(3L).get("presence"));
        // empty string is a value, never null; whitespace is kept as written
        assertEquals(false, rows.get(5L).get("s.null"));
        assertEquals("", rows.get(5L).get("s").toString());
        assertEquals(Presence.PRESENT_EMPTY.code(), rows.get(5L).get("presence"));
        assertEquals("", rows.get(3L).get("s2").toString(), "<s2/> is the empty string");
        assertNull(rows.get(2L).get("s2"), "absent s2 is null");
        assertEquals("   ", rows.get(4L).get("s").toString());
        assertEquals("  padded  ", rows.get(1L).get("s2").toString());
        // Unicode (non-BMP included)
        assertEquals("héllo 😀", rows.get(1L).get("s").toString());
        assertEquals("a\u0301😀 中文", rows.get(4L).get("s2").toString(), "combining sequence kept, never normalized");
        assertEquals(Presence.PRESENT_VALUE.code(), rows.get(1L).get("presence"));
        // zero and false are values
        assertEquals(0, rows.get(3L).get("i"));
        assertEquals(false, rows.get(3L).get("i.null"));
        assertEquals(false, rows.get(3L).get("b"));
        assertEquals(false, rows.get(3L).get("b.null"));
        assertEquals(0L, rows.get(3L).get("l"));
        assertEquals(true, rows.get(2L).get("l.null"));
        // floating-point specials by raw bits
        assertEquals(Double.doubleToRawLongBits(-0.0), rows.get(1L).get("f.bits"));
        assertEquals(Double.doubleToRawLongBits(Double.NaN), rows.get(3L).get("f.bits"));
        assertEquals(Double.doubleToRawLongBits(Double.NEGATIVE_INFINITY), rows.get(4L).get("f.bits"));
        assertEquals(Double.doubleToRawLongBits(Double.MAX_VALUE), rows.get(6L).get("f.bits"));
        // exact decimals (scale preserved), integer bounds
        assertEquals(new BigDecimal("12345678901234.5678"), rows.get(1L).get("d.decimal"));
        assertEquals(new BigDecimal("-9999999999999999.9999"), rows.get(5L).get("d.decimal"));
        assertEquals(new BigDecimal("0.1000"), rows.get(6L).get("d.decimal"));
        assertEquals(new BigDecimal("-123456789012345678901234567890"), rows.get(1L).get("bi"));
        assertEquals(new BigDecimal("99999999999999999999999999999999999999"), rows.get(5L).get("bi"));
        assertEquals(new BigDecimal("12345679.00"), rows.get(5L).get("dr"), "HALF_EVEN rounding declared in the mapping");
        assertEquals(Integer.MIN_VALUE, rows.get(1L).get("i"));
        assertEquals(Long.MAX_VALUE, rows.get(1L).get("l"));
        assertEquals(Long.MIN_VALUE, rows.get(5L).get("l"));
        assertEquals(42L, rows.get(2L).get("df"), "declared default");
    }

    @Test
    void corpusThroughTheStreamSink(@TempDir Path dir) throws Exception {
        for (IpcOption ipc : List.of(IpcOption.DEFAULT, new IpcOption(true, MetadataVersion.V5))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ArrowTypedSink sink = ArrowTypedSink.stream(bytes, ArrowOptions.defaults().withIpc(ipc));
            TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(), sink,
                    PipelineOptions.provisional(), TypedOptions.defaults().withChunk(4, 1L << 20));
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            assertEquals(TypedCorpus.expected(), text(ArrowTypedReader.streamLines(new ByteArrayInputStream(bytes.toByteArray()))),
                    "legacy=" + ipc.write_legacy_ipc_format);
            assertEquals(2, sink.recordBatches());
            assertEquals(0, sink.leakedBytes());
        }
    }

    @Test
    void corpusThroughDurableParts(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path out = dir.resolve("out");
        ArrowTypedSink sink = ArrowTypedSink.batches(out, ArrowOptions.defaults());
        BatchReport r = ArrowSupport.batches(in, sink, out, TypedCorpus.schema(), 2);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(3, ArrowSupport.parts(out).size());
        assertEquals(TypedCorpus.expected(), ArrowSupport.partsText(out));
        assertTrue(Files.exists(out.resolve(ArrowTypedSink.MANIFEST)));
        List<String> manifest = Files.readAllLines(out.resolve(ArrowTypedSink.MANIFEST));
        assertEquals(5, manifest.size(), "header, three part lines, trailer");
        assertTrue(manifest.get(1).startsWith("{\"name\":\"part-00000000.arrow\",\"sha256\":\"" + ArrowTypedSink.fileSha256(out.resolve(
                "part-00000000.arrow")) + "\",\"typedSha256\":\""), manifest.get(1));
        assertTrue(manifest.get(4).startsWith("],\"rows\":6,\"chain\":\""), manifest.get(4));
        assertEquals(0, sink.leakedBytes());
        assertTrue(sink.peakAllocatedBytes() > 0);
        assertEquals(List.of(), ArrowSupport.staging(out));
    }

    /** Decimal256 for 38 < p <= 76: the same canonical lines as the corpus (unscaled values at the same scales). */
    @Test
    void decimal256Mapping(@TempDir Path dir) throws Exception {
        TransformPlan p = TypedCorpus.plan();
        BatchSchema wide = TypedCorpus.mapping(p).integer("bi", 76).decimal("d", 76, 4).build();
        Path out = dir.resolve("wide.arrow");
        assertTrue(ArrowSupport.file(ArrowTypedSink.file(out, ArrowOptions.defaults()), TypedCorpus.feedBytes(), wide,
                TypedOptions.defaults()).committed());
        assertEquals(TypedCorpus.expected(), text(ArrowTypedReader.fileLines(out)));
        Schema s = ArrowSupport.fileSchema(out);
        assertEquals(ArrowSchemas.toArrow(wide), s);
        assertEquals("Decimal(76, 0, 256)", s.findField("bi").getType().toString());
        assertEquals("Decimal(76, 4, 256)", s.findField("d").getType().toString());
        assertEquals("Decimal(10, 2, 128)", s.findField("dr").getType().toString(), "p ≤ 38 stays decimal128");
    }

    /** Timestamp units incl. the exact INT64 nanosecond boundaries; the reference sink on the same input is the oracle. */
    @Test
    void timestampUnitsAndNanosecondBoundaries(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field("ts", "ts", FieldType.DATE_TIME)
                .field("ot", "ot", FieldType.OFFSET_DATE_TIME).toSink();
        byte[] xml = nanosBoundaries();
        for (TimestampUnit unit : TimestampUnit.values()) {
            TypedMapping m = TypedMapping.of(p).timestamps(unit).offsets(OffsetPolicy.INSTANT_ONLY);
            if (unit != TimestampUnit.NANOS) {
                m.allowTemporalTruncation();
            }
            BatchSchema s = m.build();
            Path ref = dir.resolve("ref-" + unit);
            TypedReport rr = Pipeline.runTyped(E, p, XmlSource.bytes(xml), s, ReferenceTypedSink.file(ref), PipelineOptions.staged(),
                    TypedOptions.defaults());
            assertTrue(rr.committed(), String.valueOf(rr.transform().failure()));
            Path out = dir.resolve("ts-" + unit + ".arrow");
            TypedReport r = Pipeline.runTyped(E, p, XmlSource.bytes(xml), s, ArrowTypedSink.file(out, ArrowOptions.defaults()),
                    PipelineOptions.staged(), TypedOptions.defaults());
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            assertEquals(Files.readString(ref), text(ArrowTypedReader.fileLines(out)), unit.name());
            Schema schema = ArrowSupport.fileSchema(out);
            assertEquals(ArrowSchemas.toArrow(s), schema);
            String u = switch (unit) {
                case MILLIS -> "MILLISECOND";
                case MICROS -> "MICROSECOND";
                case NANOS -> "NANOSECOND";
            };
            assertEquals("Timestamp(" + u + ", null)", schema.findField("ts").getType().toString());
            assertEquals("Timestamp(" + u + ", UTC)", schema.findField("ot").getType().toString());
        }
        assertTrue(Files.readString(dir.resolve("ref-NANOS")).startsWith("V-9223372036854775808;V-9223372036854775808\n"),
                "the boundary rows reach Long.MIN_VALUE nanoseconds");
    }

    static byte[] nanosBoundaries() {
        return ("<feed><r><ts>1677-09-21T00:12:43.145224192</ts><ot>1677-09-21T00:12:43.145224192Z</ot></r>"
                + "<r><ts>2262-04-11T23:47:16.854775807</ts><ot>2262-04-11T23:47:16.854775807Z</ot></r><r/>"
                + "<r><ts>1970-01-01T00:00:00</ts><ot>1970-01-01T00:00:00+14:00</ot></r></feed>").getBytes(StandardCharsets.UTF_8);
    }

    /** Independent readback: pinned pyarrow 26.0.1 reads the file, the stream and every part exactly as expected. */
    @Test
    void pyarrowReadsTheFileTheStreamAndEveryPart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("corpus.arrow");
        assertTrue(ArrowSupport.file(ArrowTypedSink.file(file, ArrowOptions.defaults()), TypedCorpus.feedBytes(), TypedCorpus.schema(),
                TypedOptions.defaults().withChunk(4, 1L << 20)).committed());
        PyArrowReadback.Result f = ArrowSupport.pyarrow(file, "file");
        assertEquals("# rows=6 schema=" + PYARROW_SCHEMA, f.header());
        assertEquals(TypedCorpus.expected(), f.text());

        for (IpcOption ipc : List.of(IpcOption.DEFAULT, new IpcOption(true, MetadataVersion.V5))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            assertTrue(Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                    ArrowTypedSink.stream(bytes, ArrowOptions.defaults().withIpc(ipc)), PipelineOptions.provisional(),
                    TypedOptions.defaults().withChunk(1, 1L << 20)).committed());
            String name = ipc.write_legacy_ipc_format ? "stream-legacy" : "stream";
            Path stream = dir.resolve(name + ".arrows");
            Files.write(stream, bytes.toByteArray());
            PyArrowReadback.Result s = ArrowSupport.pyarrow(stream, name);
            assertEquals("# rows=6 schema=" + PYARROW_SCHEMA, s.header());
            assertEquals(TypedCorpus.expected(), s.text(), name);
        }

        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path out = dir.resolve("parts");
        assertTrue(ArrowSupport.batches(in, ArrowTypedSink.batches(out, ArrowOptions.defaults()), out, TypedCorpus.schema(), 2).complete());
        StringBuilder all = new StringBuilder();
        List<String> headers = new ArrayList<>();
        for (Path part : ArrowSupport.parts(out)) {
            PyArrowReadback.Result r = ArrowSupport.pyarrow(part, part.getFileName().toString().replace(".arrow", ""));
            assertEquals(r.text(), text(ArrowTypedReader.fileLines(part)), "Java and pyarrow agree on " + part.getFileName());
            headers.add(r.header());
            all.append(r.text());
        }
        assertEquals(List.of("# rows=2 schema=" + PYARROW_SCHEMA, "# rows=2 schema=" + PYARROW_SCHEMA, "# rows=2 schema=" + PYARROW_SCHEMA),
                headers);
        assertEquals(TypedCorpus.expected(), all.toString());

        BatchSchema wide = TypedCorpus.mapping(TypedCorpus.plan()).integer("bi", 76).decimal("d", 76, 4).build();
        Path w = dir.resolve("wide.arrow");
        assertTrue(ArrowSupport.file(ArrowTypedSink.file(w, ArrowOptions.defaults()), TypedCorpus.feedBytes(), wide, TypedOptions.defaults())
                .committed());
        PyArrowReadback.Result wr = ArrowSupport.pyarrow(w, "decimal256");
        assertEquals("# rows=6 schema=" + PYARROW_SCHEMA.replace("bi:decimal128(38, 0)", "bi:decimal256(76, 0)")
                .replace("d:decimal128(20, 4)", "d:decimal256(76, 4)"), wr.header());
        assertEquals(TypedCorpus.expected(), wr.text());

        TransformPlan tp = Transform.records("/feed/r", TypedCorpus.NS).field("ts", "ts", FieldType.DATE_TIME)
                .field("ot", "ot", FieldType.OFFSET_DATE_TIME).toSink();
        BatchSchema ns = TypedMapping.of(tp).timestamps(TimestampUnit.NANOS).offsets(OffsetPolicy.INSTANT_ONLY).build();
        Path ref = dir.resolve("ref-ns");
        assertTrue(Pipeline.runTyped(E, tp, XmlSource.bytes(nanosBoundaries()), ns, ReferenceTypedSink.file(ref), PipelineOptions.staged(),
                TypedOptions.defaults()).committed());
        Path n = dir.resolve("nanos.arrow");
        assertTrue(Pipeline.runTyped(E, tp, XmlSource.bytes(nanosBoundaries()), ns, ArrowTypedSink.file(n, ArrowOptions.defaults()),
                PipelineOptions.staged(), TypedOptions.defaults()).committed());
        PyArrowReadback.Result nr = ArrowSupport.pyarrow(n, "nanos");
        assertEquals("# rows=4 schema=ts:timestamp[ns],ot:timestamp[ns, tz=UTC]", nr.header());
        assertEquals(Files.readString(ref), nr.text());
        assertFalse(nr.text().isEmpty());
    }
}
