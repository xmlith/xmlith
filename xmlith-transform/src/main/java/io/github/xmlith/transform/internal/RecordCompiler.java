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
package io.github.xmlith.transform.internal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.XmlChars;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.query.QueryOptions;
import io.github.xmlith.query.internal.Compiler;
import io.github.xmlith.query.internal.NameTest;
import io.github.xmlith.query.internal.PathSpec;
import io.github.xmlith.query.internal.Program;
import io.github.xmlith.query.internal.VPath;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Fields;
import io.github.xmlith.transform.MissingPolicy;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.XmlRecordOptions;

/** Compiles a {@link RecordTransform} into an immutable {@link RProgram} with its output shape. */
public final class RecordCompiler {
    private final RecordTransform t;
    private final QueryOptions qo;
    private final RProgram p = new RProgram();
    private final TransformPlan.Format format;

    private RecordCompiler(RecordTransform t, TransformPlan.Format format) {
        this.t = t;
        this.format = format;
        this.qo = QueryOptions.defaults().withLimits(t.queryLimits()).withVariables(t.declaredVariables());
    }

    static XmlException invalid(String msg) {
        return new XmlException(XmlErrorCode.TRANSFORM_INVALID, msg, XmlLocation.UNKNOWN);
    }

    static XmlException unsupported(String msg) {
        return new XmlException(XmlErrorCode.TRANSFORM_UNSUPPORTED, msg, XmlLocation.UNKNOWN);
    }

    public static TransformPlan compile(RecordTransform t, TransformPlan.Format format, Object outputOptions) {
        checkOptions(outputOptions);
        checkStrings(t, outputOptions);
        RecordCompiler c = new RecordCompiler(t, format);
        c.build();
        return TransformPlan.record(t, c.p, format, outputOptions);
    }

    /**
     * Validates every configuration string before any UTF-8 conversion: well-formed Unicode and at most
     * {@code maxLiteralBytes} UTF-8 bytes; nothing is replaced or coerced.
     */
    static void checkStrings(RecordTransform t, Object options) {
        int max = t.queryLimits().maxLiteralBytes();
        str("record path", t.recordPath(), Math.max(max, t.queryLimits().maxExpressionBytes()));
        str("filter", t.filterExpression(), t.queryLimits().maxExpressionBytes());
        str("explode group", t.explodeGroup(), max);
        decls(t, max, t.queryLimits().maxExpressionBytes());
        for (var e : t.namespaces().bindings().entrySet()) {
            str("namespace prefix", e.getKey(), max);
            str("namespace URI", e.getValue(), max);
        }
        if (options instanceof io.github.xmlith.transform.CsvOptions c) {
            str("CSV line separator", c.lineSeparator(), max);
        } else if (options instanceof XmlRecordOptions x) {
            str("XML root name", x.rootName(), max);
            str("XML record name", x.recordName(), max);
            str("XML namespace URI", x.namespaceUri(), max);
            str("XML prefix", x.prefix(), max);
        }
    }

    private static void decls(Fields f, int max, int maxExpr) {
        for (Fields.Decl d : f.declarations()) {
            str("field name", d.name(), max);
            switch (d) {
                case Fields.FieldDecl fd -> {
                    str("path of '" + fd.name() + "'", fd.spec().path(), maxExpr);
                    str("default of '" + fd.name() + "'", fd.spec().defaultValue(), max);
                    str("join separator of '" + fd.name() + "'", fd.spec().join(), max);
                }
                case Fields.GroupDecl g -> {
                    str("path of group '" + g.name() + "'", g.path(), maxExpr);
                    decls(g.body(), max, maxExpr);
                }
                case Fields.DeriveDecl dd -> str("expression of '" + dd.name() + "'", dd.expression(), maxExpr);
                case Fields.ConstDecl cd -> str("constant '" + cd.name() + "'", cd.value(), max);
            }
        }
    }

    static void str(String what, String s, int maxBytes) {
        if (s == null) {
            return;
        }
        long n = io.github.xmlith.query.internal.VariableCheck.utf8Length(s);
        if (n < 0) {
            throw invalid(what + ": malformed Unicode (unpaired surrogate at index " + (-n - 1) + ")");
        }
        if (n > maxBytes) {
            throw new XmlException(XmlErrorCode.TRANSFORM_INVALID, what + ": " + n + " UTF-8 bytes exceeds " + maxBytes, XmlLocation.UNKNOWN,
                    maxBytes, null);
        }
    }

    private void build() {
        PathSpec rec = Compiler.query(t.recordPath(), t.namespaces(), qo);
        for (PathSpec.Step s : rec.steps) {
            if (s.descendant) {
                throw unsupported("record path " + t.recordPath() + ": '//' record selection is not supported (records are selected by an "
                        + "absolute child path; nested record selection would need an explicit outermost mode)");
            }
            if (s.predicate != null) {
                throw invalid("record path " + t.recordPath() + ": use filter(...) for record predicates");
            }
        }
        if (rec.terminal != PathSpec.TERM_ELEMENT) {
            throw invalid("record path must select elements");
        }
        NameTest[] steps = new NameTest[rec.steps.length];
        for (int i = 0; i < steps.length; i++) {
            steps[i] = rec.steps[i].test;
        }
        p.recordSteps = steps;
        p.onError = t.errorPolicy();
        p.maxPredicateValues = t.queryLimits().maxPredicateValues();
        p.maxDecimalDigits = t.queryLimits().maxDecimalDigits();
        p.root = node(null);
        RProgram.Group g0 = new RProgram.Group(0, "", -1, new NameTest[0], 1, 1);
        p.groups.add(g0);
        if (t.filterExpression() != null) {
            Program f = Compiler.expression(t.filterExpression(), t.namespaces(), qo);
            if (f.resultType != Program.T_BOOL) {
                throw invalid("filter must be a boolean expression (use exists(path) to test presence): " + t.filterExpression());
            }
            p.filter = f;
        }
        body(t, 0, new ArrayList<>());
        if (p.filter != null) {
            p.filterSlots = hidden(p.filter, 0); // after the fields: reuses their captures of the same paths
        }
        p.shape = shape(0);
        csvChecks();
        if (format == TransformPlan.Format.XML) {
            for (RProgram.Group g : p.groups) {
                for (OutputShape.Column col : (g.shape == null ? p.shape : g.shape).columns()) {
                    if (!XmlChars.isNCName(col.name())) {
                        throw invalid("XML output needs NCName field names: '" + col.name() + "'");
                    }
                }
            }
        }
    }

    private RProgram.Node node(NameTest test) {
        RProgram.Node n = new RProgram.Node(test);
        n.id = p.nodes.size();
        p.nodes.add(n);
        return n;
    }

    /** The trie node for a path of child steps below the record element. */
    private RProgram.Node path(List<NameTest> steps) {
        RProgram.Node n = p.root;
        for (NameTest s : steps) {
            RProgram.Node next = null;
            for (RProgram.Node c : n.children) {
                if (c.test.toString().equals(s.toString())) {
                    next = c;
                    break;
                }
            }
            if (next == null) {
                next = node(s);
                n.children.add(next);
            }
            n = next;
        }
        return n;
    }

    private void body(Fields f, int group, List<NameTest> prefix) {
        Set<String> names = new HashSet<>();
        RProgram.Group g = p.groups.get(group);
        for (Fields.Decl d : f.declarations()) {
            if (!names.add(d.name())) {
                throw invalid("duplicate output name '" + d.name() + "' in " + (group == 0 ? "the record" : "group " + g.name));
            }
            switch (d) {
                case Fields.FieldDecl fd -> {
                    FieldSpec s = fd.spec();
                    VPath vp = Compiler.valuePath(s.path(), t.namespaces(), qo);
                    if (s.firstOnly() && !t.isLossy()) {
                        throw invalid("field '" + s.name() + "': first() is lossy and needs lossy() on the transform");
                    }
                    if (s.firstOnly()) {
                        p.lossyRules.add("first() on " + s.name());
                    }
                    if (s.concat()) {
                        p.anyConcat = true;
                        p.lossyRules.add("concatText() on " + s.name() + " (explicit mixed-content conversion)");
                        if (vp.terminal != VPath.ELEMENT) {
                            throw invalid("field '" + s.name() + "': concatText() applies to element values");
                        }
                    }
                    RProgram.Slot slot = slot(s.name(), vp, s.type(), s.min(), s.max(), s.nil(), s.missing(), s.defaultValue(),
                            s.concat(), s.join(), s.firstOnly(), group, true);
                    capture(slot, prefix);
                    g.columns.add(new int[] {RProgram.COL_FIELD, slot.id});
                }
                case Fields.GroupDecl gd -> {
                    VPath vp = Compiler.valuePath(gd.path(), t.namespaces(), qo);
                    if (vp.terminal != VPath.ELEMENT || vp.steps.length == 0) {
                        throw invalid("group '" + gd.name() + "' path must select child elements: " + gd.path());
                    }
                    int id = p.groups.size();
                    RProgram.Group ng = new RProgram.Group(id, gd.name(), group, vp.steps, gd.min(), gd.max());
                    p.groups.add(ng);
                    List<NameTest> np = new ArrayList<>(prefix);
                    np.addAll(List.of(vp.steps));
                    path(np).groupStarts.add(id);
                    body(gd.body(), id, np);
                    ng.shape = shape(id);
                    g.columns.add(new int[] {RProgram.COL_GROUP, id});
                }
                case Fields.DeriveDecl dd -> {
                    Program pr = Compiler.expression(dd.expression(), t.namespaces(), qo);
                    int want = dd.type() == FieldType.DECIMAL ? Program.T_DEC : dd.type() == FieldType.BOOLEAN ? Program.T_BOOL : -1;
                    if (want > 0 && pr.resultType != want && !(want == Program.T_DEC && pr.resultType == Program.T_NODES)) {
                        throw invalid("derived '" + dd.name() + "': expression type does not match " + dd.type());
                    }
                    int[] hs = hidden(pr, group, prefix);
                    p.derives.add(new RProgram.Derive(dd.name(), pr, hs, dd.type(), group));
                    g.columns.add(new int[] {RProgram.COL_DERIVE, p.derives.size() - 1});
                }
                case Fields.ConstDecl cd -> {
                    g.constValues.add(cd.value());
                    g.constNames.add(cd.name());
                    g.columns.add(new int[] {RProgram.COL_CONST, g.constValues.size() - 1});
                }
            }
        }
    }

    private int[] hidden(Program pr, int group) {
        return hidden(pr, group, new ArrayList<>());
    }

    /** Hidden capture slots for the value paths of an expression evaluated in {@code group}'s context. */
    private int[] hidden(Program pr, int group, List<NameTest> prefix) {
        int[] r = new int[pr.paths.length];
        for (int i = 0; i < r.length; i++) {
            int same = existing(pr.paths[i], group, prefix);
            if (same >= 0) {
                r[i] = same; // identical raw values are captured once (Experiment 3)
                continue;
            }
            RProgram.Slot s = slot(null, pr.paths[i], FieldType.STRING, 0, Integer.MAX_VALUE, true, MissingPolicy.NULL, null, false, null,
                    false, group, false);
            capture(s, prefix);
            r[i] = s.id;
        }
        return r;
    }

    /** A non-concat slot of {@code group} already capturing exactly {@code vp} under {@code prefix}, or -1. */
    private int existing(VPath vp, int group, List<NameTest> prefix) {
        List<NameTest> steps = new ArrayList<>(prefix);
        steps.addAll(List.of(vp.steps));
        RProgram.Node n = path(steps);
        switch (vp.terminal) {
            case VPath.ATTRIBUTE -> {
                for (int[] ac : n.attrCaptures) {
                    NameTest t = n.attrTests.get(ac[1]);
                    RProgram.Slot s = p.slots.get(ac[0]);
                    if (s.group == group && java.util.Objects.equals(t.uri, vp.attr.uri) && java.util.Objects.equals(t.local, vp.attr.local)) {
                        return s.id;
                    }
                }
            }
            case VPath.TEXT -> {
                for (int id : n.textCaptures) {
                    if (p.slots.get(id).group == group) {
                        return id;
                    }
                }
            }
            default -> {
                for (int id : n.elementCaptures) {
                    RProgram.Slot s = p.slots.get(id);
                    if (s.group == group && !s.concat) {
                        return id;
                    }
                }
            }
        }
        return -1;
    }

    private RProgram.Slot slot(String name, VPath vp, FieldType type, int min, int max, boolean nillable, MissingPolicy missing,
            String def, boolean concat, String join, boolean first, int group, boolean output) {
        RProgram.Slot s = new RProgram.Slot(p.slots.size(), name, vp, type, min, max, nillable, missing, def, concat, join, first, group,
                output);
        p.slots.add(s);
        return s;
    }

    private void capture(RProgram.Slot s, List<NameTest> prefix) {
        List<NameTest> steps = new ArrayList<>(prefix);
        steps.addAll(List.of(s.path.steps));
        RProgram.Node n = path(steps);
        switch (s.path.terminal) {
            case VPath.ATTRIBUTE -> {
                n.attrTests.add(s.path.attr);
                n.attrCaptures.add(new int[] {s.id, n.attrTests.size() - 1});
            }
            case VPath.TEXT -> n.textCaptures.add(s.id);
            default -> n.elementCaptures.add(s.id);
        }
    }

    private OutputShape shape(int group) {
        RProgram.Group g = p.groups.get(group);
        List<OutputShape.Column> cols = new ArrayList<>();
        for (int[] c : g.columns) {
            switch (c[0]) {
                case RProgram.COL_FIELD -> {
                    RProgram.Slot s = p.slots.get(c[1]);
                    cols.add(new OutputShape.Column(s.name, s.type, false, s.min, s.max, s.nillable, s.missing, null, s.defaultValue != null, false));
                }
                case RProgram.COL_GROUP -> {
                    RProgram.Group ng = p.groups.get(c[1]);
                    cols.add(new OutputShape.Column(ng.name, null, true, ng.min, ng.max, false, MissingPolicy.NULL, ng.shape, false, false));
                }
                case RProgram.COL_DERIVE -> {
                    RProgram.Derive d = p.derives.get(c[1]);
                    cols.add(new OutputShape.Column(d.name, d.type, false, 0, 1, true, MissingPolicy.NULL, null, false, true));
                }
                default -> cols.add(new OutputShape.Column(g.constNames.get(c[1]), FieldType.STRING, false, 1, 1, false, MissingPolicy.NULL, null, false, false));
            }
        }
        return new OutputShape(cols);
    }

    private void csvChecks() {
        if (format != TransformPlan.Format.CSV) {
            if (t.explodeGroup() != null) {
                throw invalid("explode() applies to CSV output");
            }
            return;
        }
        RProgram.Group g0 = p.groups.get(0);
        int explode = -1;
        for (int[] c : g0.columns) {
            if (c[0] == RProgram.COL_GROUP) {
                RProgram.Group g = p.groups.get(c[1]);
                if (!g.name.equals(t.explodeGroup())) {
                    throw invalid("CSV cannot represent group '" + g.name + "' without explode(\"" + g.name + "\") (no silent flattening)");
                }
                if (explode >= 0) {
                    throw invalid("CSV can explode one group");
                }
                explode = g.id;
                for (int[] gc : g.columns) {
                    if (gc[0] == RProgram.COL_GROUP) {
                        throw invalid("CSV explode supports one level of groups");
                    }
                    if (gc[0] == RProgram.COL_FIELD) {
                        csvField(p.slots.get(gc[1]));
                    }
                }
            } else if (c[0] == RProgram.COL_FIELD) {
                csvField(p.slots.get(c[1]));
            }
        }
        if (t.explodeGroup() != null && explode < 0) {
            throw invalid("explode(\"" + t.explodeGroup() + "\"): no such top-level group");
        }
        p.explodeGroup = explode;
    }

    private static void csvField(RProgram.Slot s) {
        if (s.max > 1 && s.join == null && !s.first) {
            throw invalid("CSV field '" + s.name + "' is repeated: declare join(separator) or first() (no silent flattening)");
        }
    }

    /** XML record names and CSV options are validated by the writers' factories. */
    static void checkOptions(Object o) {
        if (o instanceof XmlRecordOptions x && (!XmlChars.isNCName(x.rootName()) || !XmlChars.isNCName(x.recordName()))) {
            throw invalid("XML root and record names must be NCNames");
        }
        if (o instanceof CsvOptions) {
            return;
        }
    }
}
