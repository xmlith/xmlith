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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.Record;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;
import io.github.xmlith.testkit.ChunkedInputStream;

/** Compiled projection: semantics, validation, cardinality, filters, compile errors. */
class ProjectionTest {
    static final Namespaces NS = Namespaces.of("t", "urn:tx", "m", "urn:meta");

    static final String DOC = """
            <?xml version="1.0"?>
            <t:Batch xmlns:t="urn:tx" xmlns:m="urn:meta" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <t:Header><t:Ignored a="1">skip me &amp; validate</t:Ignored></t:Header>
              <t:Tx id="1" currency="USD" m:src="web">
                <t:Id>1</t:Id><t:Amount>10.50</t:Amount><t:When>2026-11-28</t:When>
                <t:Merchant><t:Name>Acme</t:Name><t:City>X</t:City></t:Merchant>
                <t:Tags><t:Tag>a</t:Tag><t:Tag>b</t:Tag></t:Tags>
                <t:Note></t:Note><t:Extra><deep>ignored</deep></t:Extra>
              </t:Tx>
              <t:Tx id="2" currency="EUR">
                <t:Id> 2 </t:Id><t:Amount>20000.001</t:Amount><t:When>2026-01-01</t:When>
                <t:Merchant><t:Name>B&amp;C</t:Name></t:Merchant>
                <t:Note xsi:nil="true"/>
              </t:Tx>
              <t:Other><t:Tx id="99"><t:Id>99</t:Id><t:Amount>1</t:Amount></t:Tx></t:Other>
              <t:Tx id="3" currency="USD">
                <t:Id>3</t:Id><t:Amount>10000.00</t:Amount>
                <t:Merchant><t:Name><![CDATA[Cd]]>ata</t:Name></t:Merchant>
              </t:Tx>
            </t:Batch>
            """;

    static RecordPlan.Builder base() {
        return RecordPlan.builder(NS).records("/t:Batch/t:Tx")
                .field(Field.of("id", "t:Id", FieldType.LONG).required())
                .field(Field.of("amount", "t:Amount", FieldType.DECIMAL).required())
                .field(Field.of("currency", "@currency", FieldType.STRING).required())
                .field(Field.of("when", "t:When", FieldType.DATE))
                .field(Field.of("merchant", "t:Merchant/t:Name", FieldType.STRING))
                .field(Field.of("tags", "t:Tags/t:Tag", FieldType.STRING).repeated(10))
                .field(Field.of("note", "t:Note", FieldType.STRING).nillable())
                .field(Field.of("src", "@m:src", FieldType.STRING));
    }

    static List<String> run(RecordPlan plan, XmlSource src) {
        List<String> out = new ArrayList<>();
        try (RecordReader r = plan.open(Xml.ENGINE, src)) {
            while (r.next()) {
                out.add(r.record().toString());
            }
        }
        return out;
    }

    @Test
    void extractsTypedFieldsWithPushdown() {
        List<String> got = run(base().build(), XmlSource.bytes(Xml.utf8(DOC)));
        assertEquals(List.of(
                "Record{id=1, amount=10.50, currency=USD, when=2026-11-28, merchant=Acme, tags=[a, b], note=, src=web}",
                "Record{id=2, amount=20000.001, currency=EUR, when=2026-01-01, merchant=B&C, tags=[], note=<nil>, src=<missing>}",
                "Record{id=3, amount=10000.00, currency=USD, when=<missing>, merchant=Cdata, tags=[], note=<missing>, src=<missing>}"),
                got, "records only at /t:Batch/t:Tx (not under t:Other); CDATA+text concatenated; nil vs empty vs missing");
        // identical through streaming, 1-byte chunks, UTF-16 and a session
        assertEquals(got, run(base().build(), XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(DOC), 1), true)));
        assertEquals(got, run(base().build(), XmlSource.bytes(DOC.getBytes(java.nio.charset.StandardCharsets.UTF_16))));
        try (XmlSession s = Xml.ENGINE.newSession()) {
            for (int i = 0; i < 3; i++) {
                List<String> viaSession = new ArrayList<>();
                try (RecordReader r = base().build().open(s, XmlSource.bytes(Xml.utf8(DOC)))) {
                    while (r.next()) {
                        viaSession.add(r.record().toString());
                    }
                }
                assertEquals(got, viaSession);
            }
        }
    }

    @Test
    void typedGettersAndMissingNilSemantics() {
        try (RecordReader r = base().build().open(Xml.ENGINE, XmlSource.bytes(Xml.utf8(DOC)))) {
            assertTrue(r.next());
            Record rec = r.record();
            assertEquals(1L, rec.getLong("id"));
            assertEquals(new BigDecimal("10.50"), rec.getDecimal("amount"));
            assertEquals(LocalDate.of(2026, 11, 28), rec.getDate(rec.fieldIndex("when")));
            assertEquals("", rec.getString("note"));
            assertTrue(r.next());
            assertTrue(rec.isNil("note"));
            assertTrue(rec.isPresent("note"));
            assertThrows(NoSuchElementException.class, () -> rec.getString("note"));
            assertFalse(rec.isPresent("src"));
            assertThrows(NoSuchElementException.class, () -> rec.getString("src"));
            assertThrows(IllegalStateException.class, () -> rec.getLong("amount"), "type checked");
            assertThrows(IllegalStateException.class, () -> rec.getString("tags"), "repeated needs getList");
        }
    }

    @Test
    void filters() {
        RecordPlan gt = base().filter(Filter.gt("amount", new BigDecimal("10000.00"))).build();
        assertEquals(1, run(gt, XmlSource.bytes(Xml.utf8(DOC))).size(), "decimal compare across scales: 20000.001 only");
        RecordPlan ge = base().filter(Filter.ge("amount", new BigDecimal("10000"))).build();
        assertEquals(2, run(ge, XmlSource.bytes(Xml.utf8(DOC))).size());
        RecordPlan str = base().filter(Filter.and(Filter.eq("currency", "USD"), Filter.not(Filter.exists("when")))).build();
        assertEquals(List.of("3"), ids(str));
        RecordPlan nil = base().filter(Filter.isNull("note")).build();
        assertEquals(List.of("2"), ids(nil));
        RecordPlan missing = base().filter(Filter.ne("src", "web")).build();
        assertEquals(List.of(), ids(missing), "comparisons with a missing value are false (also !=)");
        RecordPlan or = base().filter(Filter.or(Filter.lt("id", 2L), Filter.gt("when", LocalDate.of(2026, 6, 1)))).build();
        assertEquals(List.of("1"), ids(or));
        RecordPlan order = base().filter(Filter.lt("merchant", "B&D")).build(); // code point order
        assertEquals(List.of("1", "2"), ids(order));
    }

    static List<String> ids(RecordPlan plan) {
        List<String> out = new ArrayList<>();
        try (RecordReader r = plan.open(Xml.ENGINE, XmlSource.bytes(Xml.utf8(DOC)))) {
            while (r.next()) {
                out.add(Long.toString(r.record().getLong("id")));
            }
        }
        return out;
    }

    static XmlException fails(RecordPlan plan, String doc) {
        XmlException x = assertThrows(XmlException.class, () -> run(plan, XmlSource.bytes(Xml.utf8(doc))));
        return x;
    }

    @Test
    void requiredFieldsAreCheckedEvenForFilteredOutRecords() {
        RecordPlan plan = base().filter(Filter.gt("amount", new BigDecimal("1e9"))).build(); // rejects everything
        String doc = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Amount>1</t:Amount></t:Tx></t:Batch>";
        XmlException x = fails(plan, doc);
        assertEquals(XmlErrorCode.PROJECTION_REQUIRED_FIELD, x.code());
        assertEquals(XmlErrorCategory.PROJECTION_ERROR, x.category());
        assertTrue(x.getMessage().contains("'id'"));
    }

    @Test
    void cardinalityAndNilAndMixedContent() {
        String two = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Id>1</t:Id><t:Id>2</t:Id><t:Amount>1</t:Amount></t:Tx></t:Batch>";
        assertEquals(XmlErrorCode.PROJECTION_CARDINALITY, fails(base().build(), two).code());
        String tags = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Id>1</t:Id><t:Amount>1</t:Amount><t:Tags>"
                + "<t:Tag>1</t:Tag>".repeat(11) + "</t:Tags></t:Tx></t:Batch>";
        assertEquals(XmlErrorCode.PROJECTION_CARDINALITY, fails(base().build(), tags).code());
        String nilId = "<t:Batch xmlns:t='urn:tx' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><t:Tx currency='X'>"
                + "<t:Id xsi:nil='true'/><t:Amount>1</t:Amount></t:Tx></t:Batch>";
        assertEquals(XmlErrorCode.PROJECTION_NIL, fails(base().build(), nilId).code(), "not nillable");
        String nilContent = "<t:Batch xmlns:t='urn:tx' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><t:Tx currency='X'>"
                + "<t:Id>1</t:Id><t:Amount>1</t:Amount><t:Note xsi:nil='1'>x</t:Note></t:Tx></t:Batch>";
        assertEquals(XmlErrorCode.PROJECTION_NIL, fails(base().build(), nilContent).code());
        String mixed = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Id>1</t:Id><t:Amount>1</t:Amount>"
                + "<t:Merchant><t:Name>a<b>c</b>d</t:Name></t:Merchant></t:Tx></t:Batch>";
        assertEquals(XmlErrorCode.PROJECTION_MIXED_CONTENT, fails(base().build(), mixed).code());
        RecordPlan concat = RecordPlan.builder(NS).records("/t:Batch/t:Tx")
                .field(Field.of("m", "t:Merchant/t:Name", FieldType.STRING).mixedContent(Field.Mixed.CONCAT_TEXT)).build();
        assertEquals(List.of("Record{m=acd}"), run(concat, XmlSource.bytes(Xml.utf8(mixed))));
        String emptyLong = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Id></t:Id><t:Amount>1</t:Amount></t:Tx></t:Batch>";
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, fails(base().build(), emptyLong).code(), "empty is not a number");
    }

    @Test
    void malformedUnprojectedContentIsStillRejected() {
        for (String bad : new String[] {"<t:Extra>&bogus;</t:Extra>", "<t:Extra a='1' a='2'/>", "<t:Extra>\u0001</t:Extra>",
            "<t:Extra><x></y></t:Extra>", "<t:Extra>]]></t:Extra>"}) {
            String doc = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Id>1</t:Id><t:Amount>1</t:Amount>" + bad
                    + "</t:Tx></t:Batch>";
            XmlException x = fails(base().filter(Filter.gt("amount", new BigDecimal("1e9"))).build(), doc);
            assertTrue(x.category() == XmlErrorCategory.MALFORMED_XML, bad + " -> " + x.code());
        }
        // after the last record, the rest of the document is still validated
        String trailing = "<t:Batch xmlns:t='urn:tx'><t:Tx currency='X'><t:Id>1</t:Id><t:Amount>1</t:Amount></t:Tx><z>&x;</z></t:Batch>";
        RecordPlan plan = base().build();
        try (RecordReader r = plan.open(Xml.ENGINE, XmlSource.bytes(Xml.utf8(trailing)))) {
            assertTrue(r.next());
            assertThrows(XmlException.class, r::next);
        }
    }

    @Test
    void wildcardsAndAttributePaths() {
        String doc = "<r><item k='1'><a>1</a><b x='p'>2</b></item><item k='2'><c>3</c></item></r>";
        RecordPlan plan = RecordPlan.builder(Namespaces.none()).records("/r/*")
                .field(Field.of("k", "@k", FieldType.INT).required())
                .field(Field.of("any", "*", FieldType.LONG).repeated(5))
                .field(Field.of("bx", "b/@x", FieldType.STRING)).build();
        assertEquals(List.of("Record{k=1, any=[1, 2], bx=p}", "Record{k=2, any=[3], bx=<missing>}"),
                run(plan, XmlSource.bytes(Xml.utf8(doc))));
        // a namespaced document does not match unprefixed (no-namespace) steps
        assertEquals(List.of(), run(RecordPlan.builder(Namespaces.none()).records("/Batch/Tx")
                .field(Field.of("id", "Id", FieldType.LONG)).build(), XmlSource.bytes(Xml.utf8(DOC))));
    }

    @Test
    void compileErrors() {
        String[] bad = {"//t:Tx", "/t:Batch/t:Tx[1]", "/t:Batch/text()", "/t:Batch/../x", "/u:Batch", "/t:Batch/", "/@a",
            "/t:Batch/child::x"};
        for (String p : bad) {
            assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records(p)
                    .field(Field.of("x", "t:X", FieldType.STRING)).build(), p);
        }
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("t:Tx")
                .field(Field.of("x", "t:X", FieldType.STRING)).build(), "relative record path");
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("/t:Tx")
                .field(Field.of("x", "/t:X", FieldType.STRING)).build(), "absolute field path");
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("/t:Tx")
                .field(Field.of("a", "t:M", FieldType.STRING)).field(Field.of("b", "t:M/t:N", FieldType.STRING)).build(),
                "value element with projected children");
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("/t:Tx")
                .field(Field.of("a", "t:A", FieldType.LONG)).field(Field.of("a", "t:B", FieldType.LONG)).build(), "duplicate");
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("/t:Tx")
                .field(Field.of("a", "t:A", FieldType.LONG)).filter(Filter.gt("a", new BigDecimal("1.5"))).build(), "constant type");
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("/t:Tx")
                .field(Field.of("a", "t:A", FieldType.LONG).repeated(3)).filter(Filter.gt("a", 1L)).build(), "repeated filter");
        assertThrows(IllegalArgumentException.class, () -> RecordPlan.builder(NS).records("/t:Tx")
                .field(Field.of("a", "t:A", FieldType.LONG)).filter(Filter.gt("nope", 1L)).build(), "unknown field");
    }

    @Test
    void explainDescribesStrategyPushdownAndValidation() {
        String e = base().filter(Filter.gt("amount", new BigDecimal("10000.00"))).build().explain();
        assertTrue(e.contains("strategy STREAM"), e);
        assertTrue(e.contains("records: /{urn:tx}Batch/{urn:tx}Tx"), e);
        assertTrue(e.contains("amount = t:Amount : DECIMAL [1..1]"), e);
        assertTrue(e.contains("pushdown") && e.contains("still fully validated"), e);
        assertTrue(e.contains("including records the filter rejects"), e);
    }

    @Test
    void oneCompiledPlanRunsConcurrently() throws Exception {
        RecordPlan plan = base().build();
        List<String> expected = run(plan, XmlSource.bytes(Xml.utf8(DOC)));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<String>>> fs = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                Callable<List<String>> task = () -> {
                    List<String> last = null;
                    for (int k = 0; k < 50; k++) {
                        last = run(plan, XmlSource.bytes(Xml.utf8(DOC)));
                    }
                    return last;
                };
                fs.add(pool.submit(task));
            }
            for (Future<List<String>> f : fs) {
                assertEquals(expected, f.get());
            }
        } finally {
            pool.shutdown();
        }
    }
}
