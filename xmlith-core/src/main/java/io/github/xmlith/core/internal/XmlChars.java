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

/**
 * XML 1.0 (Fifth Edition) character and name classification by code point ranges from the
 * normative productions [2] Char, [4] NameStartChar and [4a] NameChar. Not Java identifier
 * rules.
 */
public final class XmlChars {
    private XmlChars() {
    }

    /** ASCII name-start characters (excluding ':'), bit table. */
    static final boolean[] ASCII_NAME_START = new boolean[128];
    /** ASCII name characters (excluding ':'). */
    static final boolean[] ASCII_NAME_CHAR = new boolean[128];

    static {
        for (int c = 'a'; c <= 'z'; c++) {
            ASCII_NAME_START[c] = true;
            ASCII_NAME_CHAR[c] = true;
        }
        for (int c = 'A'; c <= 'Z'; c++) {
            ASCII_NAME_START[c] = true;
            ASCII_NAME_CHAR[c] = true;
        }
        ASCII_NAME_START['_'] = true;
        ASCII_NAME_CHAR['_'] = true;
        for (int c = '0'; c <= '9'; c++) {
            ASCII_NAME_CHAR[c] = true;
        }
        ASCII_NAME_CHAR['-'] = true;
        ASCII_NAME_CHAR['.'] = true;
    }

    /** [2] Char. */
    public static boolean isChar(int c) {
        if (c < 0x20) {
            return c == 0x9 || c == 0xA || c == 0xD;
        }
        return c <= 0xD7FF || (c >= 0xE000 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0x10FFFF);
    }

    /** [3] S. */
    public static boolean isSpace(int c) {
        return c == 0x20 || c == 0x9 || c == 0xA || c == 0xD;
    }

    /** [4] NameStartChar excluding ':' (colon handled by the QName layer). */
    public static boolean isNameStartNoColon(int c) {
        if (c < 0x80) {
            return c >= 0 && ASCII_NAME_START[c];
        }
        return (c >= 0xC0 && c <= 0xD6) || (c >= 0xD8 && c <= 0xF6) || (c >= 0xF8 && c <= 0x2FF)
                || (c >= 0x370 && c <= 0x37D) || (c >= 0x37F && c <= 0x1FFF) || (c >= 0x200C && c <= 0x200D)
                || (c >= 0x2070 && c <= 0x218F) || (c >= 0x2C00 && c <= 0x2FEF) || (c >= 0x3001 && c <= 0xD7FF)
                || (c >= 0xF900 && c <= 0xFDCF) || (c >= 0xFDF0 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0xEFFFF);
    }

    /** [4a] NameChar excluding ':'. */
    public static boolean isNameCharNoColon(int c) {
        if (c < 0x80) {
            return c >= 0 && ASCII_NAME_CHAR[c];
        }
        return isNameStartNoColon(c) || c == 0xB7 || (c >= 0x300 && c <= 0x36F) || (c >= 0x203F && c <= 0x2040);
    }

    /** True if {@code s} matches [5] Name. */
    public static boolean isName(CharSequence s) {
        if (s.isEmpty()) {
            return false;
        }
        int i = 0;
        boolean first = true;
        while (i < s.length()) {
            int c = Character.codePointAt(s, i);
            if (c >= 0xD800 && c <= 0xDFFF) {
                return false; // unpaired surrogate
            }
            boolean ok = c == ':' || (first ? isNameStartNoColon(c) : isNameCharNoColon(c));
            if (!ok) {
                return false;
            }
            first = false;
            i += Character.charCount(c);
        }
        return true;
    }

    /** True if {@code s} matches NCName (Name without ':'). */
    public static boolean isNCName(CharSequence s) {
        if (!isName(s)) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ':') {
                return false;
            }
        }
        return true;
    }


    /** Text content classes. 0 = plain (consumed by the fast loop). */
    static final byte C_PLAIN = 0;
    static final byte C_LT = 1;
    static final byte C_AMP = 2;
    static final byte C_CR = 3;
    static final byte C_GT = 4;
    static final byte C_HIGH = 5;
    static final byte C_INVALID = 6;
    static final byte C_QUOTE = 7;
    static final byte C_WS = 8;
    static final byte C_SPECIAL = 9;
    /** LF in text and raw sections: plain content, but the scanner records the line end (location tracking). */
    static final byte C_LF = 10;

    /** Character data in content: special '<', '&', '\r', '>', bytes >= 0x80, invalid controls. */
    static final byte[] TEXT = new byte[256];
    /** Attribute values: special '<', '&', quotes, '\t' '\n' '\r', high bytes, controls. */
    static final byte[] ATTR = new byte[256];
    /**
     * Raw sections (CDATA, comment, PI): special '\r', high, controls, and the section's
     * terminator lead byte (']' for CDATA, '-' for comments, '?' for PIs) handled by caller via C_SPECIAL.
     */
    static final byte[] CDATA = new byte[256];
    static final byte[] COMMENT = new byte[256];
    static final byte[] PI = new byte[256];

    static {
        byte[][] all = {TEXT, ATTR, CDATA, COMMENT, PI};
        for (byte[] t : all) {
            for (int c = 0; c < 0x20; c++) {
                t[c] = C_INVALID;
            }
            t['\t'] = C_PLAIN;
            t['\n'] = C_PLAIN;
            t['\r'] = C_CR;
            for (int c = 0x80; c < 0x100; c++) {
                t[c] = C_HIGH;
            }
        }
        TEXT['<'] = C_LT;
        TEXT['&'] = C_AMP;
        TEXT['>'] = C_GT;
        ATTR['<'] = C_LT;
        ATTR['&'] = C_AMP;
        ATTR['"'] = C_QUOTE;
        ATTR['\''] = C_QUOTE;
        ATTR['\t'] = C_WS;
        ATTR['\n'] = C_WS;
        TEXT['\n'] = C_LF;
        CDATA['\n'] = C_LF;
        COMMENT['\n'] = C_LF;
        PI['\n'] = C_LF;
        CDATA[']'] = C_SPECIAL;
        COMMENT['-'] = C_SPECIAL;
        PI['?'] = C_SPECIAL;
    }
}
