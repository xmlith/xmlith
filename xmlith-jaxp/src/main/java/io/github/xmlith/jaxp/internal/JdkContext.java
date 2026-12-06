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
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.DOMImplementation;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.spi.NativeTrees;
import io.github.xmlith.jaxp.spi.TreeSink;

/** Shared state of one {@code JdkProvider}: policy, factory source, the JDK DOM implementation. */
public final class JdkContext {
    public static final String NAME = "jdk";
    /** Opaque system ids: provider diagnostics and relative-URI resolution never see a local path. */
    static final String STYLESHEET_ID = "xmlith:/stylesheet";
    static final String INPUT_ID = "xmlith:/input";

    private static final DOMImplementation DOM = domImplementation();

    final ProviderPolicy policy;
    final JdkFactories factories;

    public JdkContext(ProviderPolicy policy, JdkFactories factories) {
        this.policy = policy;
        this.factories = factories;
    }

    private static DOMImplementation domImplementation() {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        try {
            // the builder never parses: it only supplies the DOM implementation that creates empty documents
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return f.newDocumentBuilder().getDOMImplementation();
        } catch (ParserConfigurationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public ProviderPolicy policy() {
        return policy;
    }

    static Document newDocument() {
        return DOM.createDocument(null, null, null);
    }

    /** Native secure parse into a new DOM; {@code screen} wraps the sink (stylesheet screening) or returns it. */
    static JdkDocument materialize(XmlSource source, ProviderPolicy policy, NativeTrees.Origin origin,
            java.util.function.UnaryOperator<TreeSink> screen) {
        Document doc = newDocument();
        long n = NativeTrees.read(source, policy, origin, screen.apply(new DomSink(doc)), NAME);
        return new JdkDocument(doc, n);
    }

    static JdkDocument copy(Node dom, ProviderPolicy policy) {
        Document doc = newDocument();
        long n = NativeTrees.replay(dom, policy, NativeTrees.Origin.INPUT, new DomSink(doc), NAME);
        return new JdkDocument(doc, n);
    }

    public JdkDocument load(XmlSource source) {
        JdkDocument d = materialize(source, policy, NativeTrees.Origin.INPUT, s -> s);
        return new JdkDocument(d.dom, d.nodes, this);
    }

    public JdkDocument load(Node dom) {
        JdkDocument d = copy(dom, policy);
        return new JdkDocument(d.dom, d.nodes, this);
    }

    /** DOM materialization for callers: a new, caller-owned document built from native parser events. */
    public Document toDom(XmlSource source) {
        return load(source).dom;
    }

    /** JAXP compiler limit messages carry stable ids JAXP0801001..3 (group, operator, total operator limits). */
    static boolean jaxpLimit(Throwable t) {
        for (Throwable x = t; x != null; x = x.getCause() == x ? null : x.getCause()) {
            String m = x.getMessage();
            if (m != null && m.contains("JAXP08010")) {
                return true;
            }
        }
        return false;
    }

    static boolean has(Throwable t, Class<? extends Throwable> type) {
        for (Throwable x = t; x != null; x = x.getCause() == x ? null : x.getCause()) {
            if (type.isInstance(x)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The document if this provider instance loaded it. A document is bound to the instance, and so to the policy,
     * that materialized it: another instance (even of the same provider, possibly with a stricter policy) refuses it
     * with DOCUMENT_MISMATCH (Hardening).
     */
    JdkDocument own(ProviderDocument d) {
        if (d instanceof JdkDocument j) {
            if (j.owner != this) {
                throw new ProviderException(ProviderErrorCode.DOCUMENT_MISMATCH, NAME, "document was loaded by another "
                        + NAME + " provider instance (a document is bound to the instance and policy that loaded it)");
            }
            return j;
        }
        if (d == null) {
            throw new NullPointerException("document");
        }
        throw new ProviderException(ProviderErrorCode.DOCUMENT_MISMATCH, NAME, "document was loaded by provider "
                + d.provider() + ", not " + NAME);
    }
}
