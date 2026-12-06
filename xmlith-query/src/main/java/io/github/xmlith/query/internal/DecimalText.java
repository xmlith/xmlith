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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

/**
 * Exact {@code xs:decimal} lexical handling on UTF-8 bytes without allocation: whitespace-collapsed
 * {@code [+-]? (d+ ('.' d*)? | '.' d+)}; no exponent. Comparison is by numeric value ({@code 1.0 = 1.00}, {@code -0 =
 * 0}).
 */
public final class DecimalText {
    /** Result of {@link #compare} when the value is not a decimal lexical form. */
    public static final int NOT_DECIMAL = Integer.MIN_VALUE;

    private DecimalText() {
    }

    /** A normalized decimal constant: sign, integer digits without leading zeros, fraction without trailing zeros. */
    public static final class Lit {
        final boolean neg;
        final byte[] intDigits;
        final byte[] fracDigits;

        private Lit(boolean neg, byte[] intDigits, byte[] fracDigits) {
            this.neg = neg;
            this.intDigits = intDigits;
            this.fracDigits = fracDigits;
        }

        public static Lit of(BigDecimal d) {
            String s = d.abs().toPlainString();
            int dot = s.indexOf('.');
            String ip = dot < 0 ? s : s.substring(0, dot);
            String fp = dot < 0 ? "" : s.substring(dot + 1);
            int i = 0;
            while (i < ip.length() && ip.charAt(i) == '0') {
                i++;
            }
            int j = fp.length();
            while (j > 0 && fp.charAt(j - 1) == '0') {
                j--;
            }
            byte[] id = ip.substring(i).getBytes(StandardCharsets.US_ASCII);
            byte[] fd = fp.substring(0, j).getBytes(StandardCharsets.US_ASCII);
            boolean zero = id.length == 0 && fd.length == 0;
            return new Lit(!zero && d.signum() < 0, id, fd);
        }
    }

    private static boolean ws(int c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /**
     * Compares the decimal value of {@code b[off, off+len)} with {@code lit}: negative, zero or positive, or
     * {@link #NOT_DECIMAL}.
     */
    public static int compare(byte[] b, int off, int len, Lit lit) {
        int p = off;
        int end = off + len;
        while (p < end && ws(b[p])) {
            p++;
        }
        while (end > p && ws(b[end - 1])) {
            end--;
        }
        if (p == end) {
            return NOT_DECIMAL;
        }
        boolean neg = false;
        if (b[p] == '+' || b[p] == '-') {
            neg = b[p] == '-';
            p++;
        }
        int is = p;
        while (p < end && b[p] >= '0' && b[p] <= '9') {
            p++;
        }
        int ie = p;
        int fs = p;
        int fe = p;
        if (p < end && b[p] == '.') {
            p++;
            fs = p;
            while (p < end && b[p] >= '0' && b[p] <= '9') {
                p++;
            }
            fe = p;
        }
        if (p != end || (ie == is && fe == fs)) {
            return NOT_DECIMAL;
        }
        while (is < ie && b[is] == '0') {
            is++;
        }
        while (fe > fs && b[fe - 1] == '0') {
            fe--;
        }
        boolean zero = is == ie && fs == fe;
        if (zero) {
            neg = false;
        }
        if (neg != lit.neg) {
            return neg ? -1 : 1;
        }
        int mag = magnitude(b, is, ie, fs, fe, lit);
        return neg ? -mag : mag;
    }

    private static int magnitude(byte[] b, int is, int ie, int fs, int fe, Lit lit) {
        int il = ie - is;
        if (il != lit.intDigits.length) {
            return il < lit.intDigits.length ? -1 : 1;
        }
        for (int i = 0; i < il; i++) {
            int d = b[is + i] - lit.intDigits[i];
            if (d != 0) {
                return d < 0 ? -1 : 1;
            }
        }
        int fl = fe - fs;
        int n = Math.min(fl, lit.fracDigits.length);
        for (int i = 0; i < n; i++) {
            int d = b[fs + i] - lit.fracDigits[i];
            if (d != 0) {
                return d < 0 ? -1 : 1;
            }
        }
        return Integer.compare(fl, lit.fracDigits.length);
    }

    /** The exact value, or null when the bytes are not a decimal lexical form. */
    public static BigDecimal parse(byte[] b, int off, int len) {
        int p = off;
        int end = off + len;
        while (p < end && ws(b[p])) {
            p++;
        }
        while (end > p && ws(b[end - 1])) {
            end--;
        }
        if (compare(b, p, end - p, Lit.of(BigDecimal.ZERO)) == NOT_DECIMAL) {
            return null;
        }
        String s = new String(b, p, end - p, StandardCharsets.US_ASCII);
        if (s.startsWith("+")) {
            s = s.substring(1);
        }
        if (s.startsWith(".")) {
            s = "0" + s;
        } else if (s.startsWith("-.")) {
            s = "-0" + s.substring(1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return new BigDecimal(s);
    }

    /**
     * B1: the value of a simple decimal lexical - whitespace-trimmed {@code [+-]? d+ ('.' d*)?} with at most 18
     * significant digits - as unscaled {@code u[i]} and scale {@code sc[i]}, exactly the unscaled value and scale of
     * {@link #parse} for the same bytes (BigDecimal keeps the written fraction digits); false for every other input
     * (including valid lexicals outside the subset), which the caller then parses with {@link #parse}.
     */
    public static boolean parseUnscaled(byte[] b, int off, int len, long[] u, int[] sc, int i) {
        int p = off;
        int end = off + len;
        while (p < end && ws(b[p])) {
            p++;
        }
        while (end > p && ws(b[end - 1])) {
            end--;
        }
        if (p == end) {
            return false;
        }
        boolean neg = false;
        if (b[p] == '+' || b[p] == '-') {
            neg = b[p] == '-';
            p++;
        }
        if (p == end || b[p] < '0' || b[p] > '9') {
            return false;
        }
        long v = 0;
        int sig = 0;
        int scale = 0;
        boolean frac = false;
        for (; p < end; p++) {
            int c = b[p];
            if (c >= '0' && c <= '9') {
                if (v != 0 || c != '0') {
                    if (++sig > 18) {
                        return false;
                    }
                    v = v * 10 + (c - '0');
                }
                if (frac) {
                    scale++;
                }
            } else if (c == '.' && !frac) {
                frac = true;
            } else {
                return false;
            }
        }
        u[i] = neg ? -v : v;
        sc[i] = scale;
        return true;
    }
}
