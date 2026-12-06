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

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.internal.JdkContext;
import io.github.xmlith.jaxp.internal.JdkFactories;
import io.github.xmlith.jaxp.internal.JdkSecurity;
import io.github.xmlith.jaxp.internal.JdkStylesheet;
import io.github.xmlith.jaxp.internal.JdkXPath;

/**
 * The JDK's built-in JAXP route: XPath 1.0 and XSLT 1.0 (XSLTC) over a W3C DOM, selected explicitly. Factories come
 * from {@code newDefaultInstance()} (no lookup, no system properties, no global factory replacement), are created
 * per compilation and secured on the instance: {@code FEATURE_SECURE_PROCESSING}, {@code jdk.xml.enableExtensionFunctions
 * = false}, {@code ACCESS_EXTERNAL_DTD = ACCESS_EXTERNAL_STYLESHEET = ""}, the {@code jdk.xml.xpath*} operator limits of
 * the policy, deny-all {@code URIResolver} and {@code XPathFunctionResolver}. Every setting is read back; a factory that
 * refuses one fails with {@link ProviderErrorCode#PROVIDER_INSECURE}, checked once already in {@link #create}.
 */
public final class JdkProvider implements XmlProvider {
    /** Stable provider name. */
    public static final String NAME = JdkContext.NAME;

    private final JdkContext ctx;
    private final ProviderCapabilities capabilities;

    private JdkProvider(ProviderPolicy policy, JdkFactories factories) {
        this.ctx = new JdkContext(policy, factories);
        // fail closed now rather than at first use
        JdkSecurity.xpathFactory(factories, policy);
        JdkSecurity.transformerFactory(factories, policy, (h, b) -> null, null);
        this.capabilities = new ProviderCapabilities(NAME, Runtime.version().toString(), "1.0", "1.0",
                EnumSet.of(ProviderFeature.XPATH, ProviderFeature.XSLT, ProviderFeature.NATIVE_INPUT, ProviderFeature.DOM_INPUT,
                        ProviderFeature.NAMESPACE_BINDINGS, ProviderFeature.TYPED_PARAMETERS, ProviderFeature.NODE_RESULTS,
                        ProviderFeature.BOUNDED_OUTPUT, ProviderFeature.STAGED_FILE_OUTPUT,
                        ProviderFeature.EXPRESSION_OPERATOR_LIMITS, ProviderFeature.STYLESHEET_OPERATOR_LIMIT),
                List.of("provider DOM/DTM memory is outside the native memory budget; no hard memory limit",
                        "no CPU-time bound (use external process isolation for untrusted stylesheets)",
                        "no recursion counter: stack exhaustion is caught and reported as EXECUTION_LIMIT",
                        "extension calls that pass screening are refused at run time by secure processing; the code is "
                                + "then XSLT_DYNAMIC (only screened Java/extension namespaces give EXTENSION_DENIED)",
                        "XPath API extension functions: from JDK 25 secure processing no longer refuses an explicitly set "
                                + "XPathFunctionResolver; the bridge's own deny-all resolver (read back on every XPath object) "
                                + "is the control",
                        "one document is evaluated by one thread at a time (W3C DOM is not thread-safe)",
                        "xsl:message limits (maxMessages, maxMessageChars, maxRetainedMessageChars) bound the retained copies "
                                + "only: the provider builds each message in memory before the bridge receives it",
                        "the JAXP XPath API (Xalan) counts UTF-16 units: a computed string that splits a surrogate pair is "
                                + "refused with XPATH_DYNAMIC, never returned"));
    }

    /** Creates the JDK provider with {@code policy}; fails with PROVIDER_INSECURE if a security setting is refused. */
    public static JdkProvider create(ProviderPolicy policy) {
        return new JdkProvider(Objects.requireNonNull(policy, "policy"), JdkFactories.DEFAULT);
    }

    /** Test seam: substitute factory instances (for fail-closed tests). */
    static JdkProvider create(ProviderPolicy policy, JdkFactories factories) {
        return new JdkProvider(Objects.requireNonNull(policy, "policy"), Objects.requireNonNull(factories, "factories"));
    }

    @Override
    public ProviderCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public ProviderPolicy policy() {
        return ctx.policy();
    }

    @Override
    public ProviderDocument load(XmlSource source) {
        return ctx.load(Objects.requireNonNull(source, "source"));
    }

    @Override
    public ProviderDocument load(Node dom) {
        return ctx.load(dom);
    }

    /**
     * DOM materialization: parses {@code source} with the native secure parser (no DTD) and builds a new,
     * caller-owned, namespace-aware W3C DOM through the JDK DOM implementation, bounded by the policy's node and
     * character limits. Adjacent text and CDATA become one Text node.
     */
    public Document toDom(XmlSource source) {
        return ctx.toDom(Objects.requireNonNull(source, "source"));
    }

    @Override
    public CompiledXPath compileXPath(String expression, XPathOptions options) {
        return new JdkXPath(ctx, Objects.requireNonNull(expression, "expression"), Objects.requireNonNull(options, "options"));
    }

    @Override
    public CompiledStylesheet compileStylesheet(XmlSource stylesheet) {
        return JdkStylesheet.compile(ctx, Objects.requireNonNull(stylesheet, "stylesheet"));
    }

    @Override
    public String toString() {
        return "JdkProvider[" + capabilities.version() + ", " + ctx.policy() + "]";
    }
}
