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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import io.github.xmlith.project.FieldType;

/** The ordered output columns of a record or a nested group (builder). */
public class Fields {
    /** One declared column, in declaration order. */
    public sealed interface Decl permits FieldDecl, GroupDecl, DeriveDecl, ConstDecl {
        String name();
    }

    public record FieldDecl(FieldSpec spec) implements Decl {
        public String name() {
            return spec.name();
        }
    }

    public record GroupDecl(String name, String path, int min, int max, Fields body) implements Decl {
    }

    public record DeriveDecl(String name, String expression, FieldType type) implements Decl {
    }

    public record ConstDecl(String name, String value) implements Decl {
    }

    final List<Decl> decls = new ArrayList<>();

    Fields() {
    }

    /** The declared columns in order (read by the plan compiler). */
    public List<Decl> declarations() {
        return java.util.Collections.unmodifiableList(decls);
    }

    /** Adds a field (see {@link FieldSpec}). */
    public Fields field(FieldSpec spec) {
        decls.add(new FieldDecl(Objects.requireNonNull(spec)));
        return this;
    }

    /** Adds an optional single-valued field. */
    public Fields field(String name, String path, FieldType type) {
        return field(FieldSpec.of(name, path, type));
    }

    /** Adds a required single-valued field. */
    public Fields required(String name, String path, FieldType type) {
        return field(FieldSpec.of(name, path, type).required());
    }

    /**
     * A nested group: each element at {@code path} (relative child steps) is one item with its own columns; output as
     * a JSON object ({@code max == 1}) or array, nested XML elements, or (CSV) only with {@code explode}.
     */
    public Fields group(String name, String path, int min, int max, Consumer<Fields> body) {
        Fields f = new Fields();
        body.accept(f);
        if (min < 0 || max < 1 || min > max) {
            throw new IllegalArgumentException("invalid group cardinality " + min + ".." + max);
        }
        decls.add(new GroupDecl(Objects.requireNonNull(name), Objects.requireNonNull(path), min, max, f));
        return this;
    }

    /** A derived value: a PathExpr v2 expression in this record's / group item's context (exact decimals). */
    public Fields derive(String name, String expression, FieldType type) {
        if (type != FieldType.DECIMAL && type != FieldType.STRING && type != FieldType.BOOLEAN) {
            throw new IllegalArgumentException("derived values are DECIMAL, STRING or BOOLEAN");
        }
        decls.add(new DeriveDecl(Objects.requireNonNull(name), Objects.requireNonNull(expression), type));
        return this;
    }

    /** A constant string column. */
    public Fields constant(String name, String value) {
        decls.add(new ConstDecl(Objects.requireNonNull(name), Objects.requireNonNull(value)));
        return this;
    }
}
