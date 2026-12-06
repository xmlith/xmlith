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
package io.github.xmlith;

/**
 * A position in the source document.
 *
 * @param byteOffset zero-based offset in the raw source bytes (including any BOM), or -1 when
 *                   unavailable
 * @param line       one-based line number after line-end normalization, or -1 when unavailable
 * @param column     one-based column counted in Unicode code points, or -1 when unavailable
 */
public record XmlLocation(long byteOffset, long line, long column) {
    public static final XmlLocation UNKNOWN = new XmlLocation(-1, -1, -1);

    @Override
    public String toString() {
        return "[offset " + byteOffset + ", line " + line + ", column " + column + "]";
    }
}
