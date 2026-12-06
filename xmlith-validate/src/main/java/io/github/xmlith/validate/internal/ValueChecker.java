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

import java.nio.charset.StandardCharsets;
import io.github.xmlith.validate.ValidationCode;

/**
 * Allocation-free XSD 1.0 lexical and facet validation of normalized UTF-8 values (native profile NP-1). One per
 * session (scratch buffers); never shared between threads. {@link #check} returns null when valid, otherwise the
 * code, with the violated constraint in {@link #constraint}. Values are never copied into diagnostics.
 */
final class ValueChecker {
    private byte[] norm = new byte[256];
    private final Dec.Buf dec = new Dec.Buf();
    /** Normalized value of the last check: array, offset, length. */
    byte[] vb;
    int vo;
    int vl;
    String constraint;

    /** Applies the type's whitespace rule; the result is in vb/vo/vl. */
    void normalize(int ws, byte[] b, int off, int len) {
        if (ws == SimpleType.PRESERVE) {
            set(b, off, len);
            return;
        }
        int end = off + len;
        if (ws == SimpleType.REPLACE) {
            for (int i = off; i < end; i++) {
                byte x = b[i];
                if (x == '\t' || x == '\n' || x == '\r') {
                    byte[] n = room(len);
                    for (int k = 0; k < len; k++) {
                        byte y = b[off + k];
                        n[k] = y == '\t' || y == '\n' || y == '\r' ? (byte) ' ' : y;
                    }
                    set(n, 0, len);
                    return;
                }
            }
            set(b, off, len);
            return;
        }
        int s = off;
        while (s < end && isWs(b[s])) {
            s++;
        }
        int e = end;
        while (e > s && isWs(b[e - 1])) {
            e--;
        }
        boolean clean = true;
        for (int i = s; i < e; i++) {
            byte x = b[i];
            if (x == '\t' || x == '\n' || x == '\r' || (x == ' ' && isWs(b[i + 1]))) {
                clean = false;
                break;
            }
        }
        if (clean) {
            set(b, s, e - s);
            return;
        }
        byte[] n = room(e - s);
        int k = 0;
        boolean space = false;
        for (int i = s; i < e; i++) {
            byte x = b[i];
            if (isWs(x)) {
                space = true;
            } else {
                if (space) {
                    n[k++] = ' ';
                    space = false;
                }
                n[k++] = x;
            }
        }
        set(n, 0, k);
    }

    private static boolean isWs(byte x) {
        return x == ' ' || x == '\t' || x == '\n' || x == '\r';
    }

    private byte[] room(int n) {
        if (norm.length < n) {
            norm = new byte[Math.max(n, norm.length * 2)];
        }
        return norm;
    }

    private void set(byte[] b, int o, int l) {
        vb = b;
        vo = o;
        vl = l;
    }

    /** Validates a value against {@code t}; null if valid. */
    ValidationCode check(SimpleType t, byte[] b, int off, int len) {
        normalize(t.ws, b, off, len);
        switch (t.prim) {
            case ANY:
                return null;
            case STRING:
                return string(t);
            case BOOLEAN:
                return bool() < 0 ? fail("lexical " + t.builtin) : null;
            case DECIMAL:
                return decimal(t);
            case FLOAT:
            case DOUBLE:
                return floating(t);
            default:
                return temporal(t);
        }
    }

    private ValidationCode fail(String c) {
        constraint = c;
        return ValidationCode.VALUE_LEXICAL;
    }

    private ValidationCode fail(ValidationCode code, String c) {
        constraint = c;
        return code;
    }


    private ValidationCode string(SimpleType t) {
        switch (t.lex) {
            case LANGUAGE -> {
                if (!language()) {
                    return fail("lexical " + t.builtin);
                }
            }
            case NAME, NCNAME, NMTOKEN -> {
                int r = name(t.lex);
                if (r == 1) {
                    return fail("lexical " + t.builtin);
                }
                if (r == 2) {
                    return fail(ValidationCode.VALUE_OUT_OF_NATIVE_RANGE, "non-ASCII " + t.builtin + " (XML name tables differ between editions)");
                }
            }
            default -> {
            }
        }
        if (t.hasLengthFacet()) {
            long cp = Utf8.codePoints(vb, vo, vl);
            long u16 = cp + supplementary(vb, vo, vl);
            ValidationCode a = lengthVerdict(t, cp);
            if (cp != u16 && (a == null) != (lengthVerdict(t, u16) == null)) {
                return fail(ValidationCode.VALUE_OUT_OF_NATIVE_RANGE, "length with supplementary characters (oracle difference OD-V01)");
            }
            if (a != null) {
                return a;
            }
        }
        if (t.enumBytes != null && !inEnum(t.enumBytes)) {
            return fail(ValidationCode.VALUE_ENUMERATION, "enumeration of " + t.display());
        }
        return null;
    }

    private ValidationCode lengthVerdict(SimpleType t, long n) {
        if (t.length >= 0 && n != t.length) {
            return fail(ValidationCode.VALUE_LENGTH, "length=" + t.length);
        }
        if (t.minLength >= 0 && n < t.minLength) {
            return fail(ValidationCode.VALUE_LENGTH, "minLength=" + t.minLength);
        }
        if (t.maxLength >= 0 && n > t.maxLength) {
            return fail(ValidationCode.VALUE_LENGTH, "maxLength=" + t.maxLength);
        }
        return null;
    }

    private static long supplementary(byte[] b, int o, int l) {
        long n = 0;
        for (int i = o, e = o + l; i < e; i++) {
            if ((b[i] & 0xF8) == 0xF0) {
                n++;
            }
        }
        return n;
    }

    private boolean inEnum(byte[][] values) {
        for (byte[] v : values) {
            if (v.length == vl && java.util.Arrays.equals(v, 0, vl, vb, vo, vo + vl)) {
                return true;
            }
        }
        return false;
    }

    private boolean language() {
        int i = vo;
        int e = vo + vl;
        int part = 0;
        boolean first = true;
        if (i == e) {
            return false;
        }
        while (i < e) {
            int n = 0;
            while (i < e && b(i) != '-') {
                int c = b(i);
                boolean alpha = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
                boolean digit = c >= '0' && c <= '9';
                if (!(alpha || (!first && digit))) {
                    return false;
                }
                n++;
                i++;
            }
            if (n < 1 || n > 8) {
                return false;
            }
            part++;
            first = false;
            if (i < e) {
                i++; // '-'
                if (i == e) {
                    return false;
                }
            }
        }
        return part >= 1;
    }

    private int b(int i) {
        return vb[i] & 0xFF;
    }

    /** 0 valid, 1 invalid, 2 refused (non-ASCII). */
    private int name(SimpleType.Lex lex) {
        if (vl == 0) {
            return 1;
        }
        for (int i = vo, e = vo + vl; i < e; i++) {
            int c = b(i);
            if (c >= 0x80) {
                return 2;
            }
            boolean start = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || (c == ':' && lex != SimpleType.Lex.NCNAME);
            boolean nameChar = start || (c >= '0' && c <= '9') || c == '.' || c == '-';
            if (i == vo && lex != SimpleType.Lex.NMTOKEN ? !start : !nameChar) {
                return 1;
            }
        }
        return 0;
    }


    /** 1 true, 0 false, -1 invalid. */
    int bool() {
        if (vl == 1) {
            return vb[vo] == '1' ? 1 : vb[vo] == '0' ? 0 : -1;
        }
        if (vl == 4 && vb[vo] == 't' && vb[vo + 1] == 'r' && vb[vo + 2] == 'u' && vb[vo + 3] == 'e') {
            return 1;
        }
        if (vl == 5 && vb[vo] == 'f' && vb[vo + 1] == 'a' && vb[vo + 2] == 'l' && vb[vo + 3] == 's' && vb[vo + 4] == 'e') {
            return 0;
        }
        return -1;
    }


    private ValidationCode decimal(SimpleType t) {
        if (!Dec.parse(vb, vo, vl, t.lex == SimpleType.Lex.INTEGER, dec)) {
            return fail("lexical " + t.builtin);
        }
        if (t.totalDigits >= 0 && dec.totalDigits > t.totalDigits) {
            return fail(ValidationCode.VALUE_DIGITS, "totalDigits=" + t.totalDigits);
        }
        if (t.fractionDigits >= 0 && dec.fracDigits > t.fractionDigits) {
            return fail(ValidationCode.VALUE_DIGITS, "fractionDigits=" + t.fractionDigits);
        }
        if (t.min != null) {
            int c = Dec.compare(dec, t.min);
            if (t.minInclusive ? c < 0 : c <= 0) {
                return fail(ValidationCode.VALUE_RANGE, (t.minInclusive ? "minInclusive=" : "minExclusive=") + t.min);
            }
        }
        if (t.max != null) {
            int c = Dec.compare(dec, t.max);
            if (t.maxInclusive ? c > 0 : c >= 0) {
                return fail(ValidationCode.VALUE_RANGE, (t.maxInclusive ? "maxInclusive=" : "maxExclusive=") + t.max);
            }
        }
        if (t.enumDec != null) {
            for (Dec d : t.enumDec) {
                if (Dec.equal(dec, d)) {
                    return null;
                }
            }
            return fail(ValidationCode.VALUE_ENUMERATION, "enumeration of " + t.display());
        }
        return null;
    }

    /** Parsed decimal of the last successful decimal check (fixed-value comparison). */
    Dec.Buf lastDecimal() {
        return dec;
    }


    /** XSD 1.0 float/double lexical form. */
    static boolean floatLexical(byte[] b, int o, int l) {
        int e = o + l;
        if (l == 3 && b[o] == 'I' && b[o + 1] == 'N' && b[o + 2] == 'F') {
            return true;
        }
        if (l == 4 && b[o] == '-' && b[o + 1] == 'I' && b[o + 2] == 'N' && b[o + 3] == 'F') {
            return true;
        }
        if (l == 3 && b[o] == 'N' && b[o + 1] == 'a' && b[o + 2] == 'N') {
            return true;
        }
        int i = o;
        if (i < e && (b[i] == '+' || b[i] == '-')) {
            i++;
        }
        int d0 = i;
        while (i < e && b[i] >= '0' && b[i] <= '9') {
            i++;
        }
        int nInt = i - d0;
        int nFrac = 0;
        if (i < e && b[i] == '.') {
            i++;
            int f0 = i;
            while (i < e && b[i] >= '0' && b[i] <= '9') {
                i++;
            }
            nFrac = i - f0;
        }
        if (nInt + nFrac == 0) {
            return false;
        }
        if (i < e && (b[i] == 'e' || b[i] == 'E')) {
            i++;
            if (i < e && (b[i] == '+' || b[i] == '-')) {
                i++;
            }
            int x0 = i;
            while (i < e && b[i] >= '0' && b[i] <= '9') {
                i++;
            }
            if (i == x0) {
                return false;
            }
        }
        return i == e;
    }

    /** IEEE value of a lexically valid float/double literal (float rounding when {@code single}). */
    static double floatValue(byte[] b, int o, int l, boolean single) {
        String s = new String(b, o, l, StandardCharsets.US_ASCII);
        if (s.equals("INF")) {
            return Double.POSITIVE_INFINITY;
        }
        if (s.equals("-INF")) {
            return Double.NEGATIVE_INFINITY;
        }
        if (s.equals("NaN")) {
            return Double.NaN;
        }
        return single ? Float.parseFloat(s) : Double.parseDouble(s);
    }

    private ValidationCode floating(SimpleType t) {
        if (!floatLexical(vb, vo, vl)) {
            return fail("lexical " + t.builtin);
        }
        if (!t.hasDmin && !t.hasDmax && t.enumDbl == null) {
            return null;
        }
        double v = floatValue(vb, vo, vl, t.prim == SimpleType.Prim.FLOAT);
        if (t.hasDmin && !(t.dminInclusive ? v >= t.dmin : v > t.dmin)) {
            return fail(ValidationCode.VALUE_RANGE, (t.dminInclusive ? "minInclusive=" : "minExclusive=") + t.dmin);
        }
        if (t.hasDmax && !(t.dmaxInclusive ? v <= t.dmax : v < t.dmax)) {
            return fail(ValidationCode.VALUE_RANGE, (t.dmaxInclusive ? "maxInclusive=" : "maxExclusive=") + t.dmax);
        }
        if (t.enumDbl != null) {
            for (double d : t.enumDbl) {
                if (sameFloat(v, d)) {
                    return null;
                }
            }
            return fail(ValidationCode.VALUE_ENUMERATION, "enumeration of " + t.display());
        }
        return null;
    }

    /** Value-space equality for enumeration/fixed: NaN equals NaN; +0 equals -0. */
    static boolean sameFloat(double a, double b) {
        return Double.isNaN(a) ? Double.isNaN(b) : a == b;
    }


    private ValidationCode temporal(SimpleType t) {
        int r = switch (t.prim) {
            case DATE -> date(vo, vo + vl, true);
            case DATETIME -> dateTime(vo, vo + vl);
            default -> timeTz(vo, vo + vl);
        };
        if (r == 1) {
            return fail("lexical " + t.builtin);
        }
        if (r == 2) {
            return fail(ValidationCode.VALUE_OUT_OF_NATIVE_RANGE, "year outside 0001..999999999 or negative");
        }
        return null;
    }

    private int pos;
    private long year;
    private int month;

    private int digits(int i, int e, int n) {
        if (i + n > e) {
            return -1;
        }
        int v = 0;
        for (int k = 0; k < n; k++) {
            int c = vb[i + k];
            if (c < '0' || c > '9') {
                return -1;
            }
            v = v * 10 + (c - '0');
        }
        return v;
    }

    /** Parses yyyy-mm-dd at {@code i}; sets pos to the following index. 0 ok, 1 invalid, 2 refused. */
    private int datePart(int i, int e) {
        if (i < e && vb[i] == '-') {
            return 2;
        }
        int y0 = i;
        while (i < e && vb[i] >= '0' && vb[i] <= '9') {
            i++;
        }
        int ny = i - y0;
        if (ny < 4) {
            return 1;
        }
        if (ny > 4 && vb[y0] == '0') {
            return 1;
        }
        if (ny > 9) {
            return 2;
        }
        long y = 0;
        for (int k = y0; k < i; k++) {
            y = y * 10 + (vb[k] - '0');
        }
        if (y == 0) {
            return 1;
        }
        if (i >= e || vb[i] != '-') {
            return 1;
        }
        int m = digits(i + 1, e, 2);
        if (m < 1 || m > 12 || i + 3 >= e || vb[i + 3] != '-') {
            return 1;
        }
        int d = digits(i + 4, e, 2);
        if (d < 1 || d > days(y, m)) {
            return 1;
        }
        year = y;
        month = m;
        pos = i + 6;
        return 0;
    }

    private static int days(long y, int m) {
        return switch (m) {
            case 2 -> (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)) ? 29 : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
        };
    }

    /** hh:mm:ss(.s+)? at i; sets pos. */
    private int timePart(int i, int e) {
        int h = digits(i, e, 2);
        if (h < 0 || i + 2 >= e || vb[i + 2] != ':') {
            return 1;
        }
        int mi = digits(i + 3, e, 2);
        if (mi < 0 || mi > 59 || i + 5 >= e || vb[i + 5] != ':') {
            return 1;
        }
        int s = digits(i + 6, e, 2);
        if (s < 0 || s > 59) {
            return 1;
        }
        int k = i + 8;
        boolean fracZero = true;
        if (k < e && vb[k] == '.') {
            int f0 = ++k;
            while (k < e && vb[k] >= '0' && vb[k] <= '9') {
                if (vb[k] != '0') {
                    fracZero = false;
                }
                k++;
            }
            if (k == f0) {
                return 1;
            }
        }
        if (h > 24 || (h == 24 && (mi != 0 || s != 0 || !fracZero))) {
            return 1;
        }
        pos = k;
        return 0;
    }

    private int tz(int i, int e) {
        if (i == e) {
            return 0;
        }
        if (vb[i] == 'Z') {
            return i + 1 == e ? 0 : 1;
        }
        if ((vb[i] != '+' && vb[i] != '-') || i + 6 != e || vb[i + 3] != ':') {
            return 1;
        }
        int h = digits(i + 1, e, 2);
        int m = digits(i + 4, e, 2);
        if (h < 0 || m < 0 || h > 14 || m > 59 || (h == 14 && m != 0)) {
            return 1;
        }
        return 0;
    }

    private int date(int i, int e, boolean withTz) {
        int r = datePart(i, e);
        if (r != 0) {
            return r;
        }
        return withTz ? tz(pos, e) : (pos == e ? 0 : 1);
    }

    private int dateTime(int i, int e) {
        int r = datePart(i, e);
        if (r != 0) {
            return r;
        }
        if (pos >= e || vb[pos] != 'T') {
            return 1;
        }
        r = timePart(pos + 1, e);
        if (r != 0) {
            return r;
        }
        return tz(pos, e);
    }

    private int timeTz(int i, int e) {
        int r = timePart(i, e);
        if (r != 0) {
            return r;
        }
        return tz(pos, e);
    }
}
