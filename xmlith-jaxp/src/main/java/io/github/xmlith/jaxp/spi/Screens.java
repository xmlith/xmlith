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
package io.github.xmlith.jaxp.spi;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;

/**
 * Provider-independent static screening of expressions and stylesheets. Screening only gives deterministic early
 * error codes; it is not the enforcement. Enforcement is the provider configuration (secure processing, extension
 * functions off, deny-all resolvers), which also covers text the screen never sees ({@code xsl:evaluate},
 * {@code fn:transform}).
 */
public final class Screens {
    /** The XSLT namespace. */
    public static final String XSL = "http://www.w3.org/1999/XSL/Transform";

    /** Namespace URIs (and URI prefixes) that bind Java classes or extension elements in known processors. */
    private static final List<String> DENIED_PREFIXES = List.of(
            "java:",                                  // Saxon reflexive extension functions
            "xalan:",                                 // Xalan/XSLTC xalan://class bindings
            "http://xml.apache.org/xalan/java",       // Xalan/XSLTC Java extension namespace (+ /class)
            "http://xml.apache.org/xslt/java",        // legacy Xalan Java extension namespace
            "http://xml.apache.org/xalan/xsltc/java", // XSLTC Java extension namespace
            "http://saxon.sf.net/java-type");         // Saxon Java type namespace
    private static final List<String> DENIED_EXACT = List.of(
            "http://xml.apache.org/xalan/redirect",   // redirect:write secondary output
            "org.apache.xalan.xslt.extensions.Redirect",
            "http://xml.apache.org/xalan/xsltc");     // xsltc:output secondary output

    private Screens() {
    }

    /** True for a namespace URI that binds Java code or a secondary-output extension in a known processor. */
    public static boolean deniedNamespace(String uri) {
        if (uri == null || uri.isEmpty()) {
            return false;
        }
        String u = uri.trim().toLowerCase(Locale.ROOT);
        for (String p : DENIED_PREFIXES) {
            if (u.startsWith(p)) {
                return true;
            }
        }
        for (String e : DENIED_EXACT) {
            if (u.equals(e.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Maximum bracket nesting of <code>( [ &#123;</code> outside string literals. Linear, no recursion, no allocation.
     */
    public static int nesting(String s) {
        int depth = 0;
        int max = 0;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            switch (c) {
                case '\'', '"' -> quote = c;
                case '(', '[', '{' -> {
                    depth++;
                    if (depth > max) {
                        max = depth;
                    }
                }
                case ')', ']', '}' -> depth = Math.max(0, depth - 1);
                default -> {
                }
            }
        }
        return max;
    }

    /** First namespace URI written as an EQName ({@code Q{uri}local}) that {@link #deniedNamespace} rejects, or null. */
    static String deniedEqName(String s) {
        int i = s.indexOf("Q{");
        while (i >= 0) {
            int end = s.indexOf('}', i + 2);
            if (end < 0) {
                return null;
            }
            String uri = s.substring(i + 2, end);
            if (deniedNamespace(uri)) {
                return uri;
            }
            i = s.indexOf("Q{", end);
        }
        return null;
    }

    /** Screens an XPath expression and its static context before the provider sees it. */
    public static void expression(String expression, XPathOptions options, ProviderPolicy policy, String provider) {
        if (expression == null) {
            throw new NullPointerException("expression");
        }
        if (expression.length() > policy.maxExpressionChars()) {
            throw new ProviderException(ProviderErrorCode.EXPRESSION_LIMIT, provider, "expression length "
                    + expression.length() + " exceeds maxExpressionChars " + policy.maxExpressionChars());
        }
        if (XmlText.firstInvalid(expression) >= 0) {
            throw new ProviderException(ProviderErrorCode.XPATH_INVALID, provider, "expression: "
                    + XmlText.describeInvalid(expression));
        }
        int nest = nesting(expression);
        if (nest > policy.maxExpressionNesting()) {
            throw new ProviderException(ProviderErrorCode.EXPRESSION_LIMIT, provider, "expression nesting " + nest
                    + " exceeds maxExpressionNesting " + policy.maxExpressionNesting());
        }
        if (deniedEqName(expression) != null) {
            throw new ProviderException(ProviderErrorCode.EXTENSION_DENIED, provider,
                    "expression names a Java/extension namespace (extension functions are denied)");
        }
        for (Map.Entry<String, String> e : options.namespaces().bindings().entrySet()) {
            if (deniedNamespace(e.getValue())) {
                throw new ProviderException(ProviderErrorCode.EXTENSION_DENIED, provider, "prefix " + e.getKey()
                        + " is bound to a Java/extension namespace (extension functions are denied)");
            }
        }
    }

    /**
     * Wraps a stylesheet tree sink with screening: Java/extension namespace declarations and EQNames,
     * {@code extension-element-prefixes}, {@code xsl:result-document}, and bracket nesting of attribute values.
     */
    public static TreeSink stylesheet(TreeSink delegate, ProviderPolicy policy, String provider) {
        return new StylesheetScreen(delegate, policy, provider);
    }

    private static final class StylesheetScreen implements TreeSink {
        private final TreeSink d;
        private final ProviderPolicy policy;
        private final String provider;
        private String elementUri = "";
        private String elementLocal = "";

        StylesheetScreen(TreeSink d, ProviderPolicy policy, String provider) {
            this.d = d;
            this.policy = policy;
            this.provider = provider;
        }

        private ProviderException fail(ProviderErrorCode code, String msg) {
            return new ProviderException(code, provider, msg);
        }

        @Override
        public void startElement(String namespaceUri, String localName, String prefix) {
            if (XSL.equals(namespaceUri) && "result-document".equals(localName)) {
                throw fail(ProviderErrorCode.SECONDARY_OUTPUT_DENIED, "xsl:result-document is denied (secondary output)");
            }
            if (deniedNamespace(namespaceUri)) {
                throw fail(ProviderErrorCode.EXTENSION_DENIED, "element in a Java/extension namespace is denied");
            }
            elementUri = namespaceUri;
            elementLocal = localName;
            d.startElement(namespaceUri, localName, prefix);
        }

        @Override
        public void namespace(String prefix, String namespaceUri) {
            if (deniedNamespace(namespaceUri)) {
                throw fail(ProviderErrorCode.EXTENSION_DENIED, "prefix " + prefix
                        + " is bound to a Java/extension namespace (extension functions and elements are denied)");
            }
            d.namespace(prefix, namespaceUri);
        }

        @Override
        public void attribute(String namespaceUri, String localName, String prefix, String value) {
            boolean xslElement = XSL.equals(elementUri);
            boolean eep = "extension-element-prefixes".equals(localName)
                    && ((xslElement && namespaceUri.isEmpty() && isDeclaration(elementLocal)) || (!xslElement && XSL.equals(namespaceUri)));
            if (eep && !value.isBlank()) {
                throw fail(ProviderErrorCode.EXTENSION_DENIED, "extension-element-prefixes is denied (extension elements)");
            }
            if (deniedEqName(value) != null) {
                throw fail(ProviderErrorCode.EXTENSION_DENIED, "attribute names a Java/extension namespace");
            }
            int nest = nesting(value);
            if (nest > policy.maxExpressionNesting()) {
                throw fail(ProviderErrorCode.EXPRESSION_LIMIT, "stylesheet attribute nesting " + nest
                        + " exceeds maxExpressionNesting " + policy.maxExpressionNesting());
            }
            d.attribute(namespaceUri, localName, prefix, value);
        }

        private static boolean isDeclaration(String local) {
            return local.equals("stylesheet") || local.equals("transform") || local.equals("package");
        }

        @Override
        public void text(String text) {
            if (deniedEqName(text) != null) {
                throw fail(ProviderErrorCode.EXTENSION_DENIED, "text names a Java/extension namespace");
            }
            d.text(text);
        }

        @Override
        public void comment(String text) {
            d.comment(text);
        }

        @Override
        public void processingInstruction(String target, String data) {
            d.processingInstruction(target, data);
        }

        @Override
        public void endElement() {
            elementUri = "";
            elementLocal = "";
            d.endElement();
        }

        @Override
        public void endDocument() {
            d.endDocument();
        }
    }
}
