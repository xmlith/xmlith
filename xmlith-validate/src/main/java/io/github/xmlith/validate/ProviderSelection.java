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

import java.util.Objects;
import javax.xml.XMLConstants;
import javax.xml.validation.SchemaFactory;

/**
 * Explicit choice of the JAXP schema provider. {@link #jdk()} never consults system properties,
 * {@code jaxp.properties} or {@code ServiceLoader}.
 */
public final class ProviderSelection {
    private final String factoryClass;
    private final ClassLoader loader;

    private ProviderSelection(String factoryClass, ClassLoader loader) {
        this.factoryClass = factoryClass;
        this.loader = loader;
    }

    /** The JDK built-in XSD 1.0 provider (qualified). */
    public static ProviderSelection jdk() {
        return new ProviderSelection(null, null);
    }

    /** An explicitly named {@link SchemaFactory} implementation (unqualified unless it is the JDK built-in class). */
    public static ProviderSelection of(String factoryClass, ClassLoader loader) {
        return new ProviderSelection(Objects.requireNonNull(factoryClass, "factoryClass"), loader);
    }

    public boolean isJdk() {
        return factoryClass == null;
    }

    /** New factory instance (not yet secured; see the provider bridge). */
    public SchemaFactory newFactory() {
        if (factoryClass == null) {
            return SchemaFactory.newDefaultInstance();
        }
        return SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI, factoryClass, loader);
    }

    @Override
    public String toString() {
        return factoryClass == null ? "jdk" : factoryClass;
    }
}
