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
package io.github.xmlith.query;

import java.nio.charset.StandardCharsets;

/**
 * One query result: the normalized value of an attribute, a text node, or an element. Borrowed: valid only
 * during {@link QuerySink#accept}; copy what must be kept ({@link #asString()}, {@link #copyUtf8()}).
 */
public interface QueryValue {
    /** Result kinds. */
    enum Kind { ELEMENT, ATTRIBUTE, TEXT }

    Kind kind();

    /** True for an element with {@code xsi:nil="true"}; the value is then empty. */
    boolean isNil();

    /** True for an element with element children (no simple value; the value is then empty). */
    boolean isComplex();

    /** UTF-8 bytes of the normalized value: array, offset, length. */
    byte[] utf8Array();

    int utf8Offset();

    int utf8Length();

    /** Result ordinal in document order, 0-based. */
    long ordinal();

    /** Index node id (element/text) or -1 for streaming results and attributes. */
    int node();

    /** Identity stamp of the index that produced this result, or 0 for streaming results. */
    long origin();

    default String asString() {
        return new String(utf8Array(), utf8Offset(), utf8Length(), StandardCharsets.UTF_8);
    }

    default byte[] copyUtf8() {
        return java.util.Arrays.copyOfRange(utf8Array(), utf8Offset(), utf8Offset() + utf8Length());
    }
}
