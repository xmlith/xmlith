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
 * Redaction of provider diagnostics (house rule, xmlith-validate {@code ErrorSink.redactProvider}):
 * quoted provider text becomes {@code '...'}, URI- or path-like tokens become {@code <uri>}, control characters become
 * spaces, and the result is capped. Absolute local paths, resource contents and parameter values never appear.
 */
public final class Redaction {
    static final int MAX = 300;

    private Redaction() {
    }

    public static String redact(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        StringBuilder quoted = new StringBuilder(Math.min(message.length(), 1024));
        char close = 0;
        for (int i = 0; i < message.length() && quoted.length() < 4 * MAX; i++) {
            char c = message.charAt(i);
            if (close != 0) {
                if (c == close) {
                    quoted.append(c);
                    close = 0;
                }
                continue;
            }
            close = switch (c) {
                case '\'', '"' -> c;
                case '‘' -> '’';
                case '“' -> '”';
                default -> 0;
            };
            if (close != 0) {
                quoted.append(c).append('…');
            } else {
                quoted.append(Character.isISOControl(c) ? ' ' : c);
            }
        }
        StringBuilder b = new StringBuilder(Math.min(quoted.length(), MAX + 8));
        for (String tok : quoted.toString().split(" ", -1)) {
            if (b.length() > 0) {
                b.append(' ');
            }
            b.append(uriLike(tok) ? "<uri>" : tok);
            if (b.length() >= MAX) {
                break;
            }
        }
        String s = b.toString().replaceAll(" {2,}", " ").trim();
        return s.length() > MAX ? s.substring(0, MAX) + "…" : s;
    }

    static boolean uriLike(String tok) {
        String t = tok.toLowerCase(java.util.Locale.ROOT);
        return t.contains("://") || t.contains("file:") || t.contains("jar:") || t.contains("xmlith:")
                || (t.indexOf('/') >= 0 && t.indexOf('/') < t.length() - 1 && t.chars().filter(ch -> ch == '/').count() >= 2)
                || (t.length() > 2 && Character.isLetter(t.charAt(0)) && t.charAt(1) == ':' && (t.charAt(2) == '\\' || t.charAt(2) == '/'));
    }
}
