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
package io.github.xmlith.core.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/**
 * Lazy normalization of validated raw spans into logical UTF-8 values, and the typed
 * converter profile.
 *
 * <p>Input spans have already been validated by the scanner (UTF-8, Char production,
 * reference syntax and targets), so normalization does not re-validate.
 */
public final class ValueCodec {
    private ValueCodec() {
    }

    /**
     * Writes the normalized value of {@code src[s, e)} into {@code dst} at {@code d}; the
     * output is never longer than the input. Returns the end index in {@code dst}.
     */
    public static int normalize(byte[] src, int s, int e, int mode, byte[] dst, int d) {
        int i = s;
        while (i < e) {
            // copy the run up to the next byte that may need normalization (word-at-a-time)
            int run = i;
            while (i + 8 <= e) {
                long w = Swar.word(src, i);
                long m = mode == Parser.MODE_TEXT ? Swar.eq(w, Swar.AMP) | Swar.eq(w, Swar.CR)
                        : mode == Parser.MODE_ATTR ? Swar.eq(w, Swar.AMP) | Swar.below(w, 0x0E)
                        : Swar.eq(w, Swar.CR);
                if (m != 0) {
                    i += Swar.firstIndex(m);
                    break;
                }
                i += 8;
            }
            if (i + 8 > e) {
                while (i < e && !special(src[i], mode)) {
                    i++;
                }
            }
            if (i > run) {
                System.arraycopy(src, run, dst, d, i - run);
                d += i - run;
            }
            if (i >= e) {
                break;
            }
            byte c = src[i];
            if (c == '&' && mode != Parser.MODE_RAW) { // '&' is literal in CDATA, comments and PIs
                int semi = i + 1;
                while (src[semi] != ';') {
                    semi++;
                }
                int cp;
                if (src[i + 1] == '#') {
                    cp = 0;
                    if (src[i + 2] == 'x') {
                        for (int k = i + 3; k < semi; k++) {
                            int ch = src[k];
                            cp = cp * 16 + (ch <= '9' ? ch - '0' : (ch | 0x20) - 'a' + 10);
                        }
                    } else {
                        for (int k = i + 2; k < semi; k++) {
                            cp = cp * 10 + (src[k] - '0');
                        }
                    }
                } else {
                    cp = switch (src[i + 1]) {
                        case 'l' -> '<';
                        case 'g' -> '>';
                        case 'q' -> '"';
                        default -> src[i + 2] == 'm' ? '&' : '\'';
                    };
                }
                d = Utf8.encode(cp, dst, d);
                i = semi + 1;
            } else if (c == '\r') {
                dst[d++] = mode == Parser.MODE_ATTR ? (byte) ' ' : (byte) '\n';
                i++;
                if (i < e && src[i] == '\n') {
                    i++;
                }
            } else if (mode == Parser.MODE_ATTR && (c == '\n' || c == '\t')) {
                dst[d++] = ' ';
                i++;
            } else {
                dst[d++] = c;
                i++;
            }
        }
        return d;
    }

    private static boolean special(byte c, int mode) {
        return c == '\r' || (mode != Parser.MODE_RAW && c == '&') || (mode == Parser.MODE_ATTR && (c == '\n' || c == '\t'));
    }


    private static XmlException invalid(String what) {
        return new XmlException(XmlErrorCode.INVALID_LEXICAL_VALUE, "invalid lexical form for " + what, XmlLocation.UNKNOWN);
    }

    private static boolean ws(byte c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /** Integer in [min, max]: XML whitespace trimmed, optional sign, ASCII digits, no other forms. */
    public static long parseLong(byte[] b, int s, int e, long min, long max, String what) {
        while (s < e && ws(b[s])) {
            s++;
        }
        while (e > s && ws(b[e - 1])) {
            e--;
        }
        if (s == e) {
            throw invalid(what);
        }
        boolean neg = false;
        if (b[s] == '-' || b[s] == '+') {
            neg = b[s] == '-';
            s++;
            if (s == e) {
                throw invalid(what);
            }
        }
        // accumulate negatively to cover Long.MIN_VALUE
        long acc = 0;
        long limit = neg ? min : -max;
        long multmin = limit / 10;
        for (int i = s; i < e; i++) {
            int dgt = b[i] - '0';
            if (dgt < 0 || dgt > 9) {
                throw invalid(what);
            }
            if (acc < multmin) {
                throw overflow(what);
            }
            acc *= 10;
            if (acc < limit + dgt) {
                throw overflow(what);
            }
            acc -= dgt;
        }
        return neg ? acc : -acc;
    }

    private static XmlException overflow(String what) {
        return new XmlException(XmlErrorCode.NUMERIC_OVERFLOW, what + " value out of range", XmlLocation.UNKNOWN);
    }

    /** xs:boolean lexical space: true, false, 1, 0 (whitespace trimmed). */
    public static boolean parseBoolean(byte[] b, int s, int e) {
        while (s < e && ws(b[s])) {
            s++;
        }
        while (e > s && ws(b[e - 1])) {
            e--;
        }
        int n = e - s;
        if (n == 1) {
            if (b[s] == '1') {
                return true;
            }
            if (b[s] == '0') {
                return false;
            }
        } else if (n == 4 && b[s] == 't' && b[s + 1] == 'r' && b[s + 2] == 'u' && b[s + 3] == 'e') {
            return true;
        } else if (n == 5 && b[s] == 'f' && b[s + 1] == 'a' && b[s + 2] == 'l' && b[s + 3] == 's' && b[s + 4] == 'e') {
            return false;
        }
        throw invalid("boolean");
    }

    /**
     * xs:decimal lexical space {@code (+|-)?([0-9]+(.[0-9]*)?|.[0-9]+)}: no exponent, no
     * NaN/INF. Scale equals the number of fraction digits written (trailing zeros kept).
     */
    public static BigDecimal parseDecimal(byte[] b, int s, int e) {
        while (s < e && ws(b[s])) {
            s++;
        }
        while (e > s && ws(b[e - 1])) {
            e--;
        }
        if (s == e) {
            throw invalid("decimal");
        }
        boolean neg = false;
        if (b[s] == '-' || b[s] == '+') {
            neg = b[s] == '-';
            s++;
        }
        int intDigits = 0;
        int fracDigits = 0;
        boolean dot = false;
        long unscaled = 0;
        boolean small = true;
        for (int i = s; i < e; i++) {
            byte c = b[i];
            if (c == '.') {
                if (dot) {
                    throw invalid("decimal");
                }
                dot = true;
                continue;
            }
            int dgt = c - '0';
            if (dgt < 0 || dgt > 9) {
                throw invalid("decimal");
            }
            if (dot) {
                fracDigits++;
            } else {
                intDigits++;
            }
            if (small) {
                if (unscaled > (Long.MAX_VALUE - dgt) / 10) {
                    small = false;
                } else {
                    unscaled = unscaled * 10 + dgt;
                }
            }
        }
        if (intDigits + fracDigits == 0) {
            throw invalid("decimal");
        }
        if (small) {
            return BigDecimal.valueOf(neg ? -unscaled : unscaled, fracDigits);
        }
        StringBuilder sb = new StringBuilder(e - s);
        for (int i = s; i < e; i++) {
            if (b[i] != '.') {
                sb.append((char) b[i]);
            }
        }
        BigInteger bi = new BigInteger(sb.toString());
        return new BigDecimal(neg ? bi.negate() : bi, fracDigits);
    }


    /** Trimmed ASCII text of the value, or null if it contains non-ASCII bytes (never valid in these lexical spaces). */
    private static String trimmedAscii(byte[] b, int s, int e) {
        while (s < e && ws(b[s])) {
            s++;
        }
        while (e > s && ws(b[e - 1])) {
            e--;
        }
        for (int i = s; i < e; i++) {
            if (b[i] < 0) {
                return null;
            }
        }
        return new String(b, s, e - s, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** {@code [+-]?([0-9]+(\.[0-9]*)?|\.[0-9]+)([eE][+-]?[0-9]+)?} (hand-written; no regular expressions). */
    static boolean isDoubleLexical(String t) {
        int i = 0;
        int n = t.length();
        if (i < n && (t.charAt(i) == '+' || t.charAt(i) == '-')) {
            i++;
        }
        int digits = 0;
        while (i < n && isDigit(t.charAt(i))) {
            i++;
            digits++;
        }
        if (i < n && t.charAt(i) == '.') {
            i++;
            while (i < n && isDigit(t.charAt(i))) {
                i++;
                digits++;
            }
        }
        if (digits == 0) {
            return false;
        }
        if (i < n && (t.charAt(i) == 'e' || t.charAt(i) == 'E')) {
            i++;
            if (i < n && (t.charAt(i) == '+' || t.charAt(i) == '-')) {
                i++;
            }
            int ed = 0;
            while (i < n && isDigit(t.charAt(i))) {
                i++;
                ed++;
            }
            if (ed == 0) {
                return false;
            }
        }
        return i == n;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean digits(String t, int from, int to) {
        if (to > t.length()) {
            return false;
        }
        for (int i = from; i < to; i++) {
            if (!isDigit(t.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * xs:double lexical space: decimal or scientific notation, {@code INF}, {@code -INF}, {@code +INF},
     * {@code NaN}. Correctly rounded. A finite literal that rounds to infinity, or a non-zero literal
     * that rounds to zero, is NUMERIC_OVERFLOW (never silently coerced). Java-only forms (hex, Infinity,
     * type suffixes) are invalid.
     */
    public static double parseDouble(byte[] b, int s, int e, boolean asFloat) {
        String what = asFloat ? "float" : "double";
        String t = trimmedAscii(b, s, e);
        if (t == null || t.isEmpty()) {
            throw invalid(what);
        }
        switch (t) {
            case "INF", "+INF":
                return Double.POSITIVE_INFINITY;
            case "-INF":
                return Double.NEGATIVE_INFINITY;
            case "NaN":
                return Double.NaN;
            default:
                break;
        }
        if (!isDoubleLexical(t)) {
            throw invalid(what);
        }
        double v = Double.parseDouble(t);
        double r = asFloat ? (float) v : v;
        if (Double.isInfinite(r)) {
            throw overflow(what);
        }
        if (r == 0 && !zeroLiteral(t)) {
            throw overflow(what);
        }
        return r;
    }

    private static boolean zeroLiteral(String t) {
        int ex = Math.max(t.indexOf('e'), t.indexOf('E'));
        String m = ex < 0 ? t : t.substring(0, ex);
        for (int i = 0; i < m.length(); i++) {
            char c = m.charAt(i);
            if (c >= '1' && c <= '9') {
                return false;
            }
        }
        return true;
    }

    /** xs:integer: optional sign, ASCII digits, unbounded. */
    public static java.math.BigInteger parseBigInteger(byte[] b, int s, int e) {
        String t = trimmedAscii(b, s, e);
        int st = t == null ? 0 : (t.startsWith("+") || t.startsWith("-") ? 1 : 0);
        if (t == null || t.length() == st || !digits(t, st, t.length())) {
            throw invalid("integer");
        }
        return new java.math.BigInteger(t.startsWith("+") ? t.substring(1) : t);
    }

    /** {@code YYYY-MM-DD} at {@code i} (fixed width). */
    private static boolean dateShape(String t, int i) {
        return digits(t, i, i + 4) && t.length() > i + 9 && t.charAt(i + 4) == '-' && digits(t, i + 5, i + 7)
                && t.charAt(i + 7) == '-' && digits(t, i + 8, i + 10);
    }

    /**
     * xs:date without timezone, years 0001–9999. A timezone, year 0000, negative or 5+ digit years and
     * invalid calendar dates are INVALID_LEXICAL_VALUE.
     */
    public static java.time.LocalDate parseDate(byte[] b, int s, int e) {
        String t = trimmedAscii(b, s, e);
        if (t == null || t.length() != 10 || !dateShape(t, 0)) {
            throw invalid("date");
        }
        return date(t.substring(0, 4), t.substring(5, 7), t.substring(8, 10), "date");
    }

    private static java.time.LocalDate date(String y, String mo, String d, String what) {
        int year = Integer.parseInt(y);
        if (year == 0) {
            throw invalid(what);
        }
        try {
            return java.time.LocalDate.of(year, Integer.parseInt(mo), Integer.parseInt(d));
        } catch (java.time.DateTimeException x) {
            throw invalid(what);
        }
    }

    /**
     * xs:dateTime. {@code zoned}: the timezone ({@code Z} or ±hh:mm, |offset| <= 14:00) is required;
     * otherwise it must be absent. Fractional seconds up to 9 digits (more is invalid, never truncated);
     * hour 24 (end of day) is not supported (invalid).
     */
    public static Object parseDateTime(byte[] b, int s, int e, boolean zoned) {
        String what = zoned ? "dateTime with timezone" : "dateTime without timezone";
        String t = trimmedAscii(b, s, e);
        // YYYY-MM-DDThh:mm:ss(.f+)?(Z|[+-]hh:mm)?
        if (t == null || t.length() < 19 || !dateShape(t, 0) || t.charAt(10) != 'T' || !digits(t, 11, 13)
                || t.charAt(13) != ':' || !digits(t, 14, 16) || t.charAt(16) != ':' || !digits(t, 17, 19)) {
            throw invalid(what);
        }
        int i = 19;
        String frac = null;
        if (i < t.length() && t.charAt(i) == '.') {
            int fs = ++i;
            while (i < t.length() && isDigit(t.charAt(i))) {
                i++;
            }
            if (i == fs) {
                throw invalid(what);
            }
            frac = t.substring(fs, i);
        }
        String z = i < t.length() ? t.substring(i) : null;
        boolean zoneOk = z == null || z.equals("Z") || (z.length() == 6 && (z.charAt(0) == '+' || z.charAt(0) == '-')
                && digits(z, 1, 3) && z.charAt(3) == ':' && digits(z, 4, 6));
        if (!zoneOk || (z != null) != zoned) {
            throw invalid(what);
        }
        java.time.LocalDate d = date(t.substring(0, 4), t.substring(5, 7), t.substring(8, 10), what);
        int nanos = 0;
        if (frac != null) {
            if (frac.length() > 9) {
                throw invalid(what);
            }
            nanos = Integer.parseInt((frac + "000000000").substring(0, 9));
        }
        java.time.LocalDateTime ldt;
        try {
            ldt = d.atTime(java.time.LocalTime.of(Integer.parseInt(t.substring(11, 13)), Integer.parseInt(t.substring(14, 16)),
                    Integer.parseInt(t.substring(17, 19)), nanos));
        } catch (java.time.DateTimeException x) {
            throw invalid(what);
        }
        if (!zoned) {
            return ldt;
        }
        java.time.ZoneOffset off;
        if (z.equals("Z")) {
            off = java.time.ZoneOffset.UTC;
        } else {
            int h = Integer.parseInt(z.substring(1, 3));
            int mi = Integer.parseInt(z.substring(4, 6));
            if (mi > 59 || h > 14 || (h == 14 && mi != 0)) {
                throw invalid(what);
            }
            int secs = (h * 3600 + mi * 60) * (z.charAt(0) == '-' ? -1 : 1);
            off = java.time.ZoneOffset.ofTotalSeconds(secs);
        }
        return java.time.OffsetDateTime.of(ldt, off);
    }
}
