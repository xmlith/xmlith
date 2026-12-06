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
package io.github.xmlith.validate.binding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.ValidationException;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;
import io.github.xmlith.validate.binding.model.Order;
import io.github.xmlith.validate.binding.model.Orders;

/** Fusion: single traversal, publication, quarantine, raw data, equivalence with validate-then-bind. */
class ValidatingBinderTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final CodecRegistry REG = CodecRegistry.load(ValidatingBinderTest.class.getClassLoader());
    static final XmlBinder BINDER = XmlBinder.of(ENGINE, REG);
    static final String XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:o='urn:o' targetNamespace='urn:o' "
            + "elementFormDefault='qualified'>"
            + "<xs:element name='orders'><xs:complexType><xs:sequence><xs:element ref='o:order' minOccurs='0' maxOccurs='unbounded'/>"
            + "</xs:sequence><xs:attribute name='batch' type='xs:token'/></xs:complexType></xs:element>"
            + "<xs:element name='order'><xs:complexType><xs:sequence>"
            + "<xs:element name='name'><xs:simpleType><xs:restriction base='xs:token'><xs:maxLength value='20'/></xs:restriction></xs:simpleType></xs:element>"
            + "<xs:element name='price' minOccurs='0'><xs:simpleType><xs:restriction base='xs:decimal'><xs:fractionDigits value='2'/>"
            + "<xs:minInclusive value='0'/></xs:restriction></xs:simpleType></xs:element>"
            + "<xs:element name='disc' type='xs:decimal' nillable='true' minOccurs='0'/>"
            + "<xs:element name='tag' type='xs:token' minOccurs='0' maxOccurs='3'/>"
            + "<xs:element name='note' type='xs:string' minOccurs='0'/>"
            + "<xs:element name='count' type='xs:int' minOccurs='0' default='3'/>"
            + "<xs:element name='extra' type='xs:int' minOccurs='0'/>"
            + "</xs:sequence><xs:attribute name='id' type='xs:token' use='required'/>"
            + "<xs:attribute name='qty'><xs:simpleType><xs:restriction base='xs:int'><xs:minInclusive value='1'/><xs:maxInclusive value='20'/>"
            + "</xs:restriction></xs:simpleType></xs:attribute><xs:attribute name='unit' type='xs:token' default='EA'/>"
            + "</xs:complexType></xs:element></xs:schema>";
    static final RecordSchema SCHEMA = RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "o.xsd"));
    static final ValidatingBinder FUSED = ValidatingBinder.of(ENGINE, REG, SCHEMA);
    static final List<XmlName> ANC = List.of(new XmlName("urn:o", "orders", ""));

    static XmlSource src(String s) {
        return XmlSource.bytes(s.getBytes(StandardCharsets.UTF_8));
    }

    static String order(String id, String body) {
        return "<order id='" + id + "'>" + body + "</order>";
    }

    static String doc(String... orders) {
        return "<orders xmlns='urn:o' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' batch='B1'>" + String.join("", orders) + "</orders>";
    }

    static final String GOOD = doc(order("1", "<name>a</name><price>1.50</price><disc xsi:nil='true'/><tag>x</tag><tag>y</tag>"),
            order("2", "<name> b </name><note></note>"), "<order id='3' qty='5' unit='KG'><name>c</name><disc>0.5</disc><extra>7</extra></order>");

    @Test
    void validDocumentEqualsUnvalidatedBinding() {
        Orders fused = FUSED.read(src(GOOD), Orders.class);
        Orders plain = BINDER.read(src(GOOD), Orders.class);
        assertEquals(plain, fused);
        assertTrue(SCHEMA.validate(ENGINE, src(GOOD), RecordSelection.document(), ValidationOptions.failFast()).isValid());
        // raw binding: missing, empty, nil and schema defaults stay distinct and are never substituted
        Order o1 = fused.orders().get(0);
        Order o2 = fused.orders().get(1);
        assertTrue(o1.disc().isNil());
        assertNull(o2.disc(), "absent nillable element is absent, not nil");
        assertEquals("", o2.note(), "empty element binds as empty, not null");
        assertNull(o1.unit(), "schema attribute default 'EA' is not substituted");
        assertNull(o1.count(), "schema element default is not substituted for an absent element");
        assertEquals(new BigDecimal("1.50"), o1.price());
    }

    @Test
    void invalidContentNeverPublished() {
        String[] invalid = {
            doc(order("1", "<name>a</name><price>1.555</price>")),          // fractionDigits: binding alone accepts
            doc("<order id='1' qty='50'><name>a</name></order>"),             // attribute facet
            doc(order("1", "<price>1</price>")),                               // missing required element
            doc(order("1", "<name>a</name><tag>1</tag><tag>2</tag><tag>3</tag><tag>4</tag>")), // maxOccurs
            doc(order("1", "<name>a</name><extra>x</extra>")),               // skipped by the codec, still validated
            doc(order("1", "<name>a</name><bogus/>")),                        // codec would skip; schema rejects
            doc("<order><name>a</name></order>"),                             // required attribute
        };
        for (String d : invalid) {
            assertFalse(SCHEMA.validate(ENGINE, src(d), RecordSelection.document(), ValidationOptions.failFast()).isValid(), d);
            ValidationException e = assertThrows(ValidationException.class, () -> FUSED.read(src(d), Orders.class), d);
            assertEquals(ValidationReport.Status.INVALID, e.report().status());
            assertFalse(e.report().errors().isEmpty());
        }
        assertEquals(new BigDecimal("1.555"), BINDER.read(src(invalid[0]), Orders.class).orders().get(0).price(),
                "control: unvalidated binding accepts what the schema rejects");
        // schema-valid but not bindable: an empty int with a schema default is a binding (conversion) error, not a validation error
        XmlException conv = assertThrows(XmlException.class, () -> FUSED.read(src(doc(order("1", "<name>a</name><count/>"))), Orders.class));
        assertFalse(conv instanceof ValidationException);
        assertEquals(XmlErrorCategory.CONVERSION_ERROR, conv.category());
        assertTrue(SCHEMA.validate(ENGINE, src(doc(order("1", "<name>a</name><count/>"))), RecordSelection.document(), ValidationOptions.failFast()).isValid());
        // malformed input is a kernel failure, never a validation result
        XmlException m = assertThrows(XmlException.class, () -> FUSED.read(src(GOOD.replace("</orders>", "</order>")), Orders.class));
        assertEquals(XmlErrorCategory.MALFORMED_XML, m.category());
    }

    @Test
    void streamingFailFastAndProvisionalRecords() {
        String d = doc(order("1", "<name>a</name>"), order("2", "<name>b</name>"), order("3", "<name>c</name><price>-1</price>"), order("4", "<name>d</name>"));
        List<String> got = new ArrayList<>();
        try (ValidatedRecordStream<Order> s = FUSED.stream(src(d), Order.class, ANC, ValidationOptions.failFast())) {
            ValidationException e = assertThrows(ValidationException.class, () -> {
                while (s.hasNext()) {
                    got.add(s.next().id());
                    assertTrue(s.provisional());
                }
            });
            assertEquals(ValidationCode.VALUE_RANGE, e.report().errors().get(0).code());
            assertEquals(3, e.report().errors().get(0).recordOrdinal());
        }
        assertEquals(List.of("1", "2"), got, "only fully validated records before the failure were delivered");
        // trailing malformed input after valid records: the records were provisional, the stream fails
        String bad = doc(order("1", "<name>a</name>")).replace("</orders>", "<x></orders>");
        try (ValidatedRecordStream<Order> s = FUSED.stream(src(bad), Order.class, ANC, ValidationOptions.failFast())) {
            assertTrue(s.hasNext());
            s.next();
            assertTrue(s.provisional());
            assertThrows(XmlException.class, s::hasNext);
            assertFalse(s.isComplete());
            assertEquals(ValidationReport.Status.FAILED, s.report().status());
        }
    }

    @Test
    void quarantineExcludesInvalidAndUnbindableRecords() {
        String d = doc(order("1", "<name>a</name>"), order("2", "<name>b</name><price>1.555</price>"), order("3", "<name>c</name><count/>"),
                order("4", "<name>d</name><extra>x</extra>"), order("5", "<name>e</name><tag>t</tag>"));
        List<String> got = new ArrayList<>();
        ValidationReport r;
        try (ValidatedRecordStream<Order> s = FUSED.stream(src(d), Order.class, ANC, ValidationOptions.quarantine(100))) {
            s.forEachRemaining(o -> got.add(o.id()));
            assertTrue(s.isComplete());
            r = s.report();
        }
        assertEquals(List.of("1", "5"), got);
        assertEquals(ValidationReport.Status.VALID_WITH_REJECTS, r.status());
        assertEquals(5, r.recordsSeen());
        assertEquals(3, r.recordsQuarantined());
        assertEquals(List.of(ValidationCode.VALUE_DIGITS, ValidationCode.RECORD_BINDING, ValidationCode.VALUE_LEXICAL),
                r.errors().stream().map(e -> e.code()).toList());
        assertEquals(List.of(2L, 3L, 4L), r.errors().stream().map(e -> e.recordOrdinal()).toList());
        // equal to binding only the valid records
        List<Order> ref = new ArrayList<>();
        BINDER.stream(src(doc(order("1", "<name>a</name>"), order("5", "<name>e</name><tag>t</tag>"))), Order.class, ANC).forEachRemaining(ref::add);
        List<Order> fused = new ArrayList<>();
        FUSED.stream(src(d), Order.class, ANC, ValidationOptions.quarantine(100)).forEachRemaining(fused::add);
        assertEquals(ref, fused);
        // a malformed record is terminal even under quarantine
        try (ValidatedRecordStream<Order> s = FUSED.stream(src(d.replace("<name>c</name>", "<name>c</nam>")), Order.class, ANC, ValidationOptions.quarantine(100))) {
            assertThrows(XmlException.class, () -> s.forEachRemaining(o -> { }));
        }
        assertThrows(IllegalArgumentException.class, () -> FUSED.stream(src(d), Order.class, ANC, ValidationOptions.collect(10)));
    }

    @Test
    void sharedMemoryBudget() {
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build()).build();
        String big = doc(order("1", "<name>a</name><note>" + "n".repeat(30_000) + "<!--x-->" + "m".repeat(30_000) + "</note>"));
        XmlException x = assertThrows(XmlException.class, () -> ValidatingBinder.of(small, REG, SCHEMA).read(src(big), Orders.class));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, x.code());
        assertEquals(1, FUSED.read(src(big), Orders.class).orders().size());
        for (int i = 0; i < 50; i++) {
            FUSED.read(src(GOOD), Orders.class); // reservations are released at lease end (no budget leak across runs)
        }
    }

    /** Equivalence property: fused == validate-then-bind on random valid and mutated documents. */
    @Test
    void fusedEqualsValidateThenBind() {
        Random r = new Random(4401);
        int valid = 0;
        int invalid = 0;
        for (int i = 0; i < 2000; i++) {
            StringBuilder b = new StringBuilder();
            int n = r.nextInt(4);
            for (int k = 0; k < n; k++) {
                StringBuilder body = new StringBuilder();
                if (r.nextInt(15) != 0) {
                    body.append("<name>").append(r.nextInt(10) == 0 ? "x".repeat(25) : "nm" + k).append("</name>");
                }
                if (r.nextBoolean()) {
                    body.append("<price>").append(new String[] {"1", "1.50", "1.555", "-2", "x", " 3 "}[r.nextInt(6)]).append("</price>");
                }
                if (r.nextInt(3) == 0) {
                    body.append(r.nextBoolean() ? "<disc xsi:nil='true'/>" : "<disc>" + (r.nextBoolean() ? "0.5" : "") + "</disc>");
                }
                for (int t = r.nextInt(5); t > 0; t--) {
                    body.append("<tag>t").append(t).append("</tag>");
                }
                if (r.nextInt(4) == 0) {
                    body.append("<note>").append(r.nextBoolean() ? "" : "n").append("</note>");
                }
                if (r.nextInt(6) == 0) {
                    body.append("<count>").append(r.nextBoolean() ? "" : "4").append("</count>");
                }
                if (r.nextInt(8) == 0) {
                    body.append("<extra>").append(r.nextBoolean() ? "1" : "z").append("</extra>");
                }
                if (r.nextInt(20) == 0) {
                    body.append("<zz/>");
                }
                String attrs = (r.nextInt(12) == 0 ? "" : " id='i" + k + "'") + (r.nextInt(3) == 0 ? " qty='" + (r.nextInt(30)) + "'" : "");
                b.append("<order").append(attrs).append('>').append(body).append("</order>");
            }
            String d = doc(b.toString());
            boolean schemaValid = SCHEMA.validate(ENGINE, src(d), RecordSelection.document(), ValidationOptions.failFast()).isValid();
            Object thenBind;
            try {
                thenBind = schemaValid ? BINDER.read(src(d), Orders.class) : null;
            } catch (XmlException e) {
                thenBind = e.category();
            }
            Object fused;
            try {
                fused = FUSED.read(src(d), Orders.class);
            } catch (ValidationException e) {
                fused = null;
            } catch (XmlException e) {
                fused = e.category();
            }
            if (!schemaValid) {
                invalid++;
                assertTrue(fused == null || fused instanceof XmlErrorCategory, "invalid document bound successfully: " + d);
            } else {
                valid++;
                assertEquals(thenBind, fused, d);
            }
        }
        assertTrue(valid > 200 && invalid > 200, valid + "/" + invalid);
    }
}
