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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.PathExpr;
import io.github.xmlith.project.Record;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;
import io.github.xmlith.testkit.ChunkedInputStream;

/**
 * Exact range checks of integral constants, projection storage accounting on every input path, and release of every
 * reservation on completion, close and failure.
 */
class ProjectionHardeningTest {
    static final Namespaces NONE = Namespaces.of();

    static RecordPlan.Builder plan() {
        return RecordPlan.builder(NONE).records("/r/x");
    }

    static XmlEngine engine(Function<XmlLimits.Builder, XmlLimits.Builder> f) {
        return XmlEngine.builder().limits(f.apply(XmlLimits.builder()).build()).build();
    }

    static List<String> run(RecordPlan p, XmlEngine e, XmlSource src) {
        List<String> out = new ArrayList<>();
        try (RecordReader r = p.open(e, src)) {
            while (r.next()) {
                out.add(r.record().toString());
            }
        }
        return out;
    }

    static List<XmlSource> sources(String doc) {
        byte[] b = Xml.utf8(doc);
        return List.of(XmlSource.bytes(b), XmlSource.inputStream(new ChunkedInputStream(b, 1), true),
                XmlSource.inputStream(new ChunkedInputStream(b, 7), true), XmlSource.inputStream(new ChunkedInputStream(b, 64), true),
                XmlSource.bytes(doc.getBytes(StandardCharsets.UTF_16)), XmlSource.reader(new StringReader(doc), true));
    }

    static String values(String field, long... vs) {
        StringBuilder sb = new StringBuilder("<r>");
        for (long v : vs) {
            sb.append("<x><").append(field).append('>').append(v).append("</").append(field).append("></x>");
        }
        return sb.append("</r>").toString();
    }


    @Test
    void integralConstantsAreRangeCheckedExactly() {
        Function<Object, RecordPlan.Builder> lng = k -> plan().field(Field.of("v", "v", FieldType.LONG)).filter(Filter.eq("v", k));
        Function<Object, RecordPlan.Builder> in = k -> plan().field(Field.of("v", "v", FieldType.INT)).filter(Filter.eq("v", k));
        BigInteger maxL = BigInteger.valueOf(Long.MAX_VALUE);
        BigInteger minL = BigInteger.valueOf(Long.MIN_VALUE);
        lng.apply(maxL).build();
        lng.apply(minL).build();
        lng.apply((byte) 1).build();
        lng.apply((short) 1).build();
        lng.apply(1).build();
        for (Object bad : new Object[] {maxL.add(BigInteger.ONE), minL.subtract(BigInteger.ONE), BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE),
            BigInteger.ONE.shiftLeft(64).negate()}) {
            assertTrue(assertThrows(IllegalArgumentException.class, () -> lng.apply(bad).build()).getMessage().contains("out of range"));
        }
        in.apply(Integer.MAX_VALUE).build();
        in.apply((long) Integer.MIN_VALUE).build();
        in.apply(BigInteger.valueOf(Integer.MAX_VALUE)).build();
        for (Object bad : new Object[] {Integer.MAX_VALUE + 1L, Integer.MIN_VALUE - 1L, BigInteger.valueOf(Integer.MAX_VALUE).add(BigInteger.ONE), Long.MAX_VALUE}) {
            assertTrue(assertThrows(IllegalArgumentException.class, () -> in.apply(bad).build()).getMessage().contains("out of range"));
        }
        // incompatible numeric types are rejected, never coerced
        for (Object bad : new Object[] {new BigDecimal("1"), 1.0d, 1.0f, new AtomicLong(1), "1", Boolean.TRUE}) {
            assertThrows(IllegalArgumentException.class, () -> lng.apply(bad).build(), bad.getClass().getName());
            assertThrows(IllegalArgumentException.class, () -> in.apply(bad).build(), bad.getClass().getName());
        }
    }

    @Test
    void arbitraryBigIntegersAcceptedIffInRange() {
        Random rnd = new Random(9);
        BigInteger maxL = BigInteger.valueOf(Long.MAX_VALUE);
        BigInteger minL = BigInteger.valueOf(Long.MIN_VALUE);
        for (int i = 0; i < 2000; i++) {
            BigInteger k = new BigInteger(1 + rnd.nextInt(80), rnd);
            if (rnd.nextBoolean()) {
                k = k.negate();
            }
            boolean inRange = k.compareTo(minL) >= 0 && k.compareTo(maxL) <= 0;
            BigInteger kk = k;
            RecordPlan.Builder b = plan().field(Field.of("v", "v", FieldType.LONG)).filter(Filter.ge("v", kk));
            if (inRange) {
                b.build();
            } else {
                assertThrows(IllegalArgumentException.class, b::build, k.toString());
            }
        }
    }

    @Test
    void everyOperatorAgreesWithExactArithmetic() {
        long[] vals = {Long.MIN_VALUE, Long.MIN_VALUE + 1, -1, 0, 1, Long.MAX_VALUE - 1, Long.MAX_VALUE};
        String doc = values("v", vals);
        Object[] constants = {Long.MIN_VALUE, -1L, 0, (short) 1, BigInteger.valueOf(Long.MAX_VALUE), BigInteger.valueOf(Long.MAX_VALUE - 1)};
        for (Filter.Op op : Filter.Op.values()) {
            for (Object k : constants) {
                long kv = ((Number) k).longValue();
                List<String> expected = new ArrayList<>();
                for (long v : vals) {
                    int c = Long.compare(v, kv);
                    boolean pass = switch (op) {
                        case EQ -> c == 0;
                        case NE -> c != 0;
                        case LT -> c < 0;
                        case LE -> c <= 0;
                        case GT -> c > 0;
                        case GE -> c >= 0;
                    };
                    if (pass) {
                        expected.add("Record{v=" + v + "}");
                    }
                }
                RecordPlan p = plan().field(Field.of("v", "v", FieldType.LONG)).filter(new Filter.Compare("v", op, k)).build();
                assertEquals(expected, run(p, Xml.ENGINE, XmlSource.bytes(Xml.utf8(doc))), op + " " + k);
            }
        }
        // INT fields with the same constants at the int boundaries
        String ints = values("v", Integer.MIN_VALUE, 0, Integer.MAX_VALUE);
        RecordPlan p = plan().field(Field.of("v", "v", FieldType.INT)).filter(Filter.ge("v", BigInteger.valueOf(Integer.MAX_VALUE))).build();
        assertEquals(List.of("Record{v=" + Integer.MAX_VALUE + "}"), run(p, Xml.ENGINE, XmlSource.bytes(Xml.utf8(ints))));
    }

    @Test
    void auditOfDecimalDoubleStringAndTemporalSemantics() {
        // DECIMAL: exact, scale-insensitive equality; negative-scale and > 18-digit constants
        String dec = "<r><x><v>1000.0</v></x><x><v>123456789012345678901234567890.5</v></x><x><v>-0.00</v></x></r>";
        Function<Filter, List<String>> d = f -> run(plan().field(Field.of("v", "v", FieldType.DECIMAL)).filter(f).build(), Xml.ENGINE,
                XmlSource.bytes(Xml.utf8(dec)));
        assertEquals(List.of("Record{v=1000.0}"), d.apply(Filter.eq("v", new BigDecimal("1E+3"))));
        assertEquals(List.of("Record{v=123456789012345678901234567890.5}"),
                d.apply(Filter.gt("v", new BigInteger("123456789012345678901234567890"))));
        assertEquals(List.of("Record{v=0.00}"), d.apply(Filter.eq("v", 0))); // BigDecimal has no negative zero
        assertThrows(IllegalArgumentException.class, () -> d.apply(Filter.eq("v", 1.5d)), "double is not a DECIMAL constant");
        // DOUBLE: only exactly representable integral constants; NaN compares unordered; -0.0 == 0.0
        Function<Object, RecordPlan.Builder> dbl = k -> plan().field(Field.of("v", "v", FieldType.DOUBLE)).filter(Filter.eq("v", k));
        dbl.apply(1L << 53).build();
        assertThrows(IllegalArgumentException.class, () -> dbl.apply((1L << 53) + 1).build());
        assertThrows(IllegalArgumentException.class, () -> dbl.apply(Long.MAX_VALUE).build());
        assertThrows(IllegalArgumentException.class, () -> dbl.apply(new BigDecimal("1")).build());
        String dd = "<r><x><v>NaN</v></x><x><v>-0</v></x><x><v>9007199254740992</v></x></r>";
        Function<Filter, List<String>> dq = f -> run(plan().field(Field.of("v", "v", FieldType.DOUBLE)).filter(f).build(), Xml.ENGINE,
                XmlSource.bytes(Xml.utf8(dd)));
        assertEquals(List.of("Record{v=-0.0}"), dq.apply(Filter.eq("v", 0.0d)));
        assertEquals(List.of("Record{v=9.007199254740992E15}"), dq.apply(Filter.eq("v", 1L << 53)));
        assertEquals(List.of("Record{v=NaN}", "Record{v=9.007199254740992E15}"), dq.apply(Filter.ne("v", 0.0d)));
        assertEquals(List.of(), dq.apply(Filter.eq("v", Double.NaN)));
        // STRING: Unicode code point order (UTF-8 byte order), not UTF-16 String.compareTo order
        String ss = "<r><x><v>�</v></x><x><v>😀</v></x></r>";
        assertTrue("😀".compareTo("�") < 0, "UTF-16 order differs");
        assertEquals(List.of("Record{v=😀}"), run(plan().field(Field.of("v", "v", FieldType.STRING))
                .filter(Filter.gt("v", "�")).build(), Xml.ENGINE, XmlSource.bytes(Xml.utf8(ss))));
        assertThrows(IllegalArgumentException.class, () -> plan().field(Field.of("v", "v", FieldType.STRING)).filter(Filter.eq("v", 1)).build());
        // OFFSET_DATE_TIME: instant order; EQ means the same instant
        String ts = "<r><x><v>2026-01-01T10:00:00+01:00</v></x></r>";
        assertEquals(1, run(plan().field(Field.of("v", "v", FieldType.OFFSET_DATE_TIME))
                .filter(Filter.eq("v", OffsetDateTime.parse("2026-01-01T09:00:00Z"))).build(), Xml.ENGINE, XmlSource.bytes(Xml.utf8(ts))).size());
        assertThrows(IllegalArgumentException.class, () -> plan().field(Field.of("v", "v", FieldType.DATE)).filter(Filter.eq("v", "2026-01-01")).build());
    }


    static String twoFields(int len) {
        String v = "a".repeat(len);
        return "<r><x><a>" + v + "</a><b>" + v + "</b></x></r>";
    }

    static RecordPlan twoStrings() {
        return plan().field(Field.of("a", "a", FieldType.STRING)).field(Field.of("b", "b", FieldType.STRING)).build();
    }

    /** Opens the reader over a fresh (non-session) cursor so the budget stays inspectable after completion. */
    static long budgetUsedAfter(RecordPlan p, XmlEngine e, XmlSource src, int records, boolean closeEarly) {
        XmlCursor c = e.open(src);
        CursorImpl ci = (CursorImpl) c;
        RecordReader r = p.open(c);
        try {
            for (int i = 0; i < records && r.next(); i++) {
                r.record().toString();
            }
            if (!closeEarly) {
                while (r.next()) {
                    // drain
                }
            }
        } finally {
            r.close();
        }
        return ci.parser().memoryBudget().used();
    }

    @Test
    void projectionStorageCountsAgainstTheSharedLimitOnEveryInputPath() {
        XmlEngine small = engine(b -> b.maxWorkingMemoryBytes(131_072));
        for (XmlSource src : sources(twoFields(1 << 20))) {
            XmlException e = assertThrows(XmlException.class, () -> run(twoStrings(), small, src), src.toString());
            assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, e.code());
            assertEquals(131_072, e.limit());
        }
        // just under: a 16 KiB pair fits in the same budget
        assertEquals(1, run(twoStrings(), small, XmlSource.bytes(Xml.utf8(twoFields(16 * 1024)))).size());
    }

    @Test
    void separateKernelProjectionAndCombinedHighWater() {
        byte[] doc = Xml.utf8(twoFields(1 << 20));
        try (RecordReader r = twoStrings().open(Xml.ENGINE, XmlSource.bytes(doc))) {
            assertTrue(r.next());
            assertEquals(1 << 20, r.record().getString("b").length());
            assertFalse(r.next());
            long k = r.kernelMemoryHighWater();
            long p = r.projectionMemoryHighWater();
            long all = r.workingMemoryHighWater();
            assertTrue(p >= 2L << 20, "both values are held in the arena: " + p);
            assertTrue(k > 0 && k < p, "kernel " + k);
            assertTrue(all >= p && all >= k && all <= k + p, all + " vs " + k + " + " + p);
            assertTrue(all <= XmlLimits.secureDefaults().maxWorkingMemoryBytes());
        }
        // repeated values: lists and boxed elements are accounted
        StringBuilder sb = new StringBuilder("<r><x>");
        for (int i = 0; i < 1000; i++) {
            sb.append("<v>").append(i).append("</v>");
        }
        try (RecordReader r = plan().field(Field.of("v", "v", FieldType.LONG).repeated(1000)).build()
                .open(Xml.ENGINE, XmlSource.bytes(Xml.utf8(sb.append("</x></r>").toString())))) {
            assertTrue(r.next());
            assertEquals(1000, r.record().getList("v").size());
            assertTrue(r.projectionMemoryHighWater() >= 1000 * (24 + 8), "" + r.projectionMemoryHighWater());
        }
    }

    @Test
    void everythingIsReleasedOnCompletionCloseAndFailure() {
        String ok = "<r><x><a>1</a><b>2</b></x><x><a>3</a><b>4</b></x></r>";
        for (Function<String, XmlSource> f : List.<Function<String, XmlSource>>of(s -> XmlSource.bytes(Xml.utf8(s)),
                s -> XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(s), 3), true))) {
            assertEquals(0, budgetUsedAfter(twoStrings(), Xml.ENGINE, f.apply(ok), Integer.MAX_VALUE, false), "completion");
            assertEquals(0, budgetUsedAfter(twoStrings(), Xml.ENGINE, f.apply(ok), 1, true), "early close");
            assertThrows(XmlException.class, () -> budgetUsedAfter(twoStrings(), Xml.ENGINE, f.apply("<r><x><a>1</a></x><x><a></b></x></r>"),
                    Integer.MAX_VALUE, false));
        }
        // failure: the partition is released before the workspace goes back to a session, which stays usable
        try (XmlSession s = engine(b -> b.maxWorkingMemoryBytes(131_072)).newSession()) {
            for (int i = 0; i < 3; i++) {
                XmlException e = assertThrows(XmlException.class, () -> {
                    try (RecordReader r = twoStrings().open(s, XmlSource.bytes(Xml.utf8(twoFields(1 << 20))))) {
                        while (r.next()) {
                            // drain
                        }
                    }
                });
                assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, e.code());
                try (RecordReader r = twoStrings().open(s, XmlSource.bytes(Xml.utf8(ok)))) {
                    assertTrue(r.next());
                    assertEquals("Record{a=1, b=2}", r.record().toString());
                    Record rec = r.record();
                    assertTrue(r.next());
                    assertFalse(r.next());
                    assertThrows(IllegalStateException.class, () -> rec.getString("a"), "the record ended with the reader");
                    assertTrue(r.workingMemoryHighWater() < 131_072);
                }
            }
        }
    }

    @Test
    void failedReservationAtOpenClosesTheCursorAndReleases() {
        // a plan with 4096 fields needs more fixed projection state than a 64 KiB budget holds
        RecordPlan.Builder b = plan();
        for (int i = 0; i < 4096; i++) {
            b.field(Field.of("f" + i, "f" + i, FieldType.LONG));
        }
        RecordPlan big = b.build();
        XmlEngine tiny = engine(l -> l.maxWorkingMemoryBytes(64 * 1024));
        XmlCursor c = tiny.open(XmlSource.bytes(Xml.utf8("<r/>")));
        XmlException e = assertThrows(XmlException.class, () -> big.open(c));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, e.code());
        assertEquals(0, ((CursorImpl) c).parser().memoryBudget().used());
        assertThrows(IllegalStateException.class, c::next, "the cursor was closed");
    }


    static XmlException recordFailure(RecordPlan p, XmlEngine e, XmlSource s) {
        XmlException x = assertThrows(XmlException.class, () -> run(p, e, s));
        assertEquals(XmlErrorCode.RECORD_SIZE_LIMIT, x.code(), x.getMessage());
        return x;
    }

    @Test
    void exactBoundaryOnEveryInputPath() {
        String doc = "<r><x><v>ab</v></x><x/></r>"; // records: "<x><v>ab</v></x>" = 16 bytes, "<x/>" = 4 bytes
        RecordPlan p = plan().field(Field.of("v", "v", FieldType.STRING)).build();
        for (XmlSource s : sources(doc)) {
            assertEquals(2, run(p, engine(b -> b.maxRecordBytes(16)), s).size(), s.toString());
        }
        for (XmlSource s : sources(doc)) {
            assertEquals(15, recordFailure(p, engine(b -> b.maxRecordBytes(15)), s).limit());
        }
        String empty = "<r><x/></r>";
        assertEquals(1, run(p, engine(b -> b.maxRecordBytes(4)), XmlSource.bytes(Xml.utf8(empty))).size());
        recordFailure(p, engine(b -> b.maxRecordBytes(3)), XmlSource.bytes(Xml.utf8(empty)));
        // the start tag counts (attributes)
        recordFailure(p, engine(b -> b.maxRecordBytes(64)), XmlSource.bytes(Xml.utf8("<r><x a='" + "z".repeat(80) + "'/></r>")));
    }

    @Test
    void appliesToFilteredOutUnselectedAndNestedContent() {
        XmlEngine e = engine(b -> b.maxRecordBytes(200));
        String pad = "<skip><deep>" + "q".repeat(300) + "</deep></skip>";
        RecordPlan p = plan().field(Field.of("v", "v", FieldType.LONG)).build();
        // unselected content inside the record
        recordFailure(p, e, XmlSource.bytes(Xml.utf8("<r><x><v>1</v>" + pad + "</x></r>")));
        // filtered-out record
        RecordPlan filtered = plan().field(Field.of("v", "v", FieldType.LONG)).filter(Filter.eq("v", 2L)).build();
        recordFailure(filtered, e, XmlSource.bytes(Xml.utf8("<r><x><v>1</v>" + pad + "</x></r>")));
        // nested selected path
        RecordPlan nested = plan().field(Field.of("n", "a/b", FieldType.STRING)).build();
        recordFailure(nested, e, XmlSource.bytes(Xml.utf8("<r><x><a><b>" + "n".repeat(300) + "</b></a></x></r>")));
        // content outside records is not limited by maxRecordBytes
        assertEquals(1, run(p, e, XmlSource.bytes(Xml.utf8("<r>" + pad + pad + "<x><v>1</v></x></r>"))).size());
    }

    @Test
    void errorIsDeterministicAcrossChunkingAndCleansUp() {
        StringBuilder sb = new StringBuilder("<r><x>");
        for (int i = 0; i < 50; i++) {
            sb.append("<v>").append("0123456789".repeat(5)).append("</v>");
        }
        String doc = sb.append("</x></r>").toString();
        RecordPlan p = plan().field(Field.of("v", "v", FieldType.STRING).repeated(1000)).build();
        XmlEngine e = engine(b -> b.maxRecordBytes(1000));
        XmlLocation first = null;
        String msg = null;
        for (int chunk : new int[] {1, 7, 64, 4096}) {
            XmlException x = recordFailure(p, e, XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(doc), chunk), true));
            first = first == null ? x.location() : first;
            msg = msg == null ? x.getMessage() : msg;
            assertEquals(first, x.location(), "chunk " + chunk);
            assertEquals(msg, x.getMessage());
        }
        assertEquals(first, recordFailure(p, e, XmlSource.bytes(Xml.utf8(doc))).location());
        assertThrows(XmlException.class, () -> budgetUsedAfter(p, e, XmlSource.bytes(Xml.utf8(doc)), Integer.MAX_VALUE, false));
        XmlCursor c = e.open(XmlSource.bytes(Xml.utf8(doc)));
        RecordReader r = p.open(c);
        assertThrows(XmlException.class, r::next);
        assertEquals(0, ((CursorImpl) c).parser().memoryBudget().used(), "released after the limit error");
    }


    @Test
    void mixedPolicyConflictsAreCompileErrorsIncludingWildcards() {
        Field concat = Field.of("c", "m", FieldType.STRING).mixedContent(Field.Mixed.CONCAT_TEXT);
        Field star = Field.of("s", "*", FieldType.STRING);
        assertThrows(IllegalArgumentException.class, () -> plan().field(concat).field(star).build(), "named + wildcard overlap");
        assertThrows(IllegalArgumentException.class, () -> plan().field(star).field(concat).build(), "reversed");
        // same policy on one element, several types: each field converts independently
        RecordPlan p = plan().field(concat).field(Field.of("n", "m", FieldType.LONG).mixedContent(Field.Mixed.CONCAT_TEXT)).build();
        assertEquals(List.of("Record{c=123, n=123}"), run(p, Xml.ENGINE, XmlSource.bytes(Xml.utf8("<r><x><m>1<i>2<j/></i>3</m></x></r>"))));
        RecordPlan rej = plan().field(Field.of("a", "m", FieldType.STRING)).field(Field.of("b", "m", FieldType.LONG)).build();
        XmlException e = assertThrows(XmlException.class, () -> run(rej, Xml.ENGINE, XmlSource.bytes(Xml.utf8("<r><x><m>1<i/></m></x></r>"))));
        assertEquals(XmlErrorCode.PROJECTION_MIXED_CONTENT, e.code());
    }


    @Test
    void pathLimitBoundaries() {
        PathExpr.compile(String.join("/", Collections.nCopies(128, "a")), NONE);
        PathExpr.compile("/" + String.join("/", Collections.nCopies(128, "a")), NONE);
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile("/" + String.join("/", Collections.nCopies(129, "*")), NONE));
        PathExpr.compile("a".repeat(65_536), NONE);
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile("a".repeat(65_537), NONE));
        PathExpr.compile("é".repeat(32_768), NONE); // 65,536 UTF-8 bytes
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile("é".repeat(32_769), NONE));
    }

    @Test
    void filterAndFieldLimitBoundariesWithoutRecursion() {
        Function<Filter, RecordPlan.Builder> b = f -> plan().field(Field.of("v", "v", FieldType.LONG)).filter(f);
        Filter f = Filter.exists("v");
        for (int i = 1; i < 128; i++) {
            f = Filter.not(f);
        }
        b.apply(f).build(); // depth 128
        assertThrows(IllegalArgumentException.class, () -> b.apply(Filter.not(deep(128))).build()); // depth 129
        Filter huge = deep(200_000); // no StackOverflowError: the shape check is iterative
        assertThrows(IllegalArgumentException.class, () -> b.apply(huge).build());
        Filter[] wide = new Filter[4095];
        java.util.Arrays.fill(wide, Filter.exists("v"));
        b.apply(Filter.or(wide)).build(); // 4,096 nodes
        Filter[] wider = new Filter[4096];
        java.util.Arrays.fill(wider, Filter.exists("v"));
        assertThrows(IllegalArgumentException.class, () -> b.apply(Filter.or(wider)).build());
        RecordPlan.Builder many = plan();
        for (int i = 0; i <= 4096; i++) {
            many.field(Field.of("f" + i, "f" + i, FieldType.LONG));
        }
        assertThrows(IllegalArgumentException.class, many::build);
    }

    static Filter deep(int depth) {
        Filter f = Filter.exists("v");
        for (int i = 1; i < depth; i++) {
            f = Filter.not(f);
        }
        return f;
    }

    @Test
    void deepestSupportedFieldPathRunsAndPlansAreImmutable() {
        String path = String.join("/", Collections.nCopies(128, "a"));
        RecordPlan p = plan().field(Field.of("v", path, FieldType.STRING).required()).build();
        String doc = "<r><x>" + "<a>".repeat(128) + "deep" + "</a>".repeat(128) + "</x></r>";
        assertEquals(List.of("Record{v=deep}"), run(p, Xml.ENGINE, XmlSource.bytes(Xml.utf8(doc))));
        // builder changes after build() and caller list changes do not affect the plan
        List<Filter> any = new ArrayList<>(List.of(Filter.eq("v", 1L)));
        RecordPlan.Builder bld = plan().field(Field.of("v", "v", FieldType.LONG)).filter(new Filter.Or(any));
        RecordPlan built = bld.build();
        String before = built.explain();
        any.add(Filter.eq("v", 2L));
        bld.field(Field.of("w", "w", FieldType.LONG));
        assertEquals(before, built.explain());
        assertEquals(1, built.fields().size());
        assertThrows(UnsupportedOperationException.class, () -> built.fields().add(Field.of("z", "z", FieldType.LONG)));
        assertThrows(NullPointerException.class, () -> new Filter.And(java.util.Arrays.asList(Filter.exists("v"), null)));
    }


    static Object field(Object o, String name) throws Exception {
        java.lang.reflect.Field f = CursorImpl.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    @Test
    void endedSessionCursorsAndStaleViewsRetainNeitherSessionNorWorkspace() throws Exception {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            // completed
            XmlCursor done = s.open(XmlSource.bytes(Xml.utf8("<a>t</a>")));
            while (done.next() != XmlEvent.TEXT) {
                // to the text
            }
            ValueView stale = done.text();
            while (done.next() != XmlEvent.END_DOCUMENT) {
                // drain
            }
            // failed
            XmlCursor failed = s.open(XmlSource.bytes(Xml.utf8("<a></b>")));
            assertThrows(XmlException.class, () -> {
                while (failed.next() != XmlEvent.END_DOCUMENT) {
                    // drain
                }
            });
            // closed early
            XmlCursor closed = s.open(XmlSource.bytes(Xml.utf8("<a/>")));
            closed.next();
            closed.close();
            XmlCursor active = s.open(XmlSource.bytes(Xml.utf8("<b/>"))); // a later active document
            for (XmlCursor c : List.of(done, failed, closed)) {
                assertNull(field(c, "owner"), "session callback");
                assertNull(field(c, "p"), "workspace");
                assertNull(field(c, "auditParser"), "audit reference to the reused workspace");
                assertFalse(((CursorImpl) c).holdsWorkspace());
            }
            assertThrows(io.github.xmlith.StaleViewException.class, stale::asString);
            assertEquals(XmlEvent.START_DOCUMENT, active.next());
            active.close();
        }
    }


    @Test
    void namesFollowXmlNcNameProductions() {
        for (String ok : new String[] {"a-b.c·d", "_x", "À", "Ͱx", "、", "𐀀", "x̀ͯ", "t:Id"}) {
            PathExpr.compile(ok.equals("t:Id") ? "t:Id" : ok, ok.equals("t:Id") ? Namespaces.of("t", "urn:t") : NONE);
        }
        for (String bad : new String[] {"-a", ".a", "1a", "·a", "̀", "×", ";", "a￾", "\uDC00", "aª",
            " "}) {
            assertThrows(IllegalArgumentException.class, () -> PathExpr.compile(bad, NONE), bad);
        }
    }
}
