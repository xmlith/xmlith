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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;

/** Converter profile v2: floating point, big integers, dates and date-times; no silent coercion. */
class TypedConversionV2Test {

    static <T> T conv(String lexical, Function<ValueView, T> f) {
        // through an attribute (normalized) and through text, in UTF-8 and UTF-16
        String doc = "<r a='" + lexical.replace("&", "&amp;").replace("'", "&apos;") + "'>" + lexical.replace("&", "&amp;").replace("<", "&lt;") + "</r>";
        T fromAttr;
        T fromText;
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(Xml.utf8(doc)))) {
            c.next();
            c.next();
            fromAttr = f.apply(c.attributeValue(0));
            if (lexical.isEmpty()) {
                return fromAttr;
            }
            c.next();
            fromText = f.apply(c.text());
        }
        if (fromAttr instanceof Double d && d.isNaN()) {
            assertTrue(((Double) fromText).isNaN());
        } else {
            assertEquals(fromAttr, fromText, lexical);
        }
        byte[] utf16 = doc.getBytes(java.nio.charset.StandardCharsets.UTF_16);
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(utf16))) {
            c.next();
            c.next();
            T a16 = f.apply(c.attributeValue(0));
            if (!(a16 instanceof Double d && d.isNaN())) {
                assertEquals(fromAttr, a16, "UTF-16 " + lexical);
            }
        }
        return fromAttr;
    }

    static void bad(String lexical, Function<ValueView, ?> f, XmlErrorCode code) {
        XmlException x = assertThrows(XmlException.class, () -> conv(lexical, f), lexical);
        assertEquals(code, x.code(), lexical);
        assertEquals(XmlErrorCategory.CONVERSION_ERROR, x.category());
    }

    @Test
    void doubles() {
        Function<ValueView, Double> d = ValueView::asDouble;
        assertEquals(1.5, conv(" 1.5 ", d));
        assertEquals(-0.0, conv("-0", d));
        assertEquals(1e10, conv("1E10", d));
        assertEquals(12.0, conv("12.", d));
        assertEquals(0.5, conv(".5", d));
        assertEquals(0.1, conv("0.1", d)); // correctly rounded
        assertEquals(Double.MAX_VALUE, conv("1.7976931348623157e308", d));
        assertEquals(Double.MIN_VALUE, conv("4.9e-324", d));
        assertEquals(Double.POSITIVE_INFINITY, conv("INF", d));
        assertEquals(Double.POSITIVE_INFINITY, conv("+INF", d));
        assertEquals(Double.NEGATIVE_INFINITY, conv("-INF", d));
        assertTrue(conv("NaN", d).isNaN());
        for (String s : new String[] {"", " ", "1,5", "0x1p3", "Infinity", "inf", "nan", "1d", "1f", "1e", "e5", ".", "+",
            "1 2", "--1", "1.2.3", "١"}) {
            bad(s, d, XmlErrorCode.INVALID_LEXICAL_VALUE);
        }
        bad("1e400", d, XmlErrorCode.NUMERIC_OVERFLOW);
        bad("-1e400", d, XmlErrorCode.NUMERIC_OVERFLOW);
        bad("1e-400", d, XmlErrorCode.NUMERIC_OVERFLOW); // non-zero literal underflows to 0
        assertEquals(0.0, conv("0e-400", d));
    }

    @Test
    void floats() {
        Function<ValueView, Float> f = ValueView::asFloat;
        assertEquals(1.5f, conv("1.5", f));
        assertEquals(Float.MAX_VALUE, conv("3.4028235e38", f));
        bad("3.5e38", f, XmlErrorCode.NUMERIC_OVERFLOW);
        bad("1e-50", f, XmlErrorCode.NUMERIC_OVERFLOW);
        assertEquals(Float.NEGATIVE_INFINITY, conv("-INF", f));
    }

    @Test
    void bigIntegers() {
        Function<ValueView, BigInteger> b = ValueView::asBigInteger;
        assertEquals(new BigInteger("123456789012345678901234567890"), conv("123456789012345678901234567890", b));
        assertEquals(BigInteger.valueOf(-5), conv(" -0005 ", b));
        assertEquals(BigInteger.valueOf(7), conv("+7", b));
        for (String s : new String[] {"", "+", "-", "1.0", "1e3", "0x10", "1 000", "٣"}) {
            bad(s, b, XmlErrorCode.INVALID_LEXICAL_VALUE);
        }
    }

    @Test
    void dates() {
        Function<ValueView, LocalDate> d = ValueView::asLocalDate;
        assertEquals(LocalDate.of(2026, 11, 28), conv(" 2026-11-28 ", d));
        assertEquals(LocalDate.of(2024, 2, 29), conv("2024-02-29", d));
        assertEquals(LocalDate.of(1, 1, 1), conv("0001-01-01", d));
        for (String s : new String[] {"2023-02-29", "2026-13-01", "2026-00-10", "2026-1-1", "26-11-28", "0000-01-01",
            "-2026-11-28", "12026-11-28", "2026-11-28Z", "2026-11-28+01:00", "2026/11/28", "2026-11-28T00:00:00"}) {
            bad(s, d, XmlErrorCode.INVALID_LEXICAL_VALUE);
        }
    }

    @Test
    void dateTimes() {
        Function<ValueView, LocalDateTime> l = ValueView::asLocalDateTime;
        Function<ValueView, OffsetDateTime> o = ValueView::asOffsetDateTime;
        assertEquals(LocalDateTime.of(2026, 11, 28, 10, 15, 30), conv("2026-11-28T10:15:30", l));
        assertEquals(LocalDateTime.of(2026, 11, 28, 10, 15, 30, 123_456_789), conv("2026-11-28T10:15:30.123456789", l));
        assertEquals(LocalDateTime.of(2026, 11, 28, 10, 15, 30, 100_000_000), conv("2026-11-28T10:15:30.1", l));
        assertEquals(OffsetDateTime.of(2026, 11, 28, 10, 15, 30, 0, ZoneOffset.UTC), conv("2026-11-28T10:15:30Z", o));
        assertEquals(OffsetDateTime.of(2026, 11, 28, 10, 15, 30, 0, ZoneOffset.ofHoursMinutes(-5, -30)),
                conv("2026-11-28T10:15:30-05:30", o));
        assertEquals(OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHours(14)), conv("2026-01-01T00:00:00+14:00", o));
        // timezone presence must match the requested type
        bad("2026-11-28T10:15:30Z", l, XmlErrorCode.INVALID_LEXICAL_VALUE);
        bad("2026-11-28T10:15:30", o, XmlErrorCode.INVALID_LEXICAL_VALUE);
        for (String s : new String[] {"2026-11-28T10:15:30.1234567891", "2026-11-28T24:00:00", "2026-11-28T10:60:00",
            "2026-11-28T10:15:60", "2026-11-28 10:15:30", "2026-11-28T10:15", "2026-11-28T10:15:30.", "2026-02-30T00:00:00"}) {
            bad(s, l, XmlErrorCode.INVALID_LEXICAL_VALUE);
        }
        for (String s : new String[] {"2026-11-28T10:15:30+14:01", "2026-11-28T10:15:30+15:00", "2026-11-28T10:15:30+05:60",
            "2026-11-28T10:15:30+0530", "2026-11-28T10:15:30z", "2026-11-28T10:15:30UTC"}) {
            bad(s, o, XmlErrorCode.INVALID_LEXICAL_VALUE);
        }
    }

    @Test
    void conversionErrorsDoNotFailTheCursorAndViewsStayLive() {
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(Xml.utf8("<r a='x'>1.5</r>")))) {
            c.next();
            c.next();
            ValueView a = c.attributeValue(0);
            assertThrows(XmlException.class, a::asDouble);
            assertEquals("x", a.asString());
            c.next();
            assertEquals(1.5, c.text().asDouble());
        }
    }
}
