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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import io.github.xmlith.XmlName;

/**
 * Immutable, explicitly built set of codecs: lookup by Java type and by root element name. No global or
 * static registry exists; a registry is as large as the codecs it was given and holds no other state.
 */
public final class CodecRegistry {
    private final Map<Class<?>, XmlCodec<?>> byType;
    private final Map<XmlName, XmlCodec<?>> byRoot;

    private CodecRegistry(Map<Class<?>, XmlCodec<?>> byType, Map<XmlName, XmlCodec<?>> byRoot) {
        this.byType = Collections.unmodifiableMap(byType);
        this.byRoot = Collections.unmodifiableMap(byRoot);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static CodecRegistry of(XmlCodec<?>... codecs) {
        Builder b = builder();
        for (XmlCodec<?> c : codecs) {
            b.add(c);
        }
        return b.build();
    }

    /** Codecs of every generated provider visible to {@code loader} (ServiceLoader with that loader only). */
    public static CodecRegistry load(ClassLoader loader) {
        Builder b = builder();
        for (XmlCodecProvider p : ServiceLoader.load(XmlCodecProvider.class, Objects.requireNonNull(loader))) {
            for (XmlCodec<?> c : p.codecs()) {
                b.add(c);
            }
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    public <T> XmlCodec<T> codec(Class<T> type) {
        XmlCodec<T> c = (XmlCodec<T>) byType.get(type);
        if (c == null) {
            throw new IllegalArgumentException("no codec registered for " + type.getName());
        }
        return c;
    }

    /** The codec whose root element is {@code name}, or null. */
    public XmlCodec<?> codecForRoot(XmlName name) {
        return byRoot.get(new XmlName(name.namespaceUri(), name.localName(), ""));
    }

    public List<XmlCodec<?>> codecs() {
        return List.copyOf(byType.values());
    }

    public static final class Builder {
        private final Map<Class<?>, XmlCodec<?>> byType = new LinkedHashMap<>();
        private final Map<XmlName, XmlCodec<?>> byRoot = new LinkedHashMap<>();
        private final List<String> errors = new ArrayList<>();

        public Builder add(XmlCodec<?> codec) {
            Objects.requireNonNull(codec);
            XmlCodec<?> prev = byType.putIfAbsent(codec.type(), codec);
            if (prev != null && prev != codec) {
                errors.add("two codecs for " + codec.type().getName());
            }
            XmlName root = codec.elementName();
            if (root != null) {
                XmlName key = new XmlName(root.namespaceUri(), root.localName(), "");
                XmlCodec<?> r = byRoot.putIfAbsent(key, codec);
                if (r != null && r != codec) {
                    errors.add("root element {" + key.namespaceUri() + "}" + key.localName() + " mapped by " + r.type().getName()
                            + " and " + codec.type().getName());
                }
            }
            return this;
        }

        public CodecRegistry build() {
            if (!errors.isEmpty()) {
                throw new IllegalArgumentException(String.join("; ", errors));
            }
            return new CodecRegistry(new LinkedHashMap<>(byType), new LinkedHashMap<>(byRoot));
        }
    }
}
