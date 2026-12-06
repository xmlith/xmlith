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
import io.github.xmlith.project.FieldType;

/**
 * One column of a {@link BatchSchema} (immutable).
 *
 * @param name destination column name (well-formed Unicode)
 * @param source index of the record-transform output column it is derived from
 * @param sourceType the source field type
 * @param kind physical kind
 * @param nullable whether a null can occur (MISSING or NIL); companion presence columns are never nullable
 * @param precision decimal precision (DECIMAL), else 0
 * @param scale decimal scale (DECIMAL), else 0
 * @param rounding rounding of inexact rescaling (DECIMAL), null = reject inexact values
 * @param unit timestamp unit (TIMESTAMP_*), else null
 * @param truncate whether sub-unit fractions may be dropped (floor); false = reject
 * @param rejectNonFinite FLOAT64: NaN and ±infinity are conversion errors
 * @param lossyNull MISSING and NIL both map to null although both can occur (explicitly selected collapse)
 */
public record BatchColumn(String name, int source, FieldType sourceType, ColumnKind kind, boolean nullable, int precision, int scale,
        RoundingMode rounding, TimestampUnit unit, boolean truncate, boolean rejectNonFinite, boolean lossyNull) {

    /** Bytes per value of a DECIMAL column. */
    public int decimalWidth() {
        return precision <= 38 ? 16 : 32;
    }

    /** Whether this is a companion column (presence or offset) rather than a value column. */
    public boolean companion() {
        return kind == ColumnKind.PRESENCE || kind == ColumnKind.OFFSET_SECONDS;
    }
}
