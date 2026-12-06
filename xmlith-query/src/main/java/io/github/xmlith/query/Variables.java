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
package io.github.xmlith.query;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Typed variable declarations of a query, fixed at compile time. Immutable. */
public final class Variables {
    /** Variable types. */
    public enum Type { STRING, DECIMAL, BOOLEAN }

    private static final Variables NONE = new Variables(Map.of());
    private final Map<String, Type> types;

    private Variables(Map<String, Type> types) {
        this.types = types;
    }

    public static Variables none() {
        return NONE;
    }

    public Variables string(String name) {
        return with(name, Type.STRING);
    }

    public Variables decimal(String name) {
        return with(name, Type.DECIMAL);
    }

    public Variables bool(String name) {
        return with(name, Type.BOOLEAN);
    }

    private Variables with(String name, Type t) {
        Objects.requireNonNull(name, "name");
        if (!io.github.xmlith.core.internal.XmlChars.isNCName(name)) {
            throw new IllegalArgumentException("variable name must be an NCName: " + name);
        }
        if (types.containsKey(name)) {
            throw new IllegalArgumentException("duplicate variable $" + name);
        }
        Map<String, Type> m = new LinkedHashMap<>(types);
        m.put(name, t);
        return new Variables(Collections.unmodifiableMap(m));
    }

    /** Declared type, or null. */
    public Type type(String name) {
        return types.get(name);
    }

    public Map<String, Type> declared() {
        return types;
    }
}
