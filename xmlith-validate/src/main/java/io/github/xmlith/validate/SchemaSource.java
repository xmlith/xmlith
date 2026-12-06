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

import java.nio.file.Path;
import java.util.Objects;

/**
 * An approved main schema document. The caller chooses it explicitly; documents it references are
 * resolved only through {@link SchemaResolver}. Bytes are copied at compile time; a path is read with the
 * {@link SchemaLimits} byte bound.
 */
public sealed interface SchemaSource {
    /** Diagnostic name (never an absolute local path). */
    String name();

    static SchemaSource bytes(byte[] xsd, String name) {
        return new Bytes(xsd.clone(), Objects.requireNonNull(name, "name"));
    }

    static SchemaSource path(Path xsd) {
        return new PathSource(Objects.requireNonNull(xsd, "xsd"));
    }

    record Bytes(byte[] data, String name) implements SchemaSource {
        public Bytes {
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(name, "name");
        }
    }

    record PathSource(Path path) implements SchemaSource {
        @Override
        public String name() {
            Path f = path.getFileName();
            return f == null ? "schema" : f.toString();
        }
    }
}
