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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import io.github.xmlith.core.internal.Utf8;

/**
 * Explicit prefix bindings for {@link PathExpr} (independent of the document's own prefixes: paths
 * match expanded names). The empty prefix is never bound implicitly: an unprefixed path step means
 * "no namespace". Immutable.
 */
public final class Namespaces {
    private final Map<String, String> map;

    private Namespaces(Map<String, String> map) {
        this.map = Map.copyOf(map);
    }

    public static Namespaces none() {
        return new Namespaces(Map.of());
    }

    /** Pairs: prefix1, uri1, prefix2, uri2, ... */
    public static Namespaces of(String... prefixUriPairs) {
        if (prefixUriPairs.length % 2 != 0) {
            throw new IllegalArgumentException("prefix/uri pairs expected");
        }
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < prefixUriPairs.length; i += 2) {
            String p = Objects.requireNonNull(prefixUriPairs[i]);
            String u = Objects.requireNonNull(prefixUriPairs[i + 1]);
            if (p.isEmpty() || u.isEmpty()) {
                throw new IllegalArgumentException("prefix and namespace URI must be non-empty");
            }
            // A binding URI is compared byte-wise with document URIs; an unpaired surrogate must not become '?'
            Utf8.requireWellFormed(p, "namespace prefix");
            Utf8.requireWellFormed(u, "namespace URI bound to prefix " + p);
            if (m.put(p, u) != null) {
                throw new IllegalArgumentException("duplicate prefix " + p);
            }
        }
        return new Namespaces(m);
    }

    String uri(String prefix) {
        return map.get(prefix);
    }

    /** The namespace URI bound to {@code prefix}, or null (additive accessor for the PathExpr v2 compiler). */
    public String uriFor(String prefix) {
        return map.get(prefix);
    }

    /** The bindings, unmodifiable and unordered; callers sort for canonical forms (additive accessor). */
    public java.util.Map<String, String> bindings() {
        return map;
    }

    @Override
    public String toString() {
        return map.toString();
    }
}
