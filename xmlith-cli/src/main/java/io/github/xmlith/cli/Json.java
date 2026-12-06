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
package io.github.xmlith.cli;

import java.util.List;

/** Minimal single-line JSON object writer (diagnostics, NDJSON results, facts). Field order is insertion order. */
final class Json {
    private final StringBuilder sb = new StringBuilder(128).append('{');
    private boolean first = true;

    private Json key(String k) {
        if (!first) {
            sb.append(',');
        }
        first = false;
        quote(sb, k);
        sb.append(':');
        return this;
    }

    Json put(String k, String v) {
        key(k);
        if (v == null) {
            sb.append("null");
        } else {
            quote(sb, v);
        }
        return this;
    }

    Json put(String k, long v) {
        key(k).sb.append(v);
        return this;
    }

    Json put(String k, boolean v) {
        key(k).sb.append(v);
        return this;
    }

    /** {@code v} must already be JSON (object, array or literal). */
    Json raw(String k, String v) {
        key(k).sb.append(v);
        return this;
    }

    /** Appends the fields of {@code other} (an unfinished object) to this one. */
    Json merge(Json other) {
        if (other != null && !other.first) {
            if (!first) {
                sb.append(',');
            }
            sb.append(other.sb, 1, other.sb.length());
            first = false;
        }
        return this;
    }

    @Override
    public String toString() {
        return sb + "}";
    }

    static String array(List<String> rawItems) {
        return "[" + String.join(",", rawItems) + "]";
    }

    static String stringArray(List<String> items) {
        StringBuilder b = new StringBuilder().append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                b.append(',');
            }
            quote(b, items.get(i));
        }
        return b.append(']').toString();
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2);
        quote(b, s);
        return b.toString();
    }

    /**
     * RFC 8259 string. Control characters, U+2028/U+2029 and unpaired surrogates are escaped, so the output is valid
     * UTF-8 JSON on one line whatever the input.
     */
    static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                case '\b' -> b.append("\\b");
                case '\f' -> b.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f || c == ' ' || c == ' ') {
                        hex(b, c);
                    } else if (Character.isHighSurrogate(c)) {
                        if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                            b.append(c).append(s.charAt(++i));
                        } else {
                            hex(b, c);
                        }
                    } else if (Character.isLowSurrogate(c)) {
                        hex(b, c);
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        b.append('"');
    }

    private static void hex(StringBuilder b, char c) {
        b.append("\\u");
        String h = Integer.toHexString(c);
        for (int k = h.length(); k < 4; k++) {
            b.append('0');
        }
        b.append(h);
    }
}
