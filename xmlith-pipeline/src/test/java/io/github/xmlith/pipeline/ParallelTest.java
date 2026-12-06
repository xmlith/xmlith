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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.XmlRecordOptions;
import io.github.xmlith.transform.internal.ParallelRun;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;

/**
 * Parallel record execution equals the sequential fused run: output bytes, counts, validation errors and
 * failures for 1/2/4/8 workers and small batches; unordered keeps every record once; bounded credits, slow sinks,
 * oversized records, cancellation, worker failure, budget rejection and sequential fallbacks.
 */
class ParallelTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.of("f", "urn:feed", "x", "urn:x");
    static final String XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' targetNamespace='urn:feed' "
            + "elementFormDefault='qualified'><xs:element name='item'><xs:complexType><xs:sequence>"
            + "<xs:element name='name'><xs:simpleType><xs:restriction base='xs:string'><xs:maxLength value='10'/></xs:restriction>"
            + "</xs:simpleType></xs:element><xs:element name='amount' type='xs:decimal'/>"
            + "<xs:element name='tag' type='xs:string' minOccurs='0' maxOccurs='5'/></xs:sequence>"
            + "<xs:attribute name='id' type='xs:int' use='required'/><xs:attribute name='flag' type='xs:boolean'/>"
            + "</xs:complexType></xs:element></xs:schema>";
    static final RecordSchema SCHEMA = RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "feed.xsd"));

    @AfterEach
    void reset() {
        ParallelRun.testFailOrdinal = -1;
        ParallelRun.testDelayOrdinal = -1;
    }

    /** A feed of {@code n} records; {@code bad} maps record index to a defect. */
    static String feed(int n, long seed, int... badNames) {
        SplittableRandom r = new SplittableRandom(seed);
        StringBuilder b = new StringBuilder("<?xml version='1.0'?>\r\n<f:feed xmlns:f='urn:feed' xmlns:x='urn:x'>\n  <f:head>h</f:head>\n");
        for (int i = 0; i < n; i++) {
            boolean redeclare = i % 97 == 5;
            b.append("  <f:item").append(redeclare ? " xmlns:f='urn:feed'" : "").append(" id='").append(i).append("'");
            if (i % 3 == 0) {
                b.append(" flag='").append(i % 2 == 0).append("'");
            }
            b.append(">");
            String name = "n" + i % 1000 + (i % 11 == 0 ? "&amp;<![CDATA[c]]>" : "");
            for (int k : badNames) {
                if (k == i) {
                    name = "much-too-long-name-" + i;
                }
            }
            b.append("<f:name>").append(name).append("</f:name>");
            b.append("<f:amount>").append(r.nextInt(5000)).append('.').append(r.nextInt(10)).append(r.nextInt(10)).append("</f:amount>");
            int tags = r.nextInt(4);
            for (int t = 0; t < tags; t++) {
                b.append("<f:tag>t").append(t).append(i % 7).append("</f:tag>");
            }
            if (i % 50 == 0) {
                b.append("<!-- c --><?pi x?>");
            }
            b.append("</f:item>").append(i % 13 == 0 ? "\r\n" : "\n");
        }
        return b.append("</f:feed>\n").toString();
    }

    static io.github.xmlith.transform.RecordTransform rt() {
        return Transform.records("/f:feed/f:item", NS).filter("f:amount > 100").required("id", "@id", FieldType.LONG)
                .field("name", "f:name", FieldType.STRING).field("amount", "f:amount", FieldType.DECIMAL).field("flag", "@flag",
                        FieldType.BOOLEAN).field(FieldSpec.of("tags", "f:tag", FieldType.STRING).many(5).join("|"));
    }

    static final TransformPlan ND = rt().toNdjson();
    static final TransformPlan JS = rt().toJson(JsonOptions.jsonArray());
    static final TransformPlan CSV = rt().toCsv(CsvOptions.rfc4180());

    record Run(TransformReport report, byte[] out) {
        String key() {
            TransformReport r = report;
            return r.status() + " " + (r.failure() == null ? "-" : r.failure().code()) + " seen=" + r.recordsSeen() + " filtered="
                    + r.filtered() + " rejected=" + r.rejected() + " emitted=" + r.emitted() + " bytes=" + r.bytesWritten()
                    + " validation=" + (r.validation() == null ? "-" : r.validation().status() + " " + r.validation().recordsSeen()
                    + "/" + r.validation().recordsValid() + "/" + r.validation().recordsQuarantined() + " " + r.validation().errors());
        }
    }

    static Run run(TransformPlan p, String xml, PipelineOptions o) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(E, p, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), OutputTarget.stream(bo), o);
        return new Run(r, bo.toByteArray());
    }

    static void assertSame(Run seq, Run par, String what) {
        assertEquals(seq.key(), par.key(), what);
        assertEquals(new String(seq.out, StandardCharsets.UTF_8), new String(par.out, StandardCharsets.UTF_8), what);
    }

    static final ParallelOptions[] CONFIGS = {ParallelOptions.workers(2), ParallelOptions.workers(4), ParallelOptions.workers(8),
        ParallelOptions.workers(4).withBatch(7, 1000), ParallelOptions.workers(3).withBatch(1, 64).withCredits(4096)};

    @Test
    void parallelEqualsSequentialForEveryFormatAndWorkerCount() {
        String xml = feed(3000, 1);
        for (TransformPlan p : new TransformPlan[] {ND, JS, CSV}) {
            for (PipelineOptions base : new PipelineOptions[] {PipelineOptions.staged(), PipelineOptions.provisional()}) {
                Run seq = run(p, xml, base);
                assertTrue(seq.report().committed(), seq.key());
                assertTrue(seq.report().emitted() > 2000);
                for (ParallelOptions po : CONFIGS) {
                    Run par = run(p, xml, base.parallel(po));
                    assertSame(seq, par, p.format() + " " + po);
                    assertTrue(par.report().execution().startsWith("parallel(" + po.workers()), par.report().execution());
                }
            }
        }
    }

    @Test
    void validationPoliciesMergeInDocumentOrder() {
        String xml = feed(2000, 2, 17, 400, 401, 1999);
        ValidationOptions[] policies = {ValidationOptions.failFast(), ValidationOptions.collect(100), ValidationOptions.collect(2),
            ValidationOptions.quarantine(100), ValidationOptions.quarantine(1)};
        for (ValidationOptions v : policies) {
            for (PipelineOptions base : new PipelineOptions[] {PipelineOptions.staged(), PipelineOptions.provisional()}) {
                PipelineOptions o = base.validate(SCHEMA, v);
                Run seq = run(ND, xml, o);
                for (ParallelOptions po : CONFIGS) {
                    Run par = run(ND, xml, o.parallel(po));
                    assertSame(seq, par, v + " " + base.publication() + " " + po);
                }
            }
        }
        Run ok = run(ND, feed(500, 3), PipelineOptions.staged().validate(SCHEMA, ValidationOptions.failFast()).parallel(
                ParallelOptions.workers(4)));
        assertTrue(ok.report().committed(), ok.key());
        assertEquals(500, ok.report().validation().recordsValid());
    }

    @Test
    void failuresAreReportedInDocumentOrder() {
        String good = feed(1500, 4);
        String[] bad = {good.replace("</f:feed>", "</f:feed><extra/>"), good.substring(0, good.length() / 2), good.replace("id='700'",
                "id='x700'"), good.replace("<f:amount>", "<f:amount>¤").replaceFirst("¤", ""), good.replace("id='900' ", "id='900' id='9' ")};
        TransformPlan reject = rt().onError(OnError.REJECT_RECORD).toNdjson();
        for (String x : bad) {
            for (TransformPlan p : new TransformPlan[] {ND, reject}) {
                for (PipelineOptions base : new PipelineOptions[] {PipelineOptions.staged(), PipelineOptions.provisional()}) {
                    Run seq = run(p, x, base);
                    for (ParallelOptions po : CONFIGS) {
                        Run par = run(p, x, base.parallel(po));
                        assertSame(seq, par, base.publication() + " " + po + " " + seq.key());
                        if (seq.report().failure() != null) {
                            assertEquals(seq.report().failure().getMessage(), par.report().failure().getMessage(), "same failure and location");
                        }
                    }
                }
            }
        }
        // output limit: both fail with OUTPUT_SIZE_LIMIT, nothing beyond the limit
        Run seq = run(ND, good, PipelineOptions.provisional().withMaxOutputBytes(5000));
        Run par = run(ND, good, PipelineOptions.provisional().withMaxOutputBytes(5000).parallel(ParallelOptions.workers(4)));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, seq.report().failure().code());
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, par.report().failure().code());
        assertTrue(par.out.length <= 5000);
    }

    @Test
    void unorderedKeepsEveryRecordExactlyOnce() {
        String xml = feed(4000, 5);
        Run seq = run(ND, xml, PipelineOptions.staged());
        ParallelRun.testDelayOrdinal = 3;
        ParallelRun.testDelayMillis = 200; // the first batch finishes last
        Run par = run(ND, xml, PipelineOptions.staged().parallel(ParallelOptions.workers(4).withBatch(16, 4096).unordered()));
        assertEquals(seq.report().emitted(), par.report().emitted());
        List<String> a = Arrays.stream(new String(seq.out, StandardCharsets.UTF_8).split("\n")).sorted().collect(Collectors.toList());
        List<String> b = Arrays.stream(new String(par.out, StandardCharsets.UTF_8).split("\n")).sorted().collect(Collectors.toList());
        assertEquals(a, b, "same records, each once");
        assertFalse(Arrays.equals(seq.out, par.out), "completion order differs from document order under the injected delay");
        // ordered mode with the same delay keeps document order and does not deadlock with tiny credits
        Run ord = run(ND, xml, PipelineOptions.staged().parallel(ParallelOptions.workers(4).withBatch(16, 4096).withCredits(8192)));
        assertArrayEquals(seq.out, ord.out);
    }

    @Test
    void slowSinkBoundedCreditsAndOversizedRecords() {
        StringBuilder b = new StringBuilder("<f:feed xmlns:f='urn:feed'>");
        for (int i = 0; i < 300; i++) {
            b.append("<f:item id='").append(i).append("'><f:name>").append(i % 50 == 0 ? "x".repeat(200_000) : "n").append("</f:name>")
                    .append("<f:amount>200</f:amount></f:item>");
        }
        String xml = b.append("</f:feed>").toString();
        XmlEngine wide = XmlEngine.builder().limits(XmlLimits.builder().maxTextLength(1 << 20).build()).build();
        ByteArrayOutputStream seqOut = new ByteArrayOutputStream();
        Pipeline.run(wide, ND, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), OutputTarget.stream(seqOut), PipelineOptions.provisional());
        ByteArrayOutputStream slow = new ByteArrayOutputStream() {
            @Override
            public synchronized void write(byte[] x, int o, int l) {
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                super.write(x, o, l);
            }
        };
        TransformReport r = Pipeline.run(wide, ND, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), OutputTarget.stream(slow),
                PipelineOptions.provisional().parallel(ParallelOptions.workers(4).withBatch(4, 1024).withCredits(64 * 1024)));
        assertTrue(r.committed(), String.valueOf(r.failure()));
        assertArrayEquals(seqOut.toByteArray(), slow.toByteArray());
        String exec = r.execution();
        long hw = Long.parseLong(exec.replaceAll(".*credit high-water (\\d+) B.*", "$1"));
        assertTrue(hw <= 64 * 1024 + 4 * 2 * 220_000, "credits bounded (+ one oversized batch, + worker results in flight): " + exec);
    }

    @Test
    void streamingSourceSmallWindowAndInheritedNamespaces(@TempDir Path dir) throws Exception {
        String xml = feed(3000, 6).replace("<f:feed xmlns:f='urn:feed' xmlns:x='urn:x'>", "<f:feed xmlns:f='urn:feed' xmlns:x='urn:x' "
                + "xmlns='urn:default'>");
        Path in = dir.resolve("in.xml");
        Files.writeString(in, xml);
        TransformPlan withX = Transform.records("/f:feed/f:item", NS).required("id", "@id", FieldType.LONG).field("name", "f:name",
                FieldType.STRING).toNdjson();
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(256 * 1024).build()).build();
        ByteArrayOutputStream a = new ByteArrayOutputStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        TransformReport ra = Pipeline.run(small, withX, XmlSource.path(in), OutputTarget.stream(a), PipelineOptions.staged());
        TransformReport rb = Pipeline.run(small, withX, XmlSource.path(in), OutputTarget.stream(b), PipelineOptions.staged().parallel(
                ParallelOptions.workers(4).withMemory(1 << 20, 64L << 20).withCredits(1 << 20)));
        assertTrue(ra.committed() && rb.committed(), ra.failure() + " / " + rb.failure());
        assertArrayEquals(a.toByteArray(), b.toByteArray());
        // a value error inside a record reports the same location (line, column, offset) as the sequential run
        String bad = xml.replace("id='2222'", "id='2.5'");
        Files.writeString(in, bad);
        TransformReport sa = Pipeline.run(small, withX, XmlSource.path(in), OutputTarget.stream(new ByteArrayOutputStream()),
                PipelineOptions.staged());
        TransformReport sb = Pipeline.run(small, withX, XmlSource.path(in), OutputTarget.stream(new ByteArrayOutputStream()),
                PipelineOptions.staged().parallel(ParallelOptions.workers(4).withMemory(1 << 20, 64L << 20).withCredits(1 << 20)));
        assertNotNull(sa.failure());
        assertEquals(sa.failure().getMessage(), sb.failure().getMessage());
        assertEquals(sa.failure().location(), sb.failure().location());
    }

    @Test
    void cancellationWorkerFailureAndBudget() {
        String xml = feed(5000, 7);
        RunControl control = new RunControl();
        OutputStream cancelling = new OutputStream() {
            @Override
            public void write(int x) {
            }

            @Override
            public void write(byte[] x, int o, int l) {
                control.cancel();
            }
        };
        TransformReport c = Pipeline.run(E, ND, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), OutputTarget.stream(cancelling),
                PipelineOptions.provisional().withControl(control).parallel(ParallelOptions.workers(4).withBatch(8, 1024)));
        assertFalse(c.committed());
        assertEquals(XmlErrorCode.CANCELLED, c.failure().code());
        // an unexpected worker failure propagates; no worker thread survives
        ParallelRun.testFailOrdinal = 1234;
        assertThrows(IllegalStateException.class, () -> run(ND, xml, PipelineOptions.staged().parallel(ParallelOptions.workers(4))));
        ParallelRun.testFailOrdinal = -1;
        long alive = Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().startsWith("xmlith-worker")).count();
        assertEquals(0, alive, "workers joined");
        // a configuration that does not fit the execution budget is rejected before any input is read
        XmlException e = assertThrows(XmlException.class, () -> run(ND, xml, PipelineOptions.staged().parallel(ParallelOptions.workers(8)
                .withMemory(64L << 20, 128L << 20))));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, e.code());
    }

    @Test
    void ineligiblePlansFallBackWithAReason() {
        String xml = feed(200, 8);
        TransformPlan xmlOut = rt().toXml(XmlRecordOptions.of("rs", "r"));
        TransformPlan rewrite = Transform.rewrite(NS).rename("/f:feed/f:item", "f:it").compile();
        for (TransformPlan p : new TransformPlan[] {xmlOut, rewrite}) {
            Run seq = run(p, xml, PipelineOptions.staged());
            Run par = run(p, xml, PipelineOptions.staged().parallel(ParallelOptions.workers(4)));
            assertSame(seq, par, p.format().toString());
            assertTrue(par.report().execution().startsWith("sequential (fallback: "), par.report().execution());
        }
        byte[] latin = feed(50, 9).replace("<?xml version='1.0'?>", "<?xml version='1.0' encoding='ISO-8859-1'?>")
                .getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream a = new ByteArrayOutputStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Pipeline.run(E, ND, XmlSource.bytes(latin), OutputTarget.stream(a), PipelineOptions.staged());
        TransformReport r = Pipeline.run(E, ND, XmlSource.bytes(latin), OutputTarget.stream(b), PipelineOptions.staged().parallel(
                ParallelOptions.workers(4)));
        assertArrayEquals(a.toByteArray(), b.toByteArray());
        assertTrue(r.execution().contains("transcoded"), r.execution());
        List<String> none = new ArrayList<>();
        assertEquals(0, none.size());
    }

    static final class Ignore extends OutputStream {
        @Override
        public void write(int b) throws IOException {
        }
    }
}
