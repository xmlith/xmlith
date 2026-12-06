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
package io.github.xmlith.arrow;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.arrow.vector.types.DateUnit;
import org.apache.arrow.vector.types.FloatingPointPrecision;
import org.apache.arrow.vector.types.TimeUnit;
import org.apache.arrow.vector.types.pojo.ArrowType;
import org.apache.arrow.vector.types.pojo.Field;
import org.apache.arrow.vector.types.pojo.FieldType;
import org.apache.arrow.vector.types.pojo.Schema;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ColumnKind;
import io.github.xmlith.pipeline.typed.TimestampUnit;

/**
 * The fixed mapping of a typed {@link BatchSchema} to an Arrow {@link Schema}:
 * <table>
 * <caption>Column kinds</caption>
 * <tr><th>kind</th><th>Arrow type</th></tr>
 * <tr><td>INT32</td><td>Int(32, signed)</td></tr>
 * <tr><td>INT64</td><td>Int(64, signed)</td></tr>
 * <tr><td>FLOAT64</td><td>FloatingPoint(DOUBLE)</td></tr>
 * <tr><td>BOOLEAN</td><td>Bool</td></tr>
 * <tr><td>DECIMAL p <= 38</td><td>Decimal(p, s, 128)</td></tr>
 * <tr><td>DECIMAL p <= 76</td><td>Decimal(p, s, 256)</td></tr>
 * <tr><td>STRING</td><td>Utf8</td></tr>
 * <tr><td>DATE</td><td>Date(DAY)</td></tr>
 * <tr><td>TIMESTAMP_LOCAL</td><td>Timestamp(unit, no time zone)</td></tr>
 * <tr><td>TIMESTAMP_INSTANT</td><td>Timestamp(unit, "UTC")</td></tr>
 * <tr><td>PRESENCE</td><td>Int(8, signed), never null</td></tr>
 * <tr><td>OFFSET_SECONDS</td><td>Int(32, signed)</td></tr>
 * </table>
 * Field nullability is {@link BatchColumn#nullable()}. Field metadata records the role ({@value #ROLE}:
 * {@code value}, {@code presence}, {@code offset}), the source field type ({@value #SOURCE_TYPE}) and the typed kind
 * ({@value #KIND}); schema metadata records the mapping identity ({@value #MAPPING}) and the format
 * ({@value #FORMAT}).
 */
public final class ArrowSchemas {
    /** Field metadata key: {@code value}, {@code presence} or {@code offset}. */
    public static final String ROLE = "xmlith.role";
    /** Field metadata key: the source {@code FieldType} name. */
    public static final String SOURCE_TYPE = "xmlith.sourceType";
    /** Field metadata key: the typed {@link ColumnKind} name. */
    public static final String KIND = "xmlith.kind";
    /** Schema metadata key: {@link BatchSchema#identity()}. */
    public static final String MAPPING = "xmlith.mapping";
    /** Schema metadata key: the format and its version. */
    public static final String FORMAT = "xmlith.format";
    /** Value of {@link #FORMAT}. */
    public static final String FORMAT_VALUE = "xmlith-typed-arrow/1";

    private ArrowSchemas() {
    }

    /** The Arrow schema of {@code schema} (deterministic: equal mappings give equal schemas). */
    public static Schema toArrow(BatchSchema schema) {
        List<Field> fields = new ArrayList<>(schema.size());
        for (BatchColumn c : schema.columns()) {
            String role = switch (c.kind()) {
                case PRESENCE -> "presence";
                case OFFSET_SECONDS -> "offset";
                default -> "value";
            };
            Map<String, String> meta = new TreeMap<>(Map.of(ROLE, role, SOURCE_TYPE, c.sourceType().name(), KIND, c.kind().name()));
            fields.add(new Field(c.name(), new FieldType(c.nullable(), type(c), null, meta), null));
        }
        // sorted maps: deterministic metadata order, hence deterministic file bytes
        return new Schema(fields, new TreeMap<>(Map.of(MAPPING, schema.identity(), FORMAT, FORMAT_VALUE)));
    }

    /** The Arrow type of one column. */
    public static ArrowType type(BatchColumn c) {
        return switch (c.kind()) {
            case INT32, OFFSET_SECONDS -> new ArrowType.Int(32, true);
            case INT64 -> new ArrowType.Int(64, true);
            case PRESENCE -> new ArrowType.Int(8, true);
            case FLOAT64 -> new ArrowType.FloatingPoint(FloatingPointPrecision.DOUBLE);
            case BOOLEAN -> ArrowType.Bool.INSTANCE;
            case DECIMAL -> new ArrowType.Decimal(c.precision(), c.scale(), c.decimalWidth() * 8);
            case STRING -> ArrowType.Utf8.INSTANCE;
            case DATE -> new ArrowType.Date(DateUnit.DAY);
            case TIMESTAMP_LOCAL -> new ArrowType.Timestamp(unit(c.unit()), null);
            case TIMESTAMP_INSTANT -> new ArrowType.Timestamp(unit(c.unit()), "UTC");
        };
    }

    static TimeUnit unit(TimestampUnit u) {
        return switch (u) {
            case MILLIS -> TimeUnit.MILLISECOND;
            case MICROS -> TimeUnit.MICROSECOND;
            case NANOS -> TimeUnit.NANOSECOND;
        };
    }
}
