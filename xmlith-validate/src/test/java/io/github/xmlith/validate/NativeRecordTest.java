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
package io.github.xmlith.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/** Native runtime: record selection, policies, bounds, memory, routing, resolution, hostile schemas, concurrency. */
class NativeRecordTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final String H = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' targetNamespace='urn:t' "
            + "elementFormDefault='qualified'>";
    static final String E = "</xs:schema>";
    static final String REC = H + "<xs:element name='batch'><xs:complexType><xs:sequence><xs:element ref='t:rec' maxOccurs='unbounded'/>"
            + "</xs:sequence></xs:complexType></xs:element><xs:element name='rec'><xs:complexType><xs:sequence>"
            + "<xs:element name='q' type='t:Q'/></xs:sequence><xs:attribute name='id' type='xs:int' use='required'/></xs:complexType></xs:element>"
            + "<xs:simpleType name='Q'><xs:restriction base='xs:int'><xs:maxInclusive value='10'/></xs:restriction></xs:simpleType>" + E;
    static final RecordSelection RECORDS = RecordSelection.records(List.of(new XmlName("urn:t", "batch", "")), new XmlName("urn:t", "rec", ""));

    @TempDir
    Path dir;

    static RecordSchema rs(String xsd) {
        return RecordSchema.compile(SchemaSource.bytes(xsd.getBytes(StandardCharsets.UTF_8), "t.xsd"));
    }

    static ValidationReport run(RecordSchema s, String xml, RecordSelection sel, ValidationOptions o) {
        return s.validate(ENGINE, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), sel, o);
    }

    static String batch(int... qs) {
        StringBuilder b = new StringBuilder("<batch xmlns='urn:t'>");
        for (int i = 0; i < qs.length; i++) {
            b.append("<rec id='").append(i + 1).append("'><q>").append(qs[i]).append("</q></rec>");
        }
        return b.append("</batch>").toString();
    }

    @Test
    void recordSelectionAndReportCounts() {
        RecordSchema s = rs(REC);
        ValidationReport r = run(s, batch(1, 2, 3), RECORDS, ValidationOptions.failFast());
        assertEquals(ValidationReport.Status.VALID, r.status());
        assertEquals(ValidationReport.DocumentValidation.NOT_ASSESSED, r.documentValidation());
        assertEquals(3, r.recordsSeen());
        assertEquals(3, r.recordsValid());
        assertTrue(r.documentWellFormed());
        ValidationReport d = run(s, batch(1, 2, 3), RecordSelection.document(), ValidationOptions.failFast());
        assertEquals(ValidationReport.DocumentValidation.VALID, d.documentValidation());
        // records elsewhere are not selected; the container is not validated in record mode
        ValidationReport other = run(s, "<batch xmlns='urn:t'><x><rec id='1'><q>99</q></rec></x><rec id='2'><q>1</q></rec></batch>", RECORDS,
                ValidationOptions.failFast());
        assertEquals(ValidationReport.Status.VALID, other.status());
        assertEquals(1, other.recordsSeen());
        assertFalse(run(s, "<batch xmlns='urn:t'><x/><rec id='2'><q>1</q></rec></batch>", RecordSelection.document(),
                ValidationOptions.failFast()).isValid());
        assertThrows(IllegalArgumentException.class, () -> run(s, batch(1), RecordSelection.records(List.of(), new XmlName("urn:t", "nope", "")),
                ValidationOptions.failFast()));
        assertThrows(IllegalArgumentException.class, () -> run(s, batch(1), RecordSelection.document(), ValidationOptions.quarantine(10)));
    }

    @Test
    void policiesAndBounds() {
        RecordSchema s = rs(REC);
        String doc = batch(1, 20, 3, 40, 5, 60);
        ValidationReport ff = run(s, doc, RECORDS, ValidationOptions.failFast());
        assertEquals(ValidationReport.Status.INVALID, ff.status());
        assertEquals(1, ff.errors().size());
        assertFalse(ff.documentWellFormed(), "fail-fast stops reading");
        ValidationError e = ff.errors().get(0);
        assertEquals(ValidationCode.VALUE_RANGE, e.code());
        assertEquals(2, e.recordOrdinal());
        assertEquals("/rec/q", e.path());
        assertEquals("maxInclusive=10", e.constraint());
        assertFalse(e.diagnostic().contains("20"), "redacted: " + e.diagnostic());
        assertTrue(e.location().column() > 0);
        ValidationReport col = run(s, doc, RECORDS, ValidationOptions.collect(2));
        assertEquals(2, col.errors().size());
        assertTrue(col.errorLimitReached());
        assertEquals(ValidationReport.Status.INVALID, col.status());
        ValidationReport all = run(s, doc, RECORDS, ValidationOptions.collect(100));
        assertEquals(3, all.errors().size());
        assertTrue(all.documentWellFormed());
        ValidationReport q = run(s, doc, RECORDS, ValidationOptions.quarantine(100));
        assertEquals(ValidationReport.Status.VALID_WITH_REJECTS, q.status());
        assertEquals(6, q.recordsSeen());
        assertEquals(3, q.recordsValid());
        assertEquals(3, q.recordsQuarantined());
        assertEquals(List.of(2L, 4L, 6L), q.errors().stream().map(ValidationError::recordOrdinal).toList());
        ValidationReport ql = run(s, doc, RECORDS, ValidationOptions.quarantine(100).withMaxQuarantinedRecords(2));
        assertEquals(ValidationReport.Status.INVALID, ql.status());
        assertTrue(ql.errorLimitReached());
        ValidationReport qe = run(s, doc, RECORDS, ValidationOptions.quarantine(1));
        assertEquals(1, qe.errors().size(), "recorded errors bounded");
        assertEquals(3, qe.recordsQuarantined(), "quarantine continues after the error-record bound");
        assertThrows(ValidationException.class, q::requireValid);
    }

    @Test
    void malformedIsTerminalRegardlessOfPolicy() {
        RecordSchema s = rs(REC);
        for (ValidationOptions o : List.of(ValidationOptions.failFast(), ValidationOptions.collect(100), ValidationOptions.quarantine(100))) {
            ValidationReport r = run(s, "<batch xmlns='urn:t'><rec id='1'><q>1</q></rec><rec id='2'><q>1</q></rex></batch>", RECORDS, o);
            assertEquals(ValidationReport.Status.FAILED, r.status());
            assertEquals(XmlErrorCode.MISMATCHED_END_TAG, r.failure().code());
            ValidationReport t = run(s, batch(1) + "<trailing/>", RECORDS, o);
            assertEquals(ValidationReport.Status.FAILED, t.status());
            ValidationReport q = run(s, "<batch xmlns='urn:t'><rec id='1'><q>50</q><x></rec></batch>", RECORDS, o);
            if (o.policy() == ValidationPolicy.FAIL_FAST) {
                // fail-fast stops at the first error: INVALID, never VALID, and well-formedness not established
                assertEquals(ValidationReport.Status.INVALID, q.status());
                assertFalse(q.documentWellFormed());
            } else {
                assertEquals(ValidationReport.Status.FAILED, q.status(), "a rejected record is still fully parsed: " + o.policy());
            }
        }
    }

    @Test
    void memoryAndLimits() {
        RecordSchema s = rs(H + "<xs:element name='s' type='xs:string'/>" + E);
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build()).build();
        String big = "<s xmlns='urn:t'>" + "x".repeat(20_000) + "<!--c-->" + "y".repeat(50_000) + "</s>";
        ValidationReport r = s.validate(small, XmlSource.bytes(big.getBytes(StandardCharsets.UTF_8)), RecordSelection.document(),
                ValidationOptions.failFast());
        assertEquals(ValidationReport.Status.FAILED, r.status());
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, r.failure().code());
        assertTrue(s.validate(ENGINE, XmlSource.bytes(big.getBytes(StandardCharsets.UTF_8)), RecordSelection.document(),
                ValidationOptions.failFast()).isValid());
        XmlEngine shortText = XmlEngine.builder().limits(XmlLimits.builder().maxTextLength(30_000).build()).build();
        ValidationReport t = s.validate(shortText, XmlSource.bytes(big.getBytes(StandardCharsets.UTF_8)), RecordSelection.document(),
                ValidationOptions.failFast());
        assertEquals(XmlErrorCode.TEXT_LENGTH_LIMIT, t.failure().code(), "concatenated simple content is bounded");
        // recursion: depth bounded by the kernel; deep valid document validates without recursion
        RecordSchema n = rs(H + "<xs:element name='n' type='t:N'/><xs:complexType name='N'><xs:sequence><xs:element name='n' type='t:N' "
                + "minOccurs='0'/></xs:sequence></xs:complexType>" + E);
        String deep = "<n xmlns='urn:t'>".repeat(1) + "<n>".repeat(250) + "</n>".repeat(251);
        assertTrue(run(n, deep, RecordSelection.document(), ValidationOptions.failFast()).isValid());
        ValidationReport tooDeep = run(n, "<n xmlns='urn:t'>" + "<n>".repeat(300) + "</n>".repeat(301), RecordSelection.document(),
                ValidationOptions.failFast());
        assertEquals(XmlErrorCode.DEPTH_LIMIT, tooDeep.failure().code());
    }

    @Test
    void hostileSchemasAreBounded() {
        StringBuilder nest = new StringBuilder(H + "<xs:element name='r'><xs:complexType>");
        for (int i = 0; i < 70; i++) {
            nest.append("<xs:sequence>");
        }
        nest.append("<xs:element name='a' type='xs:int'/>");
        for (int i = 0; i < 70; i++) {
            nest.append("</xs:sequence>");
        }
        nest.append("</xs:complexType></xs:element>").append(E);
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, assertThrows(SchemaException.class, () -> rs(nest.toString())).code());
        StringBuilder wide = new StringBuilder(H + "<xs:element name='r'><xs:complexType><xs:sequence>");
        for (int i = 0; i < 5000; i++) {
            wide.append("<xs:element name='e").append(i).append("' type='xs:int' minOccurs='0'/>");
        }
        wide.append("</xs:sequence></xs:complexType></xs:element>").append(E);
        long t0 = System.nanoTime();
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, assertThrows(SchemaException.class, () -> rs(wide.toString())).code());
        StringBuilder choice = new StringBuilder(H + "<xs:element name='r'><xs:complexType><xs:choice maxOccurs='unbounded'>");
        for (int i = 0; i < 300; i++) {
            choice.append("<xs:element name='e").append(i).append("' type='xs:int'/>");
        }
        choice.append("</xs:choice></xs:complexType></xs:element>").append(E);
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, assertThrows(SchemaException.class, () -> rs(choice.toString())).code(), "90,000 transitions");
        assertTrue(System.nanoTime() - t0 < 10_000_000_000L, "hostile compilation is bounded in time");
        RecordSchema okChoice = rs(choice.toString().replace("i < 300", "").replaceAll("<xs:element name='e(1\\d\\d|2\\d\\d)' type='xs:int'/>", ""));
        assertNotNull(okChoice);
        StringBuilder enums = new StringBuilder(H + "<xs:element name='v'><xs:simpleType><xs:restriction base='xs:token'>");
        for (int i = 0; i < 10_001; i++) {
            enums.append("<xs:enumeration value='v").append(i).append("'/>");
        }
        enums.append("</xs:restriction></xs:simpleType></xs:element>").append(E);
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, assertThrows(SchemaException.class, () -> rs(enums.toString())).code());
    }

    @Test
    void routingIsExplicit() {
        String keyed = H + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='a' type='xs:int' maxOccurs='9'/></xs:sequence>"
                + "</xs:complexType><xs:unique name='u'><xs:selector xpath='t:a'/><xs:field xpath='.'/></xs:unique></xs:element>" + E;
        SchemaSource src = SchemaSource.bytes(keyed.getBytes(StandardCharsets.UTF_8), "k.xsd");
        SchemaException no = assertThrows(SchemaException.class, () -> ValidationRouting.plan(src, SchemaResolver.denyAll(), SchemaLimits.defaults(), false));
        assertEquals(XmlErrorCode.SCHEMA_NATIVE_REQUIRES_DOCUMENT, no.code());
        ValidationRouting.Plan p = ValidationRouting.plan(src, SchemaResolver.denyAll(), SchemaLimits.defaults(), true);
        assertEquals(ValidationRouting.Route.DOCUMENT_PROVIDER, p.route());
        assertTrue(p.explain().contains("unique"), p.explain());
        assertFalse(p.validateDocument(ENGINE, XmlSource.bytes("<r xmlns='urn:t'><a>1</a><a>1</a></r>".getBytes(StandardCharsets.UTF_8)),
                ValidationOptions.failFast()).isValid(), "the global constraint is enforced, never skipped");
        assertTrue(p.validateDocument(ENGINE, XmlSource.bytes("<r xmlns='urn:t'><a>1</a><a>2</a></r>".getBytes(StandardCharsets.UTF_8)),
                ValidationOptions.failFast()).isValid());
        ValidationRouting.Plan nat = ValidationRouting.plan(SchemaSource.bytes(REC.getBytes(StandardCharsets.UTF_8), "r.xsd"),
                SchemaResolver.denyAll(), SchemaLimits.defaults(), true);
        assertEquals(ValidationRouting.Route.NATIVE_RECORD, nat.route());
        assertNull(nat.document());
        String bad = H + "<xs:element name='r' type='t:Nope'/>" + E;
        assertEquals(XmlErrorCode.SCHEMA_INVALID, assertThrows(SchemaException.class, () -> ValidationRouting.plan(
                SchemaSource.bytes(bad.getBytes(StandardCharsets.UTF_8), "b.xsd"), SchemaResolver.denyAll(), SchemaLimits.defaults(), true)).code(),
                "invalid schemas are never routed");
    }

    @Test
    void nativeResolutionUsesTheSamePolicy() throws Exception {
        Path root = Files.createDirectories(dir.resolve("s"));
        Files.writeString(root.resolve("types.xsd"), H + "<xs:simpleType name='Q'><xs:restriction base='xs:int'><xs:maxInclusive value='3'/>"
                + "</xs:restriction></xs:simpleType>" + E);
        Files.writeString(root.resolve("addr.xsd"), "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' targetNamespace='urn:a' "
                + "elementFormDefault='qualified'><xs:element name='c' type='xs:token'/>" + E);
        Path main = root.resolve("main.xsd");
        Files.writeString(main, "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' xmlns:a='urn:a' targetNamespace='urn:t' "
                + "elementFormDefault='qualified'><xs:include schemaLocation='types.xsd'/><xs:import namespace='urn:a' schemaLocation='addr.xsd'/>"
                + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='q' type='t:Q'/><xs:element ref='a:c'/></xs:sequence>"
                + "</xs:complexType></xs:element>" + E);
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, assertThrows(SchemaException.class, () -> RecordSchema.compile(SchemaSource.path(main))).code());
        RecordSchema s = RecordSchema.compile(SchemaSource.path(main), SchemaResolver.offline().approvedRoot(root).build(), SchemaLimits.defaults());
        assertEquals(3, s.schemaDocuments().size());
        assertTrue(run(s, "<r xmlns='urn:t' xmlns:a='urn:a'><q>3</q><a:c>x</a:c></r>", RecordSelection.document(), ValidationOptions.failFast()).isValid());
        assertFalse(run(s, "<r xmlns='urn:t' xmlns:a='urn:a'><q>4</q><a:c>x</a:c></r>", RecordSelection.document(), ValidationOptions.failFast()).isValid());
        Files.writeString(root.resolve("c1.xsd"), H + "<xs:include schemaLocation='c2.xsd'/>" + E);
        Files.writeString(root.resolve("c2.xsd"), H + "<xs:include schemaLocation='c1.xsd'/><xs:element name='z' type='xs:int'/>" + E);
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_CYCLE, assertThrows(SchemaException.class, () -> RecordSchema.compile(
                SchemaSource.path(root.resolve("c1.xsd")), SchemaResolver.offline().approvedRoot(root).build(), SchemaLimits.defaults())).code());
        RecordSchema cyc = RecordSchema.compile(SchemaSource.path(root.resolve("c1.xsd")), SchemaResolver.offline().approvedRoot(root)
                .allowCycles(true).build(), SchemaLimits.defaults());
        assertEquals(1, cyc.globalElements().size());
        Files.writeString(root.resolve("cham.xsd"), "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='x' type='xs:int'/>" + E);
        Files.writeString(root.resolve("inc.xsd"), H + "<xs:include schemaLocation='cham.xsd'/>" + E);
        assertEquals(XmlErrorCode.SCHEMA_UNSUPPORTED, assertThrows(SchemaException.class, () -> RecordSchema.compile(
                SchemaSource.path(root.resolve("inc.xsd")), SchemaResolver.offline().approvedRoot(root).build(), SchemaLimits.defaults())).code());
    }

    @Test
    void concurrentReuse() throws Exception {
        RecordSchema s = rs(REC);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                int seed = t;
                fs.add(pool.submit(() -> {
                    int bad = 0;
                    for (int i = 0; i < 500; i++) {
                        int q = (i * 13 + seed) % 15;
                        ValidationReport r = run(s, batch(1, q, 2), RECORDS, ValidationOptions.collect(10));
                        if (r.isValid() != (q <= 10)) {
                            bad++;
                        }
                    }
                    return bad;
                }));
            }
            for (Future<Integer> f : fs) {
                assertEquals(0, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void p4DatasetsValidateLikeTheReference() throws Exception {
        Path c03 = Path.of("../testdata/generated/m0-v1/C03-1M.xml");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(c03), "frozen corpus not generated");
        RecordSchema tx = RecordSchema.compile(SchemaSource.path(Path.of("../xmlith-benchmarks/src/main/resources/p4/tx.xsd")));
        ValidationReport doc = tx.validate(ENGINE, XmlSource.path(c03), RecordSelection.document(), ValidationOptions.failFast());
        assertTrue(doc.isValid(), String.valueOf(doc.errors()));
        ValidationReport recs = tx.validate(ENGINE, XmlSource.path(c03), RecordSelection.records(List.of(new XmlName("urn:example:tx", "Transactions", "")),
                new XmlName("urn:example:tx", "Transaction", "")), ValidationOptions.collect(10));
        assertTrue(recs.isValid());
        assertTrue(recs.recordsSeen() > 1000);
        byte[] b = Files.readAllBytes(c03);
        String s = new String(b, StandardCharsets.UTF_8);
        int at = s.lastIndexOf("<t:Amount>");
        String bad = s.substring(0, at) + "<t:Amount>1.999" + s.substring(s.indexOf("</t:Amount>", at));
        ValidationReport inv = tx.validate(ENGINE, XmlSource.bytes(bad.getBytes(StandardCharsets.UTF_8)), RecordSelection.document(),
                ValidationOptions.failFast());
        assertEquals(ValidationCode.VALUE_DIGITS, inv.errors().get(0).code());
        assertFalse(Oracle.jdkValid(Oracle.jdk(Files.readString(Path.of("../xmlith-benchmarks/src/main/resources/p4/tx.xsd"))), bad));
    }
}
