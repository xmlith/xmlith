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

import io.github.xmlith.XmlErrorCategory;

/**
 * Stable error codes of the provider bridges (xmlith-jaxp, xmlith-saxon). Codes never change meaning; new codes are only
 * appended. The category reuses {@link XmlErrorCategory} so callers can route provider failures like native ones.
 */
public enum ProviderErrorCode {
    /** A mandatory security setting could not be applied or read back on a provider object (fail closed). */
    PROVIDER_INSECURE(XmlErrorCategory.SECURITY_POLICY),
    /** An external resource was requested (import/include, document(), doc(), unparsed-text(), collection(), ...). */
    RESOLUTION_DENIED(XmlErrorCategory.SECURITY_POLICY),
    /** Extension function or element, or a Java-binding namespace (Java code invocation). */
    EXTENSION_DENIED(XmlErrorCategory.SECURITY_POLICY),
    /** A secondary result document (xsl:result-document, redirect/xsltc output extensions). */
    SECONDARY_OUTPUT_DENIED(XmlErrorCategory.SECURITY_POLICY),
    /** The output destination is unsafe (directory, symbolic link, missing parent). */
    OUTPUT_REJECTED(XmlErrorCategory.SECURITY_POLICY),
    /** The output file exists and replacement was not requested. */
    OUTPUT_EXISTS(XmlErrorCategory.OUTPUT_PUBLICATION),
    /** Staging, publication or copy of the output failed. */
    OUTPUT_FAILED(XmlErrorCategory.SINK_IO),
    /** The native secure parser rejected an input document; {@link ProviderException#nativeCode()} has the detail. */
    INPUT_REJECTED(XmlErrorCategory.MALFORMED_XML),
    /** An input document exceeds a native or materialization limit (bytes, depth, nodes, characters). */
    INPUT_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** The native secure parser rejected a stylesheet; {@link ProviderException#nativeCode()} has the detail. */
    STYLESHEET_REJECTED(XmlErrorCategory.MALFORMED_XML),
    /** A stylesheet exceeds a size, node or character limit. */
    STYLESHEET_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** An expression exceeds a size, nesting or provider operator/group limit. */
    EXPRESSION_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** Serialized transformation output exceeds {@link ProviderPolicy#maxOutputBytes()}. */
    OUTPUT_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** An XPath result exceeds the item or character limit. */
    RESULT_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** Provider execution exhausted the thread stack or its own nesting guard (runaway recursion, deep input). */
    EXECUTION_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** Static error in an XPath expression (syntax, unbound prefix, unknown function). */
    XPATH_INVALID(XmlErrorCategory.QUERY_ERROR),
    /** Dynamic error while evaluating an XPath expression. */
    XPATH_DYNAMIC(XmlErrorCategory.QUERY_ERROR),
    /** Static error in a stylesheet. */
    XSLT_INVALID(XmlErrorCategory.TRANSFORM_ERROR),
    /** Dynamic error during a transformation, including xsl:message terminate="yes". */
    XSLT_DYNAMIC(XmlErrorCategory.TRANSFORM_ERROR),
    /** A parameter is undeclared, missing, wrongly typed or wrongly named. */
    PARAMETER_INVALID(XmlErrorCategory.CONVERSION_ERROR),
    /** The result cannot be returned as the requested type (for example a number as a node list). */
    RESULT_TYPE(XmlErrorCategory.CONVERSION_ERROR),
    /** A document, expression or stylesheet was used with a different provider than the one that created it. */
    DOCUMENT_MISMATCH(XmlErrorCategory.UNSUPPORTED_FEATURE),
    /** The request is outside the provider's supported profile. */
    UNSUPPORTED(XmlErrorCategory.UNSUPPORTED_FEATURE);

    private final XmlErrorCategory category;

    ProviderErrorCode(XmlErrorCategory category) {
        this.category = category;
    }

    public XmlErrorCategory category() {
        return category;
    }
}
