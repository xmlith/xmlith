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

import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;

/**
 * The shared, table-driven semantic corpus: one feed whose rows exercise missing, nil, empty,
 * whitespace, defaults, zero/false, integer and decimal boundaries, explicit rounding, floating-point specials, Unicode,
 * dates, local and offset timestamps; error cases with their expected codes. Expected canonical typed lines
 * ({@link TypedDigest}) are written by hand and were computed independently of the engine (Python {@code datetime}, {@code decimal}, {@code struct}).
 * Reused by the native, Arrow, Parquet, JDBC and recovery tests.
 */
public final class TypedCorpus {
    private TypedCorpus() {
    }

    public static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";
    public static final Namespaces NS = Namespaces.of("xsi", XSI);

    /** Column order of the mapped schema. */
    public static final List<String> COLUMNS = List.of("id", "s", "s__presence", "s2", "i", "l", "bi", "d", "dr", "dt", "f", "b", "dd", "ts",
            "ot", "ot__offset", "df");

    /** One corpus row: its XML content and the expected canonical typed line. */
    public record Row(int id, String xml, String expected) {
    }

    public static final List<Row> ROWS = List.of(
            new Row(1, "<s>héllo 😀</s><s2>  padded  </s2><i>-2147483648</i><l>9223372036854775807</l>"
                    + "<bi>-123456789012345678901234567890</bi><d>12345678901234.5678</d><dr>1.005</dr><dt>0.10</dt><f>-0.0</f><b>true</b>"
                    + "<dd>2024-02-29</dd><ts>1969-12-31T23:59:59.999999</ts><ot>2020-03-29T02:30:00.5+05:45</ot>",
                    "V1;V68c3a96c6c6f20f09f9880;V3;V20207061646465642020;V-2147483648;V9223372036854775807;"
                            + "V-123456789012345678901234567890;V123456789012345678;V100;V302e3130;V8000000000000000;V1;V19782;V-1;"
                            + "V1585428300500000;V20700;V42"),
            new Row(2, "", "V2;N;V0;N;N;N;N;N;N;N;N;N;N;N;N;N;V42"),
            new Row(3, "<s xsi:nil='true'/><s2/><i>0</i><l>-0</l><bi>+0000</bi><d>-0.00</d><dr>0</dr><dt>-0.00</dt><f>NaN</f><b>false</b>"
                    + "<dd>0001-01-01</dd><ts>9999-12-31T23:59:59.999999</ts><ot>1969-12-31T23:59:59.5-14:00</ot><df>7</df>",
                    "V3;N;V1;V;V0;V0;V0;V0;V0;V302e3030;V7ff8000000000000;V0;V-719162;V253402300799999999;V50399500000;V-50400;V7"),
            new Row(4, "<s>   </s><s2>á😀 中文</s2><i> 12 </i><f>-INF</f><b>1</b><ts>2000-01-01T00:00:00</ts><ot>2024-10-27T01:30:00Z</ot>",
                    "V4;V202020;V3;V61cc81f09f988020e4b8ade69687;V12;N;N;N;N;N;Vfff0000000000000;V1;N;V946684800000000;V1729992600000000;V0;"
                            + "V42"),
            new Row(5, "<s></s><i>2147483647</i><l>-9223372036854775808</l><bi>99999999999999999999999999999999999999</bi>"
                    + "<d>-9999999999999999.9999</d><dr>12345678.995</dr><f>INF</f>",
                    "V5;V;V2;N;V2147483647;V-9223372036854775808;V99999999999999999999999999999999999999;V-99999999999999999999;"
                            + "V1234567900;N;V7ff0000000000000;N;N;N;N;N;V42"),
            new Row(6, "<d>0.1</d><f>1.7976931348623157E308</f>", "V6;N;V0;N;N;N;N;V1000;N;N;V7fefffffffffffff;N;N;N;N;N;V42"));

    /**
     * One error case: a record body that must fail with {@code code}; {@code xsdValid}: whether the XSD accepts it;
     * {@code mappingOnly}: the value is a valid instance of its field type and only the typed mapping (precision, scale,
     * unit) rejects it, so binding and validation accept it.
     */
    public record Bad(String name, String xml, XmlErrorCode code, boolean xsdValid, boolean mappingOnly) {
        Bad(String name, String xml, XmlErrorCode code, boolean xsdValid) {
            this(name, xml, code, xsdValid, false);
        }
    }

    public static final List<Bad> ERRORS = List.of(
            new Bad("int overflow", "<i>2147483648</i>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("empty long", "<l></l>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("whitespace-only long", "<l>  </l>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("empty boolean", "<b/>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("empty date", "<dd/>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("decimal precision overflow", "<d>123456789012345678.1</d>", XmlErrorCode.TRANSFORM_CONVERSION, true, true),
            new Bad("inexact decimal rescale", "<d>1.23456</d>", XmlErrorCode.TRANSFORM_CONVERSION, true, true),
            new Bad("rounding overflow", "<dr>99999999.995</dr>", XmlErrorCode.TRANSFORM_CONVERSION, true, true),
            new Bad("big integer beyond precision 38", "<bi>" + "9".repeat(39) + "</bi>", XmlErrorCode.TRANSFORM_CONVERSION, true, true),
            new Bad("invalid date", "<dd>2023-02-29</dd>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("sub-microsecond fraction", "<ts>2024-01-01T00:00:00.0000001</ts>", XmlErrorCode.TRANSFORM_CONVERSION, true, true),
            new Bad("offset timestamp without offset", "<ot>2024-01-01T00:00:00</ot>", XmlErrorCode.TRANSFORM_CONVERSION, true),
            new Bad("invalid boolean", "<b>yes</b>", XmlErrorCode.TRANSFORM_CONVERSION, false),
            new Bad("nil on a non-nillable field", "<s2 xsi:nil='true'/>", XmlErrorCode.TRANSFORM_NIL, false));

    public static String feed(List<Row> rows) {
        StringBuilder b = new StringBuilder("<feed xmlns:xsi='" + XSI + "'>\n");
        for (Row r : rows) {
            b.append("  <r id='").append(r.id()).append("'>").append(r.xml()).append("</r>\n");
        }
        return b.append("</feed>\n").toString();
    }

    public static byte[] feedBytes() {
        return feed(ROWS).getBytes(StandardCharsets.UTF_8);
    }

    public static String bad(Bad b) {
        return "<feed xmlns:xsi='" + XSI + "'><r id='9'>" + b.xml() + "</r></feed>";
    }

    public static String expected() {
        StringBuilder b = new StringBuilder();
        for (Row r : ROWS) {
            b.append(r.expected()).append('\n');
        }
        return b.toString();
    }

    public static io.github.xmlith.transform.RecordTransform fields() {
        return Transform.records("/feed/r", NS).required("id", "@id", FieldType.LONG).field(FieldSpec.of("s", "s", FieldType.STRING).nillable())
                .field("s2", "s2", FieldType.STRING).field("i", "i", FieldType.INT).field("l", "l", FieldType.LONG)
                .field("bi", "bi", FieldType.BIG_INTEGER).field("d", "d", FieldType.DECIMAL).field("dr", "dr", FieldType.DECIMAL)
                .field("dt", "dt", FieldType.DECIMAL).field("f", "f", FieldType.DOUBLE).field("b", "b", FieldType.BOOLEAN)
                .field("dd", "dd", FieldType.DATE).field("ts", "ts", FieldType.DATE_TIME).field("ot", "ot", FieldType.OFFSET_DATE_TIME)
                .field(FieldSpec.of("df", "df", FieldType.LONG).defaultValue("42"));
    }

    /** The corpus plan for typed sinks. */
    public static TransformPlan plan() {
        return fields().toSink();
    }

    /** The same fields serialized as NDJSON (cross-format comparison). */
    public static TransformPlan ndjson() {
        return fields().toNdjson();
    }

    /** The corpus mapping: lossless presence for {@code s}, explicit decimals, rounding, text, offsets. */
    public static TypedMapping mapping(TransformPlan p) {
        return TypedMapping.of(p).presenceColumn("s").integer("bi", 38).decimal("d", 20, 4).decimal("dr", 10, 2, RoundingMode.HALF_EVEN)
                .text("dt").offsets(OffsetPolicy.INSTANT_WITH_OFFSET);
    }

    public static BatchSchema schema() {
        return mapping(plan()).build();
    }

    /** The record XSD (types of every corpus field) for native validation. */
    public static final String XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='r'><xs:complexType>"
            + "<xs:sequence><xs:element name='s' type='xs:string' minOccurs='0' nillable='true'/>"
            + "<xs:element name='s2' type='xs:string' minOccurs='0'/><xs:element name='i' type='xs:int' minOccurs='0'/>"
            + "<xs:element name='l' type='xs:long' minOccurs='0'/><xs:element name='bi' type='xs:integer' minOccurs='0'/>"
            + "<xs:element name='d' type='xs:decimal' minOccurs='0'/><xs:element name='dr' type='xs:decimal' minOccurs='0'/>"
            + "<xs:element name='dt' type='xs:decimal' minOccurs='0'/><xs:element name='f' type='xs:double' minOccurs='0'/>"
            + "<xs:element name='b' type='xs:boolean' minOccurs='0'/><xs:element name='dd' type='xs:date' minOccurs='0'/>"
            + "<xs:element name='ts' type='xs:dateTime' minOccurs='0'/><xs:element name='ot' type='xs:dateTime' minOccurs='0'/>"
            + "<xs:element name='df' type='xs:long' minOccurs='0'/></xs:sequence>"
            + "<xs:attribute name='id' type='xs:long' use='required'/></xs:complexType></xs:element></xs:schema>";

    public static RecordSchema recordSchema() {
        return RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "corpus.xsd"));
    }

    /**
     * Shared case for every typed sink: one DECIMAL(2,0) column {@code x} with mapping conversion rejection
     * ({@code TypedOptions.defaults().rejectingRecords()}). With {@link Rejection#BATCH_RECORDS} records per batch the
     * three batches carry 2, 0 (every record rejected) and 1 rows; 5 output records, 2 rejected, 3 committed rows.
     */
    public static final class Rejection {
        public static final String XML = "<r><i><x>1</x></i><i><x>2</x></i><i><x>300</x></i><i><x>400</x></i><i><x>5</x></i></r>";
        public static final String EXPECTED = "V1\nV2\nV5\n";
        public static final long BATCH_RECORDS = 2;
        public static final long RECORDS = 5;
        public static final long ROWS = 3;
        public static final long BATCHES = 3;
        public static final long[] ROWS_PER_BATCH = {2, 0, 1};

        private Rejection() {
        }

        public static TransformPlan plan() {
            return Transform.records("/r/i", Namespaces.none()).field("x", "x", FieldType.DECIMAL).toSink();
        }

        public static BatchSchema schema() {
            return TypedMapping.of(plan()).decimal("x", 2, 0).build();
        }

        public static byte[] bytes() {
            return XML.getBytes(StandardCharsets.UTF_8);
        }

        /** Checks every count of a COMPLETE run of this case. */
        public static void check(io.github.xmlith.pipeline.BatchReport r) {
            if (!r.complete() || r.recordsSeen() != RECORDS || r.emitted() != RECORDS || r.committedRecords() != ROWS
                    || r.typed().rejected() != RECORDS - ROWS || r.rejected() != RECORDS - ROWS || r.lastCommittedBatch() != BATCHES - 1) {
                throw new AssertionError("rejection case: " + r);
            }
        }
    }
}
