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
package io.github.xmlith.project;

import java.util.Objects;

/**
 * A typed field declaration: relative path, type, cardinality, nil and mixed-content policy.
 * Defaults: optional (0..1), not nillable, mixed content rejected.
 */
public final class Field {
    /** What to do when a value element contains child elements. */
    public enum Mixed { REJECT, CONCAT_TEXT }

    final String name;
    final String path;
    final FieldType type;
    final int min;
    final int max;
    final boolean nillable;
    final Mixed mixed;

    private Field(String name, String path, FieldType type, int min, int max, boolean nillable, Mixed mixed) {
        this.name = name;
        this.path = path;
        this.type = type;
        this.min = min;
        this.max = max;
        this.nillable = nillable;
        this.mixed = mixed;
    }

    public static Field of(String name, String path, FieldType type) {
        return new Field(Objects.requireNonNull(name), Objects.requireNonNull(path), Objects.requireNonNull(type), 0, 1, false,
                Mixed.REJECT);
    }

    /** Exactly one occurrence required (also for records the filter rejects). */
    public Field required() {
        return new Field(name, path, type, 1, max, nillable, mixed);
    }

    /** 0..max occurrences (max >= 1); values are returned as a list. More occurrences are a cardinality error. */
    public Field repeated(int max) {
        if (max < 1) {
            throw new IllegalArgumentException("max must be at least 1");
        }
        return new Field(name, path, type, min, max, nillable, mixed);
    }

    /** At least {@code min} occurrences. */
    public Field atLeast(int min) {
        if (min < 0 || min > max) {
            throw new IllegalArgumentException("invalid minimum");
        }
        return new Field(name, path, type, min, max, nillable, mixed);
    }

    /** {@code xsi:nil="true"} is accepted (value is null; isNil true). Otherwise nil is an error. */
    public Field nillable() {
        return new Field(name, path, type, min, max, true, mixed);
    }

    public Field mixedContent(Mixed m) {
        return new Field(name, path, type, min, max, nillable, Objects.requireNonNull(m));
    }

    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return name + " = " + path + " : " + type + " [" + min + ".." + (max == Integer.MAX_VALUE ? "*" : max) + "]"
                + (nillable ? " nillable" : "") + (mixed == Mixed.CONCAT_TEXT ? " mixed=concat" : "");
    }
}
