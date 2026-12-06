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
package io.github.xmlith.pipeline;

import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Objects;
import io.github.xmlith.transform.RecordSink;

/** Where transform output goes. */
public sealed interface OutputTarget {
    /** A file: STAGED publishes it by an atomic move of a staging file in the same directory. */
    static File path(Path file) {
        return new File(Objects.requireNonNull(file, "file"), false);
    }

    /** A caller stream: not transactional; STAGED writes nothing to it before the commit decision. */
    static Stream stream(OutputStream out) {
        return new Stream(Objects.requireNonNull(out, "out"));
    }

    /** A caller record sink (record transforms); STAGED requires a {@code TransactionalSink}. */
    static Sink sink(RecordSink sink) {
        return new Sink(Objects.requireNonNull(sink, "sink"));
    }

    record File(Path file, boolean replace) implements OutputTarget {
        /** Allows replacing an existing file (by the atomic move only). */
        public File replaceExisting() {
            return new File(file, true);
        }
    }

    record Stream(OutputStream out) implements OutputTarget {
    }

    record Sink(RecordSink sink) implements OutputTarget {
    }
}
