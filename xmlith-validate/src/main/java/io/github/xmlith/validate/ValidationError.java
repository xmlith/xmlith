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
package io.github.xmlith.validate;

import io.github.xmlith.XmlLocation;

/**
 * One validation error. {@code constraint} is schema-derived text only; {@code diagnostic} is redacted:
 * it never contains instance values.
 *
 * @param recordOrdinal 1-based record number for record selections, -1 otherwise
 * @param path          element path of the error ({@code /prefix:name/...}, attribute as {@code /@name}); empty when unknown
 */
public record ValidationError(ValidationCode code, long recordOrdinal, String path, XmlLocation location, String constraint,
                              String diagnostic) {
    @Override
    public String toString() {
        return code + (recordOrdinal > 0 ? " record " + recordOrdinal : "") + " " + path + " " + location + " [" + constraint + "] "
                + diagnostic;
    }
}
