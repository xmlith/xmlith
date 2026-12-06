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

import javax.xml.XMLConstants;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.xpath.XPathFactory;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;

/**
 * Fail-closed configuration of JDK factory instances (the xmlith-validate pattern): every mandatory setting is
 * applied on the instance (never through a system property) and read back; a factory that rejects or ignores one is
 * {@link ProviderErrorCode#PROVIDER_INSECURE}.
 */
public final class JdkSecurity {
    /** JDK implementation-specific feature (java.xml module summary); a factory feature, not a system property. */
    public static final String ENABLE_EXTENSION_FUNCTIONS = "jdk.xml.enableExtensionFunctions";
    public static final String XPATH_GROUP_LIMIT = "jdk.xml.xpathExprGrpLimit";
    public static final String XPATH_OPERATOR_LIMIT = "jdk.xml.xpathExprOpLimit";
    public static final String XPATH_TOTAL_OPERATOR_LIMIT = "jdk.xml.xpathTotalOpLimit";

    private JdkSecurity() {
    }

    static ProviderException insecure(String setting, Throwable cause) {
        return new ProviderException(ProviderErrorCode.PROVIDER_INSECURE, JdkContext.NAME,
                "provider does not support mandatory security setting " + setting, null, cause);
    }

    public static TransformerFactory transformerFactory(JdkFactories factories, ProviderPolicy p, URIResolver resolver,
            ErrorListener listener) {
        TransformerFactory f;
        try {
            f = factories.transformerFactory();
        } catch (RuntimeException | Error e) {
            throw insecure("TransformerFactory (no factory instance)", e);
        }
        feature(f, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        feature(f, ENABLE_EXTENSION_FUNCTIONS, false);
        attribute(f, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        attribute(f, XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        attribute(f, XPATH_GROUP_LIMIT, Integer.toString(p.xpathGroupLimit()));
        attribute(f, XPATH_OPERATOR_LIMIT, Integer.toString(p.xpathOperatorLimit()));
        attribute(f, XPATH_TOTAL_OPERATOR_LIMIT, Integer.toString(p.xpathTotalOperatorLimit()));
        f.setURIResolver(resolver);
        if (f.getURIResolver() != resolver) {
            throw insecure("URIResolver (deny-all)", null);
        }
        if (listener != null) {
            f.setErrorListener(listener);
        }
        return f;
    }

    private static void feature(TransformerFactory f, String name, boolean value) {
        try {
            f.setFeature(name, value);
            if (f.getFeature(name) != value) {
                throw insecure(name, null);
            }
        } catch (javax.xml.transform.TransformerConfigurationException | RuntimeException e) {
            throw e instanceof ProviderException pe ? pe : insecure(name, e);
        }
    }

    private static void attribute(TransformerFactory f, String name, String value) {
        try {
            f.setAttribute(name, value);
            Object got = f.getAttribute(name);
            if (got == null || !value.equals(String.valueOf(got))) {
                throw insecure(name, null);
            }
        } catch (RuntimeException e) {
            throw e instanceof ProviderException pe ? pe : insecure(name, e);
        }
    }

    public static XPathFactory xpathFactory(JdkFactories factories, ProviderPolicy p) {
        XPathFactory f;
        try {
            f = factories.xpathFactory();
        } catch (RuntimeException | Error e) {
            throw insecure("XPathFactory (no factory instance)", e);
        }
        feature(f, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        feature(f, ENABLE_EXTENSION_FUNCTIONS, false);
        property(f, XPATH_GROUP_LIMIT, Integer.toString(p.xpathGroupLimit()));
        property(f, XPATH_OPERATOR_LIMIT, Integer.toString(p.xpathOperatorLimit()));
        return f;
    }

    private static void feature(XPathFactory f, String name, boolean value) {
        try {
            f.setFeature(name, value);
            if (f.getFeature(name) != value) {
                throw insecure(name, null);
            }
        } catch (javax.xml.xpath.XPathFactoryConfigurationException | RuntimeException e) {
            throw e instanceof ProviderException pe ? pe : insecure(name, e);
        }
    }

    private static void property(XPathFactory f, String name, String value) {
        try {
            f.setProperty(name, value);
            if (!value.equals(f.getProperty(name))) {
                throw insecure(name, null);
            }
        } catch (RuntimeException e) {
            throw e instanceof ProviderException pe ? pe : insecure(name, e);
        }
    }
}
