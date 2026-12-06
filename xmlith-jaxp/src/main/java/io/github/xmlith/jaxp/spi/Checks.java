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

import java.util.Map;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;

/** Argument checks done before a provider sees a request. */
public final class Checks {
    private Checks() {
    }

    /**
     * Every declared variable is bound with a value of the declared type and no undeclared variable is bound; checked
     * before the document is touched.
     */
    public static void variables(XPathOptions options, Params params, String provider) {
        if (params == null) {
            throw new NullPointerException("params");
        }
        Map<String, ParamType> declared = options.variables();
        for (Map.Entry<String, Object> e : params.values().entrySet()) {
            ParamType want = declared.get(e.getKey());
            if (want == null) {
                throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, provider, "variable $" + e.getKey()
                        + " is not declared in XPathOptions");
            }
            ParamType got = Params.typeOf(e.getValue());
            if (got != want) {
                throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, provider, "variable $" + e.getKey()
                        + " is declared " + want + " but bound to " + got);
            }
        }
        for (String name : declared.keySet()) {
            if (!params.values().containsKey(name)) {
                throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, provider, "declared variable $" + name
                        + " is not bound");
            }
        }
    }

    /**
     * Parameter count and size limits of {@code policy}: at most {@link ProviderPolicy#maxParameters()} bindings
     * and {@link ProviderPolicy#maxParameterChars()} characters over names and string values; checked before the
     * provider sees a request (XPath and XSLT, both providers). Values are already strict Unicode ({@link Params}).
     */
    public static void params(Params params, ProviderPolicy policy, String provider) {
        if (params == null) {
            throw new NullPointerException("params");
        }
        if (params.values().size() > policy.maxParameters()) {
            throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, provider, params.values().size()
                    + " parameters exceed maxParameters " + policy.maxParameters());
        }
        long chars = 0;
        for (Map.Entry<String, Object> e : params.values().entrySet()) {
            chars += e.getKey().length() + (e.getValue() instanceof String v ? v.length() : 0);
        }
        if (chars > policy.maxParameterChars()) {
            throw new ProviderException(ProviderErrorCode.PARAMETER_INVALID, provider, "parameters hold " + chars
                    + " characters, more than maxParameterChars " + policy.maxParameterChars());
        }
    }

    /**
     * A computed string result must be strict Unicode: a provider that splits a surrogate pair (XPath 1.0
     * {@code substring} counts UTF-16 units in the JDK) produced a value no XML document can hold.
     */
    public static String resultText(String s, String provider) {
        if (s != null && XmlText.firstInvalid(s) >= 0) {
            throw new ProviderException(ProviderErrorCode.XPATH_DYNAMIC, provider, "result is not well-formed XML text: "
                    + XmlText.describeInvalid(s));
        }
        return s;
    }

    /** Result size accounting for node-list and string results. */
    public static final class ResultBudget {
        private final int maxItems;
        private final long maxChars;
        private final String provider;
        private int items;
        private long chars;

        public ResultBudget(int maxItems, long maxChars, String provider) {
            this.maxItems = maxItems;
            this.maxChars = maxChars;
            this.provider = provider;
        }

        public void item() {
            if (++items > maxItems) {
                throw new ProviderException(ProviderErrorCode.RESULT_LIMIT, provider, "result exceeds maxResultItems " + maxItems);
            }
        }

        public void chars(long n) {
            chars += n;
            if (chars > maxChars) {
                throw new ProviderException(ProviderErrorCode.RESULT_LIMIT, provider, "result exceeds maxResultChars " + maxChars);
            }
        }
    }
}
