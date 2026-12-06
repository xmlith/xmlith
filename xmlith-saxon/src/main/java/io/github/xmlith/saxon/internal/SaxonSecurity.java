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
package io.github.xmlith.saxon.internal;

import java.net.URI;
import java.util.Objects;
import java.util.Set;
import javax.xml.transform.Result;
import javax.xml.transform.TransformerException;
import net.sf.saxon.Configuration;
import net.sf.saxon.lib.CollationURIResolver;
import net.sf.saxon.lib.CollectionFinder;
import net.sf.saxon.lib.EnvironmentVariableResolver;
import net.sf.saxon.lib.ErrorReporter;
import net.sf.saxon.lib.Feature;
import net.sf.saxon.lib.OutputURIResolver;
import net.sf.saxon.lib.ParseOptions;
import net.sf.saxon.lib.ResourceRequest;
import net.sf.saxon.lib.ResourceResolver;
import net.sf.saxon.lib.UnparsedTextURIResolver;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.trans.XPathException;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;

/**
 * Fail-closed configuration of a Saxon HE {@link Processor}: every mandatory setting is applied to this processor's
 * own configuration (never a system property), then read back; a refused or ignored setting is
 * {@link ProviderErrorCode#PROVIDER_INSECURE}.
 */
public final class SaxonSecurity {
    public static final String NAME = "saxon-he";

    /** How configuration properties are applied and read; tests substitute one that refuses or ignores a setting. */
    public interface Knobs {
        Knobs DEFAULT = new Knobs() {
            @Override
            public <T> void set(Processor p, Feature<T> f, T value) {
                p.setConfigurationProperty(f, value);
            }

            @Override
            public <T> T get(Processor p, Feature<T> f) {
                return p.getConfigurationProperty(f);
            }
        };

        <T> void set(Processor p, Feature<T> f, T value);

        <T> T get(Processor p, Feature<T> f);
    }

    private SaxonSecurity() {
    }

    static ProviderException insecure(String setting, Throwable cause) {
        return new ProviderException(ProviderErrorCode.PROVIDER_INSECURE, NAME,
                "provider does not support mandatory security setting " + setting, null, cause);
    }

    static String nature(String n) {
        if (n == null) {
            return "resource";
        }
        return switch (n) {
            case ResourceRequest.XSLT_NATURE -> "stylesheet module (xsl:import/xsl:include/fn:transform)";
            case ResourceRequest.XML_NATURE -> "document (doc()/document()/xsl:source-document)";
            case ResourceRequest.TEXT_NATURE -> "text resource";
            case ResourceRequest.DTD_NATURE, ResourceRequest.EXTERNAL_ENTITY_NATURE -> "DTD or external entity";
            default -> "resource";
        };
    }

    /** Deny-all resource resolver: documents, stylesheet modules, entities, DTDs, schemas, anything. */
    public static final ResourceResolver DENY_RESOURCE = new ResourceResolver() {
        @Override
        public javax.xml.transform.Source resolve(ResourceRequest request) throws XPathException {
            Scope.record(ProviderErrorCode.RESOLUTION_DENIED, nature(request.nature) + " resolution denied by policy (deny-all)");
            throw new XPathException("resource resolution denied by policy (deny-all)");
        }
    };

    /** unparsed-text(), unparsed-text-lines(), unparsed-text-available(), json-doc(). */
    public static final UnparsedTextURIResolver DENY_TEXT = new UnparsedTextURIResolver() {
        @Override
        public java.io.Reader resolve(URI uri, String encoding, Configuration config) throws XPathException {
            Scope.record(ProviderErrorCode.RESOLUTION_DENIED, "unparsed-text resolution denied by policy (deny-all)");
            throw new XPathException("unparsed-text resolution denied by policy (deny-all)");
        }
    };

    /** collection(), uri-collection(). */
    public static final CollectionFinder DENY_COLLECTION = (context, uri) -> {
        Scope.record(ProviderErrorCode.RESOLUTION_DENIED, "collection resolution denied by policy (deny-all)");
        throw new XPathException("collection resolution denied by policy (deny-all)");
    };

    /** Legacy secondary-output resolution path (xsl:result-document is also refused at compile time). */
    public static final OutputURIResolver DENY_OUTPUT = new OutputURIResolver() {
        @Override
        public OutputURIResolver newInstance() {
            return this;
        }

        @Override
        public Result resolve(String href, String base) throws TransformerException {
            Scope.record(ProviderErrorCode.SECONDARY_OUTPUT_DENIED, "secondary result document denied by policy");
            throw new TransformerException("secondary result documents are denied by policy");
        }

        @Override
        public void close(Result result) {
        }
    };

    /** environment-variable() and available-environment-variables() see nothing. */
    public static final EnvironmentVariableResolver NO_ENVIRONMENT = new EnvironmentVariableResolver() {
        @Override
        public Set<String> getAvailableEnvironmentVariables() {
            return Set.of();
        }

        @Override
        public String getEnvironmentVariable(String name) {
            return null;
        }
    };

    /**
     * True for a collation URI whose query names a Java class ({@code http://saxon.sf.net/collation?class=...}): Saxon
     * would instantiate a stylesheet-chosen class (Java code invocation) even with external functions disabled. The
     * query is percent-decoded first; a malformed query is treated as naming a class.
     */
    static boolean namesClass(String uri) {
        int q = uri.indexOf('?');
        if (q < 0) {
            return false;
        }
        try {
            String query = java.net.URLDecoder.decode(uri.substring(q + 1), java.nio.charset.StandardCharsets.UTF_8);
            return query.toLowerCase(java.util.Locale.ROOT).contains("class");
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /** Saxon's standard collations, except URIs naming a Java class. */
    static CollationURIResolver collations(CollationURIResolver standard) {
        return (uri, config) -> {
            if (uri != null && namesClass(uri)) {
                Scope.record(ProviderErrorCode.EXTENSION_DENIED, "collation URI naming a Java class denied (Java code invocation)");
                throw new XPathException("collation URIs naming a Java class are denied by policy");
            }
            return standard.resolve(uri, config);
        };
    }

    /** Diagnostics surface through exceptions and the bridge's own capture, never on stderr. */
    public static final ErrorReporter QUIET = error -> {
    };

    private static final URI[] PROBES = {URI.create("file:///probe"), URI.create("http://probe.invalid/"),
        URI.create("https://probe.invalid/"), URI.create("ftp://probe.invalid/"), URI.create("jar:file:/probe.jar!/x"),
        URI.create("classpath:probe"), URI.create("data:,probe")};

    /** A new, secured Saxon HE processor. */
    public static Processor secure(Knobs k) {
        Processor p;
        try {
            p = new Processor(false);
        } catch (RuntimeException | LinkageError e) {
            throw insecure("Saxon HE processor (cannot be created)", e);
        }
        if (!"HE".equals(p.getSaxonEdition()) || p.isSchemaAware()) {
            throw new ProviderException(ProviderErrorCode.UNSUPPORTED, NAME, "only the non-schema-aware Saxon HE edition is "
                    + "supported (found " + p.getSaxonEdition() + ")");
        }
        Configuration cfg = p.getUnderlyingConfiguration();
        set(k, p, Feature.ALLOW_EXTERNAL_FUNCTIONS, false);
        set(k, p, Feature.DTD_VALIDATION, false);
        set(k, p, Feature.XINCLUDE, false);
        set(k, p, Feature.ALLOW_MULTITHREADING, false);
        set(k, p, Feature.SOURCE_PARSER_CLASS, SecureSaxReader.class.getName());
        set(k, p, Feature.STYLE_PARSER_CLASS, SecureSaxReader.class.getName());
        set(k, p, Feature.ENVIRONMENT_VARIABLE_RESOLVER, NO_ENVIRONMENT);
        set(k, p, Feature.UNPARSED_TEXT_URI_RESOLVER, DENY_TEXT);
        set(k, p, Feature.OUTPUT_URI_RESOLVER, DENY_OUTPUT);
        // first: the protocol restriction wraps the resolver current at that moment; ours replaces the wrapper below,
        // so our resolver sees (records, then refuses) every request
        set(k, p, Feature.ALLOWED_PROTOCOLS, (Object) "");
        try {
            // these two have no readable configuration property; the direct setter/getter pair is checked instead
            cfg.setCollectionFinder(DENY_COLLECTION);
            cfg.setResourceResolver(DENY_RESOURCE);
            CollationURIResolver standard = cfg.getCollationURIResolver();
            if (standard == null) {
                throw insecure("collation URI resolver (none to restrict)", null);
            }
            CollationURIResolver restricted = collations(standard);
            cfg.setCollationURIResolver(restricted);
            if (cfg.getCollationURIResolver() != restricted) {
                throw insecure("collation URI resolver (Java-class collations)", null);
            }
            for (URI u : PROBES) {
                if (cfg.getProtocolRestrictor().test(u)) {
                    throw insecure(Feature.ALLOWED_PROTOCOLS.name + " (scheme " + u.getScheme() + " still allowed)", null);
                }
            }
            ParseOptions po = cfg.getParseOptions()
                    .withParserFeature(SecureSaxReader.DISALLOW_DOCTYPE, true)
                    .withParserFeature(SecureSaxReader.EXTERNAL_GENERAL, false)
                    .withParserFeature(SecureSaxReader.EXTERNAL_PARAMETER, false);
            cfg.setParseOptions(po);
            if (!Boolean.TRUE.equals(cfg.getParseOptions().getParserFeatures().get(SecureSaxReader.DISALLOW_DOCTYPE))) {
                throw insecure("parser feature disallow-doctype-decl", null);
            }
            if (cfg.getResourceResolver() != DENY_RESOURCE || cfg.getCollectionFinder() != DENY_COLLECTION
                    || cfg.getUnparsedTextURIResolver() != DENY_TEXT) {
                throw insecure("deny-all resolvers", null);
            }
            cfg.setErrorReporterFactory(c -> QUIET);
        } catch (RuntimeException e) {
            throw e instanceof ProviderException pe ? pe : insecure("configuration", e);
        }
        return p;
    }

    private static <T> void set(Knobs k, Processor p, Feature<T> f, T value) {
        try {
            k.set(p, f, value);
            T got = k.get(p, f);
            if (!Objects.equals(got, value)) {
                throw insecure(f.name, null);
            }
        } catch (RuntimeException e) {
            throw e instanceof ProviderException pe ? pe : insecure(f.name, e);
        }
    }
}
