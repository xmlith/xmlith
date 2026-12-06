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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.ValidationOptions;

/** The shared semantic corpus through the native paths: typed batches, reference sink, JSON, query, validation, replay. */
class TypedSemanticTest {
    static final XmlEngine E = XmlEngine.secure();

    static TypedReport staged(Path out, byte[] xml, BatchSchema s, TypedOptions t) {
        return Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(xml), s, ReferenceTypedSink.file(out), PipelineOptions.staged(), t);
    }

    @Test
    void corpusRowsHaveTheExpectedTypedValues(@TempDir Path dir) throws Exception {
        BatchSchema s = TypedCorpus.schema();
        assertEquals(TypedCorpus.COLUMNS, s.columns().stream().map(BatchColumn::name).toList());
        for (TypedOptions t : List.of(TypedOptions.defaults().withDigest(true), TypedOptions.defaults().withChunk(1, 1L << 20).withDigest(true),
                TypedOptions.defaults().withChunk(4, 300).withDigest(true))) {
            Path out = dir.resolve("out-" + t.maxChunkRows() + "-" + t.maxChunkBytes());
            TypedReport r = staged(out, TypedCorpus.feedBytes(), s, t);
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            String expected = TypedCorpus.expected();
            assertEquals(expected, Files.readString(out), "chunking " + t);
            assertEquals(sha(expected), r.sha256(), "canonical digest equals the reference file content");
            assertEquals(expected.length(), r.logicalBytes());
            assertEquals(TypedCorpus.ROWS.size(), r.rows());
            assertTrue(r.memoryHighWater() > 0 && r.memoryHighWater() <= t.maxMemoryBytes());
        }
    }

    /** Presence states are visible in the native batch exactly (the companion column carries them to destinations). */
    @Test
    void presenceStatesInTheNativeBatch() {
        BatchSchema s = TypedCorpus.schema();
        List<String> states = new ArrayList<>();
        TypedBatchSink capture = new CaptureSink(b -> {
            for (int r = 0; r < b.rows(); r++) {
                states.add(b.presence(1, r) + "/" + b.presence(3, r) + "/" + b.presence(16, r));
            }
        });
        TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), s, capture,
                PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(List.of("PRESENT_VALUE/PRESENT_VALUE/PRESENT_VALUE", "MISSING/MISSING/PRESENT_VALUE", "NIL/PRESENT_EMPTY/PRESENT_VALUE",
                "PRESENT_VALUE/PRESENT_VALUE/PRESENT_VALUE", "PRESENT_EMPTY/MISSING/PRESENT_VALUE", "MISSING/MISSING/PRESENT_VALUE"), states);
    }

    @Test
    void everyErrorCaseFailsWithItsCodeAndPublishesNothing(@TempDir Path dir) throws Exception {
        BatchSchema s = TypedCorpus.schema();
        for (TypedCorpus.Bad b : TypedCorpus.ERRORS) {
            Path out = dir.resolve("e-" + b.name().replace(' ', '-'));
            TypedReport r = staged(out, TypedCorpus.bad(b).getBytes(StandardCharsets.UTF_8), s, TypedOptions.defaults());
            assertFalse(r.committed(), b.name());
            assertEquals(b.code(), r.transform().failure().code(), b.name() + ": " + r.transform().failure());
            assertFalse(Files.exists(out), b.name() + ": STAGED publishes nothing");
            assertFalse(r.transform().failure().getMessage().contains(b.xml()), "diagnostic is redacted");
        }
    }

    /** REJECT_RECORD for mapping conversion errors: the record is excluded and counted, the others are delivered. */
    @Test
    void mappingRejectionPolicy(@TempDir Path dir) throws Exception {
        TypedCorpus.Bad overflow = TypedCorpus.ERRORS.stream().filter(b -> b.name().equals("decimal precision overflow")).findFirst().orElseThrow();
        String xml = TypedCorpus.feed(List.of(TypedCorpus.ROWS.get(0), new TypedCorpus.Row(9, overflow.xml(), null), TypedCorpus.ROWS.get(1)));
        Path out = dir.resolve("out");
        TypedReport r = staged(out, xml.getBytes(StandardCharsets.UTF_8), TypedCorpus.schema(), TypedOptions.defaults().rejectingRecords());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(1, r.rejected());
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, r.firstRejection().code());
        assertTrue(r.firstRejection().getMessage().contains("column 'd'") && r.firstRejection().getMessage().contains("record 1"));
        assertEquals(TypedCorpus.ROWS.get(0).expected() + "\n" + TypedCorpus.ROWS.get(1).expected() + "\n", Files.readString(out));
    }

    /** Cross-format: the same rows as NDJSON (a documented profile difference: JSON writes null for both MISSING and NIL). */
    @Test
    void ndjsonOfTheSameRows() {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).required("id", "@id", FieldType.LONG)
                .field(FieldSpec.of("s", "s", FieldType.STRING).nillable()).field("s2", "s2", FieldType.STRING)
                .field(FieldSpec.of("df", "df", FieldType.LONG).defaultValue("42")).toNdjson();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(E, p, XmlSource.bytes(TypedCorpus.feedBytes()), OutputTarget.stream(bo), PipelineOptions.staged());
        assertTrue(r.committed());
        assertEquals("""
                {"id":1,"s":"héllo 😀","s2":"  padded  ","df":42}
                {"id":2,"s":null,"s2":null,"df":42}
                {"id":3,"s":null,"s2":"","df":7}
                {"id":4,"s":"   ","s2":"a\u0301😀 中文","df":42}
                {"id":5,"s":"","s2":null,"df":42}
                {"id":6,"s":null,"s2":null,"df":42}
                """, bo.toString(StandardCharsets.UTF_8));
    }

    /**
     * Query expressions over the same values (typed three-valued comparisons; absent values never match). Documented
     * profile difference: numeric query comparisons use xs:decimal lexical rules, so DOUBLE lexical forms with
     * exponents or INF/NaN are type mismatches and never match, while the DOUBLE field conversion accepts them.
     */
    @Test
    void queryFiltersOverTheSameValues(@TempDir Path dir) throws Exception {
        for (String[] c : new String[][] {{"i >= 0", "3,4,5"}, {"l > 0", "1"}, {"d < 0", "5"}, {"d > 1", "1"}, {"f > 1", ""}}) {
            TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).filter(c[0]).required("id", "@id", FieldType.LONG).toSink();
            BatchSchema s = TypedMapping.of(p).build();
            Path out = dir.resolve("q" + c[0].hashCode());
            TypedReport r = Pipeline.runTyped(E, p, XmlSource.bytes(TypedCorpus.feedBytes()), s, ReferenceTypedSink.file(out),
                    PipelineOptions.staged(), TypedOptions.defaults());
            assertTrue(r.committed(), c[0] + ": " + r.transform().failure());
            assertEquals(c[1], String.join(",", Files.readAllLines(out).stream().map(l -> l.substring(1)).toList()), c[0]);
        }
    }

    /** Native validation of the same values: lexical errors are schema-invalid; mapping-only errors are schema-valid. */
    @Test
    void validationAgreesWithTheConverters(@TempDir Path dir) throws Exception {
        PipelineOptions v = PipelineOptions.staged().validate(TypedCorpus.recordSchema(), ValidationOptions.failFast());
        TypedReport ok = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("valid")), v, TypedOptions.defaults());
        assertTrue(ok.committed(), String.valueOf(ok.transform().failure()));
        for (TypedCorpus.Bad b : TypedCorpus.ERRORS) {
            TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.bad(b).getBytes(StandardCharsets.UTF_8)),
                    TypedCorpus.schema(), ReferenceTypedSink.file(dir.resolve("v-" + b.name().replace(' ', '-'))), v, TypedOptions.defaults());
            assertFalse(r.committed(), b.name());
            boolean schemaInvalid = r.transform().failure().code() == XmlErrorCode.RECORD_INVALID;
            assertEquals(!b.xsdValid(), schemaInvalid, b.name() + ": " + r.transform().failure());
        }
    }

    @Test
    void mappingDecisionsAreExplicit() {
        TransformPlan p = TypedCorpus.plan();
        assertThrows(IllegalArgumentException.class, () -> TypedMapping.of(p).build(), "decimals and offsets need decisions");
        assertTrue(msg(() -> TypedCorpus.mapping(p).presenceColumns().build()) == null);
        String both = msg(() -> TypedMapping.of(p).integer("bi", 38).decimal("d", 20, 4).decimal("dr", 10, 2).text("dt")
                .offsets(OffsetPolicy.INSTANT_ONLY).build());
        assertTrue(both.contains("'s' can be both MISSING and NIL"), both);
        assertTrue(msg(() -> TypedMapping.of(p).decimal("d", 77, 0)).contains("1..76"));
        assertTrue(msg(() -> TypedMapping.of(p).decimal("nope", 5, 0).build()).contains("no output column 'nope'"));
        assertTrue(msg(() -> TypedCorpus.mapping(p).decimal("i", 5, 0).build()).contains("apply to DECIMAL"));
        assertTrue(msg(() -> TypedMapping.of(p).presenceColumn("bad\uD800")).contains("Unicode"));
        TransformPlan repeated = Transform.records("/feed/r", TypedCorpus.NS).field(FieldSpec.of("t", "t", FieldType.STRING).many(5))
                .toSink();
        assertTrue(msg(() -> TypedMapping.of(repeated).build()).contains("flat records only"));
        BatchSchema lossy = TypedMapping.of(p).collapseMissingAndNil().integer("bi", 38).decimal("d", 20, 4).decimal("dr", 10, 2, RoundingMode.DOWN)
                .text("dt").offsets(OffsetPolicy.INSTANT_ONLY).timestamps(TimestampUnit.NANOS).build();
        assertTrue(lossy.column(1).lossyNull());
        assertFalse(lossy.identity().equals(TypedCorpus.schema().identity()), "every mapping decision changes the identity");
        assertFalse(TypedCorpus.mapping(p).timestamps("ts", TimestampUnit.MILLIS).build().identity().equals(TypedCorpus.schema().identity()));
    }

    static String msg(Runnable r) {
        try {
            r.run();
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    @Test
    void temporalUnitsAndTruncation(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field("ts", "ts", FieldType.DATE_TIME).toSink();
        // the exact INT64 nanosecond range: Long.MIN_VALUE and Long.MAX_VALUE nanoseconds from the epoch
        byte[] xml = "<feed><r><ts>1677-09-21T00:12:43.145224192</ts></r><r><ts>2262-04-11T23:47:16.854775807</ts></r></feed>"
                .getBytes(StandardCharsets.UTF_8);
        TypedReport nanos = Pipeline.runTyped(E, p, XmlSource.bytes(xml), TypedMapping.of(p).timestamps(TimestampUnit.NANOS).build(),
                ReferenceTypedSink.file(dir.resolve("n")), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(nanos.committed(), String.valueOf(nanos.transform().failure()));
        assertEquals(List.of("V-9223372036854775808", "V9223372036854775807"), Files.readAllLines(dir.resolve("n")));
        byte[] beyond = "<feed><r><ts>2262-04-11T23:47:16.854775808</ts></r></feed>".getBytes(StandardCharsets.UTF_8);
        TypedReport over = Pipeline.runTyped(E, p, XmlSource.bytes(beyond), TypedMapping.of(p).timestamps(TimestampUnit.NANOS).build(),
                ReferenceTypedSink.file(dir.resolve("o")), PipelineOptions.staged(), TypedOptions.defaults());
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, over.transform().failure().code());
        TypedReport ms = Pipeline.runTyped(E, p, XmlSource.bytes(xml), TypedMapping.of(p).timestamps(TimestampUnit.MILLIS)
                .allowTemporalTruncation().build(), ReferenceTypedSink.file(dir.resolve("m")), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(ms.committed());
        assertEquals(List.of("V-9223372036855", "V9223372036854"), Files.readAllLines(dir.resolve("m")), "floored to milliseconds");
    }

    @Test
    void boundsAndMemory(@TempDir Path dir) throws Exception {
        TypedReport tiny = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("a")), PipelineOptions.staged().withMaxOutputBytes(100), TypedOptions.defaults());
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, tiny.transform().failure().code());
        assertFalse(Files.exists(dir.resolve("a")));
        TypedReport row = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("b")), PipelineOptions.staged(), TypedOptions.defaults().withChunk(8, 64));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, row.transform().failure().code(), "a single row above maxChunkBytes");
        // the batch buffers are reserved before allocation: a budget below one chunk fails before any output
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, assertThrows(XmlException.class, () -> Pipeline.runTyped(E, TypedCorpus.plan(),
                XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(), ReferenceTypedSink.file(dir.resolve("c")),
                PipelineOptions.staged(), TypedOptions.defaults().withMaxMemoryBytes(1024))).code());
        assertFalse(Files.exists(dir.resolve("c")));
    }

    /** BATCH publication through the reference sink: crash, resume, identical canonical output; changed mapping refused. */
    @Test
    void typedBatchesRecoverAndBindTheMapping(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, TypedCorpus.feedBytes());
        Path out = dir.resolve("out");
        int[] n = {0};
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint") && ++n[0] == 2) {
                throw new IllegalStateException("crash after batch 1");
            }
        };
        try {
            BatchReport first = batches(in, out, TypedCorpus.schema());
            assertFalse(first.complete());
        } catch (IllegalStateException expected) {
            // the injected crash
        } finally {
            Checkpoint.crashHook = null;
        }
        XmlException changed = assertThrows(XmlException.class, () -> batches(in, out, TypedCorpus.mapping(TypedCorpus.plan())
                .timestamps("ts", TimestampUnit.MILLIS).build()));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, changed.code());
        assertTrue(changed.getMessage().contains("mapping"), changed.getMessage());
        BatchReport second = batches(in, out, TypedCorpus.schema());
        assertTrue(second.complete(), String.valueOf(second.failure()));
        assertEquals(2, second.batchesSkipped(), "two committed batches replayed and verified");
        assertEquals(TypedCorpus.ROWS.size(), second.typed().rows());
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            all.append(Files.readString(out.resolve(String.format("part-%08d.typed", i))));
        }
        assertEquals(TypedCorpus.expected(), all.toString());
        BatchReport again = batches(in, out, TypedCorpus.schema());
        assertTrue(again.complete());
        assertEquals(0, again.batchesCommitted());
    }

    static BatchReport batches(Path in, Path out, BatchSchema s) {
        return Pipeline.runTypedBatches(E, TypedCorpus.plan(), XmlSource.path(in), s, ReferenceTypedSink.batches(out), PipelineOptions.staged(),
                BatchOptions.of(2, BatchOptions.sidecar(out)), TypedOptions.defaults());
    }

    static String sha(String s) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    /** A capturing STAGED sink (test helper). */
    static final class CaptureSink implements TypedBatchSink {
        final java.util.function.Consumer<TypedBatch> each;

        CaptureSink(java.util.function.Consumer<TypedBatch> each) {
            this.each = each;
        }

        public java.util.Set<Capability> capabilities() {
            return java.util.EnumSet.of(Capability.STAGED_DOCUMENT);
        }

        public String identity() {
            return "capture";
        }

        public void open(BatchSchema s, io.github.xmlith.pipeline.BatchSink.Run r) {
        }

        public void beginBatch(io.github.xmlith.pipeline.BatchSink.BatchId id) {
        }

        public void accept(TypedBatch b) {
            each.accept(b);
        }

        public void commit(io.github.xmlith.pipeline.BatchSink.BatchId id, long bytes, String sha) {
        }

        public void discard(io.github.xmlith.pipeline.BatchSink.BatchId id) {
        }

        public io.github.xmlith.pipeline.BatchSink.Committed committed(io.github.xmlith.pipeline.BatchSink.BatchId id, String sha) {
            return io.github.xmlith.pipeline.BatchSink.Committed.UNKNOWN;
        }

        public void abort(XmlException e) {
        }

        public void close() {
        }
    }
}
