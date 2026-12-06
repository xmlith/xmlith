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
package io.github.xmlith.project;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.core.internal.XmlChars;

/**
 * Native PathExpr (Grammar) - deliberately <em>not</em> XPath:
 * <pre>
 *   Path     ::= '/'? Step ('/' Step)* ('/' '@' QName)?  |  '@' QName
 *   Step     ::= '*' | QName
 * </pre>
 * Absolute paths ({@code /a/b}) select records; relative paths ({@code b/c}, {@code @x}, {@code b/@x})
 * select fields inside a record. Names are expanded via explicit {@link Namespaces}; an unprefixed
 * name is in no namespace. {@code //}, predicates, {@code .}, {@code ..}, functions and axes are
 * compile errors.
 */
public final class PathExpr {
    /** Compile limits (Initial defaults): expression length in UTF-8 bytes and element steps per path. */
    public static final int MAX_EXPRESSION_BYTES = 64 * 1024;
    public static final int MAX_STEPS = 128;

    /** One element step: namespace URI ("" = none) and local name, or a wildcard. */
    record Step(String uri, String local, boolean wildcard) {
        @Override
        public String toString() {
            return wildcard ? "*" : uri.isEmpty() ? local : "{" + uri + "}" + local;
        }
    }

    final boolean absolute;
    final List<Step> steps;
    /** Terminal attribute (uri, local) or null. */
    final Step attribute;
    private final String source;

    private PathExpr(String source, boolean absolute, List<Step> steps, Step attribute) {
        this.source = source;
        this.absolute = absolute;
        this.steps = List.copyOf(steps);
        this.attribute = attribute;
    }

    public static PathExpr compile(String path, Namespaces ns) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(ns, "namespaces");
        long bytes = utf8Length(path);
        if (bytes > MAX_EXPRESSION_BYTES) {
            throw error(path, 0, "expression is " + bytes + " UTF-8 bytes; the limit is " + MAX_EXPRESSION_BYTES);
        }
        String p = path.strip();
        if (p.isEmpty()) {
            throw error(path, 0, "empty path");
        }
        if (p.contains("//")) {
            throw error(path, p.indexOf("//"), "descendant axis '//' is not supported in record paths");
        }
        if (p.contains("[") || p.contains("(") || p.contains("::")) {
            throw error(path, Math.max(p.indexOf('['), Math.max(p.indexOf('('), p.indexOf("::"))),
                    "predicates, functions and axes are not supported (PathExpr is not XPath)");
        }
        boolean abs = p.startsWith("/");
        String body = abs ? p.substring(1) : p;
        if (body.endsWith("/")) {
            throw error(path, p.length() - 1, "trailing '/'");
        }
        String[] parts = body.split("/", -1);
        List<Step> steps = new ArrayList<>();
        Step attr = null;
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i];
            if (s.isEmpty()) {
                throw error(path, 0, "empty step");
            }
            if (s.equals(".") || s.equals("..")) {
                throw error(path, p.indexOf(s), "'.' and '..' are not supported");
            }
            if (s.startsWith("@")) {
                if (i != parts.length - 1) {
                    throw error(path, p.indexOf(s), "an attribute step must be last");
                }
                if (abs && steps.isEmpty()) {
                    throw error(path, 0, "an absolute path must select an element first");
                }
                attr = name(path, s.substring(1), ns, true);
            } else if (steps.size() == MAX_STEPS) {
                throw error(path, p.indexOf(s), "more than " + MAX_STEPS + " steps");
            } else if (s.equals("*")) {
                steps.add(new Step("", "*", true));
            } else {
                steps.add(name(path, s, ns, false));
            }
        }
        return new PathExpr(path, abs, steps, attr);
    }

    private static Step name(String path, String qn, Namespaces ns, boolean attribute) {
        int c = qn.indexOf(':');
        String prefix = c < 0 ? "" : qn.substring(0, c);
        String local = c < 0 ? qn : qn.substring(c + 1);
        if (local.isEmpty() || local.contains(":") || !ncName(local) || (c >= 0 && !ncName(prefix))) {
            throw error(path, path.indexOf(qn), "invalid name '" + qn + "'");
        }
        if (prefix.isEmpty()) {
            return new Step("", local, false);
        }
        String uri = ns.uri(prefix);
        if (uri == null) {
            throw error(path, path.indexOf(qn), "unbound prefix '" + prefix + "' (bind it in Namespaces)");
        }
        return new Step(uri, local, false);
    }

    /** XML 1.0 (5th ed.) NCName via the parser's own name classification; unpaired surrogates are invalid. */
    private static boolean ncName(String s) {
        return XmlChars.isNCName(s);
    }

    /** UTF-8 length of {@code s} (unpaired surrogates count 3 bytes; they are rejected as names anyway). */
    static long utf8Length(CharSequence s) {
        long n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                n++;
            } else if (c < 0x800) {
                n += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                n += 4;
                i++;
            } else {
                n += 3;
            }
        }
        return n;
    }

    private static IllegalArgumentException error(String path, int at, String msg) {
        return new IllegalArgumentException("PathExpr \"" + path + "\" at " + Math.max(0, at) + ": " + msg);
    }

    public boolean isAbsolute() {
        return absolute;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(absolute ? "/" : "");
        for (int i = 0; i < steps.size(); i++) {
            sb.append(i > 0 ? "/" : "").append(steps.get(i));
        }
        if (attribute != null) {
            sb.append(steps.isEmpty() ? "@" : "/@").append(attribute);
        }
        return sb.toString();
    }

    String source() {
        return source;
    }
}
