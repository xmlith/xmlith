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

import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.QueryLimits;
import io.github.xmlith.query.Variables;

/**
 * The one variable-binding and configuration-string contract of query, transform and rewrite plans.
 * Checked before any input is read and before any UTF-8 conversion; nothing is replaced or coerced:
 * <ul>
 * <li>every declared variable is bound, nothing undeclared is bound, and each value has the declared Java type
 * ({@code String}, {@code BigDecimal}, {@code Boolean});</li>
 * <li>strings are well-formed UTF-16 (no unpaired surrogate) and at most {@code maxLiteralBytes} UTF-8 bytes;</li>
 * <li>decimals have at most {@code maxDecimalDigits} digits of precision, a scale in
 * {@code [-maxDecimalDigits, maxDecimalDigits]} and therefore a bounded magnitude (no expensive plain-string or
 * arithmetic expansion of {@code 1E-999999999}).</li>
 * </ul>
 */
public final class VariableCheck {
    private VariableCheck() {
    }

    public static Map<String, Object> check(Variables declared, Bindings bindings, QueryLimits limits) {
        Objects.requireNonNull(bindings, "bindings");
        Map<String, Variables.Type> decl = declared.declared();
        Map<String, Object> v = bindings.values();
        for (String name : v.keySet()) {
            if (!decl.containsKey(name)) {
                throw err("binding for undeclared variable $" + name);
            }
        }
        for (Map.Entry<String, Variables.Type> e : decl.entrySet()) {
            Object x = v.get(e.getKey());
            String n = "$" + e.getKey();
            if (x == null) {
                throw err("variable " + n + " is not bound");
            }
            switch (e.getValue()) {
                case STRING -> {
                    if (!(x instanceof String s)) {
                        throw err("variable " + n + " needs a STRING value, not " + x.getClass().getSimpleName());
                    }
                    long bytes = utf8Length(s);
                    if (bytes < 0) {
                        throw err("variable " + n + ": malformed Unicode (unpaired surrogate at index " + (-bytes - 1) + ")");
                    }
                    if (bytes > limits.maxLiteralBytes()) {
                        throw new XmlException(XmlErrorCode.QUERY_LIMIT, "variable " + n + " has " + bytes + " UTF-8 bytes (maxLiteralBytes "
                                + limits.maxLiteralBytes() + ")", XmlLocation.UNKNOWN, limits.maxLiteralBytes(), null);
                    }
                }
                case DECIMAL -> {
                    if (!(x instanceof BigDecimal d)) {
                        throw err("variable " + n + " needs a DECIMAL (BigDecimal) value, not " + x.getClass().getSimpleName());
                    }
                    decimal(n, d, limits.maxDecimalDigits());
                }
                case BOOLEAN -> {
                    if (!(x instanceof Boolean)) {
                        throw err("variable " + n + " needs a BOOLEAN value, not " + x.getClass().getSimpleName());
                    }
                }
            }
        }
        return v;
    }

    /** Precision, scale and magnitude bounds of a decimal value (checked without expanding it). */
    public static void decimal(String what, BigDecimal d, int maxDigits) {
        int scale = d.scale();
        if (d.precision() > maxDigits || scale > maxDigits || scale < -maxDigits) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, what + ": decimal precision " + d.precision() + ", scale " + scale
                    + " exceeds maxDecimalDigits " + maxDigits, XmlLocation.UNKNOWN, maxDigits, null);
        }
    }

    /**
     * Validates a configuration string (field name, default, constant, separator, XML name...) before UTF-8
     * conversion: well-formed UTF-16 and at most {@code maxBytes} UTF-8 bytes. Throws {@code IllegalArgumentException}
     * (a plan-construction error).
     */
    public static void config(String what, String s, int maxBytes) {
        if (s == null) {
            return;
        }
        long bytes = utf8Length(s);
        if (bytes < 0) {
            throw new IllegalArgumentException(what + ": malformed Unicode (unpaired surrogate at index " + (-bytes - 1) + ")");
        }
        if (bytes > maxBytes) {
            throw new IllegalArgumentException(what + ": " + bytes + " UTF-8 bytes exceeds " + maxBytes);
        }
    }

    /** UTF-8 length of a well-formed string, or {@code -(index + 1)} of the first unpaired surrogate. */
    public static long utf8Length(String s) {
        long n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                n++;
            } else if (c < 0x800) {
                n += 2;
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return -(i + 1);
                }
                n += 4;
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return -(i + 1);
            } else {
                n += 3;
            }
        }
        return n;
    }

    private static XmlException err(String m) {
        return new XmlException(XmlErrorCode.QUERY_VARIABLE, m, XmlLocation.UNKNOWN);
    }
}
