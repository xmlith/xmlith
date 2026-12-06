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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.project.Namespaces;

/** PathExpr v2 grammar, static typing, deterministic rejections and compile limits. */
class QueryCompilerTest {
    static final Namespaces NS = Namespaces.of("t", "urn:t");

    static XmlErrorCode code(String q) {
        return code(q, QueryOptions.defaults());
    }

    static XmlErrorCode code(String q, QueryOptions o) {
        return assertThrows(XmlException.class, () -> Query.compile(q, NS, o), q).code();
    }

    @Test
    void acceptsTheGrammar() {
        String[] ok = {"/a", "//a", "/a/b/@c", "/a//b/text()", "/t:a/t:*/*", "/a[@x = 'y']", "/a[b > 1.5 and not(c = 'x')]",
            "/a[exists(b/c/@d) or isNull(b)]", "/a[startsWith(b, 'x') and endsWith(@y, \"z\") and contains(., 'q')]",
            "/a[length(b) >= 2]", "/a[b + c * 2 - 1 > 0]", "/a[round(b, 2, HALF_EVEN) = 1.25]", "/a[divide(b, c, 4, DOWN) < 1]",
            "/a[b = 'it''s']", "/a[-1 < b]", "/a[(b = 1)]", "/a[b != c]", "/a[text() = 'x']", "/a[.  =  'x']", "/a[exists(b)][c = 1]", "/a[b > 'abc']",
            " / a / b ", "/a[b = '𝄞']", "/a[. = '']"};
        for (String q : ok) {
            QueryPlan p = Query.compile(q, NS);
            assertTrue(p.explain().contains("strategy: "), q);
        }
        assertEquals(Query.compile("/t:a[b=1]", NS).cacheKey(), Query.compile(" /t:a [ b = 1 ] ", NS).cacheKey(), "canonical identity");
    }

    @Test
    void rejectsDeterministically() {
        Object[][] cases = {
            {"a/b", XmlErrorCode.QUERY_INVALID}, {"", XmlErrorCode.QUERY_INVALID}, {"/", XmlErrorCode.QUERY_INVALID},
            {"/a/../b", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a/parent::b", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a/following-sibling::b", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a | /b", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a[1]", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a[last()]", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a[position() = 1]", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a[count(b) = 1]", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a[b div 2 = 1]", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a[b mod 2 = 1]", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a[b = 1e3]", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a (: c :)", XmlErrorCode.QUERY_UNSUPPORTED},
            {"//@x", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a//@x", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a/@*", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a[.//b = 1]", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a[//b = 1]", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a[b[c] = 1]", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a[-b > 1]", XmlErrorCode.QUERY_UNSUPPORTED},
            {"/a/name()", XmlErrorCode.QUERY_UNSUPPORTED}, {"/x:a", XmlErrorCode.QUERY_INVALID}, {"/a[$v = 1]", XmlErrorCode.QUERY_INVALID},
            {"/a[b]", XmlErrorCode.QUERY_INVALID}, {"/a[b and c = 1]", XmlErrorCode.QUERY_INVALID}, {"/a[not(b)]", XmlErrorCode.QUERY_INVALID},
            {"/a[b = 'x' = c]", XmlErrorCode.QUERY_INVALID}, {"/a[(b = 1]", XmlErrorCode.QUERY_INVALID}, {"/a[b = 1)]", XmlErrorCode.QUERY_INVALID},
            {"/a[b = 'abc' + 1]", XmlErrorCode.QUERY_INVALID}, {"/a[b > 'abc' + 0]", XmlErrorCode.QUERY_INVALID},
            {"/a[b = 'abc' and 1 > 'x']", XmlErrorCode.QUERY_INVALID},
            {"/a[(b = 1) = 2]", XmlErrorCode.QUERY_INVALID}, {"/a[round(b) = 1]", XmlErrorCode.QUERY_INVALID},
            {"/a[round(b, 2, SIDEWAYS) = 1]", XmlErrorCode.QUERY_INVALID}, {"/a[length(b, c) = 1]", XmlErrorCode.QUERY_INVALID},
            {"/a[b = 'x]", XmlErrorCode.QUERY_INVALID}, {"/a[b = '\uD800']", XmlErrorCode.QUERY_INVALID}, {"/a[b = 1.]", XmlErrorCode.QUERY_INVALID},
            {"/a b", XmlErrorCode.QUERY_INVALID}, {"/a = 1", XmlErrorCode.QUERY_UNSUPPORTED}, {"/a[b ! c]", XmlErrorCode.QUERY_INVALID},
        };
        for (Object[] c : cases) {
            assertEquals(c[1], code((String) c[0]), (String) c[0]);
        }
    }

    @Test
    void outermostWithPredicateOnSelectedStepIsRefused() {
        assertEquals(XmlErrorCode.QUERY_UNSUPPORTED, code("//a[b = 1]", QueryOptions.defaults().outermostOnly()));
    }

    @Test
    void compileLimits() {
        QueryLimits l = QueryLimits.defaults().withCompile(200, 4, 6, 20);
        QueryOptions o = QueryOptions.defaults().withLimits(l);
        assertEquals(XmlErrorCode.QUERY_LIMIT, code("/a/b/c/d/e", o));
        assertEquals(XmlErrorCode.QUERY_LIMIT, code("/a[" + "x".repeat(300) + " = 1]", o));
        assertEquals(XmlErrorCode.QUERY_LIMIT, code("/a[" + "(".repeat(10) + "b = 1" + ")".repeat(10) + "]", o));
        assertEquals(XmlErrorCode.QUERY_LIMIT, code("/a[b = 1 and c = 1 and d = 1 and e = 1 and f = 1 and g = 1 and h = 1]", o));
        // defaults: 64 KiB text, deep nesting refused without stack overflow
        String deep = "/a[" + "(".repeat(100_000) + "b = 1" + ")".repeat(100_000) + "]";
        assertEquals(XmlErrorCode.QUERY_LIMIT, code(deep));
        String deepNot = "/a[" + "not(".repeat(5000) + "b = 1" + ")".repeat(5000) + "]";
        assertEquals(XmlErrorCode.QUERY_LIMIT, code(deepNot));
        assertEquals(XmlErrorCode.QUERY_LIMIT, code("/a[b = " + "9".repeat(1001) + "]"));
        assertEquals(XmlErrorCode.QUERY_LIMIT, code("/a[b = '" + "x".repeat(70_000) + "']"));
    }

    /** Hostile and random expression text: only QUERY_* errors, never another exception or a hang. */
    @Test
    void hostileTextFailsCleanly() {
        String alphabet = "/[]()@*.,'\"$=!<>+-:abt 0123456789é𝄞\n\t|";
        SplittableRandom r = new SplittableRandom(Long.getLong("xmlith.querySeed", 6101));
        long secs = Long.getLong("xmlith.fuzzSeconds", 0);
        long deadline = System.nanoTime() + secs * 1_000_000_000L;
        int n = secs > 0 ? Integer.MAX_VALUE : 50_000;
        int accepted = 0;
        for (int i = 0; i < n && (secs == 0 || System.nanoTime() < deadline); i++) {
            StringBuilder b = new StringBuilder(r.nextBoolean() ? "/" : "");
            int len = r.nextInt(40);
            for (int k = 0; k < len; k++) {
                b.append(alphabet.charAt(r.nextInt(alphabet.length())));
            }
            try {
                Query.compile(b.toString(), NS);
                accepted++;
            } catch (XmlException e) {
                assertTrue(e.code().name().startsWith("QUERY_"), b + " -> " + e.code());
            }
        }
        assertTrue(accepted >= 0);
    }
}
