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
package io.github.xmlith.parquet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.OffsetPolicy;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Type boundaries beyond the corpus: decimal precision 1...76 on both physical forms (INT64 for p <= 18, fixed 16/32-byte
 * binary above), timestamp units with the exact INT64 nanosecond range, IEEE specials repeated inside one dictionary
 * chunk, null versus empty versus whitespace strings, Unicode. Expected lines are written by hand (unscaled decimal
 * digits by string manipulation, IEEE bits from the specification); Hardwood and pyarrow readback must equal them.
 */
class ParquetTypesTest {
    static Path write(Path dir, String name, TransformPlan p, BatchSchema s, String rows, TypedOptions t) {
        Path out = dir.resolve(name + ".parquet");
        TypedReport r = Support.staged(p, s, out, ("<feed xmlns:xsi='" + TypedCorpus.XSI + "'>" + rows + "</feed>").getBytes(StandardCharsets.UTF_8),
                ParquetOptions.defaults(), t);
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        return out;
    }

    static void assertReadback(Path out, List<String> expected, String pyarrowSchema) throws Exception {
        Support.keep(out, "types-" + out.getFileName());
        assertEquals(expected, ParquetReadback.lines(out), "Hardwood readback");
        PyArrowReadback.Result py = PyArrowReadback.read(out);
        assertEquals("# rows=" + expected.size() + " schema=" + pyarrowSchema, py.header());
        assertEquals(expected, py.rows(), "pyarrow readback");
    }

    @Test
    void decimalPrecisionBoundaries(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field("a", "a", FieldType.DECIMAL).field("b", "b", FieldType.DECIMAL)
                .field("c", "c", FieldType.DECIMAL).field("e", "e", FieldType.DECIMAL).field("g", "g", FieldType.DECIMAL).toSink();
        BatchSchema s = TypedMapping.of(p).decimal("a", 76, 10).decimal("b", 38, 38).decimal("c", 18, 0).decimal("e", 19, 0).decimal("g", 1, 0)
                .build();
        String nines66 = "9".repeat(66);
        String rows = "<r><a>" + nines66 + "." + "9".repeat(10) + "</a><b>0." + "9".repeat(38) + "</b><c>999999999999999999</c>"
                + "<e>9999999999999999999</e><g>9</g></r>"
                + "<r><a>-" + nines66 + "." + "9".repeat(10) + "</a><b>-0." + "9".repeat(38) + "</b><c>-999999999999999999</c>"
                + "<e>-9999999999999999999</e><g>-9</g></r>"
                + "<r><a>-0.0000000001</a><b>0.00000000000000000000000000000000000001</b><c>0</c><e>-1</e><g>0</g></r>"
                + "<r><a>12345678901234567890123456789012345678901234567890.1234567890</a><c>-1</c></r>";
        Path out = write(dir, "decimals", p, s, rows, TypedOptions.defaults().withChunk(3, 1L << 20));
        // unscaled values at the column scale: the lexical digits without the point (independent of the engine)
        List<String> expected = List.of(
                "V" + "9".repeat(76) + ";V" + "9".repeat(38) + ";V999999999999999999;V9999999999999999999;V9",
                "V-" + "9".repeat(76) + ";V-" + "9".repeat(38) + ";V-999999999999999999;V-9999999999999999999;V-9",
                "V-1;V1;V0;V-1;V0",
                "V123456789012345678901234567890123456789012345678901234567890;N;V-1;N;N");
        ParquetReadback.Result rb = ParquetReadback.read(out, null);
        assertEquals(List.of("a|FIXED_LEN_BYTE_ARRAY|OPTIONAL|32|DECIMAL(76, 10)", "b|FIXED_LEN_BYTE_ARRAY|OPTIONAL|16|DECIMAL(38, 38)",
                "c|INT64|OPTIONAL|-|DECIMAL(18, 0)", "e|FIXED_LEN_BYTE_ARRAY|OPTIONAL|16|DECIMAL(19, 0)", "g|INT64|OPTIONAL|-|DECIMAL(1, 0)"),
                rb.columns());
        assertReadback(out, expected, "a:decimal256(76, 10),b:decimal128(38, 38),c:decimal128(18, 0),e:decimal128(19, 0),g:decimal128(1, 0)");
    }

    @Test
    void timestampUnitsAndTheExactNanosecondRange(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field("n", "n", FieldType.DATE_TIME).field("i", "i",
                FieldType.OFFSET_DATE_TIME).field("m", "m", FieldType.DATE_TIME).field("u", "u", FieldType.OFFSET_DATE_TIME).toSink();
        BatchSchema s = TypedMapping.of(p).timestamps("n", TimestampUnit.NANOS).timestamps("i", TimestampUnit.NANOS).timestamps("m",
                TimestampUnit.MILLIS).offsets(OffsetPolicy.INSTANT_ONLY).build();
        String rows = "<r><n>1677-09-21T00:12:43.145224192</n><i>2262-04-11T23:47:16.854775807Z</i><m>1969-12-31T23:59:59.999</m>"
                + "<u>0001-01-01T00:00:00+14:00</u></r>"
                + "<r><n>2262-04-11T23:47:16.854775807</n><i>1677-09-21T00:12:43.145224192Z</i><m>9999-12-31T23:59:59.999</m>"
                + "<u>9999-12-31T23:59:59.999999-14:00</u></r>"
                + "<r><n>1970-01-01T00:00:00</n><i>1970-01-01T05:30:00.000000001+05:30</i></r>";
        Path out = write(dir, "timestamps", p, s, rows, TypedOptions.defaults());
        // epoch counts computed independently (Python datetime): 0001-01-01T00:00+14:00 = -62135647200 s;
        // 9999-12-31T23:59:59.999999-14:00 = 253402351199.999999 s
        List<String> expected = List.of("V-9223372036854775808;V9223372036854775807;V-1;V-62135647200000000",
                "V9223372036854775807;V-9223372036854775808;V253402300799999;V253402351199999999", "V0;V1;N;N");
        ParquetReadback.Result rb = ParquetReadback.read(out, null);
        assertEquals(List.of("n|INT64|OPTIONAL|-|TIMESTAMP(NANOS, local)", "i|INT64|OPTIONAL|-|TIMESTAMP(NANOS, UTC)",
                "m|INT64|OPTIONAL|-|TIMESTAMP(MILLIS, local)", "u|INT64|OPTIONAL|-|TIMESTAMP(MICROS, UTC)"), rb.columns());
        assertReadback(out, expected, "n:timestamp[ns],i:timestamp[ns, tz=UTC],m:timestamp[ms],u:timestamp[us, tz=UTC]");
    }

    /** IEEE specials repeated inside one chunk (dictionary-encoded by the writer): raw bits survive, 0.0 and -0.0 stay apart. */
    @Test
    void doubleSpecialsInOneDictionaryChunk(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field("f", "f", FieldType.DOUBLE).field("b", "b", FieldType.BOOLEAN)
                .field("i", "i", FieldType.INT).toSink();
        BatchSchema s = TypedMapping.of(p).build();
        String[][] cells = {{"0", "0000000000000000"}, {"-0", "8000000000000000"}, {"0.0", "0000000000000000"}, {"-0.0", "8000000000000000"},
                {"NaN", "7ff8000000000000"}, {"INF", "7ff0000000000000"}, {"-INF", "fff0000000000000"}, {"4.9E-324", "0000000000000001"},
                {"-1.7976931348623157E308", "ffefffffffffffff"}};
        StringBuilder rows = new StringBuilder();
        List<String> expected = new java.util.ArrayList<>();
        for (int rep = 0; rep < 4; rep++) {
            for (int k = 0; k < cells.length; k++) {
                boolean bool = (k & 1) == 0;
                rows.append("<r><f>").append(cells[k][0]).append("</f><b>").append(bool ? "true" : "0").append("</b><i>0</i></r>");
                expected.add("V" + cells[k][1] + ";V" + (bool ? 1 : 0) + ";V0");
            }
        }
        Path out = write(dir, "doubles", p, s, rows.toString(), TypedOptions.defaults());
        assertReadback(out, expected, "f:double,b:bool,i:int32");
    }

    /** Null, empty, whitespace-only and Unicode strings; one long value; presence codes for every state. */
    @Test
    void stringsNullEmptyWhitespaceUnicode(@TempDir Path dir) throws Exception {
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).field(FieldSpec.of("s", "s", FieldType.STRING).nillable()).toSink();
        BatchSchema s = TypedMapping.of(p).presenceColumn("s").build();
        String longValue = "x😀é".repeat(20_000);
        String[] values = {"", " ", "\t\n", "á", "😀", "中文", "﻿", longValue};
        StringBuilder rows = new StringBuilder("<r/><r><s xsi:nil='true'/></r>");
        List<String> expected = new java.util.ArrayList<>(List.of("N;V0", "N;V1"));
        for (String v : values) {
            rows.append("<r><s>").append(v.replace("\t", "&#9;").replace("\n", "&#10;")).append("</s></r>");
            byte[] u = v.getBytes(StandardCharsets.UTF_8);
            expected.add("V" + HexFormat.of().formatHex(u) + ";V" + (u.length == 0 ? 2 : 3));
        }
        Path out = write(dir, "strings", p, s, rows.toString(), TypedOptions.defaults().withChunk(4, 1L << 20));
        assertEquals(List.of("s|BYTE_ARRAY|OPTIONAL|-|STRING", "s__presence|INT32|REQUIRED|-|INT_8"), ParquetReadback.read(out, null).columns());
        assertReadback(out, expected, "s:string,s__presence:int8");
    }
}
