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

import java.util.List;
import java.util.Objects;
import io.github.xmlith.pipeline.internal.CanonicalId;
import io.github.xmlith.transform.OutputShape;

/**
 * Immutable typed batch schema: the value columns of a record transform's flat output shape in order, each
 * optionally followed by its companion columns ({@code <name>__offset}, {@code <name>__presence}). Built by
 * {@link TypedMapping#build()}. {@link #identity()} is the canonical identity bound into checkpoints: every mapping
 * decision (types, nullability, precision, scale, rounding, units, truncation, offset and presence policy) changes it.
 */
public final class BatchSchema {
    /** Mapping identity version (part of the encoding). */
    public static final int VERSION = 1;
    private final OutputShape source;
    private final List<BatchColumn> columns;
    private final String identity;

    BatchSchema(OutputShape source, List<BatchColumn> columns) {
        this.source = Objects.requireNonNull(source);
        this.columns = List.copyOf(columns);
        CanonicalId id = CanonicalId.of("typed-batch-schema").field("version").num(VERSION).field("columns").num(this.columns.size());
        for (BatchColumn c : this.columns) {
            id.field("name").str(c.name()).field("source").num(c.source()).field("sourceType").str(c.sourceType().name()).field("kind")
                    .str(c.kind().name()).field("nullable").bool(c.nullable()).field("precision").num(c.precision()).field("scale")
                    .num(c.scale()).field("rounding").str(c.rounding() == null ? null : c.rounding().name()).field("unit")
                    .str(c.unit() == null ? null : c.unit().name()).field("truncate").bool(c.truncate()).field("rejectNonFinite")
                    .bool(c.rejectNonFinite()).field("lossyNull").bool(c.lossyNull());
        }
        this.identity = id.hex();
    }

    public OutputShape source() {
        return source;
    }

    public List<BatchColumn> columns() {
        return columns;
    }

    public int size() {
        return columns.size();
    }

    public BatchColumn column(int i) {
        return columns.get(i);
    }

    public int indexOf(String name) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** Canonical mapping identity (SHA-256 hex). */
    public String identity() {
        return identity;
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder("BatchSchema{");
        for (int i = 0; i < columns.size(); i++) {
            BatchColumn c = columns.get(i);
            b.append(i == 0 ? "" : ", ").append(c.name()).append(':').append(c.kind());
            if (c.kind() == ColumnKind.DECIMAL) {
                b.append('(').append(c.precision()).append(',').append(c.scale()).append(')');
            }
            if (c.unit() != null) {
                b.append('[').append(c.unit()).append(']');
            }
            b.append(c.nullable() ? "?" : "");
        }
        return b.append('}').toString();
    }
}
