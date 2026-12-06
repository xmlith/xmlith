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

/**
 * CSV output (RFC 4180, UTF-8). Null is an empty unquoted field; the empty string is {@code ""}.
 *
 * @param delimiter field delimiter (not the quote, CR or LF)
 * @param lineSeparator record separator
 * @param header write a header row with the output field names
 * @param neutralizeFormulas prefix {@code '} to values starting with = + - @ TAB CR (changes values; off by default)
 */
public record CsvOptions(char delimiter, String lineSeparator, boolean header, boolean neutralizeFormulas) {
    public CsvOptions {
        if (delimiter == '"' || delimiter == '\r' || delimiter == '\n') {
            throw new IllegalArgumentException("invalid CSV delimiter");
        }
        if (!lineSeparator.equals("\r\n") && !lineSeparator.equals("\n")) {
            throw new IllegalArgumentException("line separator must be CRLF or LF");
        }
    }

    public static CsvOptions rfc4180() {
        return new CsvOptions(',', "\r\n", true, false);
    }

    public CsvOptions withDelimiter(char d) {
        return new CsvOptions(d, lineSeparator, header, neutralizeFormulas);
    }

    public CsvOptions withLineSeparator(String s) {
        return new CsvOptions(delimiter, s, header, neutralizeFormulas);
    }

    public CsvOptions withoutHeader() {
        return new CsvOptions(delimiter, lineSeparator, false, neutralizeFormulas);
    }

    public CsvOptions withFormulaNeutralization() {
        return new CsvOptions(delimiter, lineSeparator, header, true);
    }
}
