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
package io.github.xmlith.query;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.internal.Compiler;
import io.github.xmlith.query.internal.IndexRun;
import io.github.xmlith.query.internal.PathSpec;
import io.github.xmlith.query.internal.Program;
import io.github.xmlith.query.internal.QueryErrors;
import io.github.xmlith.query.internal.RunMemory;
import io.github.xmlith.query.internal.StreamRun;
import io.github.xmlith.query.internal.VPath;

/**
 * An immutable compiled PathExpr v2 query: shareable across threads and independent executions,
 * holding no input, output or index. Execute with {@link #stream} (one forward pass over a source) or {@link #run}
 * (over an {@link XmlIndex}); both give identical results for every plan they both accept.
 */
public final class QueryPlan {
    /** Engine/plan format version in cache keys. */
    static final String ENGINE = "xmlith/0.9.0-SNAPSHOT pathexpr-v2";

    private final String text;
    private final PathSpec spec;
    private final QueryOptions options;
    private final Namespaces ns;
    private final Strategy strategy;
    private final List<String> reasons;
    private final String explain;
    private final String cacheKey;

    private QueryPlan(String text, PathSpec spec, QueryOptions options, Namespaces ns, Strategy strategy, List<String> reasons) {
        this.text = text;
        this.spec = spec;
        this.options = options;
        this.ns = ns;
        this.strategy = strategy;
        this.reasons = List.copyOf(reasons);
        this.cacheKey = key();
        this.explain = render();
    }

    static QueryPlan compile(String text, Namespaces ns, QueryOptions options) {
        Objects.requireNonNull(options, "options");
        PathSpec spec = Compiler.query(text, ns, options);
        List<String> why = new ArrayList<>();
        Strategy s = classify(text, spec, options, why);
        return new QueryPlan(text, spec, options, ns, s, why);
    }

    /** Deterministic strategy rules; each rule that applies adds its reason. */
    private static Strategy classify(String text, PathSpec spec, QueryOptions o, List<String> why) {
        PathSpec.Step[] st = spec.steps;
        int last = st.length - 1;
        for (PathSpec.Step s : st) {
            if (s.predicate != null && s.predicate.paths.length > 64) {
                throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, 0, "a predicate with more than 64 value paths", 64);
            }
        }
        if (o.outermost() && st[last].predicate != null) {
            throw QueryErrors.at(XmlErrorCode.QUERY_UNSUPPORTED, text, 0,
                    "outermost-only selection with a predicate on the selected step is not part of PathExpr v2");
        }
        Strategy s = Strategy.STREAMABLE;
        int first = spec.firstPredicated();
        if (first >= 0) {
            for (int k = first + 1; k < st.length; k++) {
                if (st[k].descendant) {
                    why.add("rule I1: a '//' step follows a predicated step, so a result can be reached through several predicated "
                            + "ancestors; set semantics need the index");
                    return Strategy.INDEX_REQUIRED;
                }
            }
        }
        boolean childDependent = false;
        boolean onlyLastSelf = true;
        for (int i = 0; i <= last; i++) {
            Program p = st[i].predicate;
            if (p != null && !p.attributeOnly) {
                childDependent = true;
                if (i != last || spec.terminal != PathSpec.TERM_ELEMENT) {
                    onlyLastSelf = false;
                }
            }
        }
        if (childDependent && !onlyLastSelf) {
            why.add("rule B1: results inside elements whose predicate reads child values are deferred until it is decided "
                    + "(decided early on the first satisfying value of an existential comparison)");
            s = Strategy.RECORD_BUFFERED;
        } else if (childDependent) {
            why.add("rule S2: the predicate of the selected element is decided at its end tag, together with its value");
        }
        if (spec.terminal == PathSpec.TERM_ELEMENT && spec.anyDescendant() && !o.outermost()) {
            why.add("rule B2: element results under '//' may nest; an inner value waits until the enclosing result is emitted "
                    + "(document order)");
            s = Strategy.RECORD_BUFFERED;
        }
        if (s == Strategy.STREAMABLE && why.isEmpty()) {
            why.add("rule S1: child/descendant name steps and attribute-only predicates; no deferred results");
        }
        return s;
    }

    public Strategy strategy() {
        return strategy;
    }

    public List<String> reasons() {
        return reasons;
    }

    public String text() {
        return text;
    }

    /** Canonical plan identity for caller-owned bounded caches; never contains variable values. */
    public String cacheKey() {
        return cacheKey;
    }

    public String explain() {
        return explain;
    }

    @Override
    public String toString() {
        return "QueryPlan[" + spec.canonical + ", " + strategy + "]";
    }


    /** One forward pass over {@code source}; the whole document is parsed (well-formedness) even after the last result. */
    public QueryReport stream(XmlEngine engine, XmlSource source, Bindings bindings, QuerySink sink) {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(source, "source");
        Map<String, Object> b = check(bindings);
        Objects.requireNonNull(sink, "sink");
        refuseIndexOnly();
        try (XmlCursor cur = engine.open(source)) {
            return stream(cur, b, sink);
        }
    }

    /** Streams over an open cursor positioned before its first event (the caller owns and closes it). */
    public QueryReport stream(XmlCursor cursor, Bindings bindings, QuerySink sink) {
        return stream(cursor, check(bindings), sink);
    }

    private QueryReport stream(XmlCursor cursor, Map<String, Object> b, QuerySink sink) {
        refuseIndexOnly();
        if (!(cursor instanceof CursorImpl ci)) {
            throw new IllegalArgumentException("streaming queries run on engine cursors (XmlEngine.open)");
        }
        RunMemory mem = RunMemory.attach(cursor, true);
        StreamRun r = new StreamRun(spec, options.strict(), options.outermost(), options.limits(), ci, sink, mem, b);
        r.run();
        return new QueryReport(strategy, r.delivered(), r.mismatches(), r.deferredHighWater(), mem.highWater());
    }

    private void refuseIndexOnly() {
        if (strategy == Strategy.INDEX_REQUIRED) {
            throw new XmlException(XmlErrorCode.QUERY_REQUIRES_INDEX, "plan " + spec.canonical
                    + " is INDEX_REQUIRED (" + reasons.get(0) + "); run it on an XmlIndex", XmlLocation.UNKNOWN);
        }
    }

    /** Executes over an index (any strategy). Concurrent runs over one index are allowed. */
    public QueryReport run(XmlIndex index, Bindings bindings, QuerySink sink) {
        Objects.requireNonNull(index, "index");
        Map<String, Object> b = check(bindings);
        Objects.requireNonNull(sink, "sink");
        RunMemory mem = RunMemory.of(new MemoryBudget(index.data().opt().maxQueryMemoryBytes()));
        try {
            IndexRun r = new IndexRun(index.data(), spec, options.strict(), options.outermost(), options.limits(), sink, mem, b);
            r.run();
            return new QueryReport(strategy, r.delivered(), r.mismatches(), 0, mem.highWater());
        } finally {
            mem.release();
        }
    }

    /** Validates bindings against the declared variables before any input is read. */
    private Map<String, Object> check(Bindings bindings) {
        return io.github.xmlith.query.internal.VariableCheck.check(options.variables(), bindings, options.limits());
    }


    private String key() {
        StringBuilder b = new StringBuilder(ENGINE).append("|query|").append(spec.canonical);
        b.append("|ns=").append(new TreeMap<>(ns.bindings()));
        b.append("|vars=").append(options.variables().declared());
        b.append("|strict=").append(options.strict()).append("|outermost=").append(options.outermost());
        b.append("|limits=").append(options.limits());
        return b.toString();
    }

    private String render() {
        QueryLimits l = options.limits();
        StringBuilder b = new StringBuilder();
        b.append("PathExpr v2 query plan (native DSL; not XPath)\n");
        b.append("  path: ").append(spec.canonical).append('\n');
        b.append("  strategy: ").append(strategy).append('\n');
        b.append("  reasons:\n");
        for (String r : reasons) {
            b.append("    - ").append(r).append('\n');
        }
        b.append("  steps:\n");
        for (int i = 0; i < spec.steps.length; i++) {
            PathSpec.Step s = spec.steps[i];
            b.append("    ").append(i + 1).append(". ").append(s.descendant ? "descendant " : "child ").append(s.test).append('\n');
            if (s.predicate != null) {
                Program p = s.predicate;
                b.append("       predicate ").append(p.canonical).append('\n');
                b.append("       evaluated at: ").append(p.attributeOnly ? "start tag (attributes only; pushed down: a false "
                        + "predicate skips the subtree)" : options.strict() ? "end tag (strict: all values captured)"
                        : !p.earlySafe ? "end tag (the expression can raise run-time errors, so it is decided on all values)"
                        : "as soon as decided (three-valued), at the latest at the end tag").append('\n');
                StringBuilder vp = new StringBuilder();
                for (VPath v : p.paths) {
                    vp.append(vp.length() > 0 ? ", " : "").append(v);
                }
                b.append("       required values: ").append(vp.length() == 0 ? "none" : vp).append('\n');
            }
        }
        b.append("  result: ").append(switch (spec.terminal) {
            case PathSpec.TERM_ATTRIBUTE -> "attribute " + spec.terminalAttr + " values";
            case PathSpec.TERM_TEXT -> "text nodes";
            default -> "element simple values (nil and complex flagged)" + (options.outermost() ? ", outermost matches only" : "");
        }).append(", document order\n");
        b.append("  pushdown: subtrees that no step, predicate value or result can use are skipped by the parser with full "
                + "well-formedness checking\n");
        b.append("  validation: well-formedness of the whole document, always (to END_DOCUMENT)\n");
        b.append("  materialization: ").append(strategy == Strategy.RECORD_BUFFERED ? "deferred results only (≤ "
                + l.maxDeferredResults() + " results, ≤ " + l.maxDeferredBytes() + " bytes); never the whole record or document"
                : "none").append('\n');
        b.append("  index: ").append(strategy == Strategy.INDEX_REQUIRED ? "required (runs only on XmlIndex)"
                : "not required (also runs on XmlIndex)").append('\n');
        b.append("  limits: values/predicate ").append(l.maxPredicateValues()).append(", decimal digits ").append(l.maxDecimalDigits())
                .append(", results ").append(l.maxResults() == 0 ? "unbounded" : Long.toString(l.maxResults())).append('\n');
        b.append("  types: ").append(options.strict() ? "strict (mismatch = QUERY_TYPE_ERROR)" : "lenient (mismatch = not satisfied, counted)")
                .append('\n');
        if (!options.variables().declared().isEmpty()) {
            b.append("  variables: ").append(options.variables().declared()).append('\n');
        }
        return b.toString();
    }
}
