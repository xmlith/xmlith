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

import java.util.List;
import javax.xml.validation.Schema;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.internal.ProviderBridge;

/**
 * Full-document XSD validation through a qualified, secured JAXP provider. Immutable and
 * thread-safe: the compiled {@link Schema} is reused; every call creates its own {@code ValidatorHandler} or
 * {@code Validator}. Complete XSD 1.0 semantics of the provider apply (identity constraints, IDs, wildcards,
 * derivation, patterns); the outcome is reported only after the provider completed the document.
 *
 * <p>Provider memory and CPU are not covered by the engine's working-memory budget; instance input on the
 * {@link #validate bridge route} is bounded by the engine's kernel limits.
 */
public final class DocumentValidator {
    private final ProviderBridge bridge;

    private DocumentValidator(ProviderBridge bridge) {
        this.bridge = bridge;
    }

    /** Compiles {@code main} and every document it references through {@code resolver}. */
    public static DocumentValidator compile(SchemaSource main, SchemaResolver resolver, ProviderSelection provider, SchemaLimits limits) {
        return new DocumentValidator(ProviderBridge.compile(main, resolver, provider, limits));
    }

    /** JDK provider, deny-all resolution, default limits. */
    public static DocumentValidator compile(SchemaSource main) {
        return compile(main, SchemaResolver.denyAll(), ProviderSelection.jdk(), SchemaLimits.defaults());
    }

    public ProviderInfo provider() {
        return bridge.info();
    }

    /** Opaque system ids of the compiled schema documents (main first). */
    public List<String> schemaDocuments() {
        return bridge.documents();
    }

    /**
     * Bridge route: the engine's secure parser feeds the provider's {@code ValidatorHandler}. Policies FAIL_FAST or
     * COLLECT_BOUNDED.
     */
    public ValidationReport validate(XmlEngine engine, XmlSource source, ValidationOptions options) {
        return bridge.validate(engine, source, options);
    }

    /**
     * Direct provider route: the provider validates a SAX source over the JDK parser with DOCTYPE disallowed and no
     * external entities; input bounded by {@link XmlLimits#secureDefaults()}'s maxInputBytes.
     */
    public ValidationReport validateWithProvider(XmlSource source, ValidationOptions options) {
        return bridge.validateWithProvider(source, options, XmlLimits.secureDefaults());
    }

    public ValidationReport validateWithProvider(XmlSource source, ValidationOptions options, XmlLimits limits) {
        return bridge.validateWithProvider(source, options, limits);
    }

    /**
     * The secured compiled provider schema, for interoperability (for example a validating JAXB unmarshaller).
     * Validators created from it directly are configured by the caller, not by this class.
     */
    public Schema providerSchema() {
        return bridge.schema();
    }
}
