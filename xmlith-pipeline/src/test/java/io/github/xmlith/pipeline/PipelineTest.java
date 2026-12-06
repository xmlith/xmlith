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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.internal.Stage;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransactionalSink;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;

/** Publication semantics, failure injection, cleanup and fused validation of the pipeline. */
class PipelineTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.none();
    static final String GOOD = "<r><a id='1' c='USD'><n>ab</n></a><a id='2' c='EUR'><n>cd</n></a><a id='3' c='USD'><n>ef</n></a></r>";
    static final String XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'>"
            + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element ref='a' minOccurs='0' maxOccurs='unbounded'/></xs:sequence>"
            + "</xs:complexType></xs:element>"
            + "<xs:element name='a'><xs:complexType><xs:sequence><xs:element name='n'><xs:simpleType><xs:restriction base='xs:string'>"
            + "<xs:maxLength value='3'/></xs:restriction></xs:simpleType></xs:element>"
            + "<xs:element name='deep' minOccurs='0'><xs:complexType><xs:sequence><xs:element name='q' type='xs:int'/></xs:sequence>"
            + "</xs:complexType></xs:element></xs:sequence>"
            + "<xs:attribute name='id' type='xs:int' use='required'/><xs:attribute name='c'><xs:simpleType><xs:restriction base='xs:token'>"
            + "<xs:enumeration value='USD'/><xs:enumeration value='EUR'/></xs:restriction></xs:simpleType></xs:attribute>"
            + "</xs:complexType></xs:element></xs:schema>";
    static final RecordSchema SCHEMA = RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "t.xsd"));

    static TransformPlan plan() {
        return Transform.records("/r/a", NS).filter("@c = 'USD'").required("id", "@id", FieldType.LONG).field("n", "n", FieldType.STRING)
                .toNdjson();
    }

    static XmlSource src(String s) {
        return XmlSource.bytes(s.getBytes(StandardCharsets.UTF_8));
    }

    static List<String> staging(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".staging")).toList();
        }
    }

    @AfterEach
    void resetFaults() {
        Stage.testFaultAfterBytes = -1;
    }

    @Test
    void stagedFileCommitsAtomicallyOrNotAtAll(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.ndjson");
        TransformReport ok = Pipeline.run(E, plan(), src(GOOD), OutputTarget.path(out), PipelineOptions.staged());
        assertTrue(ok.committed(), ok.toString());
        assertEquals("{\"id\":1,\"n\":\"ab\"}\n{\"id\":3,\"n\":\"ef\"}\n", Files.readString(out));
        assertEquals(3, ok.recordsSeen());
        assertEquals(1, ok.filtered());
        assertEquals(2, ok.emitted());
        // an existing target is never replaced unless asked, and the check happens before any input is read
        assertEquals(XmlErrorCode.OUTPUT_EXISTS, assertThrows(XmlException.class,
                () -> Pipeline.run(E, plan(), src(GOOD), OutputTarget.path(out), PipelineOptions.staged())).code());
        String[] bad = {GOOD + "trailing", GOOD.substring(0, GOOD.length() - 5), GOOD.replace("<a id='3'", "<a id='x'"),
            GOOD.replace("<n>ef</n>", "<n>ef</x>")};
        for (String b : bad) {
            TransformReport r = Pipeline.run(E, plan(), src(b), OutputTarget.path(out).replaceExisting(), PipelineOptions.staged());
            assertFalse(r.committed(), b);
            assertEquals(0, r.bytesWritten());
            assertEquals("{\"id\":1,\"n\":\"ab\"}\n{\"id\":3,\"n\":\"ef\"}\n", Files.readString(out), "previous content preserved: " + b);
            assertEquals(List.of(), staging(dir), "no staging file left: " + b);
        }
        Path fresh = dir.resolve("fresh.ndjson");
        TransformReport f = Pipeline.run(E, plan(), src(GOOD + "<x/>"), OutputTarget.path(fresh), PipelineOptions.staged());
        assertFalse(f.committed());
        assertFalse(Files.exists(fresh), "nothing is published for malformed trailing input");
    }

    @Test
    void diskExhaustionDuringStagingIsCleanedUp(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("o.ndjson");
        Files.writeString(out, "previous");
        StringBuilder big = new StringBuilder("<r>");
        for (int i = 0; i < 20_000; i++) {
            big.append("<a id='").append(i).append("' c='USD'><n>x</n></a>");
        }
        Stage.testFaultAfterBytes = 50_000;
        TransformReport r = Pipeline.run(E, plan(), src(big.append("</r>").toString()), OutputTarget.path(out).replaceExisting(),
                PipelineOptions.staged());
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r.failure().code());
        assertTrue(r.failure().getMessage().contains("No space left"), r.failure().getMessage());
        assertEquals("previous", Files.readString(out));
        assertEquals(List.of(), staging(dir));
    }

    /** A stream that records what it received and can fail after n bytes. */
    static final class Dest extends OutputStream {
        final ByteArrayOutputStream got = new ByteArrayOutputStream();
        final long failAfter;

        Dest(long failAfter) {
            this.failAfter = failAfter;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int o, int l) throws IOException {
            if (failAfter >= 0 && got.size() + l > failAfter) {
                int k = (int) Math.max(0, failAfter - got.size());
                got.write(b, o, k);
                throw new IOException("broken pipe (injected)");
            }
            got.write(b, o, l);
        }
    }

    @Test
    void stagedStreamWritesNothingBeforeTheCommit(@TempDir Path dir) throws Exception {
        Dest d = new Dest(-1);
        TransformReport f = Pipeline.run(E, plan(), src(GOOD + "junk"), OutputTarget.stream(d), PipelineOptions.staged());
        assertFalse(f.committed());
        assertEquals(0, d.got.size(), "STAGED: no byte reaches the stream of a failed run");
        TransformReport lim = Pipeline.run(E, plan(), src(GOOD), OutputTarget.stream(d), PipelineOptions.staged().withMaxStagedBytes(10));
        assertEquals(XmlErrorCode.OUTPUT_STAGING_LIMIT, lim.failure().code());
        assertEquals(0, d.got.size());
        TransformReport viaFile = Pipeline.run(E, plan(), src(GOOD), OutputTarget.stream(d), PipelineOptions.staged()
                .withMaxStagedBytes(10).withStagingDirectory(dir));
        assertTrue(viaFile.committed(), viaFile.toString());
        assertEquals("{\"id\":1,\"n\":\"ab\"}\n{\"id\":3,\"n\":\"ef\"}\n", d.got.toString(StandardCharsets.UTF_8));
        try (Stream<Path> s = Files.list(dir)) {
            assertEquals(0, s.count(), "temporary staging file removed");
        }
        Dest broken = new Dest(10);
        TransformReport inc = Pipeline.run(E, plan(), src(GOOD), OutputTarget.stream(broken), PipelineOptions.staged());
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_INCOMPLETE, inc.failure().code(), "a stream cannot roll back: reported, never hidden");
        assertFalse(inc.committed());
    }

    @Test
    void provisionalOutputIsLabelled() throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformPlan arr = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG)
                .toJson(io.github.xmlith.transform.JsonOptions.jsonArray());
        TransformReport r = Pipeline.run(E, arr, src(GOOD.replace("</r>", "<a id='9'><n>z</n></a")), OutputTarget.stream(bo),
                PipelineOptions.provisional());
        assertFalse(r.committed());
        assertEquals(Publication.PROVISIONAL, r.publication());
        assertEquals("[{\"id\":1},{\"id\":2},{\"id\":3}", bo.toString(StandardCharsets.UTF_8), "unterminated: invalid JSON by construction");
        bo.reset();
        assertTrue(Pipeline.run(E, arr, src(GOOD), OutputTarget.stream(bo), PipelineOptions.provisional()).committed());
        assertEquals("[{\"id\":1},{\"id\":2},{\"id\":3}]", bo.toString(StandardCharsets.UTF_8));
    }

    static final class TxSink implements TransactionalSink {
        final List<String> calls = new ArrayList<>();
        final List<Long> ids = new ArrayList<>();

        public void open(OutputShape s) {
            calls.add("open");
        }

        public void accept(RecordView v) {
            ids.add(v.getLong(0, 0));
        }

        public void finish() {
            calls.add("finish");
        }

        public void abort(XmlException e) {
            calls.add("abort");
        }

        public void prepare() {
            calls.add("prepare");
        }

        public void commit() {
            calls.add("commit");
        }

        public void rollback() {
            calls.add("rollback");
        }
    }

    @Test
    void sinksAndTransactions() {
        TransformPlan p = Transform.records("/r/a", NS).required("id", "@id", FieldType.LONG).toSink();
        TxSink ok = new TxSink();
        assertTrue(Pipeline.run(E, p, src(GOOD), OutputTarget.sink(ok), PipelineOptions.staged()).committed());
        assertEquals(List.of("open", "finish", "prepare", "commit"), ok.calls);
        assertEquals(List.of(1L, 2L, 3L), ok.ids);
        TxSink bad = new TxSink();
        assertFalse(Pipeline.run(E, p, src(GOOD + "x"), OutputTarget.sink(bad), PipelineOptions.staged()).committed());
        assertEquals(List.of("open", "abort", "rollback"), bad.calls);
        RecordSink plain = new RecordSink() {
            public void open(OutputShape s) {
            }

            public void accept(RecordView v) {
            }

            public void finish() {
            }

            public void abort(XmlException e) {
            }
        };
        assertEquals(XmlErrorCode.OUTPUT_ATOMIC_UNAVAILABLE, assertThrows(XmlException.class,
                () -> Pipeline.run(E, p, src(GOOD), OutputTarget.sink(plain), PipelineOptions.staged())).code());
        assertTrue(Pipeline.run(E, p, src(GOOD), OutputTarget.sink(plain), PipelineOptions.provisional()).committed());
    }

    @Test
    void validationIsFusedAndNeverBypassedByTheFilter() {
        // record 2 (EUR) is filtered out AND invalid (maxLength); record 3 has invalid content in a subtree no field reads
        String doc = "<r><a id='1' c='USD'><n>ab</n></a><a id='2' c='EUR'><n>toolong</n></a><a id='3' c='USD'><n>ef</n>"
                + "<deep><q>notint</q></deep></a><a id='4' c='USD'><n>gh</n></a></r>";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport ff = Pipeline.run(E, plan(), src(doc), OutputTarget.stream(bo), PipelineOptions.staged()
                .validate(SCHEMA, ValidationOptions.failFast()));
        assertFalse(ff.committed());
        assertEquals(XmlErrorCode.RECORD_INVALID, ff.failure().code());
        assertEquals(0, bo.size());
        assertEquals(2, ff.validation().errors().get(0).recordOrdinal(), "the filtered-out record's error is reported");
        TransformReport q = Pipeline.run(E, plan(), src(doc), OutputTarget.stream(bo), PipelineOptions.staged()
                .validate(SCHEMA, ValidationOptions.quarantine(10)));
        assertTrue(q.committed(), q.toString());
        assertEquals("{\"id\":1,\"n\":\"ab\"}\n{\"id\":4,\"n\":\"gh\"}\n", bo.toString(StandardCharsets.UTF_8));
        assertEquals(2, q.rejected());
        assertEquals(0, q.filtered(), "rejected records are not counted as filtered");
        assertEquals(ValidationReport.Status.VALID_WITH_REJECTS, q.validation().status());
        bo.reset();
        TransformReport col = Pipeline.run(E, plan(), src(doc), OutputTarget.stream(bo), PipelineOptions.staged()
                .validate(SCHEMA, ValidationOptions.collect(10)));
        assertFalse(col.committed());
        assertEquals(2, col.validation().errors().size());
        assertEquals(0, bo.size());
    }

    @Test
    void fusedEqualsValidateThenTransform() {
        SplittableRandom r = new SplittableRandom(9101);
        String[] ns = {"ab", "toolong", "", "x"};
        String[] cs = {"USD", "EUR", "GBP"};
        int compared = 0;
        for (int i = 0; i < 300; i++) {
            StringBuilder b = new StringBuilder("<r>");
            for (int k = 0, n = r.nextInt(8); k < n; k++) {
                b.append("<a id='").append(r.nextInt(5) == 0 ? "z" : String.valueOf(k)).append("' c='").append(cs[r.nextInt(3)]).append("'><n>")
                        .append(ns[r.nextInt(4)]).append("</n>").append(r.nextInt(6) == 0 ? "<deep><q>q</q></deep>" : "").append("</a>");
            }
            byte[] x = b.append("</r>").toString().getBytes(StandardCharsets.UTF_8);
            TransformPlan all = Transform.records("/r/a", NS).field("id", "@id", FieldType.STRING).field("n", "n", FieldType.STRING).toNdjson();
            ByteArrayOutputStream fused = new ByteArrayOutputStream();
            TransformReport fr = Pipeline.run(E, all, XmlSource.bytes(x), OutputTarget.stream(fused), PipelineOptions.staged()
                    .validate(SCHEMA, ValidationOptions.quarantine(1000)));
            assertTrue(fr.committed(), fr.toString());
            // unfused: validate first, then transform everything and drop the invalid records
            ValidationReport v = SCHEMA.validate(E, XmlSource.bytes(x), RecordSelection.records(List.of(new io.github.xmlith.XmlName("", "r", "")),
                    new io.github.xmlith.XmlName("", "a", "")), ValidationOptions.quarantine(1000));
            Set<Long> invalid = new HashSet<>();
            for (ValidationError e : v.errors()) {
                invalid.add(e.recordOrdinal());
            }
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            assertTrue(Pipeline.run(E, all, XmlSource.bytes(x), OutputTarget.stream(plain), PipelineOptions.staged()).committed());
            String[] lines = plain.toString(StandardCharsets.UTF_8).split("\n", -1);
            StringBuilder want = new StringBuilder();
            for (int k = 0; k < lines.length - 1; k++) {
                if (!invalid.contains((long) k + 1)) {
                    want.append(lines[k]).append('\n');
                }
            }
            assertEquals(want.toString(), fused.toString(StandardCharsets.UTF_8), new String(x, StandardCharsets.UTF_8));
            assertEquals(invalid.size(), fr.rejected());
            compared++;
        }
        assertEquals(300, compared);
    }

    @Test
    void providerPrePassAndDocumentValidatedRewrite(@TempDir Path dir) throws Exception {
        DocumentValidator dv = DocumentValidator.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "t.xsd"));
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport bad = Pipeline.run(E, plan(), src(GOOD.replace(">cd<", ">toolong<")), OutputTarget.stream(bo),
                PipelineOptions.staged().validateDocument(dv));
        assertFalse(bad.committed());
        assertEquals(ValidationReport.Status.INVALID, bad.providerValidation().status());
        assertEquals(0, bo.size());
        assertTrue(Pipeline.run(E, plan(), src(GOOD), OutputTarget.stream(bo), PipelineOptions.staged().validateDocument(dv)).committed());
        assertThrows(IllegalArgumentException.class, () -> Pipeline.run(E, plan(), XmlSource.inputStream(new java.io.ByteArrayInputStream(
                GOOD.getBytes(StandardCharsets.UTF_8)), true), OutputTarget.stream(bo), PipelineOptions.staged().validateDocument(dv)));
        TransformPlan rw = Transform.rewrite(NS).rename("/r/a", "item").compile();
        Path out = dir.resolve("o.xml");
        RecordSchema docSchema = SCHEMA;
        TransformReport inv = Pipeline.run(E, rw, src(GOOD.replace("id='2'", "id='x'")), OutputTarget.path(out), PipelineOptions.staged()
                .validate(docSchema, ValidationOptions.collect(10)));
        assertFalse(inv.committed());
        assertFalse(Files.exists(out));
        TransformReport ok = Pipeline.run(E, rw, src(GOOD), OutputTarget.path(out), PipelineOptions.staged()
                .validate(docSchema, ValidationOptions.failFast()));
        assertTrue(ok.committed(), ok.toString());
        assertTrue(Files.readString(out).contains("<item id=\"1\" c=\"USD\"><n>ab</n></item>"));
        assertNull(ok.failure());
    }
}
