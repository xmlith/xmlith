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
import static io.github.xmlith.core.Xml.fails;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.core.internal.Utf8;

/** Strict UTF-8 decoding: every ill-formed sequence class rejected in every token context. */
class Utf8Test {

    static byte[] hex(String h) {
        String[] parts = h.trim().split("\\s+");
        byte[] b = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            b[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        return b;
    }

    /** Ill-formed sequences (Unicode Table 3-7 violations). */
    static final List<String> INVALID = List.of(
            "80", "BF", "C0 80", "C1 BF", "C2", "C2 41", "E0 80 80", "E0 9F BF", "ED A0 80", "ED BF BF",
            "E1 80", "E1 41 80", "F0 80 80 80", "F0 8F BF BF", "F4 90 80 80", "F5 80 80 80", "F8 88 80 80 80",
            "FC 84 80 80 80 80", "FE", "FF", "F0 90 80", "EF BF");

    static byte[] wrap(String prefix, byte[] mid, String suffix) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(prefix.getBytes(StandardCharsets.US_ASCII));
        o.writeBytes(mid);
        o.writeBytes(suffix.getBytes(StandardCharsets.US_ASCII));
        return o.toByteArray();
    }

    @Test
    void decoderAcceptsBoundaryScalars() {
        int[] cps = {0x80, 0x7FF, 0x800, 0xD7FF, 0xE000, 0xFFFD, 0x10000, 0x10FFFF};
        for (int cp : cps) {
            byte[] b = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
            long r = Utf8.decode(b, 0, b.length);
            assertEquals(cp, (int) (r >>> 8));
            assertEquals(b.length, (int) (r & 0xFF));
        }
    }

    @Test
    void decoderRejectsIllFormed() {
        for (String h : INVALID) {
            byte[] b = hex(h);
            long r = Utf8.decode(b, 0, b.length);
            org.junit.jupiter.api.Assertions.assertTrue(r == Utf8.INVALID || r == Utf8.TRUNCATED, h);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "attr", "comment", "pi", "cdata", "name", "attrname", "prolog"})
    void parserRejectsIllFormedInEveryContext(String ctx) {
        for (String h : INVALID) {
            byte[] bad = hex(h);
            byte[] doc = switch (ctx) {
                case "text" -> wrap("<a>x", bad, "y</a>");
                case "attr" -> wrap("<a v='x", bad, "y'/>");
                case "comment" -> wrap("<a><!--x", bad, "y--></a>");
                case "pi" -> wrap("<a><?p x", bad, "y?></a>");
                case "cdata" -> wrap("<a><![CDATA[x", bad, "y]]></a>");
                case "name" -> wrap("<a", bad, "/>");
                case "attrname" -> wrap("<a b", bad, "='1'/>");
                default -> wrap("<a/><!--", bad, "-->");
            };
            var e = Xml.failure(() -> Xml.trace(doc));
            boolean ok = e.code() == XmlErrorCode.INVALID_UTF8
                    || (ctx.startsWith("name") || ctx.equals("attrname")) && e.code() == XmlErrorCode.MALFORMED_START_TAG;
            org.junit.jupiter.api.Assertions.assertTrue(ok, ctx + " " + h + " -> " + e.code());
            // name contexts: the scanner stops at the first non-name byte; ill-formed bytes must still be reported
            // as INVALID_UTF8 when they are decoded, which happens for every lead byte >= 0x80
            assertEquals(XmlErrorCode.INVALID_UTF8, e.code(), ctx + " " + h);
        }
    }

    @Test
    void nonCharactersAreRejected() {
        fails(wrap("<a>", hex("EF BF BE"), "</a>"), XmlErrorCode.INVALID_CHARACTER);
        fails(wrap("<a>", hex("EF BF BF"), "</a>"), XmlErrorCode.INVALID_CHARACTER);
        fails(wrap("<a x='", hex("EF BF BF"), "'/>"), XmlErrorCode.INVALID_CHARACTER);
    }

    @Test
    void truncatedAtEndOfInput() {
        fails(wrap("<a/><!--", hex("E2 82"), ""), XmlErrorCode.INVALID_UTF8);
        fails(wrap("<a>", hex("F0 9F 98"), ""), XmlErrorCode.INVALID_UTF8);
    }

    @Test
    void validMultibyteEverywhere() {
        String s = "é€😀𝄞";
        String doc = "<é a" + s + "='" + s + "'><!--" + s + "--><?p" + "é " + s + "?><![CDATA[" + s + "]]>" + s + "</é>";
        var t = Xml.trace(Xml.utf8(doc));
        assertEquals("S {}é {}a" + s + "=\"" + s + "\"", t.get(1));
        assertEquals("C " + s, t.get(2));
        assertEquals("P pé " + s, t.get(3));
        assertEquals("T " + s + s, t.get(4));
    }
}
