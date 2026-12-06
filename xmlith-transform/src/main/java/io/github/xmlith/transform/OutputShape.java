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

import java.util.List;
import java.util.Objects;
import io.github.xmlith.project.FieldType;

/**
 * The ordered, typed output fields of a record transform with stable indexes: the single description
 * used by the JSON, CSV and XML writers now and by columnar sinks later. Immutable.
 */
public final class OutputShape {
    /**
     * One output column or nested group. {@code type} is null for groups. {@code defaulted}: a declared default supplies
     * the value when the field is missing (so it is never missing). {@code derived}: a computed value, null when its
     * inputs are absent (never {@code xsi:nil}).
     */
    public record Column(String name, FieldType type, boolean group, int min, int max, boolean nillable, MissingPolicy missing,
            OutputShape nested, boolean defaulted, boolean derived) {
    }

    private final List<Column> columns;

    public OutputShape(List<Column> columns) {
        this.columns = List.copyOf(Objects.requireNonNull(columns));
    }

    public List<Column> columns() {
        return columns;
    }

    public int size() {
        return columns.size();
    }

    public Column column(int i) {
        return columns.get(i);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < columns.size(); i++) {
            Column c = columns.get(i);
            b.append(i > 0 ? ", " : "").append(c.name()).append(": ");
            if (c.group()) {
                b.append(c.max() > 1 ? "[" + c.nested() + "]" : c.nested());
            } else {
                b.append(c.type()).append(c.max() > 1 ? "[]" : "").append(c.min() == 0 ? "?" : "");
            }
        }
        return b.append('}').toString();
    }
}
