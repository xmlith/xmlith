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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.XmlSession;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Utf8;

/**
 * Compiled, immutable, thread-safe record extraction plan. Compile once, run on
 * any number of documents concurrently (each {@link RecordReader} is single-owner).
 *
 * <pre>{@code
 * Namespaces ns = Namespaces.of("t", "urn:example:tx");
 * RecordPlan plan = RecordPlan.builder(ns)
 *     .records("/t:Transactions/t:Transaction")
 *     .field(Field.of("id", "t:Id", FieldType.LONG).required())
 *     .field(Field.of("amount", "t:Amount", FieldType.DECIMAL).required())
 *     .field(Field.of("currency", "@currency", FieldType.STRING).required())
 *     .filter(Filter.gt("amount", new BigDecimal("10000.00")))
 *     .build();
 * try (RecordReader r = plan.open(engine, XmlSource.path(file))) {
 *     while (r.next()) { long id = r.record().getLong(0); ... }
 * }
 * }</pre>
 *
 * <p><b>Validation is never pushed away:</b> unprojected elements are skipped with full
 * well-formedness checking, filtered-out records are still checked for required fields and
 * cardinality, and the document is read to its end.
 */
public final class RecordPlan {
    /** Compile limits (Initial defaults): filter AST depth and node count, and fields per plan. */
    public static final int MAX_FILTER_DEPTH = 128;
    public static final int MAX_FILTER_NODES = 4096;
    public static final int MAX_FIELDS = 4096;

    final Namespaces ns;
    final PathExpr recordPath;
    final List<Field> fields;
    /** The fields as an array (hot-path indexing without List indirection; never exposed). */
    final Field[] fieldArr;
    final Filter filter;
    final Map<String, Integer> fieldIndex;

    final int nodeCount;
    final int[] childStart;      // per node: first child entry
    final int[] childEnd;
    final String[] childUri;     // per child entry
    final String[] childLocal;
    final byte[][] childLocalUtf8;
    final byte[][] childUriUtf8;
    final boolean[] childWildcard;
    final int[] childNode;
    final int[][] nodeValueFields;  // per node: fields taking the element's text
    final int[][] nodeAttrFields;   // per node: attribute fields
    final String[] attrUri;         // per field (attribute fields only)
    final String[] attrLocal;
    final byte[][] attrLocalUtf8;
    final byte[][] attrUriUtf8;
    final FilterProgram filterProgram;
    /** Deepest compiled trie node below the record element (sizes the runtime node stack; <= PathExpr.MAX_STEPS). */
    final int maxNodeDepth;

    private RecordPlan(Builder b) {
        this.ns = b.ns;
        this.recordPath = Objects.requireNonNull(b.recordPath, "record path (records(...)) is required");
        if (!recordPath.absolute || recordPath.attribute != null || recordPath.steps.isEmpty()) {
            throw new IllegalArgumentException("the record path must be an absolute element path: " + recordPath.source());
        }
        this.fields = List.copyOf(b.fields);
        this.fieldArr = fields.toArray(new Field[0]);
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("at least one field is required");
        }
        if (fields.size() > MAX_FIELDS) {
            throw new IllegalArgumentException("a plan has at most " + MAX_FIELDS + " fields: " + fields.size());
        }
        Map<String, Integer> idx = new LinkedHashMap<>();
        for (int i = 0; i < fields.size(); i++) {
            if (idx.put(fields.get(i).name, i) != null) {
                throw new IllegalArgumentException("duplicate field name " + fields.get(i).name);
            }
        }
        this.fieldIndex = Map.copyOf(idx);
        // build the trie
        List<Map<PathExpr.Step, Integer>> children = new ArrayList<>();
        List<List<Integer>> values = new ArrayList<>();
        List<List<Integer>> attrs = new ArrayList<>();
        children.add(new LinkedHashMap<>());
        values.add(new ArrayList<>());
        attrs.add(new ArrayList<>());
        attrUri = new String[fields.size()];
        attrLocal = new String[fields.size()];
        attrLocalUtf8 = new byte[fields.size()][];
        attrUriUtf8 = new byte[fields.size()][];
        int deepest = 0;
        for (int f = 0; f < fields.size(); f++) {
            Field fd = fields.get(f);
            PathExpr p = PathExpr.compile(fd.path, ns);
            if (p.absolute) {
                throw new IllegalArgumentException("field " + fd.name + ": field paths are relative to the record: " + fd.path);
            }
            int node = 0;
            deepest = Math.max(deepest, p.steps.size());
            for (PathExpr.Step st : p.steps) {
                Integer next = children.get(node).get(st);
                if (next == null) {
                    next = children.size();
                    children.get(node).put(st, next);
                    children.add(new LinkedHashMap<>());
                    values.add(new ArrayList<>());
                    attrs.add(new ArrayList<>());
                }
                node = next;
            }
            if (p.attribute != null) {
                attrs.get(node).add(f);
                attrUri[f] = p.attribute.uri();
                attrLocal[f] = p.attribute.local();
                attrLocalUtf8[f] = Utf8.encodeStrict(attrLocal[f], "attribute name");
                attrUriUtf8[f] = Utf8.encodeStrict(attrUri[f], "attribute namespace URI");
            } else {
                if (node == 0) {
                    throw new IllegalArgumentException("field " + fd.name + ": the record element itself cannot be a value field");
                }
                values.get(node).add(f);
            }
        }
        nodeCount = children.size();
        maxNodeDepth = deepest;
        // An element can match a named step and a sibling '*' step: the wildcard's value and attribute fields also
        // apply to every named sibling (the element is processed once with all fields it feeds). A wildcard with
        // nested steps next to named siblings would need merged subtrees: rejected (Restriction).
        for (int n = 0; n < nodeCount; n++) {
            Integer w = null;
            for (Map.Entry<PathExpr.Step, Integer> c : children.get(n).entrySet()) {
                if (c.getKey().wildcard()) {
                    w = c.getValue();
                }
            }
            if (w == null || children.get(n).size() == 1) {
                continue;
            }
            if (!children.get(w).isEmpty()) {
                throw new IllegalArgumentException("a '*' step with nested fields next to named sibling steps is not supported");
            }
            for (Map.Entry<PathExpr.Step, Integer> c : children.get(n).entrySet()) {
                if (!c.getKey().wildcard()) {
                    values.get(c.getValue()).addAll(values.get(w));
                    attrs.get(c.getValue()).addAll(attrs.get(w));
                }
            }
        }
        // All value fields of one element share one mixed-content policy (else the result would depend on
        // declaration order); checked after wildcard merging so named/wildcard overlaps are covered too.
        for (int n = 0; n < nodeCount; n++) {
            List<Integer> vf = values.get(n);
            for (int i = 1; i < vf.size(); i++) {
                Field a = fields.get(vf.get(0));
                Field b2 = fields.get(vf.get(i));
                if (a.mixed != b2.mixed) {
                    throw new IllegalArgumentException("fields " + a.name + " (" + a.mixed + ") and " + b2.name + " ("
                            + b2.mixed + ") select the same element with conflicting mixed-content policies");
                }
            }
        }
        for (int n = 0; n < nodeCount; n++) {
            if (!values.get(n).isEmpty() && !children.get(n).isEmpty()) {
                throw new IllegalArgumentException("a value field's element cannot also contain projected child fields (node "
                        + values.get(n) + ")");
            }
        }
        int entries = 0;
        for (Map<PathExpr.Step, Integer> m : children) {
            entries += m.size();
        }
        childStart = new int[nodeCount];
        childEnd = new int[nodeCount];
        childUri = new String[entries];
        childLocal = new String[entries];
        childLocalUtf8 = new byte[entries][];
        childUriUtf8 = new byte[entries][];
        childWildcard = new boolean[entries];
        childNode = new int[entries];
        nodeValueFields = new int[nodeCount][];
        nodeAttrFields = new int[nodeCount][];
        int e = 0;
        for (int n = 0; n < nodeCount; n++) {
            childStart[n] = e;
            // exact names before the wildcard (precedence)
            for (boolean wildPass : new boolean[] {false, true}) {
                for (Map.Entry<PathExpr.Step, Integer> c : children.get(n).entrySet()) {
                    if (c.getKey().wildcard() != wildPass) {
                        continue;
                    }
                    childUri[e] = c.getKey().uri();
                    childLocal[e] = c.getKey().local();
                    childLocalUtf8[e] = Utf8.encodeStrict(childLocal[e], "element name");
                    childUriUtf8[e] = Utf8.encodeStrict(childUri[e], "element namespace URI");
                    childWildcard[e] = c.getKey().wildcard();
                    childNode[e] = c.getValue();
                    e++;
                }
            }
            childEnd[n] = e;
            nodeValueFields[n] = values.get(n).stream().mapToInt(Integer::intValue).toArray();
            nodeAttrFields[n] = attrs.get(n).stream().mapToInt(Integer::intValue).toArray();
        }
        this.filter = b.filter;
        if (b.filter != null) {
            checkFilterShape(b.filter);
        }
        this.filterProgram = b.filter == null ? null : FilterProgram.compile(b.filter, this);
    }

    /** Iterative (no recursion on caller-supplied depth) check of filter depth and node count. */
    private static void checkFilterShape(Filter root) {
        Filter[] stack = new Filter[64];
        int[] depth = new int[64];
        int top = 0;
        int nodes = 0;
        stack[0] = root;
        depth[0] = 1;
        top = 1;
        while (top > 0) {
            Filter f = stack[--top];
            int d = depth[top];
            if (++nodes > MAX_FILTER_NODES) {
                throw new IllegalArgumentException("filter has more than " + MAX_FILTER_NODES + " nodes");
            }
            if (d > MAX_FILTER_DEPTH) {
                throw new IllegalArgumentException("filter nesting exceeds depth " + MAX_FILTER_DEPTH);
            }
            List<Filter> kids = switch (f) {
                case Filter.And a -> a.all();
                case Filter.Or o -> o.any();
                case Filter.Not n -> List.of(n.f());
                default -> List.of();
            };
            if (kids.size() > MAX_FILTER_NODES) {
                throw new IllegalArgumentException("filter has more than " + MAX_FILTER_NODES + " nodes");
            }
            for (Filter k : kids) {
                if (top == stack.length) {
                    stack = java.util.Arrays.copyOf(stack, top * 2);
                    depth = java.util.Arrays.copyOf(depth, top * 2);
                }
                stack[top] = k;
                depth[top++] = d + 1;
            }
        }
    }

    public static Builder builder(Namespaces ns) {
        return new Builder(ns);
    }

    public List<Field> fields() {
        return fields;
    }

    public int fieldIndex(String name) {
        Integer i = fieldIndex.get(name);
        if (i == null) {
            throw new IllegalArgumentException("unknown field " + name);
        }
        return i;
    }

    /** Runs the plan over a cursor (the reader owns and closes it). The cursor must not have been advanced. */
    public RecordReader open(XmlCursor cursor) {
        if (!(cursor instanceof CursorImpl c)) {
            throw new IllegalArgumentException("projection requires a cursor of this engine");
        }
        return new RecordReader(this, c);
    }

    public RecordReader open(XmlEngine engine, XmlSource source) {
        return open(engine.open(source));
    }

    public RecordReader open(XmlSession session, XmlSource source) {
        return open(session.open(source));
    }

    /** Human-readable plan: strategy, record path, field trie, filter, pushdown and validation notes. */
    public String explain() {
        StringBuilder sb = new StringBuilder();
        sb.append("RecordPlan (strategy STREAM, sequential)\n");
        sb.append("  records: ").append(recordPath).append('\n');
        sb.append("  fields:\n");
        for (int i = 0; i < fields.size(); i++) {
            sb.append("    [").append(i).append("] ").append(fields.get(i)).append('\n');
        }
        sb.append("  matching: ").append(nodeCount - 1).append(" compiled element steps; names resolved to per-document symbol ids\n");
        sb.append("  filter: ").append(filter == null ? "none" : filter).append('\n');
        sb.append("  pushdown: unprojected elements skipped without materialization, still fully validated;"
                + " values converted once at extraction\n");
        sb.append("  validation: whole document well-formedness to END_DOCUMENT; required fields and cardinality"
                + " checked for every record, including records the filter rejects\n");
        return sb.toString();
    }

    @Override
    public String toString() {
        return explain();
    }

    public static final class Builder {
        private final Namespaces ns;
        private PathExpr recordPath;
        private final List<Field> fields = new ArrayList<>();
        private Filter filter;

        private Builder(Namespaces ns) {
            this.ns = Objects.requireNonNull(ns, "namespaces");
        }

        public Builder records(String absolutePath) {
            this.recordPath = PathExpr.compile(absolutePath, ns);
            return this;
        }

        public Builder field(Field f) {
            fields.add(Objects.requireNonNull(f));
            return this;
        }

        public Builder filter(Filter f) {
            this.filter = f;
            return this;
        }

        public RecordPlan build() {
            return new RecordPlan(this);
        }
    }


    /** Filter compiled against field indices and normalized typed constants. */
    static final class FilterProgram {
        final int kind; // 0 compare, 1 exists, 2 isNull, 3 and, 4 or, 5 not
        final int field;
        final Filter.Op op;
        final Object constant;
        final FilterProgram[] kids;
        // precomputed constant forms (no per-record allocation)
        final long cUnscaled;
        final int cScale;
        final boolean cFits;
        final byte[] cUtf8;

        private FilterProgram(int kind, int field, Filter.Op op, Object constant, FilterProgram[] kids) {
            this.kind = kind;
            this.field = field;
            this.op = op;
            this.constant = constant;
            this.kids = kids;
            if (constant instanceof BigDecimal d && d.unscaledValue().bitLength() < 63 && d.scale() >= 0 && d.scale() <= 18) {
                cUnscaled = d.unscaledValue().longValue();
                cScale = d.scale();
                cFits = true;
            } else {
                cUnscaled = 0;
                cScale = 0;
                cFits = false;
            }
            cUtf8 = constant instanceof String str ? Utf8.encodeStrict(str, "filter constant") : null; // checked in normalize
        }

        static FilterProgram compile(Filter f, RecordPlan plan) {
            return switch (f) {
                case Filter.Compare c -> {
                    int i = single(plan, c.field());
                    yield new FilterProgram(0, i, c.op(), normalize(plan.fields.get(i), c.value()), null);
                }
                case Filter.Exists e -> new FilterProgram(1, plan.fieldIndex(e.field()), null, null, null);
                case Filter.IsNull n -> new FilterProgram(2, plan.fieldIndex(n.field()), null, null, null);
                case Filter.And a -> new FilterProgram(3, -1, null, null, kids(a.all(), plan));
                case Filter.Or o -> new FilterProgram(4, -1, null, null, kids(o.any(), plan));
                case Filter.Not n -> new FilterProgram(5, -1, null, null, new FilterProgram[] {compile(n.f(), plan)});
            };
        }

        private static FilterProgram[] kids(List<Filter> l, RecordPlan plan) {
            FilterProgram[] k = new FilterProgram[l.size()];
            for (int i = 0; i < k.length; i++) {
                k[i] = compile(l.get(i), plan);
            }
            return k;
        }

        private static int single(RecordPlan plan, String name) {
            int i = plan.fieldIndex(name);
            if (plan.fields.get(i).max != 1) {
                throw new IllegalArgumentException("filter on repeated field " + name + " is not supported");
            }
            return i;
        }

        /**
         * Converts the constant to the field's type at compile time, exactly: no truncation, wrapping,
         * rounding or implicit coercion. Supported constant types per field type:
         * <ul>
         * <li>INT, LONG: Byte, Short, Integer, Long, BigInteger - within the field type's range;</li>
         * <li>BIG_INTEGER: Byte, Short, Integer, Long, BigInteger;</li>
         * <li>DECIMAL: BigDecimal, BigInteger, Byte, Short, Integer, Long;</li>
         * <li>DOUBLE: Double, Float, Byte, Short, Integer, and Long only when exactly representable as a double;</li>
         * <li>STRING: String; BOOLEAN: Boolean; DATE: LocalDate; DATE_TIME: LocalDateTime;
         *     OFFSET_DATE_TIME: OffsetDateTime.</li>
         * </ul>
         * Anything else (other Number subclasses such as AtomicLong, BigDecimal for integral fields, ...) or an
         * out-of-range value is a compile error.
         */
        static Object normalize(Field f, Object v) {
            return switch (f.type) {
                case STRING -> v instanceof String str ? Utf8.requireWellFormed(str, "STRING filter constant for field " + f.name) : fail(f, v);
                case INT -> exactIntegral(f, v, Integer.MIN_VALUE, Integer.MAX_VALUE);
                case LONG -> exactIntegral(f, v, Long.MIN_VALUE, Long.MAX_VALUE);
                case BIG_INTEGER -> v instanceof BigInteger bi ? bi : smallIntegral(v) ? BigInteger.valueOf(((Number) v).longValue())
                        : fail(f, v);
                case DECIMAL -> v instanceof BigDecimal d ? d : v instanceof BigInteger bi ? new BigDecimal(bi)
                        : smallIntegral(v) ? BigDecimal.valueOf(((Number) v).longValue()) : fail(f, v);
                case DOUBLE -> exactDouble(f, v);
                case BOOLEAN -> v instanceof Boolean x ? x : fail(f, v);
                case DATE -> v instanceof LocalDate x ? x : fail(f, v);
                case DATE_TIME -> v instanceof LocalDateTime x ? x : fail(f, v);
                case OFFSET_DATE_TIME -> v instanceof OffsetDateTime x ? x : fail(f, v);
            };
        }

        private static boolean smallIntegral(Object v) {
            return v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long;
        }

        private static Object exactIntegral(Field f, Object v, long min, long max) {
            long x;
            if (smallIntegral(v)) {
                x = ((Number) v).longValue();
            } else if (v instanceof BigInteger bi) {
                if (bi.bitLength() > 63) {
                    throw outOfRange(f, v);
                }
                x = bi.longValue();
            } else {
                return fail(f, v);
            }
            if (x < min || x > max) {
                throw outOfRange(f, v);
            }
            return x;
        }

        private static Object exactDouble(Field f, Object v) {
            if (v instanceof Double d) {
                return d;
            }
            if (v instanceof Float x) {
                return (double) x; // exact widening
            }
            if (v instanceof Byte || v instanceof Short || v instanceof Integer) {
                return ((Number) v).doubleValue(); // exact
            }
            if (v instanceof Long l) {
                double d = (double) l;
                if (Double.isFinite(d) && new BigDecimal(d).compareTo(BigDecimal.valueOf(l)) == 0) {
                    return d;
                }
                throw new IllegalArgumentException("filter constant " + v + " is not exactly representable as a DOUBLE for field "
                        + f.name + " (out of the exact double range)");
            }
            return fail(f, v);
        }

        private static IllegalArgumentException outOfRange(Field f, Object v) {
            return new IllegalArgumentException("filter constant " + v + " is out of range for " + f.type + " field " + f.name);
        }

        private static Object fail(Field f, Object v) {
            throw new IllegalArgumentException("filter constant " + v + " (" + v.getClass().getSimpleName()
                    + ") is not a " + f.type + " for field " + f.name);
        }
    }
}
