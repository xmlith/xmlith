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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.Utf8;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;

/**
 * Strict Unicode validation of semantic configuration strings and the declared STRING comparison
 * order. STRING filter comparisons compare Unicode scalar values (code points) lexicographically, which equals the
 * unsigned byte order of the UTF-8 encodings; no normalization, case folding or collation is applied. This differs
 * from {@link String#compareTo} (UTF-16 code-unit order) for supplementary characters versus U+E000...U+FFFF.
 */
class UnicodeConfigurationTest {
    static final Filter.Op[] OPS = Filter.Op.values();

    static String esc(String v) {
        return v.replace("&", "&amp;").replace("<", "&lt;");
    }

    static byte[] doc(String... values) {
        StringBuilder b = new StringBuilder("<r>");
        for (String v : values) {
            b.append("<e><x>").append(esc(v)).append("</x></e>");
        }
        return b.append("</r>").toString().getBytes(StandardCharsets.UTF_8);
    }

    static RecordPlan plan(Filter f) {
        return RecordPlan.builder(Namespaces.none()).records("/r/e").field(Field.of("x", "x", FieldType.STRING)).filter(f).build();
    }

    static int count(RecordPlan p, byte[] doc) {
        int n = 0;
        try (RecordReader r = p.open(Xml.ENGINE, XmlSource.bytes(doc))) {
            while (r.next()) {
                n++;
            }
        }
        return n;
    }

    static boolean matches(Filter.Op op, String value, String constant) {
        return count(plan(new Filter.Compare("x", op, constant)), doc(value)) == 1;
    }

    /** Reference: code-point lexicographic order. */
    static int codePointCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    }

    static boolean expected(Filter.Op op, int c) {
        return switch (op) {
            case EQ -> c == 0;
            case NE -> c != 0;
            case LT -> c < 0;
            case LE -> c <= 0;
            case GT -> c > 0;
            case GE -> c >= 0;
        };
    }

    @Test
    void malformedConstantsAreRejectedForEveryOperatorAndPosition() {
        String[] bad = {"\uD800", "\uDBFF", "\uDC00", "\uDFFF", "a\uD800", "\uD800b", "\uDC00\uD800", "😀\uDE00", "x\uDC00y"};
        for (String k : bad) {
            for (Filter.Op op : OPS) {
                IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> plan(new Filter.Compare("x", op, k)),
                        () -> op + " " + escapeJava(k));
                assertTrue(e.getMessage().contains("unpaired") && e.getMessage().contains("field x"), e.getMessage());
            }
            // nested inside boolean combinators too
            assertThrows(IllegalArgumentException.class, () -> plan(Filter.not(Filter.eq("x", k))));
            assertThrows(IllegalArgumentException.class, () -> plan(Filter.and(Filter.exists("x"), Filter.or(Filter.ne("x", "a"), Filter.eq("x", k)))));
        }
    }

    @Test
    void literalQuestionMarkAndReplacementCharacterKeepTheirOwnIdentity() {
        assertTrue(matches(Filter.Op.EQ, "?", "?"));
        assertTrue(matches(Filter.Op.EQ, "�", "�"));
        assertTrue(!matches(Filter.Op.EQ, "?", "�") && !matches(Filter.Op.EQ, "�", "?"));
        assertTrue(matches(Filter.Op.NE, "?", "�"));
        // a document cannot contain an unpaired surrogate (XML Char); the parser rejects a character reference to one
        byte[] ref = "<r><e><x>&#xD800;</x></e></r>".getBytes(StandardCharsets.UTF_8);
        assertThrows(io.github.xmlith.XmlException.class, () -> count(plan(Filter.eq("x", "?")), ref));
    }

    @Test
    void validSupplementaryCharactersMatchExactly() {
        String grin = "😀"; // U+1F600
        String max = "􏿽"; // U+10FFFD
        assertTrue(matches(Filter.Op.EQ, grin, grin));
        assertTrue(matches(Filter.Op.EQ, "a" + max + "b", "a" + max + "b"));
        assertTrue(!matches(Filter.Op.EQ, grin, "😁"));
        // numeric character reference and literal produce the same value
        assertEquals(1, count(plan(Filter.eq("x", grin)), "<r><e><x>&#x1F600;</x></e></r>".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void ordering_isCodePointOrderNotUtf16CodeUnitOrder() {
        String bmpHigh = "�"; // U+FFFD; as UTF-16 0xFFFD > 0xD83D
        String supp = "😀"; // U+1F600
        assertTrue(bmpHigh.compareTo(supp) > 0, "precondition: String.compareTo disagrees with code-point order");
        assertTrue(matches(Filter.Op.LT, bmpHigh, supp), "U+FFFD < U+1F600 in code-point order");
        assertTrue(matches(Filter.Op.GT, supp, bmpHigh));
        assertTrue(matches(Filter.Op.LT, "", "𐀀"), "U+E000 < U+10000");
        assertTrue(matches(Filter.Op.LT, "ab", "abc") && matches(Filter.Op.GT, "b", "abc"), "lexicographic, prefix first");
        assertTrue(matches(Filter.Op.LT, "Z", "a") && !matches(Filter.Op.EQ, "a", "A"), "no case folding");
        assertTrue(!matches(Filter.Op.EQ, "é", "é"), "no Unicode normalization");
    }

    @Test
    void randomStringsCompareInCodePointOrderForEveryOperator() {
        Random rnd = new Random(18);
        int[][] ranges = {{0x20, 0x7E}, {0xA0, 0x7FF}, {0x800, 0xD7FF}, {0xE000, 0xFFFD}, {0x10000, 0x10FFFD}};
        BiFunction<Random, Integer, String> gen = (r, n) -> {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < n; i++) {
                int[] g = ranges[r.nextInt(ranges.length)];
                b.appendCodePoint(g[0] + r.nextInt(Math.min(g[1] - g[0] + 1, 40)));
            }
            return b.toString();
        };
        for (int iter = 0; iter < 400; iter++) {
            String v = gen.apply(rnd, 1 + rnd.nextInt(4));
            String k = rnd.nextInt(5) == 0 ? v : gen.apply(rnd, 1 + rnd.nextInt(4));
            int c = codePointCompare(v, k);
            for (Filter.Op op : OPS) {
                assertEquals(expected(op, c), matches(op, v, k), () -> op + " v=" + escapeJava(v) + " k=" + escapeJava(k));
            }
        }
    }

    @Test
    void namespaceBindingsRejectMalformedPrefixesAndUris() {
        for (String bad : List.of("\uD800", "urn:\uDC00", "urn:a\uD83D")) {
            assertThrows(IllegalArgumentException.class, () -> Namespaces.of("p", bad));
            assertThrows(IllegalArgumentException.class, () -> Namespaces.of(bad, "urn:x"));
        }
        // well-formed supplementary URI is accepted and matches exactly
        String uri = "urn:😀";
        RecordPlan p = RecordPlan.builder(Namespaces.of("p", uri)).records("/r/p:x").field(Field.of("v", "@a", FieldType.STRING)).build();
        assertEquals(1, count(p, ("<r xmlns:p='" + uri + "'><p:x a='1'/><x a='2'/></r>").getBytes(StandardCharsets.UTF_8)));
        assertEquals(0, count(p, "<r xmlns:p='urn:?'><p:x a='1'/></r>".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void cursorPrefixLookupWithMalformedPrefixIsUnbound() {
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes("<r xmlns:a='urn:a'/>".getBytes(StandardCharsets.UTF_8)))) {
            assertEquals(XmlEvent.START_DOCUMENT, c.next());
            assertEquals(XmlEvent.START_ELEMENT, c.next());
            assertEquals("urn:a", c.namespaceUriForPrefix("a"));
            assertNull(c.namespaceUriForPrefix("\uD800"));
            assertNull(c.namespaceUriForPrefix("a\uDC00"));
        }
    }

    @Test
    void strictEncoderAgreesWithJdkOnWellFormedInputAndLocatesTheFirstDefect() {
        Random rnd = new Random(1818);
        for (int i = 0; i < 2_000; i++) {
            StringBuilder b = new StringBuilder();
            int n = rnd.nextInt(8);
            for (int j = 0; j < n; j++) {
                b.appendCodePoint(rnd.nextInt(3) == 0 ? 0x10000 + rnd.nextInt(0x100000) : rnd.nextInt(0xD800));
            }
            String s = b.toString();
            assertEquals(-1, Utf8.firstUnpairedSurrogate(s));
            org.junit.jupiter.api.Assertions.assertArrayEquals(s.getBytes(StandardCharsets.UTF_8), Utf8.encodeStrict(s, "t"));
            int at = rnd.nextInt(s.length() + 1);
            if (at < s.length() && Character.isLowSurrogate(s.charAt(at))) {
                continue; // inserting before a low surrogate would pair it
            }
            String broken = s.substring(0, at) + (rnd.nextBoolean() ? '\uD800' : '\uDC00') + s.substring(at);
            if (broken.charAt(at) == '\uD800' && at + 1 < broken.length() && Character.isLowSurrogate(broken.charAt(at + 1))) {
                continue;
            }
            assertEquals(at, Utf8.firstUnpairedSurrogate(broken), () -> escapeJava(broken));
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Utf8.encodeStrict(broken, "t"));
            assertTrue(e.getMessage().contains("index " + at), e.getMessage());
        }
    }

    static String escapeJava(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            b.append(c < 0x7F && c >= 0x20 ? String.valueOf(c) : String.format("\\u%04X", (int) c));
        }
        return b.toString();
    }
}
