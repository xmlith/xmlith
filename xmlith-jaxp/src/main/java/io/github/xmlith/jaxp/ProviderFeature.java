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

/**
 * Features a provider may report in {@link ProviderCapabilities#features()}. Features that no provider route offers
 * (streaming, schema awareness, extension functions, external resources) are listed so a caller can test for them
 * and get an explicit {@code false}.
 */
public enum ProviderFeature {
    /** Compiled XPath expressions ({@link XmlProvider#compileXPath}). */
    XPATH,
    /** Compiled stylesheets ({@link XmlProvider#compileStylesheet}). */
    XSLT,
    /** Input materialized from the native secure parser ({@link XmlProvider#load(io.github.xmlith.XmlSource)}). */
    NATIVE_INPUT,
    /** Caller DOM input, screened and copied ({@link XmlProvider#load(org.w3c.dom.Node)}). */
    DOM_INPUT,
    /** Namespace bindings for expressions. */
    NAMESPACE_BINDINGS,
    /** Typed parameters (string, number, integer, boolean). */
    TYPED_PARAMETERS,
    /** Node-list results materialized as owned {@link NodeValue}s. */
    NODE_RESULTS,
    /** Serialized output bounded by {@link ProviderPolicy#maxOutputBytes()}. */
    BOUNDED_OUTPUT,
    /** File output staged beside the target and published atomically. */
    STAGED_FILE_OUTPUT,
    /** Per-expression operator and group limits enforced by the provider itself (JDK {@code jdk.xml.xpath*}). */
    EXPRESSION_OPERATOR_LIMITS,
    /** Per-stylesheet accumulated operator limit enforced by the provider itself (JDK {@code jdk.xml.xpathTotalOpLimit}). */
    STYLESHEET_OPERATOR_LIMIT,
    /** The provider detects runaway template/function recursion itself (otherwise stack exhaustion is caught). */
    RECURSION_GUARD,
    /** Never offered: streaming XSLT/XPath execution. */
    STREAMING,
    /** Never offered: schema-aware processing. */
    SCHEMA_AWARE,
    /** Never offered: extension functions or Java calls. */
    EXTENSION_FUNCTIONS,
    /** Never offered: access to external resources (files, network, catalogs, collections). */
    EXTERNAL_RESOURCES
}
