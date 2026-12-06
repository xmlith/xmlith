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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransactionalSink;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.SchemaSource;

/**
 * Regression test: provider validation and the transform read the same bytes. Contract tests are in
 * {@code PipelineContractTest}.
 */
class PipelineRegressionTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.none();


    static final String INT_XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='r'><xs:complexType>"
            + "<xs:sequence><xs:element name='p' type='xs:string'/><xs:element name='a'><xs:complexType><xs:sequence>"
            + "<xs:element name='v' type='xs:int'/></xs:sequence></xs:complexType></xs:element></xs:sequence></xs:complexType>"
            + "</xs:element></xs:schema>";

    /** A sink whose open() rewrites the later bytes of the source file (the record is not yet read). */
    static final class MutatingSink implements TransactionalSink {
        final Path file;
        final List<String> values = new ArrayList<>();

        MutatingSink(Path file) {
            this.file = file;
        }

        public void open(OutputShape s) {
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
                byte[] all = Files.readAllBytes(file);
                int at = new String(all, StandardCharsets.ISO_8859_1).indexOf("<v>123</v>");
                raf.seek(at + 3);
                raf.write("abc".getBytes(StandardCharsets.US_ASCII));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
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

    @Test
    void providerValidationAndTransformReadTheSameBytes(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.writeString(in, "<r><p>" + "x".repeat(300_000) + "</p><a><v>123</v></a></r>");
        DocumentValidator dv = DocumentValidator.compile(SchemaSource.bytes(INT_XSD.getBytes(StandardCharsets.UTF_8), "i.xsd"));
        TransformPlan p = Transform.records("/r/a", NS).field("v", "v", FieldType.STRING).toSink();
        MutatingSink sink = new MutatingSink(in);
        TransformReport r = Pipeline.run(E, p, XmlSource.path(in), OutputTarget.sink(sink), PipelineOptions.staged().validateDocument(dv));
        assertTrue(Files.readString(in).contains("<v>abc</v>"),
                "the test really mutated the file");
        System.out.println("status=" + r.status() + " provider=" + (r.providerValidation() == null ? null
                : r.providerValidation().status()) + " values=" + sink.values);
        if (r.committed()) {
            assertEquals(List.of("123"), sink.values, "committed output must come from the validated content");
        }
        assertFalse(sink.values.contains("abc") && r.committed(), "never publish output validated against different content");
    }


    @Test
    void jsonAndCsvRespectMaxOutputBytes() {
        String xml = "<r><a id='1'/></r>";
        TransformPlan nd = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toNdjson();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(E, nd, src(xml), OutputTarget.stream(bo), PipelineOptions.staged().withMaxOutputBytes(1));
        assertFalse(r.committed(), "a " + bo.size() + "-byte NDJSON result exceeds maxOutputBytes 1");
        assertEquals(0, bo.size());
        TransformPlan csv = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toCsv(CsvOptions.rfc4180());
        bo.reset();
        TransformReport c = Pipeline.run(E, csv, src(xml), OutputTarget.stream(bo), PipelineOptions.staged().withMaxOutputBytes(1));
        assertFalse(c.committed(), "a CSV result exceeds maxOutputBytes 1");
        assertEquals(0, bo.size());
    }


    @Test
    void prepareFailureRollsBackAndIsReported() {
        List<String> calls = new ArrayList<>();
        TransactionalSink s = new TransactionalSink() {
            public void open(OutputShape sh) {
            }

            public void accept(RecordView v) {
            }

            public void finish() {
                calls.add("finish");
            }

            public void abort(XmlException e) {
                calls.add("abort");
            }

            public void prepare() {
                calls.add("prepare");
                throw new IllegalStateException("prepare failed");
            }

            public void commit() {
                calls.add("commit");
            }

            public void rollback() {
                calls.add("rollback");
            }
        };
        TransformPlan p = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toSink();
        TransformReport r = org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> Pipeline.run(E, p, src("<r><a id='1'/></r>"),
                OutputTarget.sink(s), PipelineOptions.staged()));
        assertFalse(r.committed());
        assertTrue(calls.contains("rollback"), calls.toString());
        assertFalse(calls.contains("commit"), calls.toString());
    }


    @Test
    void sameInputAndOutputPathIsRejectedAndInputPreserved(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        byte[] original = "<r><a id='1'/></r>".getBytes(StandardCharsets.UTF_8);
        Files.write(in, original);
        TransformPlan p = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toNdjson();
        for (PipelineOptions o : new PipelineOptions[] {PipelineOptions.provisional(), PipelineOptions.staged()}) {
            try {
                TransformReport r = Pipeline.run(E, p, XmlSource.path(in), OutputTarget.path(in).replaceExisting(), o);
                assertFalse(r.committed(), "aliasing must not succeed (" + o.publication() + ")");
            } catch (XmlException | IllegalArgumentException expected) {
                // rejected before opening
            }
            assertArrayEquals(original, Files.readAllBytes(in), "input preserved (" + o.publication() + ")");
        }
    }


    @Test
    void malformedStringVariableIsRejectedNotCoerced() {
        TransformPlan p = Transform.records("/r/a", NS).variables(Variables.none().string("s")).filter("n = $s")
                .field("n", "n", FieldType.STRING).toNdjson();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        assertThrows(XmlException.class, () -> Pipeline.run(E, p, src("<r><a><n>?</n></a></r>"), OutputTarget.stream(bo),
                PipelineOptions.staged().withBindings(Bindings.none().with("s", "\uD800"))));
        assertEquals(0, bo.size());
    }


    @Test
    void statisticsSurviveAFailedRun(@TempDir Path dir) throws Exception {
        StringBuilder b = new StringBuilder("<r>");
        for (int i = 0; i < 12_000; i++) {
            b.append("<a id='").append(i % 10).append("'/>");
        }
        b.append("</r><bad");
        Path out = dir.resolve("o.ndjson");
        TransformPlan p = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toNdjson();
        TransformReport r = Pipeline.run(E, p, src(b.toString()), OutputTarget.path(out), PipelineOptions.provisional());
        assertFalse(r.committed());
        long size = Files.size(out);
        assertTrue(size > 0, "provisional bytes were delivered");
        assertEquals(12_000, r.recordsSeen());
        assertEquals(12_000, r.emitted());
        assertEquals(size, r.bytesWritten(), "delivered bytes are reported");
    }

    static XmlSource src(String s) {
        return XmlSource.bytes(s.getBytes(StandardCharsets.UTF_8));
    }
}
