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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/**
 * Encoding detection and the supported-encoding policy (XML 1.0, Appendix F).
 *
 * <p>Detection uses the byte order mark, then the encoding signature of {@code <?}, then (for
 * ASCII-compatible input) the {@code encoding} pseudo-attribute of the XML declaration. Supported:
 * UTF-8 (zero-copy fast path), UTF-16 with BOM, UTF-16LE/UTF-16BE (with BOM or a matching
 * declaration), and the ASCII-compatible single-byte charsets in {@link #SINGLE_BYTE}. Everything
 * else (UTF-32, EBCDIC, multi-byte legacy charsets, unknown names) is rejected with
 * {@link XmlErrorCode#UNSUPPORTED_ENCODING}. Decoding is strict (malformed and unmappable input is
 * an error, never replaced).
 */
public final class Encodings {
    private Encodings() {
    }

    public enum Family { UTF8, UTF16LE, UTF16BE, SINGLE_BYTE, CHARS }

    /**
     * Result of detection.
     *
     * @param family     encoding family of the input
     * @param charset    JDK charset used to decode (null for UTF-8 and character input)
     * @param bomLength  bytes of byte order mark to skip before decoding (0 when none; UTF-8 BOMs are left to the parser)
     * @param declared   encoding name from the XML declaration found during detection (null when none)
     */
    public record Detected(Family family, Charset charset, int bomLength, String declared) {
        public boolean transcoded() {
            return family != Family.UTF8;
        }

        public boolean hasBom() {
            return bomLength > 0;
        }

        public static final Detected UTF8 = new Detected(Family.UTF8, null, 0, null);
        public static final Detected CHARS = new Detected(Family.CHARS, null, 0, null);
    }

    /** Supported single-byte charsets: canonical declaration name (upper case) -> JDK charset. */
    static final Map<String, Charset> SINGLE_BYTE = new TreeMap<>();

    static {
        String[] names = {"US-ASCII", "ISO-8859-1", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5", "ISO-8859-6",
            "ISO-8859-7", "ISO-8859-8", "ISO-8859-9", "ISO-8859-13", "ISO-8859-15", "ISO-8859-16", "WINDOWS-1250",
            "WINDOWS-1251", "WINDOWS-1252", "WINDOWS-1253", "WINDOWS-1254", "WINDOWS-1255", "WINDOWS-1256", "WINDOWS-1257",
            "WINDOWS-1258"};
        for (String n : names) {
            if (Charset.isSupported(n)) {
                SINGLE_BYTE.put(n, Charset.forName(n));
            }
        }
        // common aliases accepted in declarations
        alias("ASCII", "US-ASCII");
        alias("LATIN1", "ISO-8859-1");
        alias("ISO8859-1", "ISO-8859-1");
        alias("ISO_8859-1", "ISO-8859-1");
        alias("CP1252", "WINDOWS-1252");
    }

    private static void alias(String a, String target) {
        Charset c = SINGLE_BYTE.get(target);
        if (c != null) {
            SINGLE_BYTE.put(a, c);
        }
    }

    /** The documented list of supported encoding names (for diagnostics and the support matrix). */
    public static String supportedList() {
        return "UTF-8, UTF-16 (BOM), UTF-16LE, UTF-16BE, " + String.join(", ", SINGLE_BYTE.keySet());
    }

    /**
     * Charset for an encoding name the engine supports for byte input (UTF-8, UTF-16, UTF-16LE, UTF-16BE and the
     * documented single-byte charsets, case-insensitive, with the documented aliases), or null.
     */
    public static Charset byteCharset(String name) {
        String up = name.toUpperCase(Locale.ROOT);
        return switch (up) {
            case "UTF-8", "UTF8" -> StandardCharsets.UTF_8;
            case "UTF-16" -> StandardCharsets.UTF_16;
            case "UTF-16BE" -> StandardCharsets.UTF_16BE;
            case "UTF-16LE" -> StandardCharsets.UTF_16LE;
            default -> SINGLE_BYTE.get(up);
        };
    }

    /** Bytes of input to inspect before parsing (BOM, signature and an XML declaration). */
    public static final int HEAD = 1024;

    private static XmlException unsupported(String msg) {
        return new XmlException(XmlErrorCode.UNSUPPORTED_ENCODING, msg, new XmlLocation(0, 1, 1), -1, null);
    }

    private static XmlException mismatch(String msg) {
        return new XmlException(XmlErrorCode.ENCODING_MISMATCH, msg, new XmlLocation(0, 1, 1), -1, null);
    }

    /** Detects the encoding from the first {@code len} bytes (all bytes of the input if fewer than {@link #HEAD}). */
    public static Detected detect(byte[] b, int off, int len) {
        int b0 = len > 0 ? b[off] & 0xFF : -1;
        int b1 = len > 1 ? b[off + 1] & 0xFF : -1;
        int b2 = len > 2 ? b[off + 2] & 0xFF : -1;
        int b3 = len > 3 ? b[off + 3] & 0xFF : -1;
        if ((b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF) || (b0 == 0xFF && b1 == 0xFE && b2 == 0 && b3 == 0)) {
            throw unsupported("UTF-32 is not supported (supported: " + supportedList() + ")");
        }
        if ((b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0x3C) || (b0 == 0x3C && b1 == 0 && b2 == 0 && b3 == 0)
                || (b0 == 0 && b1 == 0 && b2 == 0x3C && b3 == 0) || (b0 == 0 && b1 == 0x3C && b2 == 0 && b3 == 0)) {
            throw unsupported("UTF-32 encoding signature: not supported");
        }
        if (b0 == 0x4C && b1 == 0x6F && b2 == 0xA7 && b3 == 0x94) {
            throw unsupported("EBCDIC encoding signature: not supported");
        }
        if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
            return Detected.UTF8; // the parser skips the UTF-8 BOM and checks the declaration
        }
        if (b0 == 0xFE && b1 == 0xFF) {
            return new Detected(Family.UTF16BE, StandardCharsets.UTF_16BE, 2, null);
        }
        if (b0 == 0xFF && b1 == 0xFE) {
            return new Detected(Family.UTF16LE, StandardCharsets.UTF_16LE, 2, null);
        }
        if (b0 == 0 && b1 == 0x3C && b2 == 0 && b3 == 0x3F) {
            return new Detected(Family.UTF16BE, StandardCharsets.UTF_16BE, 0, null);
        }
        if (b0 == 0x3C && b1 == 0 && b2 == 0x3F && b3 == 0) {
            return new Detected(Family.UTF16LE, StandardCharsets.UTF_16LE, 0, null);
        }
        // ASCII-compatible: read the declared encoding, if any
        String declared = declaredEncoding(b, off, len);
        if (declared == null || !validName(declared)) {
            return Detected.UTF8; // no usable declaration: UTF-8; the parser reports any syntax error precisely
        }
        Charset cs = SINGLE_BYTE.get(declared.toUpperCase(Locale.ROOT));
        if (cs != null) {
            return new Detected(Family.SINGLE_BYTE, cs, 0, declared);
        }
        // UTF-8, unsupported or contradictory names: parse as UTF-8; the parser judges the declaration after its
        // syntax (so every input path reports the same error with the same precedence)
        return Detected.UTF8;
    }

    /**
     * Extracts the encoding pseudo-attribute of an XML declaration in ASCII bytes, or null when there
     * is no declaration, no encoding attribute, or the declaration is not well-formed enough to read
     * it (the parser then reports the precise syntax error).
     */
    static String declaredEncoding(byte[] b, int off, int len) {
        int e = off + len;
        if (len < 6 || b[off] != '<' || b[off + 1] != '?' || b[off + 2] != 'x' || b[off + 3] != 'm' || b[off + 4] != 'l'
                || !isSpace(b[off + 5])) {
            return null;
        }
        // find "encoding" before "?>" (bytes only; no allocation unless the name is not UTF-8)
        for (int i = off + 5; i + 1 < e; i++) {
            byte c = b[i];
            if (c == '?' && b[i + 1] == '>') {
                return null;
            }
            if (c < 0) {
                return null;
            }
            if (c == 'e' && i + 8 <= e && matches(b, i, "encoding")) {
                int j = i + 8;
                while (j < e && isSpace(b[j])) {
                    j++;
                }
                if (j >= e || b[j] != '=') {
                    return null;
                }
                j++;
                while (j < e && isSpace(b[j])) {
                    j++;
                }
                if (j >= e || (b[j] != '"' && b[j] != '\'')) {
                    return null;
                }
                byte q = b[j];
                int k = j + 1;
                while (k < e && b[k] != q) {
                    if (b[k] < 0) {
                        return null;
                    }
                    k++;
                }
                if (k >= e) {
                    return null;
                }
                if (k - j - 1 == 5 && (b[j + 1] | 0x20) == 'u' && (b[j + 2] | 0x20) == 't' && (b[j + 3] | 0x20) == 'f'
                        && b[j + 4] == '-' && b[j + 5] == '8') {
                    return "UTF-8";
                }
                return new String(b, j + 1, k - j - 1, StandardCharsets.ISO_8859_1);
            }
        }
        return null;
    }

    private static boolean matches(byte[] b, int i, String s) {
        for (int k = 0; k < s.length(); k++) {
            if (b[i + k] != s.charAt(k)) {
                return false;
            }
        }
        return true;
    }

    /** XML 1.0 [81] EncName. */
    static boolean validName(String s) {
        if (s.isEmpty() || !((s.charAt(0) >= 'A' && s.charAt(0) <= 'Z') || (s.charAt(0) >= 'a' && s.charAt(0) <= 'z'))) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSpace(byte c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /** An inconsistency between the declared and the detected encoding. */
    record Problem(XmlErrorCode code, String message) {
    }

    /**
     * Checks the encoding named by the XML declaration (null when absent) against the detected
     * encoding; returns the problem, or null when consistent.
     */
    static Problem checkDeclared(Detected d, String name) {
        String m = checkDeclared0(d, name);
        if (m == null) {
            return null;
        }
        String up = name == null ? "" : name.toUpperCase(Locale.ROOT);
        boolean known = up.isEmpty() || up.equals("UTF-8") || up.startsWith("UTF-16") || SINGLE_BYTE.containsKey(up);
        boolean contradiction = up.startsWith("UTF-32") || up.equals("UCS-2") || up.equals("ISO-10646-UCS-2");
        return known || contradiction ? new Problem(XmlErrorCode.ENCODING_MISMATCH, m)
                : new Problem(XmlErrorCode.UNSUPPORTED_ENCODING, "unsupported encoding " + name + " (supported: " + supportedList() + ")");
    }

    private static String checkDeclared0(Detected d, String name) {
        if (d.family() == Family.CHARS) {
            return null; // character input: the declaration's encoding is informational (XML 1.0)
        }
        String up = name == null ? null : name.toUpperCase(Locale.ROOT);
        switch (d.family()) {
            case UTF8:
                return up == null || up.equals("UTF-8") ? null : "declared encoding " + name + " but the input is UTF-8";
            case UTF16LE:
            case UTF16BE: {
                String order = d.family() == Family.UTF16LE ? "UTF-16LE" : "UTF-16BE";
                if (up == null) {
                    return d.hasBom() ? null : "UTF-16 input without a byte order mark requires an encoding declaration";
                }
                if (up.equals(order) || (d.hasBom() && up.equals("UTF-16"))) {
                    return null;
                }
                if (up.equals("UTF-16")) {
                    return "encoding UTF-16 requires a byte order mark";
                }
                return "declared encoding " + name + " but the input is " + order;
            }
            case SINGLE_BYTE:
                return up != null && SINGLE_BYTE.get(up) == d.charset() ? null : "declared encoding changed after detection";
            default:
                return null;
        }
    }
}
