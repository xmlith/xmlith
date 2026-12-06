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

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Values of declared variables for one execution. Checked against the plan's {@link Variables} before
 * any input is read: missing, extra or mistyped bindings fail with {@code QUERY_VARIABLE}. Immutable.
 */
public final class Bindings {
    private static final Bindings NONE = new Bindings(Map.of());
    private final Map<String, Object> values;

    private Bindings(Map<String, Object> values) {
        this.values = values;
    }

    public static Bindings none() {
        return NONE;
    }

    public Bindings with(String name, String value) {
        return put(name, Objects.requireNonNull(value, "value"));
    }

    public Bindings with(String name, BigDecimal value) {
        return put(name, Objects.requireNonNull(value, "value"));
    }

    public Bindings with(String name, long value) {
        return put(name, BigDecimal.valueOf(value));
    }

    public Bindings with(String name, boolean value) {
        return put(name, value);
    }

    private Bindings put(String name, Object v) {
        Objects.requireNonNull(name, "name");
        if (values.containsKey(name)) {
            throw new IllegalArgumentException("duplicate binding $" + name);
        }
        Map<String, Object> m = new LinkedHashMap<>(values);
        m.put(name, v);
        return new Bindings(Collections.unmodifiableMap(m));
    }

    public Map<String, Object> values() {
        return values;
    }
}
