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
package io.github.xmlith.binding.spi;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.Utf8;
import io.github.xmlith.core.internal.ValueCodec;

/**
 * Lexical conversions shared by generated codecs, the annotation processor (default-value validation) and the
 * schema code generator: the kernel converter profile v2 for parsing ({@code ValueCodec}), canonical forms for
 * writing. No other coercion.
 */
public final class Values {
    private Values() {
    }

    /** Simple types supported by the binding, with the names the processor uses. */
    public enum Kind {
        STRING, BOOLEAN, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BIG_INTEGER, BIG_DECIMAL, LOCAL_DATE, LOCAL_DATE_TIME,
        OFFSET_DATE_TIME
    }

    /** Parses a lexical value (as in a document) into the boxed Java value of {@code kind}. */
    public static Object parse(Kind kind, String lexical) {
        byte[] b = Utf8.encodeStrict(lexical, "lexical value");
        return parse(kind, b, 0, b.length);
    }

    static Object parse(Kind kind, byte[] b, int s, int e) {
        return switch (kind) {
            case STRING -> new String(b, s, e - s, java.nio.charset.StandardCharsets.UTF_8);
            case BOOLEAN -> ValueCodec.parseBoolean(b, s, e);
            case BYTE -> (byte) ValueCodec.parseLong(b, s, e, Byte.MIN_VALUE, Byte.MAX_VALUE, "byte");
            case SHORT -> (short) ValueCodec.parseLong(b, s, e, Short.MIN_VALUE, Short.MAX_VALUE, "short");
            case INT -> (int) ValueCodec.parseLong(b, s, e, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
            case LONG -> ValueCodec.parseLong(b, s, e, Long.MIN_VALUE, Long.MAX_VALUE, "long");
            case FLOAT -> (float) ValueCodec.parseDouble(b, s, e, true);
            case DOUBLE -> ValueCodec.parseDouble(b, s, e, false);
            case BIG_INTEGER -> ValueCodec.parseBigInteger(b, s, e);
            case BIG_DECIMAL -> ValueCodec.parseDecimal(b, s, e);
            case LOCAL_DATE -> ValueCodec.parseDate(b, s, e);
            case LOCAL_DATE_TIME -> ValueCodec.parseDateTime(b, s, e, false);
            case OFFSET_DATE_TIME -> ValueCodec.parseDateTime(b, s, e, true);
        };
    }


    public static String format(double d) {
        if (Double.isNaN(d)) {
            return "NaN";
        }
        if (Double.isInfinite(d)) {
            return d > 0 ? "INF" : "-INF";
        }
        return Double.toString(d);
    }

    public static String format(float f) {
        if (Float.isNaN(f)) {
            return "NaN";
        }
        if (Float.isInfinite(f)) {
            return f > 0 ? "INF" : "-INF";
        }
        return Float.toString(f);
    }

    public static String format(BigDecimal d) {
        return d.toPlainString();
    }

    /**
     * {@link BigDecimal#toPlainString()} into {@code dst} (at least 64 chars) without building strings (A2): for a
     * value whose unscaled part has at most 18 digits and whose scale lies in [-40, 40]; returns the length written, or -1
     * when the value is outside that range (format it with {@link #format(BigDecimal)}). Equal to {@code toPlainString}
     * on every value it accepts (randomized test against the JDK).
     */
    public static int formatPlain(BigDecimal d, char[] dst) {
        int scale = d.scale();
        if (scale > 40 || scale < -40 || d.precision() > 18) {
            return -1;
        }
        long u = scale == 0 ? d.longValueExact() : d.unscaledValue().longValue();
        // digits of |u| right-aligned in dst[44, 64) (negative arithmetic: no overflow at Long.MIN_VALUE)
        int end = 64;
        int p = end;
        long x = u < 0 ? u : -u;
        do {
            dst[--p] = (char) ('0' - (x % 10));
            x /= 10;
        } while (x != 0);
        int digits = end - p;
        int o = 0;
        if (u == 0 && scale < 0) {
            dst[0] = '0';
            return 1;
        }
        if (u < 0) {
            dst[o++] = '-';
        }
        if (scale <= 0) {
            System.arraycopy(dst, p, dst, o, digits);
            o += digits;
            for (int i = 0; i < -scale; i++) {
                dst[o++] = '0';
            }
            return o;
        }
        int insertion = digits - scale;
        if (insertion > 0) {
            System.arraycopy(dst, p, dst, o, insertion);
            o += insertion;
            dst[o++] = '.';
            System.arraycopy(dst, p + insertion, dst, o, scale);
            return o + scale;
        }
        dst[o++] = '0';
        dst[o++] = '.';
        for (int i = 0; i < -insertion; i++) {
            dst[o++] = '0';
        }
        System.arraycopy(dst, p, dst, o, digits);
        return o + digits;
    }

    public static String format(BigInteger i) {
        return i.toString();
    }

    public static String format(LocalDate d) {
        checkYear(d.getYear());
        return d.toString();
    }

    public static String format(LocalDateTime d) {
        checkYear(d.getYear());
        return DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(d);
    }

    public static String format(OffsetDateTime d) {
        checkYear(d.getYear());
        if (d.getOffset().getTotalSeconds() % 60 != 0) {
            throw unrepresentable("offset with seconds " + d.getOffset());
        }
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(d);
    }

    private static void checkYear(int y) {
        if (y < 1 || y > 9999) {
            throw unrepresentable("year " + y + " (supported: 0001-9999)");
        }
    }

    static XmlException unrepresentable(String what) {
        return new XmlException(XmlErrorCode.BIND_INVALID_VALUE, "value cannot be written: " + what, XmlLocation.UNKNOWN);
    }
}
