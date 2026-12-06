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

/**
 * Source presence state of one typed cell. Stored as two bitmaps per column (value present, explicit nil);
 * never as an object per cell. {@link #code()} is the value of a companion presence column.
 */
public enum Presence {
    /** No corresponding source element or attribute (and no declared default). */
    MISSING(0),
    /** Explicit {@code xsi:nil="true"} under a nillable mapping. */
    NIL(1),
    /** A present zero-length value (strings only: the valid empty string). */
    PRESENT_EMPTY(2),
    /** An actual typed value (also a value supplied by a declared default). */
    PRESENT_VALUE(3);

    private final int code;

    Presence(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static Presence ofCode(int c) {
        return switch (c) {
            case 0 -> MISSING;
            case 1 -> NIL;
            case 2 -> PRESENT_EMPTY;
            case 3 -> PRESENT_VALUE;
            default -> throw new IllegalArgumentException("presence code " + c);
        };
    }
}
