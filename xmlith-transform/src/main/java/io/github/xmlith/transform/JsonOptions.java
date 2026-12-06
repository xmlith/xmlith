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
 * JSON output (RFC 8259, UTF-8).
 *
 * @param array one JSON array closed on success (otherwise NDJSON: one object per line)
 * @param escapeLineSeparators escape U+2028 and U+2029 (default true)
 * @param nonFiniteAsString write NaN/±Infinity doubles as strings instead of failing
 */
public record JsonOptions(boolean array, boolean escapeLineSeparators, boolean nonFiniteAsString) {
    public static JsonOptions ndjson() {
        return new JsonOptions(false, true, false);
    }

    public static JsonOptions jsonArray() {
        return new JsonOptions(true, true, false);
    }

    public JsonOptions withNonFiniteAsString() {
        return new JsonOptions(array, escapeLineSeparators, true);
    }
}
