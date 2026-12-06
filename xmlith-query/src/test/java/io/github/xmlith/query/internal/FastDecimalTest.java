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
package io.github.xmlith.query.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.QueryOptions;

/**
 * B1: the unscaled-long decimal path equals the BigDecimal path (the evaluator, kept as the oracle) - value,
 * scale, missing/unknown and error codes - on random lexicals (signs, whitespace, leading/trailing zeros, "3.", ".5",
 * 18/19-digit edges, non-decimals) and expressions mixing +, -, *, round, divide, comparisons and literals.
 */
class FastDecimalTest {
    static final String[] EXPR = {"a * b", "a + b", "a - b", "a * b + c", "(a - b) * c", "a * 1.50", "a + 0.001 - b",
            "round(a * b, 2, HALF_UP)", "divide(a + b, c, 4, HALF_EVEN)", "a * b > c", "a + b = c", "a * b * c", "a - 999999999999999999",
            "a * 10000000000"};

    static String lexical(Random r) {
        String[] fixed = {"0", "-0", "0.00", "-0.0", "3.", ".5", "-.5", "+7", "007.50", "999999999999999999", "-999999999999999999",
                "9999999999999999999", "123456789012345678.9", "0.000000000000000001", " 12.5 ", "\t-3\n", "1e3", "abc", "", "1.2.3",
                "-", "+", "12345678901234567890"};
        if (r.nextInt(4) == 0) {
            return fixed[r.nextInt(fixed.length)];
        }
        StringBuilder b = new StringBuilder();
        if (r.nextInt(4) == 0) {
            b.append(r.nextBoolean() ? '-' : '+');
        }
        int ip = r.nextInt(r.nextInt(5) == 0 ? 20 : 7);
        for (int i = 0; i < Math.max(1, ip); i++) {
            b.append((char) ('0' + r.nextInt(10)));
        }
        if (r.nextBoolean()) {
            b.append('.');
            int fp = r.nextInt(r.nextInt(5) == 0 ? 20 : 5);
            for (int i = 0; i < fp; i++) {
                b.append((char) ('0' + r.nextInt(10)));
            }
        }
        return b.toString();
    }

    static final class Vals implements Evaluator.Values {
        final byte[][] v = new byte[3][];
        final boolean[] present = new boolean[3];
        final int[] map;

        Vals(Program p) {
            map = new int[p.paths.length];
            for (int i = 0; i < map.length; i++) {
                map[i] = p.paths[i].toString().charAt(0) - 'a';
            }
        }

        public int count(int path) {
            return present[map[path]] ? 1 : 0;
        }

        public boolean complete(int path) {
            return true;
        }

        public int flags(int path, int i) {
            return 0;
        }

        public byte[] array(int path, int i) {
            return v[map[path]];
        }

        public int offset(int path, int i) {
            return 0;
        }

        public int length(int path, int i) {
            return v[map[path]].length;
        }
    }

    static String outcome(Evaluator e, Vals v, boolean value) {
        try {
            if (value) {
                Object o = e.evalValue(v, XmlLocation.UNKNOWN);
                return o instanceof BigDecimal d ? d.unscaledValue() + "E" + (-d.scale()) : String.valueOf(o);
            }
            return "b" + e.eval(v, true, XmlLocation.UNKNOWN) + "m" + e.drainMismatches();
        } catch (XmlException x) {
            return "ERR " + x.code();
        }
    }

    @Test
    void unscaledPathEqualsTheBigDecimalPath() {
        Random r = new Random(11);
        int fastHits = 0;
        for (String text : EXPR) {
            for (int maxDigits : new int[] {38, 18, 6}) {
                Program p = Compiler.expression(text, Namespaces.none(), QueryOptions.defaults());
                Evaluator fast = new Evaluator(p, false, maxDigits, true);
                Evaluator slow = new Evaluator(p, false, maxDigits, false);
                Vals v = new Vals(p);
                for (int i = 0; i < 20_000; i++) {
                    for (int k = 0; k < 3; k++) {
                        v.present[k] = r.nextInt(30) != 0;
                        v.v[k] = lexical(r).getBytes(StandardCharsets.UTF_8);
                    }
                    boolean value = !text.contains(">") && !text.contains("=");
                    String a = outcome(fast, v, value);
                    String b = outcome(slow, v, value);
                    assertEquals(b, a, () -> text + " maxDigits " + maxDigits + " a=" + new String(v.v[0], StandardCharsets.UTF_8)
                            + " b=" + new String(v.v[1], StandardCharsets.UTF_8) + " c=" + new String(v.v[2], StandardCharsets.UTF_8));
                    if (a.contains("E")) {
                        fastHits++;
                    }
                }
            }
        }
        assertEquals(true, fastHits > 100_000, "the fast path is exercised: " + fastHits);
    }

    /**
     * Timed differential (Fuzz of the changed evaluator): random seeds, expressions and digit limits for
     * {@code -Dxmlith.fuzzSeconds} seconds (default 2), fast path against the BigDecimal oracle.
     */
    @Test
    void timedFastDecimalDifferential() {
        long secs = Long.getLong("xmlith.fuzzSeconds", 2L);
        long end = System.nanoTime() + secs * 1_000_000_000L;
        Random seeds = new Random(System.nanoTime());
        long cases = 0;
        int[] limits = {38, 18, 12, 6, 3};
        while (System.nanoTime() < end) {
            long seed = seeds.nextLong();
            Random r = new Random(seed);
            String text = EXPR[r.nextInt(EXPR.length)];
            int maxDigits = limits[r.nextInt(limits.length)];
            Program p = Compiler.expression(text, Namespaces.none(), QueryOptions.defaults());
            Evaluator fast = new Evaluator(p, false, maxDigits, true);
            Evaluator slow = new Evaluator(p, false, maxDigits, false);
            Vals v = new Vals(p);
            boolean value = !text.contains(">") && !text.contains("=");
            for (int i = 0; i < 2_000; i++, cases++) {
                for (int k = 0; k < 3; k++) {
                    v.present[k] = r.nextInt(30) != 0;
                    v.v[k] = lexical(r).getBytes(StandardCharsets.UTF_8);
                }
                String a = outcome(fast, v, value);
                String b = outcome(slow, v, value);
                if (!a.equals(b)) {
                    throw new AssertionError("seed " + seed + " " + text + " maxDigits " + maxDigits + ": fast " + a + " oracle " + b);
                }
            }
        }
        System.out.println("fast-decimal differential: " + cases + " cases in " + secs + " s, 0 failures");
    }

    @Test
    void parseUnscaledAgreesWithParse() {
        Random r = new Random(5);
        long[] u = new long[1];
        int[] sc = new int[1];
        for (int i = 0; i < 300_000; i++) {
            byte[] b = lexical(r).getBytes(StandardCharsets.UTF_8);
            BigDecimal d = DecimalText.parse(b, 0, b.length);
            if (DecimalText.parseUnscaled(b, 0, b.length, u, sc, 0)) {
                assertEquals(d, BigDecimal.valueOf(u[0], sc[0]), new String(b, StandardCharsets.UTF_8));
            }
        }
    }
}
