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
package io.github.xmlith.binding;

import java.util.Objects;

/**
 * A value that may be explicitly nil ({@code xsi:nil="true"}), distinct from an absent element (a {@code null}
 * {@code Nillable} reference) and from an empty value. Immutable.
 */
public final class Nillable<T> {
    private static final Nillable<?> NIL = new Nillable<>(null);
    private final T value;

    private Nillable(T value) {
        this.value = value;
    }

    @SuppressWarnings("unchecked")
    public static <T> Nillable<T> nil() {
        return (Nillable<T>) NIL;
    }

    public static <T> Nillable<T> of(T value) {
        return new Nillable<>(Objects.requireNonNull(value, "use Nillable.nil() for nil"));
    }

    public boolean isNil() {
        return value == null;
    }

    /** The value; throws if nil. */
    public T value() {
        if (value == null) {
            throw new IllegalStateException("nil");
        }
        return value;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Nillable<?> n && Objects.equals(value, n.value);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(value);
    }

    @Override
    public String toString() {
        return value == null ? "Nillable[nil]" : "Nillable[" + value + "]";
    }
}
