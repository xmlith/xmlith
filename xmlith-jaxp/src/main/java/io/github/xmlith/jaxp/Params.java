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
package io.github.xmlith.jaxp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import io.github.xmlith.jaxp.spi.Names;
import io.github.xmlith.jaxp.spi.XmlText;

/**
 * Immutable typed parameter values for an XPath evaluation (variables) or a transformation (stylesheet parameters).
 * Names are unprefixed XML names (NCName); values are {@link String}, {@link Double}, {@link Long} or
 * {@link Boolean}. String values must consist of XML 1.0 characters with paired surrogates (the native strict Unicode contract):
 * an unpaired surrogate or a non-XML character is refused, never replaced. Doubles keep their IEEE
 * semantics (NaN and the infinities are XPath numbers). Count and size are bounded per evaluation by
 * {@link ProviderPolicy#maxParameters()} and {@link ProviderPolicy#maxParameterChars()}.
 */
public final class Params {
    private static final Params NONE = new Params(Map.of());

    private final Map<String, Object> values;

    private Params(Map<String, Object> values) {
        this.values = values;
    }

    public static Params none() {
        return NONE;
    }

    /** @throws IllegalArgumentException if {@code value} holds an unpaired surrogate or a non-XML 1.0 character */
    public Params with(String name, String value) {
        Objects.requireNonNull(value, "value");
        if (XmlText.firstInvalid(value) >= 0) {
            throw new IllegalArgumentException("parameter " + Names.requireNcName(name, "parameter name") + " value: "
                    + XmlText.describeInvalid(value));
        }
        return put(name, value);
    }

    public Params with(String name, double value) {
        return put(name, value);
    }

    public Params with(String name, long value) {
        return put(name, value);
    }

    public Params with(String name, boolean value) {
        return put(name, value);
    }

    private Params put(String name, Object v) {
        Names.requireNcName(name, "parameter name");
        if (values.containsKey(name)) {
            throw new IllegalArgumentException("duplicate parameter " + name);
        }
        Map<String, Object> m = new LinkedHashMap<>(values);
        m.put(name, v);
        return new Params(Collections.unmodifiableMap(m));
    }

    /** Values in insertion order, unmodifiable. */
    public Map<String, Object> values() {
        return values;
    }

    /** The type of a value held by a {@code Params}. */
    public static ParamType typeOf(Object v) {
        if (v instanceof String) {
            return ParamType.STRING;
        }
        if (v instanceof Double) {
            return ParamType.NUMBER;
        }
        if (v instanceof Long) {
            return ParamType.INTEGER;
        }
        if (v instanceof Boolean) {
            return ParamType.BOOLEAN;
        }
        throw new IllegalArgumentException("not a parameter value: " + (v == null ? "null" : v.getClass().getName()));
    }

    @Override
    public String toString() {
        return "Params" + values.keySet();
    }
}
