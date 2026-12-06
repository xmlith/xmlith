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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransactionState;
import io.github.xmlith.transform.TransactionalSink;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.XmlRecordOptions;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.SchemaSource;

/**
 * Contract tests of the pipeline publication paths, provider validation and sink callbacks.
 */
class PipelineContractTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.none();
    static final DocumentValidator DV = DocumentValidator.compile(SchemaSource.bytes(PipelineRegressionTest.INT_XSD.getBytes(
            StandardCharsets.UTF_8), "i.xsd"));
    static final TransformPlan V_SINK = Transform.records("/r/a", NS).field("v", "v", FieldType.STRING).toSink();
    static final TransformPlan ID_ND = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toNdjson();

    @AfterEach
    void reset() {
        Stage.testFaultAfterBytes = -1;
        Stage.testBeforePublish = null;
    }

    static XmlSource src(String s) {
        return XmlSource.bytes(s.getBytes(StandardCharsets.UTF_8));
    }

    static String doc(String v) {
        return "<r><p>" + "x".repeat(200_000) + "</p><a><v>" + v + "</v></a></r>";
    }

    /** A transactional sink that runs {@code onOpen} and collects the values. */
    static final class Tx implements TransactionalSink {
        final Runnable onOpen;
        final List<String> values = new ArrayList<>();

        Tx(Runnable onOpen) {
            this.onOpen = onOpen;
        }

        public void open(OutputShape s) {
            onOpen.run();
        }

        public void accept(RecordView v) {
            values.add(v.getString(0, 0));
        }

        public void finish() {
        }

        public void abort(XmlException e) {
        }

        public void prepare() {
        }

        public void commit() {
        }

        public void rollback() {
        }
    }

    static List<String> names(Path dir, String part) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.contains(part)).toList();
        }
    }


    @Test
    void mutableCallerArrayAndBufferAreSnapshotted() {
        byte[] data = doc("123").getBytes(StandardCharsets.UTF_8);
        int at = new String(data, StandardCharsets.ISO_8859_1).indexOf("123");
        Tx sink = new Tx(() -> System.arraycopy("abc".getBytes(StandardCharsets.US_ASCII), 0, data, at, 3));
        TransformReport r = Pipeline.run(E, V_SINK, XmlSource.bytes(data), OutputTarget.sink(sink), PipelineOptions.staged().validateDocument(DV));
        assertTrue(r.committed(), r.toString());
        assertEquals(List.of("123"), sink.values);
        assertEquals(data.length, r.resources().snapshotHeapBytes());

        byte[] data2 = doc("123").getBytes(StandardCharsets.UTF_8);
        ByteBuffer bb = ByteBuffer.wrap(data2);
        Tx sink2 = new Tx(() -> bb.put(at, (byte) 'z'));
        TransformReport r2 = Pipeline.run(E, V_SINK, XmlSource.byteBuffer(bb), OutputTarget.sink(sink2),
                PipelineOptions.staged().validateDocument(DV));
        assertTrue(r2.committed());
        assertEquals(List.of("123"), sink2.values);
    }

    @Test
    void largeInputsAreSpooledPrivatelyAndVerified(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.writeString(in, doc("123"));
        Path spoolDir = Files.createDirectory(dir.resolve("spool"));
        PipelineOptions o = PipelineOptions.staged().validateDocument(DV).withMaxSnapshotBytes(1024).withStagingDirectory(spoolDir);
        // the caller's file changes after the spool: the run sees the spooled (validated) bytes
        Tx sink = new Tx(() -> {
            try {
                Files.writeString(in, doc("abc"));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        TransformReport r = Pipeline.run(E, V_SINK, XmlSource.path(in), OutputTarget.sink(sink), o);
        assertTrue(r.committed(), r.toString());
        assertEquals(List.of("123"), sink.values);
        assertTrue(r.resources().snapshotSpoolBytes() > 200_000);
        assertEquals(List.of(), names(spoolDir, "snapshot"), "spool deleted");
        // tampering with the private spool itself is detected before publication
        Files.writeString(in, doc("123"));
        Tx tamper = new Tx(() -> {
            try (Stream<Path> s = Files.list(spoolDir)) {
                Path sp = s.filter(p -> p.getFileName().toString().contains("snapshot")).findFirst().orElseThrow();
                byte[] b = Files.readAllBytes(sp);
                int k = new String(b, StandardCharsets.ISO_8859_1).indexOf("123");
                b[k] = '9';
                Files.write(sp, b);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        TransformReport t = Pipeline.run(E, V_SINK, XmlSource.path(in), OutputTarget.sink(tamper), o);
        assertFalse(t.committed());
        assertEquals(XmlErrorCode.SOURCE_CHANGED, t.failure().code());
        assertEquals(TransactionState.ROLLED_BACK, t.transaction());
        assertEquals(List.of(), names(spoolDir, "snapshot"), "spool deleted after failure");
    }

    @Test
    void bothPassesUseTheEngineInputLimit(@TempDir Path dir) throws Exception {
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(10_000).build()).build();
        Path in = dir.resolve("in.xml");
        Files.writeString(in, doc("123"));
        for (XmlSource s : new XmlSource[] {XmlSource.path(in), src(doc("123"))}) {
            TransformReport r = Pipeline.run(small, V_SINK, s, OutputTarget.sink(new Tx(() -> { })), PipelineOptions.staged()
                    .validateDocument(DV));
            assertFalse(r.committed());
            assertEquals(XmlErrorCode.INPUT_SIZE_LIMIT, r.failure().code());
            assertEquals(null, r.providerValidation(), "the provider never saw input beyond the engine limit");
        }
    }

    @Test
    void invalidSnapshotIsNotTransformed() {
        Tx sink = new Tx(() -> { });
        TransformReport r = Pipeline.run(E, V_SINK, src(doc("abc")), OutputTarget.sink(sink), PipelineOptions.staged().validateDocument(DV));
        assertFalse(r.committed());
        assertEquals(List.of(), sink.values);
        assertEquals(null, r.transaction(), "the sink was never opened");
    }


    @Test
    void exactOutputBoundaries() {
        String xml = "<r><a id='1'/><a id='22'/></r>";
        TransformPlan[] plans = {ID_ND, Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toJson(JsonOptions.jsonArray()),
            Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toCsv(CsvOptions.rfc4180()),
            Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toXml(XmlRecordOptions.of("rs", "x")),
            Transform.rewrite(NS).rename("/r/a", "b").compile()};
        for (TransformPlan p : plans) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            TransformReport full = Pipeline.run(E, p, src(xml), OutputTarget.stream(bo), PipelineOptions.staged());
            assertTrue(full.committed(), p.explain());
            long size = bo.size();
            for (PipelineOptions base : new PipelineOptions[] {PipelineOptions.staged(), PipelineOptions.provisional()}) {
                bo.reset();
                TransformReport at = Pipeline.run(E, p, src(xml), OutputTarget.stream(bo), base.withMaxOutputBytes(size));
                assertTrue(at.committed(), "exactly at the limit: " + p.format() + " " + base.publication());
                assertEquals(size, at.bytesWritten());
                bo.reset();
                TransformReport over = Pipeline.run(E, p, src(xml), OutputTarget.stream(bo), base.withMaxOutputBytes(size - 1));
                assertFalse(over.committed(), "one byte over: " + p.format());
                assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, over.failure().code());
                assertTrue(bo.size() <= size - 1, "never more than the limit reaches the destination");
                assertTrue(over.output().bytesProduced() <= size - 1);
                if (base.publication() == Publication.STAGED) {
                    assertEquals(0, bo.size());
                }
            }
        }
    }

    @Test
    void oversizedSingleRecordAndNewSink(@TempDir Path dir) throws Exception {
        String big = "<r><a><v>" + "y".repeat(100_000) + "</v></a></r>";
        TransformPlan p = Transform.records("/r/a", NS).field("v", "v", FieldType.STRING).toNdjson();
        Path out = dir.resolve("o.ndjson");
        TransformReport r = Pipeline.run(E, p, src(big), OutputTarget.path(out), PipelineOptions.staged().withMaxOutputBytes(50_000));
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, r.failure().code());
        assertFalse(Files.exists(out));
        assertEquals(List.of(), names(dir, ".staging"));
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        RecordSink s = ID_ND.newSink(bo, 3);
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, assertThrows(XmlException.class, () -> {
            s.open(ID_ND.shape());
            s.accept(view(ID_ND.shape(), 12345));
            s.finish();
        }).code());
        assertTrue(bo.size() <= 3);
        assertThrows(IllegalArgumentException.class, () -> ID_ND.newSink(bo, 0));
    }

    static RecordView view(OutputShape shape, long v) {
        byte[] b = Long.toString(v).getBytes(StandardCharsets.US_ASCII);
        return new RecordView() {
            public OutputShape shape() {
                return shape;
            }

            public int count(int f) {
                return 1;
            }

            public boolean isNull(int f) {
                return false;
            }

            public boolean isNullAt(int f, int i) {
                return false;
            }

            public boolean isOmitted(int f) {
                return false;
            }

            public long getLong(int f, int i) {
                return v;
            }

            public boolean getBoolean(int f, int i) {
                return false;
            }

            public double getDouble(int f, int i) {
                return v;
            }

            public BigDecimal getDecimal(int f, int i) {
                return BigDecimal.valueOf(v);
            }

            public String getString(int f, int i) {
                return Long.toString(v);
            }

            public byte[] utf8Array(int f, int i) {
                return b;
            }

            public int utf8Offset(int f, int i) {
                return 0;
            }

            public int utf8Length(int f, int i) {
                return b.length;
            }

            public RecordView item(int f, int i) {
                throw new UnsupportedOperationException();
            }

            public long ordinal() {
                return 1;
            }

            public long sourceOffset() {
                return 0;
            }
        };
    }


    /** A transactional sink failing at a chosen callback. */
    static final class Faulty implements TransactionalSink {
        final String failAt;
        final boolean rollbackFails;
        final List<String> calls = new ArrayList<>();

        Faulty(String failAt, boolean rollbackFails) {
            this.failAt = failAt;
            this.rollbackFails = rollbackFails;
        }

        void call(String c) {
            calls.add(c);
            if (c.equals(failAt)) {
                throw new IllegalStateException(c + " failed");
            }
        }

        public void open(OutputShape s) {
            call("open");
        }

        public void accept(RecordView v) {
            call("accept");
        }

        public void finish() {
            call("finish");
        }

        public void abort(XmlException e) {
            call("abort");
        }

        public void prepare() {
            call("prepare");
        }

        public void commit() {
            call("commit");
        }

        public void rollback() {
            calls.add("rollback");
            if (rollbackFails) {
                throw new IllegalStateException("rollback failed");
            }
        }
    }

    @Test
    void everyTransitionFailure() {
        TransformPlan p = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toSink();
        Object[][] cases = {
            {"open", TransformReport.Status.FAILED, TransactionState.ROLLED_BACK, XmlErrorCode.SINK_CALLBACK_FAILED},
            {"accept", TransformReport.Status.FAILED, TransactionState.ROLLED_BACK, XmlErrorCode.SINK_CALLBACK_FAILED},
            {"finish", TransformReport.Status.FAILED, TransactionState.ROLLED_BACK, XmlErrorCode.SINK_CALLBACK_FAILED},
            {"prepare", TransformReport.Status.FAILED, TransactionState.ROLLED_BACK, XmlErrorCode.SINK_CALLBACK_FAILED},
            {"commit", TransformReport.Status.COMMIT_UNKNOWN, TransactionState.COMMIT_UNKNOWN, XmlErrorCode.OUTPUT_COMMIT_UNKNOWN},
        };
        for (Object[] c : cases) {
            for (boolean rbFails : new boolean[] {false, true}) {
                Faulty s = new Faulty((String) c[0], rbFails);
                TransformReport r = Pipeline.run(E, p, src("<r><a id='1'/><a id='2'/></r>"), OutputTarget.sink(s), PipelineOptions.staged());
                String what = c[0] + (rbFails ? " + rollback fails" : "");
                assertEquals(c[1], r.status(), what);
                assertEquals(c[3], r.failure().code(), what);
                assertTrue(r.failure().getCause() instanceof IllegalStateException, "primary cause preserved: " + what);
                TransactionState expected = (TransactionState) c[2];
                if (rbFails && expected == TransactionState.ROLLED_BACK) {
                    expected = TransactionState.ROLLBACK_FAILED;
                    assertTrue(Arrays.stream(r.failure().getSuppressed()).anyMatch(t -> t.getMessage().equals("rollback failed")), what);
                }
                assertEquals(expected, r.transaction(), what);
                if (c[0].equals("commit")) {
                    assertFalse(s.calls.contains("rollback"), "a commit of unknown outcome is never rolled back");
                    assertEquals(-1, r.output().committed());
                } else {
                    assertTrue(s.calls.contains("rollback"), what + " " + s.calls);
                    assertFalse(s.calls.contains("commit"), what);
                    assertEquals(0, r.output().committed());
                }
            }
        }
        Faulty ok = new Faulty("none", false);
        TransformReport r = Pipeline.run(E, p, src("<r><a id='1'/></r>"), OutputTarget.sink(ok), PipelineOptions.staged());
        assertTrue(r.committed());
        assertEquals(TransactionState.COMMITTED, r.transaction());
        assertEquals(List.of("open", "accept", "finish", "prepare", "commit"), ok.calls);
        // a data failure before prepare: rollback, never prepare
        Faulty data = new Faulty("none", false);
        TransformReport d = Pipeline.run(E, p, src("<r><a id='1'/><a id='x'/></r>"), OutputTarget.sink(data), PipelineOptions.staged());
        assertEquals(TransactionState.ROLLED_BACK, d.transaction());
        assertFalse(data.calls.contains("prepare"));
    }


    @Test
    void everyKnownAliasIsRejected(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        byte[] original = "<r><a id='1'/></r>".getBytes(StandardCharsets.UTF_8);
        Files.write(in, original);
        Files.createDirectory(dir.resolve("sub"));
        List<Path> aliases = new ArrayList<>(List.of(in, dir.resolve("./in.xml"), dir.resolve("sub/../in.xml")));
        try {
            aliases.add(Files.createSymbolicLink(dir.resolve("sym.xml"), in));
        } catch (UnsupportedOperationException | IOException e) {
            // no symbolic links here
        }
        try {
            aliases.add(Files.createLink(dir.resolve("hard.xml"), in));
        } catch (UnsupportedOperationException | IOException e) {
            // no hard links here
        }
        assertTrue(aliases.size() >= 4, "at least one link kind is testable on this platform");
        for (Path alias : aliases) {
            for (PipelineOptions o : new PipelineOptions[] {PipelineOptions.provisional(), PipelineOptions.staged()}) {
                XmlException e = assertThrows(XmlException.class, () -> Pipeline.run(E, ID_ND, XmlSource.path(in),
                        OutputTarget.path(alias).replaceExisting(), o), alias + " " + o.publication());
                assertEquals(XmlErrorCode.OUTPUT_ALIASES_INPUT, e.code());
                // and the source given through the alias, the target as the original
                XmlException e2 = assertThrows(XmlException.class, () -> Pipeline.run(E, ID_ND, XmlSource.path(alias),
                        OutputTarget.path(in).replaceExisting(), o));
                assertEquals(XmlErrorCode.OUTPUT_ALIASES_INPUT, e2.code());
                assertArrayEquals(original, Files.readAllBytes(in));
            }
        }
        // a different file is fine
        Path out = dir.resolve("out.ndjson");
        assertTrue(Pipeline.run(E, ID_ND, XmlSource.path(in), OutputTarget.path(out), PipelineOptions.staged()).committed());
    }

    @Test
    void targetTurnedIntoTheInputBeforePublicationIsRejected(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        byte[] original = "<r><a id='1'/></r>".getBytes(StandardCharsets.UTF_8);
        Files.write(in, original);
        Path out = dir.resolve("out.ndjson");
        Stage.testBeforePublish = () -> {
            try {
                Files.createLink(out, in); // the target becomes a hard link to the input during the run
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        TransformReport r = Pipeline.run(E, ID_ND, XmlSource.path(in), OutputTarget.path(out).replaceExisting(), PipelineOptions.staged());
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.OUTPUT_ALIASES_INPUT, r.failure().code());
        assertArrayEquals(original, Files.readAllBytes(in));
        assertEquals(List.of(), names(dir, ".staging"));
    }


    @Test
    void variableContract() {
        TransformPlan p = Transform.records("/r/a", NS).variables(Variables.none().string("s")).filter("n = $s")
                .field("n", "n", FieldType.STRING).toNdjson();
        String[] bad = {"\uD800", "a\uDC00", "x\uD83D", "\uDE00\uD83D"};
        for (String b : bad) {
            assertEquals(XmlErrorCode.QUERY_VARIABLE, assertThrows(XmlException.class, () -> Pipeline.run(E, p, src("<r><a><n>?</n></a></r>"),
                    OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged().withBindings(Bindings.none().with("s", b))))
                    .code());
        }
        for (String good : new String[] {"\uD83D\uDE00", "\uFFFD", "?"}) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            TransformReport r = Pipeline.run(E, p, src("<r><a><n>" + good + "</n></a><a><n>other</n></a></r>"), OutputTarget.stream(bo),
                    PipelineOptions.staged().withBindings(Bindings.none().with("s", good)));
            assertTrue(r.committed());
            assertEquals("{\"n\":\"" + good + "\"}\n", bo.toString(StandardCharsets.UTF_8));
        }
        assertEquals(XmlErrorCode.QUERY_LIMIT, assertThrows(XmlException.class, () -> Pipeline.run(E, p, src("<r/>"),
                OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged().withBindings(Bindings.none().with("s",
                        "é".repeat(40_000))))).code());
        assertEquals(XmlErrorCode.QUERY_VARIABLE, assertThrows(XmlException.class, () -> Pipeline.run(E, p, src("<r/>"),
                OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged().withBindings(Bindings.none().with("s", 1L)))).code());
        TransformPlan d = Transform.records("/r/a", NS).variables(Variables.none().decimal("x")).filter("n < $x")
                .field("n", "n", FieldType.DECIMAL).toNdjson();
        for (BigDecimal huge : new BigDecimal[] {new BigDecimal("1E-999999999"), new BigDecimal("1E+999999999"),
            new BigDecimal("1".repeat(1001))}) {
            long t0 = System.nanoTime();
            assertEquals(XmlErrorCode.QUERY_LIMIT, assertThrows(XmlException.class, () -> Pipeline.run(E, d, src("<r><a><n>1</n></a></r>"),
                    OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged().withBindings(Bindings.none().with("x", huge))))
                    .code());
            assertTrue(System.nanoTime() - t0 < 2_000_000_000L, "rejected before any expansion");
        }
        assertTrue(Pipeline.run(E, d, src("<r><a><n>1</n></a></r>"), OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions
                .staged().withBindings(Bindings.none().with("x", new BigDecimal("1E+999")))).committed(), "scale at the bound is accepted");
    }

    @Test
    void arithmeticIsBoundedBeforeAllocation() {
        // 0.000...01 with 100,000 fraction digits plus 1: the exact sum is too wide; rejected without computing it
        String tiny = "0." + "0".repeat(100_000) + "1";
        TransformPlan p = Transform.records("/r/a", NS).derive("s", "n + 1", FieldType.DECIMAL).toNdjson();
        TransformReport r = Pipeline.run(E, p, src("<r><a><n>" + tiny + "</n></a></r>"), OutputTarget.stream(new ByteArrayOutputStream()),
                PipelineOptions.staged());
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.QUERY_LIMIT, r.failure().code());
        TransformPlan m = Transform.records("/r/a", NS).derive("s", "n * n", FieldType.DECIMAL).toNdjson();
        TransformReport rm = Pipeline.run(E, m, src("<r><a><n>" + "9".repeat(600) + "</n></a></r>"), OutputTarget.stream(
                new ByteArrayOutputStream()), PipelineOptions.staged());
        assertEquals(XmlErrorCode.QUERY_LIMIT, rm.failure().code());
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        assertTrue(Pipeline.run(E, m, src("<r><a><n>" + "9".repeat(500) + "</n></a></r>"), OutputTarget.stream(bo), PipelineOptions.staged())
                .committed(), "999 digits is within 1000");
    }

    @Test
    void configurationStrings() {
        List<java.util.function.Supplier<TransformPlan>> bad = List.of(
            () -> Transform.records("/r/a", NS).field("n\uD800", "n", FieldType.STRING).toNdjson(),
            () -> Transform.records("/r/a", NS).constant("c", "v\uDC00").toNdjson(),
            () -> Transform.records("/r/a", NS).field(io.github.xmlith.transform.FieldSpec.of("n", "n", FieldType.STRING).defaultValue("\uD800"))
                    .toNdjson(),
            () -> Transform.records("/r/a", NS).field(io.github.xmlith.transform.FieldSpec.of("n", "n", FieldType.STRING).many(3).join("\uD800"))
                    .toCsv(CsvOptions.rfc4180()),
            () -> Transform.records("/r/a", NS).field("n", "n", FieldType.STRING).toXml(new XmlRecordOptions("rs", "x", "urn:\uD800", "p")),
            () -> Transform.rewrite(NS).rename("/r/a", "b\uD800").compile());
        for (var b : bad) {
            assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, b::get).code());
        }
        TransformPlan ok = Transform.records("/r/a", NS).field("n\uD83D\uDE00", "n", FieldType.STRING).constant("c", "\uFFFD").toNdjson();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        assertTrue(Pipeline.run(E, ok, src("<r><a><n>x</n></a></r>"), OutputTarget.stream(bo), PipelineOptions.staged()).committed());
        assertEquals("{\"n\uD83D\uDE00\":\"x\",\"c\":\"\uFFFD\"}\n", bo.toString(StandardCharsets.UTF_8));
    }


    @Test
    void accountingOnEveryTerminalPath(@TempDir Path dir) throws Exception {
        StringBuilder b = new StringBuilder("<r>");
        for (int i = 0; i < 12_000; i++) {
            b.append("<a id='").append(i % 10).append("'/>");
        }
        String bad = b + "</r><bad";
        String good = b + "</r>";
        // STAGED failure: produced, nothing delivered or committed
        Path out = dir.resolve("s.ndjson");
        TransformReport s = Pipeline.run(E, ID_ND, src(bad), OutputTarget.path(out), PipelineOptions.staged());
        assertEquals(12_000, s.recordsSeen());
        assertEquals(12_000, s.output().produced());
        assertEquals(0, s.output().delivered());
        assertEquals(0, s.output().committed());
        assertEquals(12_000 * 9L, s.output().bytesProduced());
        assertEquals(0, s.bytesWritten());
        // STAGED success: everything committed, file durable where the directory can be synced
        TransformReport ok = Pipeline.run(E, ID_ND, src(good), OutputTarget.path(out), PipelineOptions.staged());
        assertEquals(12_000, ok.output().committed());
        assertEquals(Files.size(out), ok.output().bytesCommitted());
        // PROVISIONAL sink: accepted records count as delivered, none committed
        List<Long> got = new ArrayList<>();
        RecordSink plain = new RecordSink() {
            public void open(OutputShape sh) {
            }

            public void accept(RecordView v) {
                got.add(v.getLong(0, 0));
            }

            public void finish() {
            }

            public void abort(XmlException e) {
            }
        };
        TransformPlan sinkPlan = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toSink();
        TransformReport ps = Pipeline.run(E, sinkPlan, src(bad), OutputTarget.sink(plain), PipelineOptions.provisional());
        assertEquals(12_000, ps.output().delivered());
        assertEquals(12_000, got.size());
        assertEquals(0, ps.output().committed());
        // PROVISIONAL I/O failure part-way: honest, inexact accounting
        OutputStream failing = new OutputStream() {
            long n;

            @Override
            public void write(int x) throws IOException {
                write(new byte[] {(byte) x}, 0, 1);
            }

            @Override
            public void write(byte[] x, int o, int l) throws IOException {
                if (n + l > 70_000) {
                    throw new IOException("device gone");
                }
                n += l;
            }
        };
        TransformReport io = Pipeline.run(E, ID_ND, src(good), OutputTarget.stream(failing), PipelineOptions.provisional());
        assertFalse(io.committed());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, io.failure().code());
        assertFalse(io.output().exact());
        assertEquals(-1, io.output().delivered());
        assertTrue(io.output().bytesDelivered() <= 70_000);
    }


    @Test
    void writerBuffersAndStagingAreAccounted() {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(E, ID_ND, src("<r><a id='1'/></r>"), OutputTarget.stream(bo), PipelineOptions.staged());
        assertTrue(r.managedHighWater() >= 65_536, "the 64 KiB JSON buffer is in the run memory: " + r.managedHighWater());
        assertTrue(r.resources().stagingHeapHighWater() <= 256L << 20);
        // a tiny staging bound allocates no more than the bound
        TransformReport t = Pipeline.run(E, ID_ND, src("<r><a id='1'/></r>"), OutputTarget.stream(bo), PipelineOptions.staged()
                .withMaxStagedBytes(100));
        assertTrue(t.committed());
        assertTrue(t.resources().stagingHeapHighWater() <= 100, "chunk capacity bounded: " + t.resources().stagingHeapHighWater());
        // a working-memory budget too small for the writer fails at initialization, before output
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build()).build();
        bo.reset();
        TransformReport m = Pipeline.run(small, ID_ND, src("<r><a id='1'/></r>"), OutputTarget.stream(bo), PipelineOptions.staged());
        assertFalse(m.committed());
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, m.failure().code());
        assertEquals(0, bo.size());
    }


    @Test
    void concurrentlyCreatedTargetIsNeverOverwritten(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("o.ndjson");
        Stage.testBeforePublish = () -> {
            try {
                Files.writeString(out, "independent");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        TransformReport r = Pipeline.run(E, ID_ND, src("<r><a id='1'/></r>"), OutputTarget.path(out), PipelineOptions.staged());
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.OUTPUT_EXISTS, r.failure().code());
        assertEquals("independent", Files.readString(out));
        assertEquals(List.of(), names(dir, ".staging"), "staging file removed");
        // with replaceExisting() the atomic rename replaces it
        TransformReport rr = Pipeline.run(E, ID_ND, src("<r><a id='1'/></r>"), OutputTarget.path(out).replaceExisting(),
                PipelineOptions.staged());
        assertTrue(rr.committed());
        assertEquals("{\"id\":1}\n", Files.readString(out));
        Stage.testBeforePublish = null;
        // without a race the hard-link publication commits; the published file is complete and the staging name is gone
        Path fresh = dir.resolve("fresh.ndjson");
        TransformReport f = Pipeline.run(E, ID_ND, src("<r><a id='1'/></r>"), OutputTarget.path(fresh), PipelineOptions.staged());
        assertTrue(f.committed(), String.valueOf(f.failure()));
        assertEquals("{\"id\":1}\n", Files.readString(fresh));
        assertEquals(List.of(), names(dir, ".staging"));
        assertEquals(1, ((Number) Files.getAttribute(fresh, "unix:nlink")).intValue(), "only the published name links the data");
    }

    @Test
    void manyConcurrentPublishersExactlyOneWins(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(Runtime.getRuntime().availableProcessors() > 1);
        Path out = dir.resolve("race.ndjson");
        int n = 8;
        List<Thread> ts = new ArrayList<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        List<TransformReport> reports = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        for (int i = 0; i < n; i++) {
            int id = i;
            Thread t = new Thread(() -> {
                try {
                    go.await();
                    reports.add(Pipeline.run(E, ID_ND, src("<r><a id='" + id + "'/></r>"), OutputTarget.path(out), PipelineOptions.staged()));
                } catch (XmlException e) {
                    assertSame(XmlErrorCode.OUTPUT_EXISTS, e.code()); // the early check saw a winner
                } catch (Throwable e) {
                    err.set(e);
                }
            });
            ts.add(t);
            t.start();
        }
        go.countDown();
        for (Thread t : ts) {
            t.join();
        }
        assertEquals(null, err.get());
        assertEquals(1, reports.stream().filter(TransformReport::committed).count(), "exactly one publisher wins");
        String content = Files.readString(out);
        assertTrue(content.matches("\\{\"id\":[0-7]\\}\n"), content);
        assertNotNull(content);
        assertEquals(List.of(), names(dir, ".staging"));
    }
}
