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

import java.nio.file.Path;
import java.util.Objects;

/**
 * Where an index snapshot comes. The index always takes an engine-owned immutable snapshot: a copy
 * of a caller array, or one bounded read of a file checked for change during the read. There is no zero-copy or
 * adopt variant, and {@code Reader} input is not indexable.
 */
public sealed interface IndexSource {
    /** Copies {@code data[offset, offset+length)} into engine-owned storage at build time. */
    static IndexSource copyOf(byte[] data, int offset, int length) {
        Objects.checkFromIndexSize(offset, length, Objects.requireNonNull(data, "data").length);
        return new Copy(data, offset, length);
    }

    static IndexSource copyOf(byte[] data) {
        return copyOf(data, 0, data.length);
    }

    /** Reads the file once into engine-owned storage; fails with INDEX_SOURCE_CHANGED if it changes during the read. */
    static IndexSource file(Path path) {
        return new File(Objects.requireNonNull(path, "path"));
    }

    record Copy(byte[] data, int offset, int length) implements IndexSource {
    }

    record File(Path path) implements IndexSource {
    }
}
