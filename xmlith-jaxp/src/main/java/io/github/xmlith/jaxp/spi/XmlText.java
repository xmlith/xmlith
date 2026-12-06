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
package io.github.xmlith.jaxp.spi;

/**
 * The strict XML 1.0 (Fifth Edition) character and name rules of the native kernel, for content that reaches a
 * provider without passing the native parser: caller DOM nodes, parameter values, expressions, provider results. A
 * code-point-for-code-point copy of the kernel's {@code XmlChars} (pinned by an exhaustive test) so that the provider
 * bridges do not depend on kernel internals. Unpaired surrogates are always invalid; nothing is ever replaced.
 */
public final class XmlText {
    private XmlText() {
    }

    /** [2] Char. */
    public static boolean isChar(int c) {
        if (c < 0x20) {
            return c == 0x9 || c == 0xA || c == 0xD;
        }
        return c <= 0xD7FF || (c >= 0xE000 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0x10FFFF);
    }

    /** [4] NameStartChar without ':'. */
    public static boolean isNameStart(int c) {
        if (c < 0x80) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
        }
        return (c >= 0xC0 && c <= 0xD6) || (c >= 0xD8 && c <= 0xF6) || (c >= 0xF8 && c <= 0x2FF)
                || (c >= 0x370 && c <= 0x37D) || (c >= 0x37F && c <= 0x1FFF) || (c >= 0x200C && c <= 0x200D)
                || (c >= 0x2070 && c <= 0x218F) || (c >= 0x2C00 && c <= 0x2FEF) || (c >= 0x3001 && c <= 0xD7FF)
                || (c >= 0xF900 && c <= 0xFDCF) || (c >= 0xFDF0 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0xEFFFF);
    }

    /** [4a] NameChar without ':'. */
    public static boolean isNameChar(int c) {
        if (c < 0x80) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-'
                    || c == '.';
        }
        return isNameStart(c) || c == 0xB7 || (c >= 0x300 && c <= 0x36F) || (c >= 0x203F && c <= 0x2040);
    }

    /** NCName: a [5] Name without ':'; false for null, empty and any unpaired surrogate. */
    public static boolean isNcName(CharSequence s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); ) {
            int c = Character.codePointAt(s, i);
            if (c >= 0xD800 && c <= 0xDFFF) {
                return false;
            }
            if (!(i == 0 ? isNameStart(c) : isNameChar(c))) {
                return false;
            }
            i += Character.charCount(c);
        }
        return true;
    }

    /** Index of the first UTF-16 unit that is not part of an XML 1.0 Char (an unpaired surrogate included), or -1. */
    public static int firstInvalid(CharSequence s) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char ch = s.charAt(i);
            if (ch >= 0x20 && ch < 0xD800) {
                continue; // the common case
            }
            if (Character.isHighSurrogate(ch) && i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                i++; // a pair: every supplementary code point is a Char
                continue;
            }
            if (Character.isSurrogate(ch) || !isChar(ch)) {
                return i;
            }
        }
        return -1;
    }

    /** True if every character of {@code s} is an XML 1.0 Char and every surrogate is paired. */
    public static boolean isText(CharSequence s) {
        return firstInvalid(s) < 0;
    }

    /**
     * A diagnostic for the first invalid unit of {@code s}: its code unit and index, never the surrounding content
     * (values may be confidential).
     */
    public static String describeInvalid(CharSequence s) {
        int i = firstInvalid(s);
        return i < 0 ? "valid" : String.format("U+%04X at index %d is not an XML 1.0 character (or is an unpaired surrogate)",
                (int) s.charAt(i), i);
    }

    /** Returns {@code s} or throws {@link IllegalArgumentException} naming {@code what} and the first invalid unit. */
    public static String requireText(String s, String what) {
        if (firstInvalid(s) >= 0) {
            throw new IllegalArgumentException(what + ": " + describeInvalid(s));
        }
        return s;
    }

    /**
     * The longest prefix of {@code s} with at most {@code max} UTF-16 units that does not end inside a surrogate pair.
     */
    public static String truncate(String s, int max) {
        if (s.length() <= max) {
            return s;
        }
        int end = max;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1)) && Character.isLowSurrogate(s.charAt(end))) {
            end--;
        }
        return s.substring(0, end);
    }
}
