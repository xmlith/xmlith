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
 * Strict UTF-8 (RFC 3629 / Unicode Table 3-7 well-formed byte sequences): rejects overlong
 * forms, encoded surrogates, values above U+10FFFF, stray continuation bytes and truncated
 * sequences.
 */
public final class Utf8 {
    private Utf8() {
    }

    /** Return value of {@link #decode} when the sequence is ill-formed. */
    public static final long INVALID = -1L;
    /** Return value of {@link #decode} when more bytes are needed (truncated at {@code end}). */
    public static final long TRUNCATED = -2L;

    /**
     * Decodes one multi-byte sequence whose lead byte is at {@code p} ({@code b[p] < 0}).
     *
     * @return {@code (codePoint << 8) | length} or {@link #INVALID} / {@link #TRUNCATED}
     */
    public static long decode(byte[] b, int p, int end) {
        int b0 = b[p] & 0xFF;
        if (b0 < 0xC2) {
            return INVALID; // continuation byte as lead, or overlong C0/C1
        }
        if (b0 < 0xE0) {
            if (p + 1 >= end) {
                return TRUNCATED;
            }
            int b1 = b[p + 1] & 0xFF;
            if ((b1 & 0xC0) != 0x80) {
                return INVALID;
            }
            return ((long) (((b0 & 0x1F) << 6) | (b1 & 0x3F)) << 8) | 2;
        }
        if (b0 < 0xF0) {
            if (p + 1 >= end) {
                return TRUNCATED;
            }
            int b1 = b[p + 1] & 0xFF;
            int lo = b0 == 0xE0 ? 0xA0 : 0x80;
            int hi = b0 == 0xED ? 0x9F : 0xBF;
            if (b1 < lo || b1 > hi) {
                return INVALID;
            }
            if (p + 2 >= end) {
                return TRUNCATED;
            }
            int b2 = b[p + 2] & 0xFF;
            if ((b2 & 0xC0) != 0x80) {
                return INVALID;
            }
            return ((long) (((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F)) << 8) | 3;
        }
        if (b0 < 0xF5) {
            if (p + 1 >= end) {
                return TRUNCATED;
            }
            int b1 = b[p + 1] & 0xFF;
            int lo = b0 == 0xF0 ? 0x90 : 0x80;
            int hi = b0 == 0xF4 ? 0x8F : 0xBF;
            if (b1 < lo || b1 > hi) {
                return INVALID;
            }
            if (p + 2 >= end) {
                return TRUNCATED;
            }
            int b2 = b[p + 2] & 0xFF;
            if ((b2 & 0xC0) != 0x80) {
                return INVALID;
            }
            if (p + 3 >= end) {
                return TRUNCATED;
            }
            int b3 = b[p + 3] & 0xFF;
            if ((b3 & 0xC0) != 0x80) {
                return INVALID;
            }
            return ((long) (((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F)) << 8) | 4;
        }
        return INVALID;
    }

    /** Length of the sequence announced by lead byte {@code b0} (1 for ASCII, 0 if invalid lead). */
    public static int sequenceLength(int b0) {
        b0 &= 0xFF;
        if (b0 < 0x80) {
            return 1;
        }
        if (b0 < 0xC2) {
            return 0;
        }
        if (b0 < 0xE0) {
            return 2;
        }
        if (b0 < 0xF0) {
            return 3;
        }
        return b0 < 0xF5 ? 4 : 0;
    }

    /** Number of UTF-8 bytes for a code point. */
    public static int encodedLength(int cp) {
        return cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
    }

    /** Encodes {@code cp} at {@code p}; returns new position. */
    public static int encode(int cp, byte[] out, int p) {
        if (cp < 0x80) {
            out[p++] = (byte) cp;
        } else if (cp < 0x800) {
            out[p++] = (byte) (0xC0 | (cp >> 6));
            out[p++] = (byte) (0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out[p++] = (byte) (0xE0 | (cp >> 12));
            out[p++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
            out[p++] = (byte) (0x80 | (cp & 0x3F));
        } else {
            out[p++] = (byte) (0xF0 | (cp >> 18));
            out[p++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
            out[p++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
            out[p++] = (byte) (0x80 | (cp & 0x3F));
        }
        return p;
    }

    /**
     * Strict UTF-8 encoding of a semantic configuration string (filter constant, namespace URI, name).
     * Unlike {@link String#getBytes(java.nio.charset.Charset)}, which silently replaces an unpaired surrogate with
     * {@code '?'}, a malformed UTF-16 sequence is rejected: the string has no Unicode scalar-value interpretation, so
     * it cannot be compared with document content.
     *
     * @param what describes the string in the error message (e.g. "filter constant for field x")
     * @throws IllegalArgumentException if {@code s} contains an unpaired high or low surrogate
     */
    public static byte[] encodeStrict(String s, String what) {
        requireWellFormed(s, what);
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8); // exact for well-formed UTF-16
    }

    /**
     * Rejects a string that is not well-formed UTF-16 (an unpaired surrogate code unit), see {@link #encodeStrict}.
     *
     * @throws IllegalArgumentException naming the index of the first unpaired surrogate
     */
    public static String requireWellFormed(String s, String what) {
        int i = firstUnpairedSurrogate(s);
        if (i >= 0) {
            throw new IllegalArgumentException(what + " contains an unpaired " + (Character.isHighSurrogate(s.charAt(i)) ? "high" : "low")
                    + " surrogate U+" + Integer.toHexString(s.charAt(i)).toUpperCase(java.util.Locale.ROOT) + " at index " + i
                    + " (not well-formed Unicode)");
        }
        return s;
    }

    /** Index of the first unpaired surrogate code unit in {@code s}, or -1 if {@code s} is well-formed UTF-16. */
    public static int firstUnpairedSurrogate(CharSequence s) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                    i++;
                } else {
                    return i;
                }
            }
        }
        return -1;
    }
}
