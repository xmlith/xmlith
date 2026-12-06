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
package io.github.xmlith.validate.internal;

import java.util.Arrays;

/**
 * Exact canonical decimal: value = sign × 0.d1d2...dn × 10^exp with d1 != 0 and dn != 0 (zero: sign 0, no digits).
 * Used for facet bounds and enumerations (immutable instances) and, through {@link Buf}, for allocation-free parsing
 * of instance values. Arbitrary precision; no {@code BigDecimal}.
 */
final class Dec {
    final int sign;
    final byte[] digits;
    final long exp;

    Dec(int sign, byte[] digits, long exp) {
        this.sign = sign;
        this.digits = digits;
        this.exp = exp;
    }

    /** Mutable parse target (one per validation session). */
    static final class Buf {
        int sign;
        byte[] digits = new byte[64];
        int len;
        long exp;
        /** Significant digits after the decimal point (fractionDigits facet) and total digits (totalDigits facet). */
        long fracDigits;
        long totalDigits;

        Dec freeze() {
            return new Dec(sign, Arrays.copyOf(digits, len), exp);
        }
    }

    /**
     * Parses the XSD decimal lexical form {@code [+-]?(d+(.d*)?|.d+)} from {@code b[off, off+len)} (already
     * whitespace-collapsed). {@code integer}: no decimal point allowed (xs:integer lexical space). Returns false if
     * the form is invalid.
     */
    static boolean parse(byte[] b, int off, int len, boolean integer, Buf out) {
        int i = off;
        int end = off + len;
        int sign = 1;
        if (i < end && (b[i] == '+' || b[i] == '-')) {
            sign = b[i] == '-' ? -1 : 1;
            i++;
        }
        int intStart = i;
        while (i < end && b[i] >= '0' && b[i] <= '9') {
            i++;
        }
        int intEnd = i;
        int fracStart = -1;
        int fracEnd = -1;
        if (i < end && b[i] == '.') {
            if (integer) {
                return false;
            }
            i++;
            fracStart = i;
            while (i < end && b[i] >= '0' && b[i] <= '9') {
                i++;
            }
            fracEnd = i;
        }
        if (i != end) {
            return false;
        }
        boolean anyDigits = intEnd > intStart || (fracStart >= 0 && fracEnd > fracStart);
        if (!anyDigits) {
            return false;
        }
        // strip leading zeros of the integer part and trailing zeros of the fraction
        int is = intStart;
        while (is < intEnd && b[is] == '0') {
            is++;
        }
        int fe = fracStart < 0 ? -1 : fracEnd;
        if (fracStart >= 0) {
            while (fe > fracStart && b[fe - 1] == '0') {
                fe--;
            }
        }
        long intDigits = intEnd - is;
        long frac = fracStart < 0 ? 0 : fe - fracStart;
        out.fracDigits = frac;
        out.totalDigits = intDigits + frac;
        // significant digits: integer digits (from is) then fraction digits (fracStart..fe)
        int n = 0;
        int need = (int) (intDigits + frac);
        if (need > out.digits.length) {
            out.digits = new byte[Math.max(need, out.digits.length * 2)];
        }
        byte[] d = out.digits;
        for (int k = is; k < intEnd; k++) {
            d[n++] = b[k];
        }
        for (int k = fracStart; fracStart >= 0 && k < fe; k++) {
            d[n++] = b[k];
        }
        // normalize: leading zeros (only possible in a pure-fraction value) shift the exponent
        int lead = 0;
        while (lead < n && d[lead] == '0') {
            lead++;
        }
        int trail = n;
        while (trail > lead && d[trail - 1] == '0') {
            trail--;
        }
        if (lead == trail) {
            out.sign = 0;
            out.len = 0;
            out.exp = 0;
            return true;
        }
        if (lead > 0 || trail < n) {
            System.arraycopy(d, lead, d, 0, trail - lead);
        }
        out.len = trail - lead;
        out.exp = intDigits - lead;
        out.sign = sign;
        return true;
    }

    /** Compares a parsed buffer with a canonical value: negative, zero, positive. */
    static int compare(Buf a, Dec b) {
        return compare(a.sign, a.digits, a.len, a.exp, b.sign, b.digits, b.digits.length, b.exp);
    }

    static int compare(Dec a, Dec b) {
        return compare(a.sign, a.digits, a.digits.length, a.exp, b.sign, b.digits, b.digits.length, b.exp);
    }

    private static int compare(int sa, byte[] da, int la, long ea, int sb, byte[] db, int lb, long eb) {
        if (sa != sb) {
            return Integer.compare(sa, sb);
        }
        if (sa == 0) {
            return 0;
        }
        int mag;
        if (ea != eb) {
            mag = Long.compare(ea, eb);
        } else {
            mag = 0;
            int n = Math.max(la, lb);
            for (int i = 0; i < n && mag == 0; i++) {
                int x = i < la ? da[i] : '0';
                int y = i < lb ? db[i] : '0';
                mag = Integer.compare(x, y);
            }
        }
        return sa > 0 ? mag : -mag;
    }

    static boolean equal(Buf a, Dec b) {
        return compare(a, b) == 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Dec d && compare(this, d) == 0;
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(digits) * 31 + Long.hashCode(exp) * 7 + sign;
    }

    /** Plain canonical text (deterministic, for describe()). */
    @Override
    public String toString() {
        if (sign == 0) {
            return "0";
        }
        StringBuilder s = new StringBuilder();
        if (sign < 0) {
            s.append('-');
        }
        String ds = new String(digits, java.nio.charset.StandardCharsets.US_ASCII);
        if (exp <= 0) {
            s.append("0.");
            for (long i = exp; i < 0; i++) {
                s.append('0');
            }
            s.append(ds);
        } else if (exp >= ds.length()) {
            s.append(ds);
            for (long i = ds.length(); i < exp; i++) {
                s.append('0');
            }
        } else {
            s.append(ds, 0, (int) exp).append('.').append(ds.substring((int) exp));
        }
        return s.toString();
    }

    static Dec of(String lexical) {
        byte[] b = lexical.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        Buf buf = new Buf();
        if (!parse(b, 0, b.length, false, buf)) {
            throw new IllegalArgumentException(lexical);
        }
        return buf.freeze();
    }
}
