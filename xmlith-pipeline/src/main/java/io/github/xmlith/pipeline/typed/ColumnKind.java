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

/** Physical kind of a typed batch column. */
public enum ColumnKind {
    /** {@code int} values (FieldType.INT). */
    INT32,
    /** {@code long} values (FieldType.LONG). */
    INT64,
    /** IEEE-754 double (FieldType.DOUBLE); NaN, ±infinity and -0.0 preserved unless the column rejects non-finite values. */
    FLOAT64,
    BOOLEAN,
    /** Exact decimal with fixed precision and scale: big-endian two's-complement unscaled value, 16 bytes (p <= 38) or 32 (p <= 76). */
    DECIMAL,
    /** UTF-8 text (STRING, or the lossless textual mapping of DECIMAL / BIG_INTEGER). */
    STRING,
    /** Days since 1970-01-01 (FieldType.DATE). */
    DATE,
    /** Timezone-free local timestamp in the column's unit (FieldType.DATE_TIME). */
    TIMESTAMP_LOCAL,
    /** UTC instant in the column's unit (FieldType.OFFSET_DATE_TIME). */
    TIMESTAMP_INSTANT,
    /** Companion presence column: {@link Presence#code()} as a non-null 8-bit value. */
    PRESENCE,
    /** Companion offset column: original UTC offset in seconds (null where the value column is null). */
    OFFSET_SECONDS
}
