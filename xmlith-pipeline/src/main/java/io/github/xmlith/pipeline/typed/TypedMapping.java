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

import java.math.RoundingMode;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.TransformPlan;

/**
 * Explicit mapping of a record transform's output to a typed {@link BatchSchema}. Defaults are lossless
 * where a lossless choice exists; every potentially lossy or destination-specific decision must be made explicitly,
 * otherwise {@link #build()} fails before any output:
 * <ul>
 * <li>DECIMAL needs {@link #decimal} (precision <= 76, scale <= precision) or {@link #text}; BIG_INTEGER needs
 * {@link #integer} or {@link #text}. Inexact rescaling is rejected unless a {@link RoundingMode} is given.</li>
 * <li>OFFSET_DATE_TIME needs an {@link OffsetPolicy}; DATE_TIME and OFFSET_DATE_TIME use {@link TimestampUnit#MICROS}
 * unless set; sub-unit fractions are rejected unless {@link #allowTemporalTruncation}.</li>
 * <li>A column that can be both MISSING and NIL (optional, nillable, no default) needs {@link #presenceColumn}
 * (lossless companion state column) or {@link #collapseMissingAndNil} (explicitly lossy: both become null).</li>
 * <li>Repeated and nested columns are not supported (flat profile) and are rejected.</li>
 * </ul>
 * Not thread-safe (a builder).
 */
public final class TypedMapping {
    private final OutputShape shape;
    private final Map<String, Dec> decimals = new HashMap<>();
    private final Set<String> texts = new HashSet<>();
    private final Map<String, TimestampUnit> units = new HashMap<>();
    private final Set<String> presence = new LinkedHashSet<>();
    private final Set<String> collapse = new HashSet<>();
    private final Set<String> nonFinite = new HashSet<>();
    private TimestampUnit unit = TimestampUnit.MICROS;
    private boolean truncate;
    private OffsetPolicy offsets;
    private boolean presenceAll;
    private boolean collapseAll;
    private boolean nonFiniteAll;

    private record Dec(int precision, int scale, RoundingMode rounding) {
    }

    private TypedMapping(OutputShape shape) {
        this.shape = Objects.requireNonNull(shape, "shape");
    }

    public static TypedMapping of(OutputShape shape) {
        return new TypedMapping(shape);
    }

    public static TypedMapping of(TransformPlan plan) {
        if (plan.kind() != TransformPlan.Kind.RECORD) {
            throw new IllegalArgumentException("typed batches need a record transform");
        }
        return new TypedMapping(plan.shape());
    }

    /** Exact fixed-point decimal; inexact rescaling is rejected. */
    public TypedMapping decimal(String column, int precision, int scale) {
        return decimal(column, precision, scale, null);
    }

    /** Exact fixed-point decimal with an explicit rounding mode for inexact rescaling (UNNECESSARY = reject). */
    public TypedMapping decimal(String column, int precision, int scale, RoundingMode rounding) {
        if (precision < 1 || precision > 76) {
            throw new IllegalArgumentException("decimal precision must be 1..76 (use text() for larger values): " + precision);
        }
        if (scale < 0 || scale > precision) {
            throw new IllegalArgumentException("decimal scale must be 0..precision: " + scale);
        }
        decimals.put(name(column), new Dec(precision, scale, rounding == RoundingMode.UNNECESSARY ? null : rounding));
        return this;
    }

    /** BIG_INTEGER as DECIMAL(precision, 0); values with more digits are conversion errors. */
    public TypedMapping integer(String column, int precision) {
        return decimal(column, precision, 0, null);
    }

    /** Lossless textual mapping of DECIMAL or BIG_INTEGER (the canonical plain lexical form, scale preserved). */
    public TypedMapping text(String column) {
        texts.add(name(column));
        return this;
    }

    public TypedMapping timestamps(TimestampUnit u) {
        this.unit = Objects.requireNonNull(u);
        return this;
    }

    public TypedMapping timestamps(String column, TimestampUnit u) {
        units.put(name(column), Objects.requireNonNull(u));
        return this;
    }

    /** Authorizes dropping (flooring) fractions finer than the timestamp unit; otherwise such values are rejected. */
    public TypedMapping allowTemporalTruncation() {
        this.truncate = true;
        return this;
    }

    public TypedMapping offsets(OffsetPolicy p) {
        this.offsets = Objects.requireNonNull(p);
        return this;
    }

    /** Adds the lossless companion presence column {@code <column>__presence}. */
    public TypedMapping presenceColumn(String column) {
        presence.add(name(column));
        return this;
    }

    /** Adds a presence column for every value column. */
    public TypedMapping presenceColumns() {
        presenceAll = true;
        return this;
    }

    /** Explicitly lossy: MISSING and NIL both map to destination null for {@code column}. */
    public TypedMapping collapseMissingAndNil(String column) {
        collapse.add(name(column));
        return this;
    }

    /** Explicitly lossy for every column that can be both MISSING and NIL. */
    public TypedMapping collapseMissingAndNil() {
        collapseAll = true;
        return this;
    }

    /** NaN and ±infinity in DOUBLE columns are conversion errors (never substituted). */
    public TypedMapping rejectNonFinite() {
        nonFiniteAll = true;
        return this;
    }

    public TypedMapping rejectNonFinite(String column) {
        nonFinite.add(name(column));
        return this;
    }

    /** Validates every decision and builds the immutable schema; IllegalArgumentException names the first problem. */
    public BatchSchema build() {
        Set<String> known = new HashSet<>();
        for (OutputShape.Column c : shape.columns()) {
            known.add(c.name());
        }
        for (Set<String> s : List.of(decimals.keySet(), texts, units.keySet(), presence, collapse, nonFinite)) {
            for (String n : s) {
                if (!known.contains(n)) {
                    throw new IllegalArgumentException("the transform has no output column '" + n + "'");
                }
            }
        }
        List<BatchColumn> out = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < shape.size(); i++) {
            OutputShape.Column c = shape.column(i);
            String n = c.name();
            if (c.group() || c.max() > 1) {
                throw new IllegalArgumentException("column '" + n + "' is " + (c.group() ? "a nested group" : "repeated")
                        + ": typed batches map flat records only; select one value (firstOnly)");
            }
            FieldType t = c.type();
            boolean canMissing = c.min() == 0 && !c.defaulted();
            boolean canNil = c.nillable() && !c.derived();
            boolean both = canMissing && canNil;
            boolean withPresence = presenceAll || presence.contains(n);
            boolean lossy = both && !withPresence && (collapseAll || collapse.contains(n));
            if (both && !withPresence && !lossy) {
                throw new IllegalArgumentException("column '" + n + "' can be both MISSING and NIL: choose presenceColumn(\"" + n
                        + "\") (lossless) or collapseMissingAndNil(\"" + n + "\") (lossy)");
            }
            boolean nullable = canMissing || canNil;
            Dec d = decimals.get(n);
            boolean asText = texts.contains(n);
            if ((d != null || asText) && t != FieldType.DECIMAL && t != FieldType.BIG_INTEGER) {
                throw new IllegalArgumentException("decimal/integer/text mappings apply to DECIMAL and BIG_INTEGER columns, not '" + n + "' (" + t + ")");
            }
            if (d != null && asText) {
                throw new IllegalArgumentException("column '" + n + "' has both a decimal and a text mapping");
            }
            if (units.containsKey(n) && t != FieldType.DATE_TIME && t != FieldType.OFFSET_DATE_TIME) {
                throw new IllegalArgumentException("timestamp unit applies to DATE_TIME / OFFSET_DATE_TIME, not '" + n + "'");
            }
            if (nonFinite.contains(n) && t != FieldType.DOUBLE) {
                throw new IllegalArgumentException("rejectNonFinite applies to DOUBLE columns, not '" + n + "'");
            }
            TimestampUnit u = units.getOrDefault(n, unit);
            BatchColumn value = switch (t) {
                case STRING -> col(n, i, t, ColumnKind.STRING, nullable, lossy);
                case INT -> col(n, i, t, ColumnKind.INT32, nullable, lossy);
                case LONG -> col(n, i, t, ColumnKind.INT64, nullable, lossy);
                case BOOLEAN -> col(n, i, t, ColumnKind.BOOLEAN, nullable, lossy);
                case DATE -> col(n, i, t, ColumnKind.DATE, nullable, lossy);
                case DOUBLE -> new BatchColumn(n, i, t, ColumnKind.FLOAT64, nullable, 0, 0, null, null, false, nonFiniteAll || nonFinite.contains(n),
                        lossy);
                case DECIMAL, BIG_INTEGER -> {
                    if (asText) {
                        yield col(n, i, t, ColumnKind.STRING, nullable, lossy);
                    }
                    if (d == null) {
                        throw new IllegalArgumentException(t + " column '" + n + "' needs an explicit " + (t == FieldType.DECIMAL
                                ? "decimal(\"" + n + "\", precision, scale)" : "integer(\"" + n + "\", precision)") + " or text(\"" + n + "\") mapping");
                    }
                    if (t == FieldType.BIG_INTEGER && d.scale() != 0) {
                        throw new IllegalArgumentException("BIG_INTEGER column '" + n + "' maps to scale 0");
                    }
                    yield new BatchColumn(n, i, t, ColumnKind.DECIMAL, nullable, d.precision(), d.scale(), d.rounding(), null, false, false, lossy);
                }
                case DATE_TIME -> new BatchColumn(n, i, t, ColumnKind.TIMESTAMP_LOCAL, nullable, 0, 0, null, u, truncate, false, lossy);
                case OFFSET_DATE_TIME -> {
                    if (offsets == null) {
                        throw new IllegalArgumentException("OFFSET_DATE_TIME column '" + n + "' needs an explicit offsets(OffsetPolicy): "
                                + "destinations store instants; INSTANT_WITH_OFFSET keeps the offset, INSTANT_ONLY drops it");
                    }
                    yield new BatchColumn(n, i, t, ColumnKind.TIMESTAMP_INSTANT, nullable, 0, 0, null, u, truncate, false, lossy);
                }
            };
            add(out, names, value);
            if (t == FieldType.OFFSET_DATE_TIME && offsets == OffsetPolicy.INSTANT_WITH_OFFSET) {
                add(out, names, new BatchColumn(n + "__offset", i, t, ColumnKind.OFFSET_SECONDS, nullable, 0, 0, null, null, false, false, lossy));
            }
            if (withPresence) {
                add(out, names, new BatchColumn(n + "__presence", i, t, ColumnKind.PRESENCE, false, 0, 0, null, null, false, false, false));
            }
        }
        return new BatchSchema(shape, out);
    }

    private static BatchColumn col(String n, int i, FieldType t, ColumnKind k, boolean nullable, boolean lossy) {
        return new BatchColumn(n, i, t, k, nullable, 0, 0, null, null, false, false, lossy);
    }

    private static void add(List<BatchColumn> out, Set<String> names, BatchColumn c) {
        if (!names.add(c.name())) {
            throw new IllegalArgumentException("duplicate destination column name '" + c.name() + "'");
        }
        out.add(c);
    }

    /** Column names must be well-formed Unicode (no unpaired surrogates) and non-empty. */
    static String name(String n) {
        Objects.requireNonNull(n, "column");
        try {
            StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(n));
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("column name is not well-formed Unicode", e);
        }
        if (n.isEmpty()) {
            throw new IllegalArgumentException("empty column name");
        }
        return n;
    }
}
