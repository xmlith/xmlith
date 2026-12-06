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

import java.util.Objects;
import io.github.xmlith.project.FieldType;

/**
 * One output field of a record transform: output name, relative value path (PathExpr v2 value path:
 * child steps, {@code @a}, {@code text()}, {@code .}), type and contract. Immutable; methods return modified copies.
 */
public record FieldSpec(String name, String path, FieldType type, int min, int max, boolean nil, MissingPolicy missing,
        String defaultValue, boolean concat, String join, boolean firstOnly) {

    public FieldSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(missing, "missing");
        if (min < 0 || max < 1 || min > max) {
            throw new IllegalArgumentException("invalid cardinality " + min + ".." + max);
        }
    }

    /** An optional single-valued field. */
    public static FieldSpec of(String name, String path, FieldType type) {
        return new FieldSpec(name, path, type, 0, 1, false, MissingPolicy.NULL, null, false, null, false);
    }

    public FieldSpec required() {
        return new FieldSpec(name, path, type, 1, 1, nil, missing, defaultValue, concat, join, firstOnly);
    }

    /** Repeated: 0..max occurrences, output as a JSON array (CSV needs {@link #join} or {@link #first}). */
    public FieldSpec many(int maxOccurs) {
        return new FieldSpec(name, path, type, 0, maxOccurs, nil, missing, defaultValue, concat, join, firstOnly);
    }

    public FieldSpec nillable() {
        return new FieldSpec(name, path, type, min, max, true, missing, defaultValue, concat, join, firstOnly);
    }

    public FieldSpec missing(MissingPolicy p) {
        return new FieldSpec(name, path, type, min, max, nil, p, defaultValue, concat, join, firstOnly);
    }

    /** Value used when the optional field is absent (converted like a document value). */
    public FieldSpec defaultValue(String v) {
        return new FieldSpec(name, path, type, min, max, nil, missing, Objects.requireNonNull(v), concat, join, firstOnly);
    }

    /** Explicit mixed-content conversion: the subtree's text in document order, unnormalized. */
    public FieldSpec concatText() {
        return new FieldSpec(name, path, type, min, max, nil, missing, defaultValue, true, join, firstOnly);
    }

    /** CSV rule for repeated values: join with {@code separator}; a value containing it is a TRANSFORM_VALUE error. */
    public FieldSpec join(String separator) {
        return new FieldSpec(name, path, type, min, max, nil, missing, defaultValue, concat, Objects.requireNonNull(separator),
                firstOnly);
    }

    /** Lossy CSV rule for repeated values: the first value only (requires {@code lossy()} on the transform). */
    public FieldSpec first() {
        return new FieldSpec(name, path, type, min, max, nil, missing, defaultValue, concat, join, true);
    }
}
