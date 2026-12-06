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
package io.github.xmlith.saxon;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import org.w3c.dom.Node;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.ProviderCapabilities;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderFeature;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.XmlProvider;
import io.github.xmlith.saxon.internal.SaxonContext;
import io.github.xmlith.saxon.internal.SaxonSecurity;
import io.github.xmlith.saxon.internal.SaxonStylesheet;
import io.github.xmlith.saxon.internal.SaxonXPath;

/**
 * Optional Saxon HE route: XPath 3.1 and XSLT 3.0, non-streaming and non-schema-aware, selected explicitly (never
 * discovered, never a fallback for the JDK route). Each provider owns one {@code Processor} whose configuration is
 * secured and read back at creation: external functions off (which also disables {@code xsl:result-document}),
 * deny-all resource, unparsed-text and collection resolvers, refusing output resolver, no environment variables, no
 * permitted URI protocols, DTD validation and XInclude off, and a DOCTYPE-refusing SAX parser for the text Saxon parses
 * itself. Inputs and stylesheets are built into TinyTrees from native parser events.
 */
public final class SaxonProvider implements XmlProvider {
    /** Stable provider name. */
    public static final String NAME = SaxonSecurity.NAME;

    private final SaxonContext ctx;
    private final ProviderCapabilities capabilities;

    private SaxonProvider(ProviderPolicy policy, SaxonSecurity.Knobs knobs) {
        this.ctx = new SaxonContext(policy, knobs);
        this.capabilities = new ProviderCapabilities(NAME, ctx.processor().getSaxonProductVersion(), "3.1", "3.0",
                EnumSet.of(ProviderFeature.XPATH, ProviderFeature.XSLT, ProviderFeature.NATIVE_INPUT, ProviderFeature.DOM_INPUT,
                        ProviderFeature.NAMESPACE_BINDINGS, ProviderFeature.TYPED_PARAMETERS, ProviderFeature.NODE_RESULTS,
                        ProviderFeature.BOUNDED_OUTPUT, ProviderFeature.STAGED_FILE_OUTPUT, ProviderFeature.RECURSION_GUARD),
                List.of("provider TinyTree and evaluation memory is outside the native memory budget; no hard memory limit",
                        "no CPU-time bound (regular expressions, deep or exponential evaluations; use external process isolation)",
                        "no provider operator or group limit: expressions are bounded only by length and bracket nesting",
                        "XSLT 3.0 streaming and schema awareness are not available (Saxon HE)",
                        "parse-xml()/parse-xml-fragment() parse with the JDK SAX parser (DOCTYPE refused), not the native parser",
                        "approved stylesheet modules are accepted by the native parser and screen, then parsed again by Saxon's "
                                + "secure style parser from the same in-memory bytes (Saxon needs parse-time module locations)",
                        "xsl:message limits (maxMessages, maxMessageChars, maxRetainedMessageChars) bound the retained copies "
                                + "only: the provider builds each message in memory before the bridge receives it"));
    }

    /** Creates the Saxon HE provider; fails with PROVIDER_INSECURE if a mandatory setting is refused. */
    public static SaxonProvider create(ProviderPolicy policy) {
        return new SaxonProvider(Objects.requireNonNull(policy, "policy"), SaxonSecurity.Knobs.DEFAULT);
    }

    /** Test seam: substitute how configuration properties are applied (fail-closed tests). */
    static SaxonProvider create(ProviderPolicy policy, SaxonSecurity.Knobs knobs) {
        return new SaxonProvider(Objects.requireNonNull(policy, "policy"), Objects.requireNonNull(knobs, "knobs"));
    }

    @Override
    public ProviderCapabilities capabilities() {
        return capabilities;
    }

    @Override
    public ProviderPolicy policy() {
        return ctx.policyValue();
    }

    @Override
    public ProviderDocument load(XmlSource source) {
        return ctx.load(Objects.requireNonNull(source, "source"));
    }

    @Override
    public ProviderDocument load(Node dom) {
        return ctx.load(dom);
    }

    @Override
    public CompiledXPath compileXPath(String expression, XPathOptions options) {
        return new SaxonXPath(ctx, Objects.requireNonNull(expression, "expression"), Objects.requireNonNull(options, "options"));
    }

    @Override
    public CompiledStylesheet compileStylesheet(XmlSource stylesheet) {
        return SaxonStylesheet.compile(ctx, Objects.requireNonNull(stylesheet, "stylesheet"));
    }

    @Override
    public String toString() {
        return "SaxonProvider[HE " + capabilities.version() + ", " + ctx.policyValue() + "]";
    }
}
