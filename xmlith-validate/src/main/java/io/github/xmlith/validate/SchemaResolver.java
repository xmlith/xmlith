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
package io.github.xmlith.validate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Offline schema resolution policy, shared by the native compiler and providers. Immutable.
 * {@link #denyAll()} (the default) rejects every include/import/redefine. {@link #offline()} permits local files under
 * approved roots only: explicit catalog entries first, then relative locations; never any network scheme.
 */
public final class SchemaResolver {
    private final boolean denyAll;
    private final List<Path> roots;
    private final Map<String, Path> byNamespace;
    private final Map<String, Path> byLocation;
    private final boolean allowCycles;

    private SchemaResolver(boolean denyAll, List<Path> roots, Map<String, Path> byNamespace, Map<String, Path> byLocation,
                           boolean allowCycles) {
        this.denyAll = denyAll;
        this.roots = List.copyOf(roots);
        this.byNamespace = Map.copyOf(byNamespace);
        this.byLocation = Map.copyOf(byLocation);
        this.allowCycles = allowCycles;
    }

    public static SchemaResolver denyAll() {
        return new SchemaResolver(true, List.of(), Map.of(), Map.of(), false);
    }

    public static Builder offline() {
        return new Builder();
    }

    public boolean isDenyAll() {
        return denyAll;
    }

    /** Approved roots as canonical real paths, in registration order (the index is part of opaque system ids). */
    public List<Path> approvedRoots() {
        return roots;
    }

    /** Catalog: target namespace -> canonical file (imports). */
    public Map<String, Path> namespaceCatalog() {
        return byNamespace;
    }

    /** Catalog: literal schemaLocation -> canonical file. */
    public Map<String, Path> locationCatalog() {
        return byLocation;
    }

    public boolean allowCycles() {
        return allowCycles;
    }

    /** Index of the approved root containing {@code real} (a canonical path), or -1. */
    public int rootIndexOf(Path real) {
        for (int i = 0; i < roots.size(); i++) {
            if (real.startsWith(roots.get(i)) && !real.equals(roots.get(i))) {
                return i;
            }
        }
        return -1;
    }

    public static final class Builder {
        private final List<Path> roots = new ArrayList<>();
        private final Map<String, Path> byNamespace = new LinkedHashMap<>();
        private final Map<String, Path> byLocation = new LinkedHashMap<>();
        private boolean allowCycles;

        private Builder() {
        }

        /** An approved directory; canonicalized immediately (symlinks resolved). */
        public Builder approvedRoot(Path dir) {
            try {
                Path real = dir.toRealPath();
                if (!Files.isDirectory(real)) {
                    throw new IllegalArgumentException("approved root is not a directory");
                }
                roots.add(real);
            } catch (IOException e) {
                throw new IllegalArgumentException("approved root cannot be resolved", e);
            }
            return this;
        }

        /** Import of {@code namespace} resolves to {@code file} (must be under an approved root at build time). */
        public Builder namespace(String namespace, Path file) {
            byNamespace.put(Objects.requireNonNull(namespace, "namespace"), Objects.requireNonNull(file, "file"));
            return this;
        }

        /** A literal schemaLocation value resolves to {@code file} (must be under an approved root at build time). */
        public Builder location(String schemaLocation, Path file) {
            byLocation.put(Objects.requireNonNull(schemaLocation, "schemaLocation"), Objects.requireNonNull(file, "file"));
            return this;
        }

        /** Accept include/import cycles (legal XSD); each document is still loaded once and every bound applies. */
        public Builder allowCycles(boolean v) {
            allowCycles = v;
            return this;
        }

        public SchemaResolver build() {
            SchemaResolver probe = new SchemaResolver(false, roots, Map.of(), Map.of(), allowCycles);
            return new SchemaResolver(false, roots, canonical(probe, byNamespace), canonical(probe, byLocation), allowCycles);
        }

        private static Map<String, Path> canonical(SchemaResolver r, Map<String, Path> m) {
            Map<String, Path> out = new LinkedHashMap<>();
            for (Map.Entry<String, Path> e : m.entrySet()) {
                try {
                    Path real = e.getValue().toRealPath();
                    if (!Files.isRegularFile(real) || r.rootIndexOf(real) < 0) {
                        throw new IllegalArgumentException("catalog entry '" + e.getKey() + "' is not a file under an approved root");
                    }
                    out.put(e.getKey(), real);
                } catch (IOException x) {
                    throw new IllegalArgumentException("catalog entry '" + e.getKey() + "' cannot be resolved", x);
                }
            }
            return out;
        }
    }
}
