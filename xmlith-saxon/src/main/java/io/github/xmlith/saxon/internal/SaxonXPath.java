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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import net.sf.saxon.s9api.ItemType;
import net.sf.saxon.s9api.OccurrenceIndicator;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.SaxonApiUncheckedException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathExecutable;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XdmItem;
import net.sf.saxon.s9api.XdmNode;
import net.sf.saxon.s9api.XdmValue;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.spi.Checks;
import io.github.xmlith.jaxp.spi.Screens;

/** Saxon XPath 3.1 expression; {@link XPathExecutable} is immutable and thread-safe, a selector is made per call. */
public final class SaxonXPath implements CompiledXPath {
    private static final String NAME = SaxonSecurity.NAME;

    private final SaxonContext ctx;
    private final String expression;
    private final XPathOptions options;
    private final XPathExecutable exec;

    public SaxonXPath(SaxonContext ctx, String expression, XPathOptions options) {
        this.ctx = ctx;
        this.expression = expression;
        this.options = options;
        Screens.expression(expression, options, ctx.policy, NAME);
        XPathCompiler c = ctx.processor.newXPathCompiler();
        c.setBaseURI(SaxonContext.XPATH_BASE);
        c.setLanguageVersion("3.1");
        c.setBackwardsCompatible(options.xpath10Compatibility());
        c.setWarningHandler(SaxonSecurity.QUIET);
        for (Map.Entry<String, String> e : options.namespaces().bindings().entrySet()) {
            c.declareNamespace(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, ParamType> e : options.variables().entrySet()) {
            c.declareVariable(new QName(e.getKey()), itemType(e.getValue()), OccurrenceIndicator.ONE);
        }
        try (Scope s = Scope.open()) {
            try {
                this.exec = c.compile(expression);
            } catch (SaxonApiException e) {
                if (s.denials.any()) {
                    // e.g. a static collation naming a Java class: report the denial, not the provider's static error
                    throw new ProviderException(s.denials.first(), NAME, s.denials.firstWhat(), null, e);
                }
                throw new ProviderException(SaxonContext.classify(SaxonContext.code(e.getErrorCode()), true, false), NAME,
                        "cannot compile the expression: " + SaxonContext.detail(e, null), null, e);
            } catch (StackOverflowError e) {
                throw new ProviderException(ProviderErrorCode.EXPRESSION_LIMIT, NAME,
                        "the provider exhausted the stack compiling the expression", null, null);
            }
            if (s.denials.any()) {
                throw new ProviderException(s.denials.first(), NAME, s.denials.firstWhat());
            }
        }
    }

    static ItemType itemType(ParamType t) {
        return switch (t) {
            case STRING -> ItemType.STRING;
            case NUMBER -> ItemType.DOUBLE;
            case INTEGER -> ItemType.INTEGER;
            case BOOLEAN -> ItemType.BOOLEAN;
        };
    }

    static XdmAtomicValue value(Object v) {
        if (v instanceof String s) {
            return new XdmAtomicValue(s);
        }
        if (v instanceof Double d) {
            return new XdmAtomicValue(d.doubleValue());
        }
        if (v instanceof Long l) {
            return new XdmAtomicValue(l.longValue());
        }
        return new XdmAtomicValue((Boolean) v);
    }

    @Override
    public String expression() {
        return expression;
    }

    @Override
    public String provider() {
        return NAME;
    }

    @FunctionalInterface
    private interface Body<T> {
        T apply(XPathSelector s) throws SaxonApiException;
    }

    private <T> T run(ProviderDocument document, Params params, Body<T> body) {
        SaxonDocument doc = ctx.own(document);
        Checks.variables(options, params, NAME);
        Checks.params(params, ctx.policy, NAME);
        try (Scope scope = Scope.open()) {
            T r;
            try {
                XPathSelector s = exec.load();
                s.setResourceResolver(SaxonSecurity.DENY_RESOURCE);
                s.setUnparsedTextResolver(SaxonSecurity.DENY_TEXT);
                if (s.getResourceResolver() != SaxonSecurity.DENY_RESOURCE) {
                    throw SaxonSecurity.insecure("ResourceResolver (deny-all) on the selector", null);
                }
                s.setContextItem(doc.node);
                for (Map.Entry<String, Object> e : params.values().entrySet()) {
                    s.setVariable(new QName(e.getKey()), value(e.getValue()));
                }
                r = body.apply(s);
            } catch (SaxonApiException | SaxonApiUncheckedException e) {
                if (scope.denials.any()) {
                    throw new ProviderException(scope.denials.first(), NAME, scope.denials.firstWhat(), null, e);
                }
                SaxonApiException x = e instanceof SaxonApiException se ? se
                        : e.getCause() instanceof SaxonApiException se2 ? se2 : null;
                String code = x == null ? "" : SaxonContext.code(x.getErrorCode());
                throw new ProviderException(SaxonContext.classify(code, false, false), NAME, "evaluation failed: "
                        + SaxonContext.detail(e, null), null, e);
            } catch (StackOverflowError e) {
                throw new ProviderException(ProviderErrorCode.EXECUTION_LIMIT, NAME, "the provider exhausted the stack", null, null);
            }
            if (scope.denials.any()) {
                // a provider that swallowed a denial (doc-available(), unparsed-text-available()) still fails closed
                throw new ProviderException(scope.denials.first(), NAME, scope.denials.firstWhat());
            }
            return r;
        }
    }

    @Override
    public boolean evaluateBoolean(ProviderDocument document, Params params) {
        return run(document, params, XPathSelector::effectiveBooleanValue);
    }

    @Override
    public double evaluateNumber(ProviderDocument document, Params params) {
        return run(document, params, s -> {
            XdmValue v = s.evaluate();
            if (v.size() == 0) {
                return Double.NaN;
            }
            XdmItem first = v.itemAt(0);
            if (first instanceof XdmAtomicValue a) {
                Object o = a.getValue();
                if (o instanceof Boolean b) {
                    return b ? 1.0 : 0.0;
                }
                if (o instanceof Number) {
                    return a.getDoubleValue();
                }
            }
            return number(first.getStringValue());
        });
    }

    /** XPath 1.0 {@code number(string)}: optional whitespace, optional minus, digits with an optional point; else NaN. */
    static double number(String s) {
        String t = s.strip();
        int i = t.startsWith("-") ? 1 : 0;
        boolean digits = false;
        boolean point = false;
        for (int k = i; k < t.length(); k++) {
            char c = t.charAt(k);
            if (c >= '0' && c <= '9') {
                digits = true;
            } else if (c == '.' && !point) {
                point = true;
            } else {
                return Double.NaN;
            }
        }
        return digits ? Double.parseDouble(t) : Double.NaN;
    }

    @Override
    public String evaluateString(ProviderDocument document, Params params) {
        String s = run(document, params, sel -> {
            XdmValue v = sel.evaluate();
            return v.size() == 0 ? "" : v.itemAt(0).getStringValue();
        });
        new Checks.ResultBudget(1, ctx.policy.maxResultChars(), NAME).chars(s.length());
        return Checks.resultText(s, NAME);
    }

    @Override
    public List<NodeValue> evaluateNodes(ProviderDocument document, Params params) {
        return run(document, params, s -> {
            Checks.ResultBudget budget = new Checks.ResultBudget(ctx.policy.maxResultItems(), ctx.policy.maxResultChars(), NAME);
            List<NodeValue> out = new ArrayList<>();
            for (XdmItem item : s.evaluate()) {
                if (!(item instanceof XdmNode n)) {
                    throw new ProviderException(ProviderErrorCode.RESULT_TYPE, NAME,
                            "the expression returns a non-node item, not a node list");
                }
                out.add(XdmValues.of(n, budget));
            }
            return Collections.unmodifiableList(out);
        });
    }
}
