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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.internal.Compiler;
import io.github.xmlith.query.internal.PathSpec;

/**
 * Differential tests of PathExpr v2: streaming and indexed execution against the independent DOM reference
 * ({@link ReferenceEvaluator}) on fixed semantic cases and on random documents and queries. Property:
 * identical ordered results (kind, value, nil, complex), or an error in all strategies; INDEX_REQUIRED plans are
 * refused by streaming with QUERY_REQUIRES_INDEX.
 */
class QueryDifferentialTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final Namespaces NS = Namespaces.of("n", "urn:n", "xsi", ReferenceEvaluator.XSI);

    record Run(List<ReferenceEvaluator.Item> items, XmlErrorCode error) {
    }

    static Run stream(QueryPlan p, byte[] xml, Bindings b) {
        List<ReferenceEvaluator.Item> out = new ArrayList<>();
        try {
            p.stream(ENGINE, XmlSource.bytes(xml), b, v -> out.add(item(v)));
            return new Run(out, null);
        } catch (XmlException e) {
            return new Run(null, e.code());
        }
    }

    static Run index(QueryPlan p, byte[] xml, Bindings b) {
        List<ReferenceEvaluator.Item> out = new ArrayList<>();
        try (XmlIndex ix = XmlIndex.build(ENGINE, IndexSource.copyOf(xml))) {
            p.run(ix, b, v -> out.add(item(v)));
            return new Run(out, null);
        } catch (XmlException e) {
            return new Run(null, e.code());
        }
    }

    static ReferenceEvaluator.Item item(QueryValue v) {
        return new ReferenceEvaluator.Item(v.kind().name(), v.asString(), v.isNil(), v.isComplex());
    }

    /** Compares all strategies; returns the number of results. */
    static int check(String xml, String query, QueryOptions o, Bindings b) throws Exception {
        byte[] x = xml.getBytes(StandardCharsets.UTF_8);
        QueryPlan p = Query.compile(query, NS, o);
        PathSpec spec = Compiler.query(query, NS, o);
        Map<String, Object> vars = b.values();
        ReferenceEvaluator.Outcome ref = new ReferenceEvaluator(x, o.strict()).run(spec, vars);
        Run ix = index(p, x, b);
        String ctx = "\nquery: " + query + "\nxml: " + xml;
        if (ref.error() != null) {
            assertTrue(ix.error() != null, "reference error " + ref.error() + " but index returned " + ix.items() + ctx);
        } else {
            assertEquals(ref.items(), ix.items(), "index vs reference" + ctx);
        }
        Run st = stream(p, x, b);
        if (p.strategy() == Strategy.INDEX_REQUIRED) {
            assertEquals(XmlErrorCode.QUERY_REQUIRES_INDEX, st.error(), ctx);
        } else if (ref.error() != null) {
            assertTrue(st.error() != null, "reference error " + ref.error() + " but streaming returned " + st.items() + ctx);
        } else {
            assertEquals(ref.items(), st.items(), "streaming vs reference" + ctx);
        }
        return ref.items() == null ? 0 : ref.items().size();
    }

    static int check(String xml, String query) throws Exception {
        return check(xml, query, QueryOptions.defaults(), Bindings.none());
    }

    static final String D = "<r xmlns:xsi='" + ReferenceEvaluator.XSI + "' xmlns:n='urn:n'>"
            + "<a k='1' v='x'><b>10</b><b>2.50</b><c>abc</c></a>"
            + "<a k='2'><b>-0</b><c/></a>"
            + "<a k='3'><b xsi:nil='true'/><c>  7 </c><d><b>1</b></d></a>"
            + "<a k='04' v=''><b>1.0</b><b>1.00</b><c>x<![CDATA[y]]>z</c></a>"
            + "<n:a k='5'><n:b>5</n:b><b>6</b></n:a>"
            + "<a k='6'><b>été</b><c>𝄞</c><c></c></a>"
            + "<a k='7'><a k='8'><b>3</b></a><b>4</b></a>"
            + "</r>";

    @Test
    void semanticsCases() throws Exception {
        String[] qs = {
            "/r/a/@k", "//a/@k", "/r/a[@k = '1']/b", "/r/a[@k = 1]/b", "/r/a[@k = 4]/@k", "/r/a[@k = '04']/@k",
            "/r/a[b > 5]/@k", "/r/a[b = 1]/@k", "/r/a[b = '1.0']/@k", "/r/a[b != 10]/@k", "/r/a[not(b > 5)]/@k",
            "/r/a[exists(b)]/@k", "/r/a[not(exists(v))]/@k", "/r/a[exists(@v)]/@k", "/r/a[@v = '']/@k", "/r/a[isNull(b)]/@k",
            "/r/a[c = '']/@k", "/r/a[c = 7]/@k", "/r/a[c = '  7 ']/@k", "/r/a[c = 'xyz']/@k", "/r/a/c/text()", "/r/a[c > 'b']/@k",
            "/r/a[c < 'é']/@k", "/r/a[c > '']/@k", "/r/a[startsWith(c, 'a')]/@k", "/r/a[contains(c, 'y')]/@k",
            "/r/a[endsWith(c, 'z')]/@k", "/r/a[length(c) = 1]/@k", "/r/a[length(c) >= 3]/@k", "/r/a[d > 0]/@k", "/r/a[d/b = 1]/@k",
            "/r/a/d/b", "/r/a/b", "//b", "//a//b", "/r/a[b + 1 > 3]/@k", "/r/a[c * 2 = 14]/@k", "/r/a[round(c, 0, HALF_UP) = 7]/@k",
            "/r/a[divide(c, 2, 1, HALF_EVEN) = 3.5]/@k", "/r/n:a/n:b", "/r/n:a/b", "/r/*[@k = 5]/@k", "/r/n:*/@k", "//*[@k > 6]/@k",
            "/r/a[@k > 6]/a/b", "//a[@k = 8]/b", "/r/a[b = 3 or b = 4]/@k", "/r/a[a/@k = 8]/@k", "/r/a[(b > 1 and c = 'abc') or @k = 2]/@k",
            "/r/a[. = 'x']/@k", "/r/a/c[. = 'abc']", "/r/a/c[text() = 'x']", "/r/a[@k = '1'][b = 10]/c", "/r/a[-0 = b]/@k",
            "/r/a[b - 1 = -1]/@k", "//a/b[. > 2]", "/r/a/b[. = 1]",
        };
        int results = 0;
        for (String q : qs) {
            results += check(D, q);
            results += check(D, q, QueryOptions.defaults().strictTypes(), Bindings.none());
        }
        assertTrue(results > 100, "cases produced results: " + results);
    }

    /** Divergences found by the random differential before the first commit; each failed before its fix. */
    @Test
    void regressions() throws Exception {
        QueryOptions strict = QueryOptions.defaults().strictTypes();
        String x = " xmlns:xsi='" + ReferenceEvaluator.XSI + "' xmlns:n='urn:n'";
        // Nil takes precedence over complex for an element value
        assertEquals(1, check("<r" + x + "><a><b xsi:nil='true'><c/></b></a></r>", "//a//b"));
        // A strict type error inside an element excluded by an enclosing predicate is not raised
        check("<r" + x + "><b>2<a/></b></r>", "/r[n:c = 100]/b[not(length(.) > 3)]", strict, Bindings.none());
        // Strict mode checks every value, not only up to the first satisfying one
        check("<r" + x + "><x><c k='1'/><a>1</a><a><z/></a></x></r>", "/r/x[c/@k = a]/@k", strict, Bindings.none());
        check("<r" + x + "><x><a>1</a><a><z/></a></x></r>", "/r/x[a = 1]/a", strict, Bindings.none());
        // A candidate's captured values are not overwritten after an inner candidate is released
        assertEquals(0, check("<r><c><b k='1'><x>1</x>5.<a>.5</a></b></c></r>", "/r/c//*[((. = '' and @k != '1') or x != '1')]/text()"));
    }

    @Test
    void variables() throws Exception {
        QueryOptions o = QueryOptions.defaults().withVariables(Variables.none().decimal("min").string("s").bool("f"));
        Bindings b = Bindings.none().with("min", new BigDecimal("2.5")).with("s", "abc").with("f", true);
        check(D, "/r/a[b >= $min and ($f = (c = $s) or @k = 2)]/@k", o, b);
        QueryPlan p = Query.compile("/r/a[b >= $min]/@k", NS, o);
        for (Bindings bad : List.of(Bindings.none(), Bindings.none().with("min", "x").with("s", "a").with("f", true),
                Bindings.none().with("min", 1).with("s", "a").with("f", true).with("extra", 2),
                Bindings.none().with("min", 1).with("s", "\uD800").with("f", true))) {
            XmlException e = org.junit.jupiter.api.Assertions.assertThrows(XmlException.class,
                    () -> p.stream(ENGINE, XmlSource.bytes(D.getBytes(StandardCharsets.UTF_8)), bad, v -> { }));
            assertEquals(XmlErrorCode.QUERY_VARIABLE, e.code());
        }
        // The shared contract bounds decimal scale and magnitude, and string length, before any expansion
        for (BigDecimal huge : List.of(new BigDecimal("1E-999999999"), new BigDecimal("1E+999999999"))) {
            XmlException e = org.junit.jupiter.api.Assertions.assertThrows(XmlException.class, () -> p.stream(ENGINE, XmlSource.bytes(
                    D.getBytes(StandardCharsets.UTF_8)), Bindings.none().with("min", huge).with("s", "a").with("f", true), v -> { }));
            assertEquals(XmlErrorCode.QUERY_LIMIT, e.code());
        }
        XmlException big = org.junit.jupiter.api.Assertions.assertThrows(XmlException.class, () -> p.stream(ENGINE, XmlSource.bytes(
                D.getBytes(StandardCharsets.UTF_8)), Bindings.none().with("min", 1).with("s", "x".repeat(70_000)).with("f", true), v -> { }));
        assertEquals(XmlErrorCode.QUERY_LIMIT, big.code());
    }

    @Test
    void runtimeErrorsAgree() throws Exception {
        // cardinality (arithmetic over two values), division by zero, inexact UNNECESSARY rounding, strict mismatch
        String[] qs = {"/r/a[b + 1 > 0]/@k", "/r/a[divide(b, 0, 2, HALF_UP) > 1]/@k", "/r/a[round(b, 0, UNNECESSARY) = 3]/@k",
            "/r/a[length(b) = 1]/@k", "/r/a[startsWith(c, b)]/@k"};
        for (String q : qs) {
            check(D, q);
        }
        assertEquals(XmlErrorCode.QUERY_TYPE_ERROR, stream(Query.compile("/r/a[c > 1]/@k", NS, QueryOptions.defaults().strictTypes()),
                D.getBytes(StandardCharsets.UTF_8), Bindings.none()).error());
    }


    static final String[] VALUES = {"1", "2", "10", "2.50", "-0", "0", "abc", "", " 7 ", "x y", "été", "𝄞", "2.5", "100", "a&amp;b",
        "1e5", ".5", "5."};
    static final String[] NAMES = {"a", "b", "c", "x"};

    static String doc(SplittableRandom r) {
        StringBuilder b = new StringBuilder("<r xmlns:xsi='" + ReferenceEvaluator.XSI + "' xmlns:n='urn:n'>");
        int top = 1 + r.nextInt(5);
        for (int i = 0; i < top; i++) {
            element(r, b, 1);
        }
        return b.append("</r>").toString();
    }

    /** Wide documents (up to 11 children, whitespace between them): subtrees exceed the postings threshold. */
    static boolean wide;

    static void element(SplittableRandom r, StringBuilder b, int depth) {
        String name = (r.nextInt(8) == 0 ? "n:" : "") + NAMES[r.nextInt(NAMES.length)];
        b.append('<').append(name);
        if (r.nextInt(3) > 0) {
            b.append(" k='").append(VALUES[r.nextInt(VALUES.length)]).append('\'');
        }
        if (r.nextInt(4) == 0) {
            b.append(" v='").append(VALUES[r.nextInt(VALUES.length)]).append('\'');
        }
        boolean nil = r.nextInt(10) == 0;
        if (nil) {
            b.append(" xsi:nil='").append(r.nextBoolean() ? "true" : "false").append('\'');
        }
        b.append('>');
        int kids = depth >= 4 ? 0 : r.nextInt(wide ? 12 : 4);
        if (kids == 0 || r.nextInt(6) == 0) {
            String v = VALUES[r.nextInt(VALUES.length)];
            b.append(r.nextInt(8) == 0 ? "<![CDATA[" + v.replace("&amp;", "&") + "]]>" : v);
        }
        for (int i = 0; i < kids; i++) {
            if (wide) {
                b.append("\n  ");
            }
            element(r, b, depth + 1);
            if (r.nextInt(8) == 0) {
                b.append(VALUES[r.nextInt(VALUES.length)]);
            }
        }
        b.append("</").append(name).append('>');
    }

    static String nameTest(SplittableRandom r) {
        return switch (r.nextInt(10)) {
            case 0 -> "*";
            case 1 -> "n:" + NAMES[r.nextInt(NAMES.length)];
            case 2 -> "n:*";
            default -> NAMES[r.nextInt(NAMES.length)];
        };
    }

    static String valuePath(SplittableRandom r) {
        return switch (r.nextInt(9)) {
            case 0 -> "@k";
            case 1 -> "@v";
            case 2 -> ".";
            case 3 -> "text()";
            case 4 -> nameTest(r) + "/@k";
            case 5 -> nameTest(r) + "/" + nameTest(r);
            default -> nameTest(r);
        };
    }

    static String literal(SplittableRandom r) {
        return switch (r.nextInt(8)) {
            case 0 -> "'abc'";
            case 1 -> "''";
            case 2 -> "2.5";
            case 3 -> "-0";
            case 4 -> "'1'";
            case 5 -> "100";
            case 6 -> "'x y'";
            default -> String.valueOf(r.nextInt(12));
        };
    }

    static String expr(SplittableRandom r, int depth) {
        if (depth > 1 || r.nextInt(3) > 0) {
            String[] ops = {"=", "!=", "<", "<=", ">", ">="};
            return switch (r.nextInt(12)) {
                case 0 -> "exists(" + valuePath(r) + ")";
                case 1 -> "isNull(" + valuePath(r) + ")";
                case 2 -> "startsWith(" + valuePath(r) + ", 'a')";
                case 3 -> "contains(" + valuePath(r) + ", " + (r.nextBoolean() ? "'b'" : valuePath(r)) + ")";
                case 4 -> "length(" + valuePath(r) + ") " + ops[r.nextInt(6)] + " " + r.nextInt(4);
                case 5 -> valuePath(r) + " + 1 " + ops[r.nextInt(6)] + " " + r.nextInt(12);
                case 6 -> "round(" + valuePath(r) + ", 0, HALF_UP) = " + r.nextInt(12);
                case 7 -> valuePath(r) + " " + ops[r.nextInt(6)] + " " + valuePath(r);
                default -> valuePath(r) + " " + ops[r.nextInt(6)] + " " + literal(r);
            };
        }
        return switch (r.nextInt(3)) {
            case 0 -> "not(" + expr(r, depth + 1) + ")";
            case 1 -> "(" + expr(r, depth + 1) + " and " + expr(r, depth + 1) + ")";
            default -> "(" + expr(r, depth + 1) + " or " + expr(r, depth + 1) + ")";
        };
    }

    static String query(SplittableRandom r) {
        StringBuilder q = new StringBuilder();
        int steps = 1 + r.nextInt(3);
        for (int i = 0; i < steps; i++) {
            boolean desc = r.nextInt(3) == 0;
            q.append(desc ? "//" : "/");
            q.append(i == 0 && !desc ? "r" : nameTest(r));
            if (r.nextInt(3) == 0) {
                q.append('[').append(expr(r, 0)).append(']');
            }
        }
        switch (r.nextInt(4)) {
            case 0 -> q.append("/@k");
            case 1 -> q.append("/text()");
            default -> {
            }
        }
        return q.toString();
    }

    /**
     * The index's postings path for exact-name child steps (subtrees over IndexData.POSTINGS_CHILD_THRESHOLD nodes,
     * nested same-name elements, candidates out of document order under //) agrees with streaming and the DOM
     * reference.
     */
    @Test
    void wideDocumentsUsePostings() throws Exception {
        SplittableRandom r = new SplittableRandom(Long.getLong("xmlith.querySeed", 5202));
        long results = 0;
        int queries = 0;
        // wide documents exceed the default 64 predicate values per element (a resource limit): raise it so the
        // comparison is about semantics
        QueryOptions o = QueryOptions.defaults().withLimits(QueryLimits.defaults().withMaxPredicateValues(1 << 20));
        wide = true;
        try {
            for (int i = 0; i < 600; i++) {
                String xml = doc(r);
                for (int k = 0; k < 4; k++) {
                    String q = query(r);
                    QueryPlan p;
                    try {
                        p = Query.compile(q, NS, o);
                    } catch (XmlException e) {
                        continue;
                    }
                    queries++;
                    results += check(xml, q, o, Bindings.none());
                }
            }
        } finally {
            wide = false;
        }
        assertTrue(queries > 1500 && results > 5000, "queries=" + queries + " results=" + results);
    }

    @Test
    void randomDifferential() throws Exception {
        long seed = Long.getLong("xmlith.querySeed", 5101);
        long secs = Long.getLong("xmlith.fuzzSeconds", 0);
        int iterations = secs > 0 ? Integer.MAX_VALUE : 3000;
        long deadline = System.nanoTime() + secs * 1_000_000_000L;
        SplittableRandom r = new SplittableRandom(seed);
        long queries = 0;
        long results = 0;
        long compileErrors = 0;
        long indexRequired = 0;
        for (int i = 0; i < iterations; i++) {
            if (secs > 0 && System.nanoTime() > deadline) {
                break;
            }
            String xml = doc(r);
            for (int k = 0; k < 4; k++) {
                String q = query(r);
                QueryOptions o = r.nextInt(5) == 0 ? QueryOptions.defaults().strictTypes() : QueryOptions.defaults();
                QueryPlan p;
                try {
                    p = Query.compile(q, NS, o);
                } catch (XmlException e) {
                    compileErrors++;
                    assertTrue(e.code().name().startsWith("QUERY_"), q + " -> " + e.code());
                    continue;
                }
                if (p.strategy() == Strategy.INDEX_REQUIRED) {
                    indexRequired++;
                }
                queries++;
                results += check(xml, q, o, Bindings.none());
            }
        }
        String summary = "target=queryDifferential seed=" + seed + " queries=" + queries + " results=" + results + " compileErrors="
                + compileErrors + " indexRequired=" + indexRequired + " failures=0";
        Path out = Path.of("target/fuzz");
        Files.createDirectories(out);
        Files.writeString(out.resolve(secs > 0 ? "timed-query.txt" : "property-query.txt"), summary + "\n");
        System.out.println(summary);
        assertTrue(queries > 1000 || secs > 0, summary);
    }
}
