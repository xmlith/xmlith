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

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.PathExpr;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;

/**
 * Regression tests for projection compilation limits, working-memory accounting of projection storage, the default
 * record size limit, conflicting mixed-content policies and cursor completion.
 */
class ProjectionRegressionTest {
    static final Namespaces NONE = Namespaces.of();

    static RecordPlan.Builder plan() {
        return RecordPlan.builder(NONE).records("/r/x");
    }

    static int count(RecordPlan p, XmlEngine engine, byte[] doc) {
        int n = 0;
        try (RecordReader r = p.open(engine, XmlSource.bytes(doc))) {
            while (r.next()) {
                n++;
            }
        }
        return n;
    }

    /** A LONG field holding 1 matched eq(2^64 + 1) because the constant was narrowed with longValue(). */
    @Test
    void integralConstantOutsideLongIsRejectedAtCompileTime() {
        BigInteger big = BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE);
        RecordPlan.Builder b = plan().field(Field.of("v", "v", FieldType.LONG).required()).filter(Filter.eq("v", big));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, b::build,
                "an out-of-range constant must be rejected, not truncated (it matched the value 1)");
        assertTrue(e.getMessage().contains("range"), e.getMessage());
    }

    /** Two 1 MiB projected strings were extracted under a 128 KiB working-memory limit. */
    @Test
    void projectionStorageIsChargedToTheWorkingMemoryBudget() {
        XmlEngine engine = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(131_072).build()).build();
        String mib = "a".repeat(1 << 20);
        byte[] doc = Xml.utf8("<r><x><a>" + mib + "</a><b>" + mib + "</b></x></r>");
        RecordPlan p = plan().field(Field.of("a", "a", FieldType.STRING)).field(Field.of("b", "b", FieldType.STRING)).build();
        XmlException e = assertThrows(XmlException.class, () -> count(p, engine, doc));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, e.code());
    }

    /** A record of 17,000 repeated 1 KiB values (≈ 17.6 MB) was accepted despite the 16 MiB record limit. */
    @Test
    void recordSizeLimitDefaultsTo16MiB() {
        StringBuilder sb = new StringBuilder("<r><x>");
        String kib = "v".repeat(1024);
        for (int i = 0; i < 17_000; i++) {
            sb.append("<v>").append(kib).append("</v>");
        }
        byte[] doc = Xml.utf8(sb.append("</x></r>").toString());
        RecordPlan p = plan().field(Field.of("v", "v", FieldType.STRING).repeated(Integer.MAX_VALUE)).build();
        XmlException e = assertThrows(XmlException.class, () -> count(p, Xml.ENGINE, doc));
        assertEquals(XmlErrorCategory.LIMIT_EXCEEDED, e.category());
        assertEquals("RECORD_SIZE_LIMIT", e.code().name());
        assertEquals(16L * 1024 * 1024, e.limit());
    }

    /** CONCAT_TEXT and REJECT on the same element: the outcome depended on declaration order. */
    @Test
    void conflictingMixedPoliciesAreRejectedInEitherOrder() {
        Field concat = Field.of("c", "m", FieldType.STRING).mixedContent(Field.Mixed.CONCAT_TEXT);
        Field reject = Field.of("r", "m", FieldType.STRING);
        assertThrows(IllegalArgumentException.class, () -> plan().field(concat).field(reject).build());
        assertThrows(IllegalArgumentException.class, () -> plan().field(reject).field(concat).build());
    }

    /** Path steps, path length, filter depth and node count are compile-time limits. */
    @Test
    void compileLimitsAreEnforced() {
        String steps129 = String.join("/", java.util.Collections.nCopies(129, "a"));
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile(steps129, NONE));
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile("a".repeat(65_537), NONE));
        Filter deep = Filter.exists("v");
        for (int i = 0; i < 200; i++) {
            deep = Filter.not(deep);
        }
        Filter fdeep = deep;
        assertThrows(IllegalArgumentException.class,
                () -> plan().field(Field.of("v", "v", FieldType.LONG)).filter(fdeep).build());
        Filter[] wide = new Filter[5000];
        java.util.Arrays.fill(wide, Filter.exists("v"));
        assertThrows(IllegalArgumentException.class,
                () -> plan().field(Field.of("v", "v", FieldType.LONG)).filter(Filter.or(wide)).build());
    }

    /** A supported 100-step field path must not fail at run time on the fixed 64-entry node stack. */
    @Test
    void supportedDepthDoesNotFailAtRunTime() {
        String path = String.join("/", java.util.Collections.nCopies(100, "a"));
        RecordPlan p = plan().field(Field.of("v", path, FieldType.STRING).required()).build();
        String doc = "<r><x>" + "<a>".repeat(100) + "deep" + "</a>".repeat(100) + "</x></r>";
        assertEquals(1, count(p, Xml.ENGINE, Xml.utf8(doc)));
    }

    /** Mutable filter inputs are copied: changing the caller's list after build() does not change the plan. */
    @Test
    void filterListsAreDefensivelyCopied() {
        List<Filter> any = new ArrayList<>(List.of(Filter.eq("v", 1L)));
        Filter f = new Filter.Or(any);
        any.add(Filter.eq("v", 2L));
        assertEquals(1, ((Filter.Or) f).any().size(), "the filter must not observe later changes to the caller's list");
    }

    /** A completed session cursor kept the session callback (owner) reachable. */
    @Test
    void completedCursorDropsTheSessionCallback() throws Exception {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<a/>")));
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // drain
            }
            java.lang.reflect.Field owner = CursorImpl.class.getDeclaredField("owner");
            owner.setAccessible(true);
            assertNull(owner.get(c), "the lease ended: the cursor must not retain the session callback");
            c.close();
        }
    }

    /** PathExpr names follow XML NCName rules, not Java letter classes. */
    @Test
    void pathNamesUseXmlNameRules() {
        PathExpr.compile("x̀", NONE);       // U+0300 combining grave: NameChar, not a Java letter/digit
        PathExpr.compile("a‿", NONE);       // U+203F undertie: NameChar
        PathExpr.compile("⁰x", NONE);       // U+2070 superscript zero: NameStartChar, not a Java letter
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile("ª", NONE)); // a Java letter, not a NameStartChar
        assertThrows(IllegalArgumentException.class, () -> PathExpr.compile("a\uD800", NONE)); // unpaired surrogate
    }
}
