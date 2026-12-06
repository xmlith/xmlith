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
package io.github.xmlith.bench.p10;

import java.math.RoundingMode;
import java.util.Map;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.OffsetPolicy;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** P10-v1 rows (the C10 plan, mapping equal the corpus plan, mapping). Adapter rows are added per adapter. */
public final class P10Rows {
    private P10Rows() {
    }

    static final Namespaces NS = Namespaces.of("xsi", "http://www.w3.org/2001/XMLSchema-instance");

    static RecordTransform fields() {
        return Transform.records("/feed/r", NS).required("id", "@id", FieldType.LONG).field(FieldSpec.of("s", "s", FieldType.STRING).nillable())
                .field("s2", "s2", FieldType.STRING).field("i", "i", FieldType.INT).field("l", "l", FieldType.LONG)
                .field("bi", "bi", FieldType.BIG_INTEGER).field("d", "d", FieldType.DECIMAL).field("dr", "dr", FieldType.DECIMAL)
                .field("dt", "dt", FieldType.DECIMAL).field("f", "f", FieldType.DOUBLE).field("b", "b", FieldType.BOOLEAN)
                .field("dd", "dd", FieldType.DATE).field("ts", "ts", FieldType.DATE_TIME).field("ot", "ot", FieldType.OFFSET_DATE_TIME)
                .field(FieldSpec.of("df", "df", FieldType.LONG).defaultValue("42"));
    }

    public static TransformPlan plan() {
        return fields().toSink();
    }

    public static BatchSchema schema() {
        return TypedMapping.of(plan()).presenceColumn("s").integer("bi", 38).decimal("d", 20, 4).decimal("dr", 10, 2, RoundingMode.HALF_EVEN)
                .text("dt").offsets(OffsetPolicy.INSTANT_WITH_OFFSET).build();
    }

    static final Map<String, P10Run.Row> ROWS = new java.util.LinkedHashMap<>();

    static {
        ROWS.put("PHASE1", (in, out) -> P10Run.phase1(in, plan()));
        ROWS.put("PHASE2", (in, out) -> P10Run.phase2(in, plan(), schema()));
        ROWS.put("A1", new P10Run.Row() {
            public Map<String, Object> run(java.nio.file.Path in, java.nio.file.Path out) throws Exception {
                return ArrowRows.xmlith(in, out);
            }

            public String digest(java.nio.file.Path out) throws Exception {
                return ArrowRows.digest(out);
            }
        });
        ROWS.put("Q1", ParquetRows.row(true, io.github.xmlith.parquet.ParquetOptions.Codec.UNCOMPRESSED));
        ROWS.put("Q1B", ParquetRows.row(false, io.github.xmlith.parquet.ParquetOptions.Codec.UNCOMPRESSED));
        ROWS.put("Q2", ParquetRows.row(true, io.github.xmlith.parquet.ParquetOptions.Codec.GZIP));
        ROWS.put("Q2B", ParquetRows.row(false, io.github.xmlith.parquet.ParquetOptions.Codec.GZIP));
        ROWS.put("J1", JdbcRows.row(true));
        ROWS.put("J1B", JdbcRows.row(false));
        // P10S-v1 (supplementary, registered before measurement): equal-guarantee comparisons
        ROWS.put("J2", JdbcRows.row(JdbcRows::xmlithStaged));
        ROWS.put("J2B", JdbcRows.row((in, out) -> JdbcRows.baseline(in, out, JdbcRows.TXN, false, false)));
        ROWS.put("J3B", JdbcRows.row((in, out) -> JdbcRows.baseline(in, out, JdbcRows.TXN, true, true),
                out -> JdbcRows.checkpointEvidence(out, "durableCheckpoint")));
        ROWS.put("J1-10K", JdbcRows.row((in, out) -> JdbcRows.xmlith(in, out, 10_000)));
        ROWS.put("J1B-10K", JdbcRows.row((in, out) -> JdbcRows.baseline(in, out, 10_000, true, false)));
        // P10S-v2 (registered before measurement): database-marker recovery vs the matched direct reference
        ROWS.put("J4", JdbcRows.row(JdbcRows::xmlithMarkers));
        ROWS.put("J4B", JdbcRows.row(JdbcRows::baselineMarkers, JdbcRows::markerEvidence));
        ROWS.put("R1", JdbcRows.row((in, out) -> JdbcRows.recovery(in, out, false)));
        ROWS.put("R4", JdbcRows.row((in, out) -> JdbcRows.recovery(in, out, true)));
        ROWS.put("A1B", new P10Run.Row() {
            public Map<String, Object> run(java.nio.file.Path in, java.nio.file.Path out) throws Exception {
                return ArrowRows.baseline(in, out);
            }

            public String digest(java.nio.file.Path out) throws Exception {
                return ArrowRows.digest(out);
            }
        });
    }

    static P10Run.Row get(String name) {
        P10Run.Row r = ROWS.get(name);
        if (r == null) {
            throw new IllegalArgumentException("unknown P10 row " + name + "; known: " + ROWS.keySet());
        }
        return r;
    }
}
