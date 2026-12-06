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

import io.github.xmlith.XmlSource;

/**
 * An explicitly selected XPath/XSLT provider. Instances are created only through a named factory
 * method ({@link JdkProvider#create}, {@code SaxonProvider.create}); there is no discovery, no default lookup, no
 * fallback to another provider and no change of JVM-wide properties or default factories.
 *
 * <p>Every route fails closed: external resources, extension functions and secondary output are denied, and a
 * mandatory security setting the provider does not accept is a {@link ProviderErrorCode#PROVIDER_INSECURE} failure.
 * Inputs and stylesheets reach the provider only through the native secure parser (no DTD) or as a screened copy of a
 * caller DOM. Provider instances, compiled expressions and compiled stylesheets are thread-safe.
 */
public interface XmlProvider {
    ProviderCapabilities capabilities();

    ProviderPolicy policy();

    /** Parses {@code source} with the native secure parser and materializes it in the provider's tree model. */
    ProviderDocument load(XmlSource source);

    /**
     * Screens a caller DOM (namespace-aware; Document or Element; no DocumentType, entity or entity-reference nodes;
     * node, character and depth limits) and copies it into the provider's tree model.
     */
    ProviderDocument load(org.w3c.dom.Node dom);

    /** Compiles a reusable expression; static errors are reported now. */
    CompiledXPath compileXPath(String expression, XPathOptions options);

    /** Parses the stylesheet with the native secure parser and compiles it into an immutable, reusable plan. */
    CompiledStylesheet compileStylesheet(XmlSource stylesheet);
}
