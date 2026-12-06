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

import java.math.BigDecimal;

/**
 * Typed, columnar-friendly access to one output record, valid only during {@link RecordSink#accept}.
 * Column {@code f}, occurrence {@code i} (0 for single-valued columns). The lexical form ({@link #utf8Array} etc.) is
 * the canonical output text: STRING as normalized, DECIMAL as {@code BigDecimal.toPlainString()}, integers as plain
 * digits, BOOLEAN {@code true}/{@code false}, temporal values ISO-8601.
 */
public interface RecordView {
    OutputShape shape();

    /** Occurrences of column {@code f} (0 = absent; groups: items). */
    int count(int f);

    /** Single-valued column {@code f} is null (absent with MissingPolicy NULL, or nil). */
    boolean isNull(int f);

    /** Occurrence {@code i} of a repeated column {@code f} is nil. */
    boolean isNullAt(int f, int i);

    /** Column {@code f} is absent and its MissingPolicy is OMIT. */
    boolean isOmitted(int f);

    long getLong(int f, int i);

    boolean getBoolean(int f, int i);

    double getDouble(int f, int i);

    BigDecimal getDecimal(int f, int i);

    String getString(int f, int i);

    byte[] utf8Array(int f, int i);

    int utf8Offset(int f, int i);

    int utf8Length(int f, int i);

    /** BIG_INTEGER (or any integer) value of column {@code f}, occurrence {@code i}. */
    default java.math.BigInteger getBigInteger(int f, int i) {
        return new java.math.BigInteger(getString(f, i));
    }

    /** DATE value. */
    default java.time.LocalDate getDate(int f, int i) {
        return java.time.LocalDate.parse(getString(f, i));
    }

    /** DATE_TIME value: a timezone-free local date-time. */
    default java.time.LocalDateTime getDateTime(int f, int i) {
        return java.time.LocalDateTime.parse(getString(f, i));
    }

    /** OFFSET_DATE_TIME value with its original offset. */
    default java.time.OffsetDateTime getOffsetDateTime(int f, int i) {
        return java.time.OffsetDateTime.parse(getString(f, i));
    }

    /** Item {@code i} of group column {@code f}: a view valid until the next call on this view. */
    RecordView item(int f, int i);

    /** Input record ordinal (0-based, document order). */
    long ordinal();

    /** Byte offset of the record's start tag in the input stream (internal UTF-8 offset). */
    long sourceOffset();
}
