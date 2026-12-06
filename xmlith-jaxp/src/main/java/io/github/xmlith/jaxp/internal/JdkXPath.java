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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.namespace.QName;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathEvaluationResult;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFunction;
import javax.xml.xpath.XPathFunctionException;
import javax.xml.xpath.XPathFunctionResolver;
import javax.xml.xpath.XPathNodes;
import javax.xml.xpath.XPathVariableResolver;
import org.w3c.dom.Node;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.jaxp.spi.Checks;
import io.github.xmlith.jaxp.spi.Denials;
import io.github.xmlith.jaxp.spi.Redaction;
import io.github.xmlith.jaxp.spi.Screens;
import io.github.xmlith.project.Namespaces;

/**
 * JDK XPath 1.0 expression. {@link XPathExpression} is not thread-safe by contract, so each evaluation borrows a slot
 * (its own secured factory, compiled expression, variable and function resolvers) from a small pool.
 */
public final class JdkXPath implements CompiledXPath {
    private static final int POOL = 8;
    private static final String NAME = JdkContext.NAME;

    private final JdkContext ctx;
    private final String expression;
    private final XPathOptions options;
    private final ConcurrentLinkedQueue<Slot> pool = new ConcurrentLinkedQueue<>();

    public JdkXPath(JdkContext ctx, String expression, XPathOptions options) {
        this.ctx = ctx;
        this.expression = expression;
        this.options = options;
        Screens.expression(expression, options, ctx.policy, NAME);
        pool.offer(newSlot());
    }

    @Override
    public String expression() {
        return expression;
    }

    @Override
    public String provider() {
        return NAME;
    }

    private Slot newSlot() {
        XPath xp = JdkSecurity.xpathFactory(ctx.factories, ctx.policy).newXPath();
        Slot s = new Slot();
        xp.setNamespaceContext(new Ns(options.namespaces()));
        xp.setXPathVariableResolver(s);
        xp.setXPathFunctionResolver(s);
        if (xp.getXPathFunctionResolver() != s) {
            throw JdkSecurity.insecure("XPathFunctionResolver (deny-all)", null);
        }
        try {
            s.expr = xp.compile(expression);
        } catch (XPathExpressionException e) {
            ProviderErrorCode code = JdkContext.jaxpLimit(e) ? ProviderErrorCode.EXPRESSION_LIMIT : ProviderErrorCode.XPATH_INVALID;
            throw new ProviderException(code, NAME, "cannot compile the expression: " + Redaction.redact(e.getMessage()), null, e);
        } catch (StackOverflowError e) {
            throw new ProviderException(ProviderErrorCode.EXPRESSION_LIMIT, NAME,
                    "the provider exhausted the stack compiling the expression", null, null);
        }
        return s;
    }

    @FunctionalInterface
    private interface Body<T> {
        T apply(XPathExpression e, Node context) throws XPathExpressionException;
    }

    private <T> T run(ProviderDocument document, Params params, Body<T> body) {
        JdkDocument doc = ctx.own(document);
        Checks.variables(options, params, NAME);
        Checks.params(params, ctx.policy, NAME);
        Slot s = pool.poll();
        if (s == null) {
            s = newSlot();
        }
        s.begin(params);
        try {
            T r;
            synchronized (doc.lock) {
                r = body.apply(s.expr, doc.dom);
            }
            if (s.denials.any()) {
                throw denied(s.denials, null);
            }
            return r;
        } catch (XPathExpressionException e) {
            if (s.denials.any()) {
                throw denied(s.denials, e);
            }
            ProviderErrorCode code = JdkContext.has(e, XPathFunctionException.class) ? ProviderErrorCode.EXTENSION_DENIED
                    : JdkContext.jaxpLimit(e) ? ProviderErrorCode.EXPRESSION_LIMIT : ProviderErrorCode.XPATH_DYNAMIC;
            throw new ProviderException(code, NAME, "evaluation failed: " + Redaction.redact(e.getMessage()), null, e);
        } catch (StackOverflowError e) {
            throw new ProviderException(ProviderErrorCode.EXECUTION_LIMIT, NAME, "the provider exhausted the stack", null, null);
        } finally {
            s.end();
            if (pool.size() < POOL) {
                pool.offer(s);
            }
        }
    }

    private static ProviderException denied(Denials d, Throwable cause) {
        return new ProviderException(d.first(), NAME, d.firstWhat(), null, cause);
    }

    @Override
    public boolean evaluateBoolean(ProviderDocument document, Params params) {
        return run(document, params, (e, n) -> (Boolean) e.evaluate(n, XPathConstants.BOOLEAN));
    }

    @Override
    public double evaluateNumber(ProviderDocument document, Params params) {
        return run(document, params, (e, n) -> (Double) e.evaluate(n, XPathConstants.NUMBER));
    }

    @Override
    public String evaluateString(ProviderDocument document, Params params) {
        String s = run(document, params, (e, n) -> (String) e.evaluate(n, XPathConstants.STRING));
        new Checks.ResultBudget(1, ctx.policy.maxResultChars(), NAME).chars(s.length());
        return Checks.resultText(s, NAME);
    }

    @Override
    public List<NodeValue> evaluateNodes(ProviderDocument document, Params params) {
        return run(document, params, (e, n) -> {
            XPathEvaluationResult<?> r = e.evaluateExpression(n, XPathEvaluationResult.class);
            Checks.ResultBudget budget = new Checks.ResultBudget(ctx.policy.maxResultItems(), ctx.policy.maxResultChars(), NAME);
            List<NodeValue> out = new ArrayList<>();
            switch (r.type()) {
                case NODESET -> {
                    for (Node x : (XPathNodes) r.value()) {
                        out.add(DomValues.of(x, budget));
                    }
                }
                case NODE -> out.add(DomValues.of((Node) r.value(), budget));
                default -> throw new ProviderException(ProviderErrorCode.RESULT_TYPE, NAME, "the expression returns a "
                        + r.type() + ", not a node list");
            }
            return Collections.unmodifiableList(out);
        });
    }

    /** One pooled evaluation context. */
    private static final class Slot implements XPathVariableResolver, XPathFunctionResolver {
        XPathExpression expr;
        Params params;
        Denials denials = new Denials();

        void begin(Params p) {
            params = p;
            denials = new Denials();
        }

        void end() {
            params = null;
        }

        @Override
        public Object resolveVariable(QName name) {
            Object v = params == null || !name.getNamespaceURI().isEmpty() ? null : params.values().get(name.getLocalPart());
            if (v == null) {
                denials.record(ProviderErrorCode.PARAMETER_INVALID, "variable $" + name.getLocalPart()
                        + " is not declared and bound");
                return null;
            }
            return v instanceof Long l ? (Object) l.doubleValue() : v;
        }

        @Override
        public XPathFunction resolveFunction(QName name, int arity) {
            denials.record(ProviderErrorCode.EXTENSION_DENIED, "extension function call denied (extension functions are disabled)");
            return null;
        }
    }

    /** Namespace bindings of the expression; {@code xml} is always bound, nothing else implicitly. */
    private static final class Ns implements NamespaceContext {
        private final Map<String, String> map;

        Ns(Namespaces ns) {
            this.map = ns.bindings();
        }

        @Override
        public String getNamespaceURI(String prefix) {
            if (prefix == null) {
                throw new IllegalArgumentException("prefix");
            }
            if (XMLConstants.XML_NS_PREFIX.equals(prefix)) {
                return XMLConstants.XML_NS_URI;
            }
            if (XMLConstants.XMLNS_ATTRIBUTE.equals(prefix)) {
                return XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
            }
            String u = map.get(prefix);
            return u == null ? XMLConstants.NULL_NS_URI : u;
        }

        @Override
        public String getPrefix(String uri) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (e.getValue().equals(uri)) {
                    return e.getKey();
                }
            }
            return null;
        }

        @Override
        public Iterator<String> getPrefixes(String uri) {
            List<String> l = new ArrayList<>();
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (e.getValue().equals(uri)) {
                    l.add(e.getKey());
                }
            }
            return l.iterator();
        }
    }
}
