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
package io.github.xmlith.jaxp.internal;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.spi.Denials;
import io.github.xmlith.jaxp.spi.NativeTrees;
import io.github.xmlith.jaxp.spi.OutputSession;
import io.github.xmlith.jaxp.spi.Redaction;
import io.github.xmlith.jaxp.spi.Screens;

/**
 * JDK (XSLTC) XSLT 1.0 stylesheet: native secure parse and screening into a DOM, compiled by a freshly secured
 * {@link TransformerFactory} into immutable {@link Templates}; a new {@link Transformer} per run with its own deny-all
 * resolver and message capture.
 */
public final class JdkStylesheet implements CompiledStylesheet {
    private static final String NAME = JdkContext.NAME;

    private final JdkContext ctx;
    private final Templates templates;

    private JdkStylesheet(JdkContext ctx, Templates templates) {
        this.ctx = ctx;
        this.templates = templates;
    }

    @Override
    public String provider() {
        return NAME;
    }

    static URIResolver deny(Denials d, String what) {
        return (href, base) -> {
            d.record(ProviderErrorCode.RESOLUTION_DENIED, what + " resolution denied by policy (deny-all)");
            throw new TransformerException("resource resolution denied by policy (deny-all)");
        };
    }

    /**
     * The compile-time resolver: deny-all, or the approved stylesheet-module policy. An approved module is read
     * once, parsed and screened by the native secure parser and handed to the provider as that native tree.
     */
    static URIResolver modules(ProviderPolicy p, Denials d) {
        io.github.xmlith.jaxp.spi.ModuleAccess access = new io.github.xmlith.jaxp.spi.ModuleAccess(p);
        if (!access.enabled()) {
            return deny(d, "xsl:import/xsl:include");
        }
        return (href, base) -> {
            io.github.xmlith.jaxp.spi.ModuleAccess.Module m = access.acquire(href, base, d); // bounded, identity-checked read
            if (m == null) {
                throw new TransformerException("stylesheet module resolution denied by policy");
            }
            try {
                JdkDocument tree = JdkContext.materialize(XmlSource.bytes(m.bytes()), p, NativeTrees.Origin.STYLESHEET,
                        sink -> Screens.stylesheet(sink, p, NAME));
                return new DOMSource(tree.dom, m.path().toUri().toString());
            } catch (ProviderException e) {
                d.record(e.code(), "stylesheet module rejected: " + e.getMessage());
                throw new TransformerException("stylesheet module rejected");
            }
        };
    }

    public static JdkStylesheet compile(JdkContext ctx, XmlSource source) {
        ProviderPolicy p = ctx.policy;
        JdkDocument sheet = JdkContext.materialize(source, p, NativeTrees.Origin.STYLESHEET,
                sink -> Screens.stylesheet(sink, p, NAME));
        Denials d = new Denials();
        Listener l = new Listener(null);
        TransformerFactory tf = JdkSecurity.transformerFactory(ctx.factories, p, modules(p, d), l);
        Templates t;
        try {
            t = tf.newTemplates(new DOMSource(sheet.dom, JdkContext.STYLESHEET_ID));
        } catch (TransformerConfigurationException e) {
            if (d.any()) {
                throw new ProviderException(d.first(), NAME, d.firstWhat(), null, e);
            }
            ProviderErrorCode code = JdkContext.jaxpLimit(e) || JdkContext.jaxpLimit(l.firstError)
                    ? ProviderErrorCode.EXPRESSION_LIMIT : ProviderErrorCode.XSLT_INVALID;
            String detail = l.firstError != null ? l.firstError.getMessage() : e.getMessage();
            throw new ProviderException(code, NAME, "cannot compile the stylesheet: " + Redaction.redact(detail), null, e);
        } catch (StackOverflowError e) {
            throw new ProviderException(ProviderErrorCode.EXECUTION_LIMIT, NAME,
                    "the provider exhausted the stack compiling the stylesheet", null, null);
        }
        if (t == null || d.any()) {
            throw new ProviderException(d.any() ? d.first() : ProviderErrorCode.XSLT_INVALID, NAME,
                    d.any() ? d.firstWhat() : "the provider produced no compiled stylesheet");
        }
        return new JdkStylesheet(ctx, t);
    }

    @Override
    public TransformResult transform(ProviderDocument input, Params params, OutputTarget target) {
        JdkDocument doc = ctx.own(input);
        if (params == null || target == null) {
            throw new NullPointerException(params == null ? "params" : "target");
        }
        Transformer t;
        try {
            t = templates.newTransformer();
        } catch (TransformerConfigurationException e) {
            throw new ProviderException(ProviderErrorCode.XSLT_INVALID, NAME, "cannot create a transformer: "
                    + Redaction.redact(e.getMessage()), null, e);
        }
        Denials d = new Denials();
        URIResolver r = deny(d, "document()");
        t.setURIResolver(r);
        if (t.getURIResolver() != r) {
            throw JdkSecurity.insecure("URIResolver (deny-all) on the transformer", null);
        }
        Listener l = new Listener(new io.github.xmlith.jaxp.spi.Messages(ctx.policy));
        t.setErrorListener(l);
        io.github.xmlith.jaxp.spi.Checks.params(params, ctx.policy, NAME);
        for (Map.Entry<String, Object> e : params.values().entrySet()) {
            Object v = e.getValue();
            t.setParameter(e.getKey(), v instanceof Long n ? (Object) n.doubleValue() : v); // XPath 1.0 has one number type
        }
        OutputSession out = OutputSession.open(target, ctx.policy.maxOutputBytes(), NAME);
        try {
            synchronized (doc.lock) {
                t.transform(new DOMSource(doc.dom, JdkContext.INPUT_ID), new StreamResult(out.stream()));
            }
            if (out.limitExceeded()) {
                throw new ProviderException(ProviderErrorCode.OUTPUT_LIMIT, NAME, "output exceeds maxOutputBytes "
                        + ctx.policy.maxOutputBytes());
            }
            if (d.any()) {
                throw new ProviderException(d.first(), NAME, d.firstWhat());
            }
            Path published = out.commit();
            return new TransformResult(out.bytes(), published, l.messages.kept(), l.messages.count(), l.messages.truncated());
        } catch (TransformerException | RuntimeException e) {
            out.abort();
            if (e instanceof ProviderException pe) {
                throw pe;
            }
            throw classify(e, d, out, l);
        } catch (StackOverflowError e) {
            out.abort();
            throw new ProviderException(ProviderErrorCode.EXECUTION_LIMIT, NAME,
                    "the provider exhausted the stack (runaway recursion or very deep input)", null, null);
        } finally {
            out.close();
        }
    }

    private ProviderException classify(Exception e, Denials d, OutputSession out, Listener l) {
        if (out.limitExceeded()) {
            return new ProviderException(ProviderErrorCode.OUTPUT_LIMIT, NAME, "output exceeds maxOutputBytes "
                    + ctx.policy.maxOutputBytes(), null, e);
        }
        if (d.any()) {
            return new ProviderException(d.first(), NAME, d.firstWhat(), null, e);
        }
        if (JdkContext.jaxpLimit(e)) {
            return new ProviderException(ProviderErrorCode.EXPRESSION_LIMIT, NAME, Redaction.redact(e.getMessage()), null, e);
        }
        String detail = l.firstError != null ? l.firstError.getMessage() : e.getMessage();
        return new ProviderException(ProviderErrorCode.XSLT_DYNAMIC, NAME, "transformation failed: " + Redaction.redact(detail),
                null, e);
    }

    /**
     * Captures xsl:message (reported by XSLTC as warnings) with bounded retention (null at compile time: warnings are not kept)
     *  and the first error; every error is fatal.
     */
    private static final class Listener implements ErrorListener {
        final io.github.xmlith.jaxp.spi.Messages messages;
        TransformerException firstError;

        Listener(io.github.xmlith.jaxp.spi.Messages messages) {
            this.messages = messages;
        }

        @Override
        public void warning(TransformerException e) {
            if (messages != null) {
                messages.add(e.getMessage());
            }
        }

        @Override
        public void error(TransformerException e) throws TransformerException {
            if (firstError == null) {
                firstError = e;
            }
            throw e;
        }

        @Override
        public void fatalError(TransformerException e) throws TransformerException {
            if (firstError == null) {
                firstError = e;
            }
            throw e;
        }
    }
}
