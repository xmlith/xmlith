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
package io.github.xmlith.jaxp;

import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Destination of a transformation's principal result. Providers never receive a file name or URI: the bridge hands
 * them a bounded stream and publishes it here only after success.
 * <ul>
 *   <li>{@link #stream}: output is staged in memory (bounded by {@link ProviderPolicy#maxOutputBytes()}) and copied
 *       to the caller's stream after success; the stream is flushed, never closed.</li>
 *   <li>{@link #file}: output is staged in an owner-only temporary file beside the target, forced to disk and
 *       published by an atomic rename (replace) or an atomic hard link (no-clobber); every failure deletes the staging
 *       file and leaves an existing target untouched. Directories, symbolic links and missing parents are rejected.</li>
 * </ul>
 */
public sealed interface OutputTarget {
    static OutputTarget stream(OutputStream out) {
        return new Stream(Objects.requireNonNull(out, "out"));
    }

    /** No-clobber file target: fails with {@link ProviderErrorCode#OUTPUT_EXISTS} if the file exists. */
    static OutputTarget file(Path path) {
        return new File(Objects.requireNonNull(path, "path"), false);
    }

    static OutputTarget file(Path path, boolean replaceExisting) {
        return new File(Objects.requireNonNull(path, "path"), replaceExisting);
    }

    record Stream(OutputStream out) implements OutputTarget {
    }

    record File(Path path, boolean replaceExisting) implements OutputTarget {
    }
}
