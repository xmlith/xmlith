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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.sf.saxon.s9api.ItemType;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.SaxonApiUncheckedException;
import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XmlProcessingError;
import net.sf.saxon.s9api.Xslt30Transformer;
import net.sf.saxon.s9api.XsltCompiler;
import net.sf.saxon.s9api.XsltExecutable;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.spi.NativeTrees;
import io.github.xmlith.jaxp.spi.OutputSession;
import io.github.xmlith.jaxp.spi.Screens;

/**
 * Saxon XSLT 3.0 stylesheet (non-streaming, non-schema-aware): native secure parse and screening into a TinyTree,
 * compiled into an immutable {@link XsltExecutable}; a new {@link Xslt30Transformer} per run with deny-all resolvers,
 * a refusing result-document handler, message capture and a bounded serializer.
 */
public final class SaxonStylesheet implements CompiledStylesheet {
    private static final String NAME = SaxonSecurity.NAME;

    private final SaxonContext ctx;
    private final XsltExecutable exec;

    private SaxonStylesheet(SaxonContext ctx, XsltExecutable exec) {
        this.ctx = ctx;
        this.exec = exec;
    }

    @Override
    public String provider() {
        return NAME;
    }

    /**
     * Deny-all, or the approved stylesheet-module policy for stylesheet modules only: an approved module is
     * read once and built from the native secure parser's events; every other request (documents, text, DTDs) is denied.
     */
    static net.sf.saxon.lib.ResourceResolver modules(SaxonContext ctx, ProviderPolicy p) {
        io.github.xmlith.jaxp.spi.ModuleAccess access = new io.github.xmlith.jaxp.spi.ModuleAccess(p);
        if (!access.enabled()) {
            return SaxonSecurity.DENY_RESOURCE;
        }
        return request -> {
            if (!net.sf.saxon.lib.ResourceRequest.XSLT_NATURE.equals(request.nature)) {
                return SaxonSecurity.DENY_RESOURCE.resolve(request);
            }
            String href = request.relativeUri != null ? request.relativeUri : request.uri;
            String base = request.relativeUri != null ? request.baseUri : null;
            io.github.xmlith.jaxp.spi.ModuleAccess.Module m = access.acquire(href, base, Scope.current()); // bounded read
            if (m == null) {
                throw new net.sf.saxon.trans.XPathException("stylesheet module resolution denied by policy");
            }
            try {
                // gate: the native secure parser and the stylesheet screen accept these exact acquired bytes (no DTD, no
                // entities) ...
                ctx.build(NativeTrees.Origin.STYLESHEET, m.path().toUri(), sk -> NativeTrees.read(XmlSource.bytes(m.bytes()), p,
                        NativeTrees.Origin.STYLESHEET, sk, NAME), sk -> Screens.stylesheet(sk, p, NAME));
                // ... then Saxon parses the same private in-memory copy (never the file again) with its configured secure
                // style parser (SecureSaxReader) under the module's file URI. A pre-built tree was tried and
                // refused: Saxon takes module base URIs and include/import cycle identity from parse-time locations, which a
                // copied tree does not carry (XTSE0210, then empty bases for nested relative includes).
                return new javax.xml.transform.stream.StreamSource(new java.io.ByteArrayInputStream(m.bytes()),
                        m.path().toUri().toString());
            } catch (ProviderException e) {
                Scope.record(e.code(), "stylesheet module rejected: " + e.getMessage());
                throw new net.sf.saxon.trans.XPathException("stylesheet module rejected");
            }
        };
    }

    public static SaxonStylesheet compile(SaxonContext ctx, XmlSource source) {
        ProviderPolicy p = ctx.policy;
        SaxonDocument sheet = ctx.build(NativeTrees.Origin.STYLESHEET, SaxonContext.STYLESHEET_BASE,
                s -> NativeTrees.read(source, p, NativeTrees.Origin.STYLESHEET, s, NAME), s -> Screens.stylesheet(s, p, NAME));
        XsltCompiler c = ctx.processor.newXsltCompiler();
        net.sf.saxon.lib.ResourceResolver rr = modules(ctx, p);
        c.setResourceResolver(rr);
        if (c.getResourceResolver() != rr) {
            throw SaxonSecurity.insecure("ResourceResolver (deny-all or approved stylesheet modules) on the XSLT compiler", null);
        }
        List<XmlProcessingError> errors = new ArrayList<>();
        c.setErrorReporter(e -> keep(errors, e));
        try (Scope s = Scope.open()) {
            XsltExecutable exec;
            try {
                exec = c.compile(sheet.node.asSource());
            } catch (SaxonApiException e) {
                if (s.denials.any()) {
                    throw new ProviderException(s.denials.first(), NAME, s.denials.firstWhat(), null, e);
                }
                String code = SaxonContext.code(e, errors);
                ProviderErrorCode pc = SaxonContext.classify(code, true, true);
                throw new ProviderException(pc, NAME, "cannot compile the stylesheet: " + code + " "
                        + SaxonContext.detail(e, errors), null, e);
            } catch (StackOverflowError e) {
                throw new ProviderException(ProviderErrorCode.EXECUTION_LIMIT, NAME,
                        "the provider exhausted the stack compiling the stylesheet", null, null);
            }
            if (s.denials.any()) {
                throw new ProviderException(s.denials.first(), NAME, s.denials.firstWhat());
            }
            return new SaxonStylesheet(ctx, exec);
        }
    }

    @Override
    public TransformResult transform(ProviderDocument input, Params params, OutputTarget target) {
        SaxonDocument doc = ctx.own(input);
        if (params == null || target == null) {
            throw new NullPointerException(params == null ? "params" : "target");
        }
        io.github.xmlith.jaxp.spi.Messages messages = new io.github.xmlith.jaxp.spi.Messages(ctx.policy);
        List<XmlProcessingError> errors = new ArrayList<>();
        Xslt30Transformer t = exec.load30();
        t.setResourceResolver(SaxonSecurity.DENY_RESOURCE);
        t.setUnparsedTextResolver(SaxonSecurity.DENY_TEXT);
        if (t.getResourceResolver() != SaxonSecurity.DENY_RESOURCE) {
            throw SaxonSecurity.insecure("ResourceResolver (deny-all) on the transformer", null);
        }
        t.setResultDocumentHandler(uri -> {
            Scope.record(ProviderErrorCode.SECONDARY_OUTPUT_DENIED, "secondary result document denied by policy");
            throw new SaxonApiUncheckedException(new SaxonApiException("secondary result documents are denied by policy"));
        });
        t.setMessageHandler(m -> messages.add(m.getStringValue()));
        t.setErrorReporter(e -> keep(errors, e));
        Map<QName, XdmAtomicValue> ps = new LinkedHashMap<>();
        io.github.xmlith.jaxp.spi.Checks.params(params, ctx.policy, NAME);
        for (Map.Entry<String, Object> e : params.values().entrySet()) {
            ps.put(new QName(e.getKey()), SaxonXPath.value(e.getValue()));
        }
        checkParameters(ps);
        OutputSession out = OutputSession.open(target, ctx.policy.maxOutputBytes(), NAME);
        try (Scope s = Scope.open()) {
            try {
                t.setStylesheetParameters(ps);
                t.setGlobalContextItem(doc.node);
                t.applyTemplates(doc.node, t.newSerializer(out.stream()));
            } catch (SaxonApiException | SaxonApiUncheckedException e) {
                out.abort();
                throw classify(e, s, out, errors);
            } catch (StackOverflowError e) {
                out.abort();
                throw new ProviderException(ProviderErrorCode.EXECUTION_LIMIT, NAME,
                        "the provider exhausted the stack (runaway recursion or very deep input)", null, null);
            }
            if (out.limitExceeded()) {
                out.abort();
                throw new ProviderException(ProviderErrorCode.OUTPUT_LIMIT, NAME, "output exceeds maxOutputBytes "
                        + ctx.policy.maxOutputBytes());
            }
            if (s.denials.any()) {
                out.abort();
                throw new ProviderException(s.denials.first(), NAME, s.denials.firstWhat());
            }
            Path published = out.commit();
            return new TransformResult(out.bytes(), published, messages.kept(), messages.count(), messages.truncated());
        } catch (RuntimeException e) {
            out.abort();
            throw e;
        } finally {
            out.close();
        }
    }

    /**
     * Structural parameter check before the run (Saxon reports a mistyped parameter only as the generic XPTY0004):
     * required parameters must be bound, and a bound value must match the declared item type or be promotable to it
     * (numeric to xs:double/xs:float, string to xs:anyURI). Parameters the stylesheet does not declare are ignored, as
     * XSLT specifies.
     */
    private void checkParameters(Map<QName, XdmAtomicValue> ps) {
        for (Map.Entry<QName, XsltExecutable.ParameterDetails> e : exec.getGlobalParameters().entrySet()) {
            XsltExecutable.ParameterDetails d = e.getValue();
            XdmAtomicValue v = ps.get(e.getKey());
            if (v == null) {
                if (d.isRequired()) {
                    throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, NAME, "required stylesheet parameter $"
                            + e.getKey().getLocalName() + " is not bound");
                }
                continue;
            }
            ItemType t = d.getDeclaredItemType();
            if (t != null && !accepts(t, v)) {
                throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, NAME, "stylesheet parameter $"
                        + e.getKey().getLocalName() + " is declared " + t + " but bound to " + v.getPrimitiveTypeName().getLocalName());
            }
        }
    }

    private static boolean same(ItemType a, ItemType b) {
        return a.subsumes(b) && b.subsumes(a);
    }

    static boolean accepts(ItemType t, XdmAtomicValue v) {
        if (t.matches(v)) {
            return true;
        }
        boolean decimal = ItemType.DECIMAL.matches(v);
        if (same(t, ItemType.DOUBLE)) {
            return decimal || ItemType.FLOAT.matches(v);
        }
        if (same(t, ItemType.FLOAT)) {
            return decimal;
        }
        return same(t, ItemType.ANY_URI) && ItemType.STRING.matches(v);
    }

    /** Errors kept for the diagnostic: only non-warnings are used, and at most {@link #KEPT_ERRORS} of them. */
    static final int KEPT_ERRORS = 8;

    static void keep(List<XmlProcessingError> errors, XmlProcessingError e) {
        if (!e.isWarning() && errors.size() < KEPT_ERRORS) {
            errors.add(e);
        }
    }

    private ProviderException classify(Exception e, Scope s, OutputSession out, List<XmlProcessingError> errors) {
        if (out.limitExceeded()) {
            return new ProviderException(ProviderErrorCode.OUTPUT_LIMIT, NAME, "output exceeds maxOutputBytes "
                    + ctx.policy.maxOutputBytes(), null, e);
        }
        if (s.denials.any()) {
            return new ProviderException(s.denials.first(), NAME, s.denials.firstWhat(), null, e);
        }
        SaxonApiException x = e instanceof SaxonApiException se ? se : e.getCause() instanceof SaxonApiException se2 ? se2 : null;
        String code = x == null ? "" : SaxonContext.code(x, errors);
        return new ProviderException(SaxonContext.classify(code, false, true), NAME, "transformation failed: " + code + " "
                + SaxonContext.detail(e, errors), null, e);
    }
}
