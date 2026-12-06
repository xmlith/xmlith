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

import dev.hardwood.metadata.LogicalType;
import dev.hardwood.metadata.PhysicalType;
import dev.hardwood.metadata.RepetitionType;
import dev.hardwood.schema.ColumnSchema;
import dev.hardwood.schema.FileSchema;
import dev.hardwood.writer.ColumnEncoding;
import dev.hardwood.writer.Compression;
import dev.hardwood.writer.DataPageVersion;
import dev.hardwood.writer.ParquetFileWriter;
import dev.hardwood.writer.PrecisionLossPolicy;
import dev.hardwood.writer.WriterConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ColumnKind;
import io.github.xmlith.pipeline.typed.TimestampUnit;

/**
 * The typed-batch -> Parquet mapping, Hardwood-facing and package-private:
 *
 * <pre>
 * INT32            -> INT32                               OFFSET_SECONDS  -> INT32
 * INT64            -> INT64                               PRESENCE        -> INT32 INT(8, signed), REQUIRED
 * FLOAT64          -> DOUBLE (raw bits kept)              BOOLEAN         -> BOOLEAN
 * DECIMAL p <= 18   -> INT64 DECIMAL(p, s)                 DECIMAL p > 18  -> FIXED_LEN_BYTE_ARRAY(16|32) DECIMAL(p, s)
 * STRING           -> BYTE_ARRAY STRING                   DATE            -> INT32 DATE
 * TIMESTAMP_LOCAL  -> INT64 TIMESTAMP(unit, isAdjustedToUTC=false)
 * TIMESTAMP_INSTANT-> INT64 TIMESTAMP(unit, isAdjustedToUTC=true)
 * </pre>
 *
 * Non-nullable columns are REQUIRED, nullable ones OPTIONAL. The footer's key-value metadata records the mapping
 * (roles, source types, every decision) and the schema identity.
 */
final class ParquetMapping {
    /** Version of this mapping profile (part of the layout identity and of the footer metadata). */
    static final int PROFILE_VERSION = 1;
    static final String KEY_PROFILE = "xmlith.typed.profile";
    static final String KEY_SCHEMA = "xmlith.typed.schema";
    static final String KEY_COLUMNS = "xmlith.typed.columns";
    static final String KEY_LAYOUT = "xmlith.parquet.layout";

    private ParquetMapping() {
    }

    static String writerBuild() {
        return ParquetFileWriter.DEFAULT_CREATED_BY;
    }

    /** DECIMAL columns of precision <= 18 are written as INT64 (no per-cell arrays). */
    static boolean int64Decimal(BatchColumn c) {
        return c.kind() == ColumnKind.DECIMAL && c.precision() <= 18;
    }

    static FileSchema fileSchema(BatchSchema schema) {
        FileSchema.Builder b = FileSchema.builder("schema");
        for (BatchColumn c : schema.columns()) {
            RepetitionType rep = c.nullable() ? RepetitionType.OPTIONAL : RepetitionType.REQUIRED;
            switch (c.kind()) {
                case INT32, OFFSET_SECONDS -> b.primitive(c.name(), PhysicalType.INT32, rep);
                case INT64 -> b.primitive(c.name(), PhysicalType.INT64, rep);
                case FLOAT64 -> b.primitive(c.name(), PhysicalType.DOUBLE, rep);
                case BOOLEAN -> b.primitive(c.name(), PhysicalType.BOOLEAN, rep);
                case PRESENCE -> b.primitive(c.name(), PhysicalType.INT32, rep, p -> p.logicalType(LogicalType.intType(8, true)));
                case DATE -> b.primitive(c.name(), PhysicalType.INT32, rep, p -> p.logicalType(LogicalType.date()));
                case STRING -> b.primitive(c.name(), PhysicalType.BYTE_ARRAY, rep, p -> p.logicalType(LogicalType.string()));
                case TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> b.primitive(c.name(), PhysicalType.INT64, rep, p -> p.logicalType(LogicalType
                        .timestamp(c.kind() == ColumnKind.TIMESTAMP_INSTANT, unit(c.unit()))));
                case DECIMAL -> {
                    LogicalType d = LogicalType.decimal(c.precision(), c.scale());
                    if (int64Decimal(c)) {
                        b.primitive(c.name(), PhysicalType.INT64, rep, p -> p.logicalType(d));
                    } else {
                        b.primitive(c.name(), PhysicalType.FIXED_LEN_BYTE_ARRAY, rep, p -> p.logicalType(d).typeLength(c.decimalWidth()));
                    }
                }
            }
        }
        return b.build();
    }

    private static LogicalType.TimeUnit unit(TimestampUnit u) {
        return switch (u) {
            case MILLIS -> LogicalType.TimeUnit.MILLIS;
            case MICROS -> LogicalType.TimeUnit.MICROS;
            case NANOS -> LogicalType.TimeUnit.NANOS;
        };
    }

    static WriterConfig config(ParquetOptions o) {
        return WriterConfig.builder().compression(compression(o.codec())).pageTargetBytes(o.pageTargetBytes()).pageTargetRows(o.pageTargetRows())
                .rowGroupBufferTargetBytes(o.rowGroupBufferTargetBytes()).rowGroupTargetRows(o.rowGroupTargetRows())
                .precisionLossPolicy(PrecisionLossPolicy.REJECT).dataPageVersion(DataPageVersion.V1).encoding(ColumnEncoding.AUTO).build();
    }

    static Compression compression(ParquetOptions.Codec c) {
        return switch (c) {
            case UNCOMPRESSED -> Compression.uncompressed();
            case GZIP -> Compression.gzip();
        };
    }

    /** Footer key-value metadata: profile, schema identity, per-column mapping decisions, writer layout. */
    static Map<String, String> metadata(BatchSchema schema, ParquetOptions o) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(KEY_PROFILE, Integer.toString(PROFILE_VERSION));
        m.put(KEY_SCHEMA, schema.identity());
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < schema.size(); i++) {
            BatchColumn c = schema.column(i);
            String role = c.kind() == ColumnKind.PRESENCE ? "presence" : c.kind() == ColumnKind.OFFSET_SECONDS ? "offset" : "value";
            b.append(i == 0 ? "" : ",").append("{\"name\":").append(json(c.name())).append(",\"role\":\"").append(role).append("\",\"kind\":\"")
                    .append(c.kind()).append("\",\"source\":").append(c.source()).append(",\"sourceType\":\"").append(c.sourceType())
                    .append("\",\"nullable\":").append(c.nullable()).append(",\"precision\":").append(c.precision()).append(",\"scale\":")
                    .append(c.scale()).append(",\"rounding\":").append(c.rounding() == null ? "null" : "\"" + c.rounding() + "\"")
                    .append(",\"unit\":").append(c.unit() == null ? "null" : "\"" + c.unit() + "\"").append(",\"truncate\":").append(c.truncate())
                    .append(",\"rejectNonFinite\":").append(c.rejectNonFinite()).append(",\"lossyNull\":").append(c.lossyNull()).append('}');
        }
        m.put(KEY_COLUMNS, b.append(']').toString());
        m.put(KEY_LAYOUT, o.identity());
        return m;
    }

    /** Physical description of every leaf column ({@code name|TYPE|REPETITION|length|logical}), Hardwood-independent text. */
    static List<String> describe(FileSchema s) {
        List<String> out = new ArrayList<>(s.getColumnCount());
        for (ColumnSchema c : s.getColumns()) {
            out.add(c.name() + "|" + c.type() + "|" + c.repetitionType() + "|" + (c.typeLength() == null ? "-" : c.typeLength()) + "|"
                    + (c.logicalType() == null ? "-" : c.logicalType().toString()));
        }
        return out;
    }

    static String json(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (ch < 0x20) {
                        b.append(String.format("\\u%04x", (int) ch));
                    } else {
                        b.append(ch);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
