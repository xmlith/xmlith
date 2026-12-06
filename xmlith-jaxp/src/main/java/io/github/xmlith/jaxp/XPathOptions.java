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
import javax.xml.XMLConstants;
import io.github.xmlith.jaxp.spi.Names;
import io.github.xmlith.project.Namespaces;

/**
 * Static context of a compiled XPath expression: namespace bindings (the same {@link Namespaces} type the native
 * PathExpr uses), declared typed variables, and the XPath 1.0 compatibility switch. Every declared variable must be
 * bound at evaluation with a value of the declared type, and only declared variables may be bound.
 */
public final class XPathOptions {
    private static final XPathOptions NONE = new XPathOptions(Namespaces.none(), Map.of(), false);

    private final Namespaces namespaces;
    private final Map<String, ParamType> variables;
    private final boolean xpath10Compatibility;

    private XPathOptions(Namespaces namespaces, Map<String, ParamType> variables, boolean xpath10Compatibility) {
        this.namespaces = namespaces;
        this.variables = variables;
        this.xpath10Compatibility = xpath10Compatibility;
    }

    public static XPathOptions none() {
        return NONE;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Namespaces namespaces() {
        return namespaces;
    }

    /** Declared variables in declaration order, unmodifiable. */
    public Map<String, ParamType> variables() {
        return variables;
    }

    /**
     * XPath 1.0 compatibility mode. The JDK provider is XPath 1.0 in every case; Saxon compiles in its XPath 1.0
     * backwards-compatible mode when set.
     */
    public boolean xpath10Compatibility() {
        return xpath10Compatibility;
    }

    public static final class Builder {
        private Namespaces namespaces = Namespaces.none();
        private final Map<String, ParamType> variables = new LinkedHashMap<>();
        private boolean xpath10Compatibility;

        private Builder() {
        }

        /** Prefix bindings; the {@code xmlns} prefix cannot be bound and {@code xml} only to its fixed URI. */
        public Builder namespaces(Namespaces ns) {
            Objects.requireNonNull(ns, "namespaces");
            for (Map.Entry<String, String> e : ns.bindings().entrySet()) {
                Names.requireNcName(e.getKey(), "namespace prefix");
                if (XMLConstants.XMLNS_ATTRIBUTE.equals(e.getKey())
                        || XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(e.getValue())
                        || (XMLConstants.XML_NS_PREFIX.equals(e.getKey()) != XMLConstants.XML_NS_URI.equals(e.getValue()))) {
                    throw new IllegalArgumentException("reserved namespace binding for prefix " + e.getKey());
                }
            }
            this.namespaces = ns;
            return this;
        }

        public Builder variable(String name, ParamType type) {
            Names.requireNcName(name, "variable name");
            Objects.requireNonNull(type, "type");
            if (variables.putIfAbsent(name, type) != null) {
                throw new IllegalArgumentException("duplicate variable " + name);
            }
            return this;
        }

        public Builder xpath10Compatibility(boolean v) {
            this.xpath10Compatibility = v;
            return this;
        }

        public XPathOptions build() {
            return new XPathOptions(namespaces, Collections.unmodifiableMap(new LinkedHashMap<>(variables)),
                    xpath10Compatibility);
        }
    }
}
