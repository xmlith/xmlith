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
package io.github.xmlith;

import java.math.BigDecimal;

/**
 * A borrowed view of one decoded, normalized value (text, CDATA, comment, PI data or
 * attribute value).
 *
 * <p><b>Lifetime:</b> a view expires when its cursor advances or closes. Every method of an
 * expired view throws {@link StaleViewException}; it never returns data from a later event.
 * Results of {@link #asString()}, {@link #copyUtf8()} and the typed conversions are immutable
 * copies that survive the view.
 *
 * <p><b>Content:</b> the value is the logical value defined by XML 1.0: references expanded,
 * line ends normalized and, for attributes, whitespace normalized. It is never the raw source
 * bytes unless those are identical to the logical value.
 *
 * <p><b>Typed conversions</b> follow the converter profile documented in
 * {@code }: XML whitespace is trimmed, no implicit
 * coercion, overflow and invalid lexical forms fail with {@link XmlErrorCategory#CONVERSION_ERROR}.
 */
public interface ValueView {
    /** Length of the normalized value in UTF-8 bytes. */
    int utf8Length();

    /** Delivers the normalized UTF-8 bytes as one or more borrowed segments. */
    void readUtf8(Utf8Sink sink);

    /** Owned copy of the normalized UTF-8 bytes. */
    byte[] copyUtf8();

    /** Owned string copy of the value. */
    String asString();

    /** True if the value is exactly equal to {@code s} (compared as Unicode code points). */
    boolean contentEquals(CharSequence s);

    long asLong();

    int asInt();

    /** {@code true}, {@code false}, {@code 1} or {@code 0} after whitespace trimming. */
    boolean asBoolean();

    /** Exact decimal: optional sign, digits, optional fraction; no exponent. */
    BigDecimal asDecimal();

    /** xs:double (converter profile v2): decimal/scientific, INF, -INF, NaN; overflow and underflow are errors. */
    double asDouble();

    /** xs:float, as {@link #asDouble()} rounded to float precision; overflow and underflow are errors. */
    float asFloat();

    /** xs:integer, unbounded. */
    java.math.BigInteger asBigInteger();

    /** xs:date without timezone, years 0001–9999. */
    java.time.LocalDate asLocalDate();

    /** xs:dateTime without timezone (a timezone is an error), fractional seconds up to nanoseconds. */
    java.time.LocalDateTime asLocalDateTime();

    /** xs:dateTime with a required timezone ({@code Z} or ±hh:mm). */
    java.time.OffsetDateTime asOffsetDateTime();
}
