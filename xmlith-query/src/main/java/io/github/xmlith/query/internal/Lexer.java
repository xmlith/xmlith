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
package io.github.xmlith.query.internal;

import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.core.internal.XmlChars;

/** Tokenizer for PathExpr v2 / Expr text. Iterative; positions are char indexes. */
final class Lexer {
    enum K { SLASH, DSLASH, LBRACK, RBRACK, LPAREN, RPAREN, COMMA, AT, STAR, DOT, VAR, CMP, PLUS, MINUS, NAME, STRING, NUMBER, END }

    record Tok(K k, String text, int pos) {
    }

    private Lexer() {
    }

    static List<Tok> lex(String s, int maxLiteralBytes) {
        List<Tok> out = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (true) {
            while (i < n && isWs(s.charAt(i))) {
                i++;
            }
            if (i >= n) {
                out.add(new Tok(K.END, "", n));
                return out;
            }
            char c = s.charAt(i);
            int start = i;
            switch (c) {
                case '/' -> {
                    if (i + 1 < n && s.charAt(i + 1) == '/') {
                        out.add(new Tok(K.DSLASH, "//", start));
                        i += 2;
                    } else {
                        out.add(new Tok(K.SLASH, "/", start));
                        i++;
                    }
                }
                case '[' -> {
                    out.add(new Tok(K.LBRACK, "[", start));
                    i++;
                }
                case ']' -> {
                    out.add(new Tok(K.RBRACK, "]", start));
                    i++;
                }
                case '(' -> {
                    if (i + 1 < n && s.charAt(i + 1) == ':') {
                        throw QueryErrors.at(XmlErrorCode.QUERY_UNSUPPORTED, s, start, "comments '(: :)' are not part of PathExpr v2");
                    }
                    out.add(new Tok(K.LPAREN, "(", start));
                    i++;
                }
                case ')' -> {
                    out.add(new Tok(K.RPAREN, ")", start));
                    i++;
                }
                case ',' -> {
                    out.add(new Tok(K.COMMA, ",", start));
                    i++;
                }
                case '@' -> {
                    out.add(new Tok(K.AT, "@", start));
                    i++;
                }
                case '*' -> {
                    out.add(new Tok(K.STAR, "*", start));
                    i++;
                }
                case '+' -> {
                    out.add(new Tok(K.PLUS, "+", start));
                    i++;
                }
                case '-' -> {
                    out.add(new Tok(K.MINUS, "-", start));
                    i++;
                }
                case '|' -> throw QueryErrors.at(XmlErrorCode.QUERY_UNSUPPORTED, s, start, "union '|' is not part of PathExpr v2");
                case '=' -> {
                    out.add(new Tok(K.CMP, "=", start));
                    i++;
                }
                case '!' -> {
                    if (i + 1 < n && s.charAt(i + 1) == '=') {
                        out.add(new Tok(K.CMP, "!=", start));
                        i += 2;
                    } else {
                        throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, start, "'!' must be followed by '='");
                    }
                }
                case '<', '>' -> {
                    if (i + 1 < n && s.charAt(i + 1) == '=') {
                        out.add(new Tok(K.CMP, c + "=", start));
                        i += 2;
                    } else {
                        out.add(new Tok(K.CMP, String.valueOf(c), start));
                        i++;
                    }
                }
                case '\'', '"' -> {
                    StringBuilder b = new StringBuilder();
                    i++;
                    long bytes = 0;
                    while (true) {
                        if (i >= n) {
                            throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, start, "unterminated string literal");
                        }
                        char d = s.charAt(i);
                        if (d == c) {
                            if (i + 1 < n && s.charAt(i + 1) == c) {
                                b.append(c);
                                i += 2;
                                bytes++;
                                continue;
                            }
                            i++;
                            break;
                        }
                        if (Character.isHighSurrogate(d)) {
                            if (i + 1 >= n || !Character.isLowSurrogate(s.charAt(i + 1))) {
                                throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, i, "unpaired surrogate in string literal");
                            }
                            b.append(d).append(s.charAt(i + 1));
                            i += 2;
                            bytes += 4;
                        } else if (Character.isLowSurrogate(d)) {
                            throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, i, "unpaired surrogate in string literal");
                        } else {
                            b.append(d);
                            i++;
                            bytes += d < 0x80 ? 1 : d < 0x800 ? 2 : 3;
                        }
                        if (bytes > maxLiteralBytes) {
                            throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, s, start, "string literal longer than " + maxLiteralBytes
                                    + " UTF-8 bytes", maxLiteralBytes);
                        }
                    }
                    out.add(new Tok(K.STRING, b.toString(), start));
                }
                case '$' -> {
                    int j = i + 1;
                    while (j < n && nameChar(s.charAt(j)) && s.charAt(j) != ':') {
                        j++;
                    }
                    String name = s.substring(i + 1, j);
                    if (!XmlChars.isNCName(name)) {
                        throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, start, "invalid variable name");
                    }
                    out.add(new Tok(K.VAR, name, start));
                    i = j;
                }
                default -> {
                    if (c >= '0' && c <= '9' || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                        int j = i;
                        while (j < n && s.charAt(j) >= '0' && s.charAt(j) <= '9') {
                            j++;
                        }
                        if (j < n && s.charAt(j) == '.') {
                            j++;
                            int f = j;
                            while (j < n && s.charAt(j) >= '0' && s.charAt(j) <= '9') {
                                j++;
                            }
                            if (j == f) {
                                throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, start, "decimal literal needs fraction digits after '.'");
                            }
                        }
                        if (j < n && (s.charAt(j) == 'e' || s.charAt(j) == 'E')) {
                            throw QueryErrors.at(XmlErrorCode.QUERY_UNSUPPORTED, s, j, "exponent notation is not part of PathExpr v2");
                        }
                        if (j < n && nameStart(s.charAt(j))) {
                            throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, j, "unexpected character after number");
                        }
                        String lit = s.substring(i, j);
                        out.add(new Tok(K.NUMBER, lit.startsWith(".") ? "0" + lit : lit, start));
                        i = j;
                    } else if (c == '.') {
                        if (i + 1 < n && s.charAt(i + 1) == '.') {
                            throw QueryErrors.at(XmlErrorCode.QUERY_UNSUPPORTED, s, start, "parent step '..' is not part of PathExpr v2");
                        }
                        out.add(new Tok(K.DOT, ".", start));
                        i++;
                    } else if (nameStart(c)) {
                        int j = i;
                        while (j < n && nameChar(s.charAt(j)) && s.charAt(j) != ':') {
                            j++;
                        }
                        if (j + 1 < n && s.charAt(j) == ':' && s.charAt(j + 1) == ':') {
                            throw QueryErrors.at(XmlErrorCode.QUERY_UNSUPPORTED, s, start, "axis '" + s.substring(i, j)
                                    + "::' is not part of PathExpr v2 (child, descendant '//' and attribute '@' only)");
                        }
                        if (j < n && s.charAt(j) == ':') {
                            if (j + 1 < n && s.charAt(j + 1) == '*') {
                                j += 2;
                            } else {
                                int k = j + 1;
                                while (k < n && nameChar(s.charAt(k)) && s.charAt(k) != ':') {
                                    k++;
                                }
                                if (k == j + 1) {
                                    throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, j, "missing local name after prefix");
                                }
                                j = k;
                            }
                        }
                        String name = s.substring(i, j);
                        validateName(s, start, name);
                        out.add(new Tok(K.NAME, name, start));
                        i = j;
                    } else {
                        throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, start, "unexpected character '" + new String(Character.toChars(
                                s.codePointAt(i))) + "'");
                    }
                }
            }
        }
    }

    private static void validateName(String s, int pos, String name) {
        int c = name.indexOf(':');
        String p = c < 0 ? name : name.substring(0, c);
        String l = c < 0 ? null : name.substring(c + 1);
        if (!XmlChars.isNCName(p) || (l != null && !l.equals("*") && !XmlChars.isNCName(l))) {
            throw QueryErrors.at(XmlErrorCode.QUERY_INVALID, s, pos, "invalid name '" + name + "'");
        }
    }

    static boolean isWs(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static boolean nameStart(char c) {
        return Character.isHighSurrogate(c) || XmlChars.isNameStartNoColon(c);
    }

    private static boolean nameChar(char c) {
        return c == ':' || Character.isSurrogate(c) || XmlChars.isNameCharNoColon(c);
    }
}
