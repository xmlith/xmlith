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
package io.github.xmlith.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;

/** Typed RecordView accessors used by typed batches, including declared defaults. */
class TypedAccessTest {
    static final XmlEngine E = XmlEngine.secure();

    /** A missing DOUBLE field with a declared default was read from another record's slot (or out of bounds). */
    @Test
    void defaultedDoubleAndBooleanAreTheirDefaults() {
        TransformPlan p = Transform.records("/r/x", Namespaces.none()).field(FieldSpec.of("d", "d", FieldType.DOUBLE).defaultValue("-0.0"))
                .field(FieldSpec.of("b", "b", FieldType.BOOLEAN).defaultValue("1")).field("k", "k", FieldType.DOUBLE).toNdjson();
        String xml = "<r><x><k>1</k></x><x><d>5.5</d><b>false</b><k>2</k></x><x><k>3</k></x></r>";
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        try (XmlCursor c = E.open(XmlSource.bytes(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)))) {
            p.execute(c, Bindings.none(), null, bo, 1L << 20);
        }
        assertEquals("{\"d\":-0.0,\"b\":true,\"k\":1.0}\n{\"d\":5.5,\"b\":false,\"k\":2.0}\n{\"d\":-0.0,\"b\":true,\"k\":3.0}\n", bo.toString());
        List<String> seen = new ArrayList<>();
        sink(p.shape().size() > 0 ? Transform.records("/r/x", Namespaces.none()).field(FieldSpec.of("d", "d", FieldType.DOUBLE)
                .defaultValue("-0.0")).field(FieldSpec.of("b", "b", FieldType.BOOLEAN).defaultValue("1")).field("k", "k", FieldType.DOUBLE)
                .toSink() : null, xml, r -> seen.add(Double.doubleToRawLongBits(r.getDouble(0, 0)) + "/" + r.getBoolean(1, 0) + "/"
                        + r.getDouble(2, 0)));
        long negZero = Double.doubleToRawLongBits(-0.0);
        assertEquals(List.of(negZero + "/true/1.0", Double.doubleToRawLongBits(5.5) + "/false/2.0", negZero + "/true/3.0"), seen);
    }

    @Test
    void typedObjectsAndDefaults() {
        TransformPlan p = Transform.records("/r/x", Namespaces.none()).field("i", "i", FieldType.BIG_INTEGER).field("d", "d", FieldType.DATE)
                .field("t", "t", FieldType.DATE_TIME).field("o", "o", FieldType.OFFSET_DATE_TIME)
                .field(FieldSpec.of("di", "zi", FieldType.BIG_INTEGER).defaultValue("-0099"))
                .field(FieldSpec.of("dd", "zd", FieldType.DATE).defaultValue(" 2024-02-29 "))
                .field(FieldSpec.of("dt", "zt", FieldType.DATE_TIME).defaultValue("0001-01-01T00:00:00.000000001"))
                .field(FieldSpec.of("do", "zo", FieldType.OFFSET_DATE_TIME).defaultValue("1969-12-31T23:59:59.5-14:00")).toSink();
        String xml = "<r><x><i>123456789012345678901234567890</i><d>1900-02-28</d><t>2024-02-29T23:59:59.123456789</t>"
                + "<o>2020-03-29T02:30:00+05:45</o></x></r>";
        List<Object> got = new ArrayList<>();
        sink(p, xml, r -> {
            got.add(r.getBigInteger(0, 0));
            got.add(r.getDate(1, 0));
            got.add(r.getDateTime(2, 0));
            got.add(r.getOffsetDateTime(3, 0));
            got.add(r.getBigInteger(4, 0));
            got.add(r.getDate(5, 0));
            got.add(r.getDateTime(6, 0));
            got.add(r.getOffsetDateTime(7, 0));
        });
        assertEquals(List.of(new BigInteger("123456789012345678901234567890"), LocalDate.of(1900, 2, 28), LocalDateTime.of(2024, 2, 29, 23, 59,
                59, 123456789), OffsetDateTime.parse("2020-03-29T02:30:00+05:45"), BigInteger.valueOf(-99), LocalDate.of(2024, 2, 29),
                LocalDateTime.of(1, 1, 1, 0, 0, 0, 1), OffsetDateTime.parse("1969-12-31T23:59:59.5-14:00")), got);
    }

    static void sink(TransformPlan p, String xml, java.util.function.Consumer<RecordView> each) {
        try (XmlCursor c = E.open(XmlSource.bytes(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)))) {
            p.execute(c, Bindings.none(), null, new RecordSink() {
                public void open(OutputShape s) {
                }

                public void accept(RecordView r) {
                    each.accept(r);
                }

                public void finish() {
                }

                public void abort(XmlException e) {
                }
            });
        }
    }
}
