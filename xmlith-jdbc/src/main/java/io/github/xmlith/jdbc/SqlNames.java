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
package io.github.xmlith.jdbc;

import java.nio.charset.StandardCharsets;

/**
 * SQL identifier validation. Every table and column name reaches SQL only as a validated, quoted identifier
 * of the dialect; values never reach SQL text (they are bound parameters).
 *
 * <p>Accepted everywhere: non-empty, well-formed Unicode, no double quote and no backtick (rejected rather than escaped),
 * no control character (including NUL), no leading or trailing whitespace, at most {@value #MAX_CHARS} characters.
 * Each dialect adds its length limit - PostgreSQL 63 UTF-8 bytes (longer names are silently truncated, which could alias
 * two names), Oracle 128 bytes, MySQL/MariaDB 64 characters, SQL Server 128 characters - checked when the dialect is
 * known ({@code open}, {@code verify}, {@code markerTableDdl}). Quoted identifiers are case-sensitive where the database
 * folds unquoted names: a table created unquoted as {@code Orders} is {@code orders} in PostgreSQL and {@code ORDERS} in
 * Oracle and H2.
 */
final class SqlNames {
    /** Dialect-independent upper bound (characters). */
    static final int MAX_CHARS = 1024;

    private SqlNames() {
    }

    /** Dialect-independent validation; returns {@code name} unchanged. */
    static String check(String what, String name) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException(what + ": an SQL identifier must not be empty");
        }
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= name.length() || !Character.isLowSurrogate(name.charAt(i + 1))) {
                    throw new IllegalArgumentException(what + ": not well-formed Unicode (unpaired surrogate)");
                }
                i++;
                continue;
            }
            if (Character.isLowSurrogate(ch)) {
                throw new IllegalArgumentException(what + ": not well-formed Unicode (unpaired surrogate)");
            }
            if (ch == '"' || ch == '`') {
                throw new IllegalArgumentException(what + ": quote characters (\" and `) are not allowed in an SQL identifier");
            }
            if (Character.isISOControl(ch)) {
                throw new IllegalArgumentException(what + ": control characters (including NUL) are not allowed in an SQL identifier");
            }
        }
        if (Character.isWhitespace(name.codePointAt(0)) || Character.isWhitespace(name.codePointBefore(name.length()))) {
            throw new IllegalArgumentException(what + ": leading or trailing whitespace is not allowed in an SQL identifier");
        }
        if (name.length() > MAX_CHARS) {
            throw new IllegalArgumentException(what + ": an SQL identifier is limited to " + MAX_CHARS + " characters");
        }
        return name;
    }

    /** Validation plus a dialect's quote character and length limit. */
    static String check(String what, String name, char quote, int max, boolean bytes) {
        check(what, name);
        if (name.indexOf(quote) >= 0) {
            throw new IllegalArgumentException(what + ": the quote character " + quote + " is not allowed");
        }
        int len = bytes ? name.getBytes(StandardCharsets.UTF_8).length : name.codePointCount(0, name.length());
        if (len > max) {
            throw new IllegalArgumentException(what + ": an SQL identifier is limited to " + max + (bytes ? " UTF-8 bytes" : " characters")
                    + " by this database (it could be truncated or refused)");
        }
        return name;
    }
}
