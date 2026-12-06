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
import java.util.List;
import java.util.function.UnaryOperator;
import net.sf.saxon.s9api.DocumentBuilder;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XmlProcessingError;
import org.w3c.dom.Node;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.spi.NativeTrees;
import io.github.xmlith.jaxp.spi.Redaction;
import io.github.xmlith.jaxp.spi.TreeSink;

/** Shared state of one SaxonProvider: its secured processor and policy. */
public final class SaxonContext {
    static final String NAME = SaxonSecurity.NAME;
    /** Opaque base URIs: relative references resolve to these (and are then denied); diagnostics never see a path. */
    static final URI INPUT_BASE = URI.create("xmlith:/input");
    static final URI STYLESHEET_BASE = URI.create("xmlith:/stylesheet");
    static final URI XPATH_BASE = URI.create("xmlith:/xpath");

    final Processor processor;
    final ProviderPolicy policy;

    public SaxonContext(ProviderPolicy policy, SaxonSecurity.Knobs knobs) {
        this.policy = policy;
        this.processor = SaxonSecurity.secure(knobs);
    }

    public Processor processor() {
        return processor;
    }

    public ProviderPolicy policyValue() {
        return policy;
    }

    SaxonDocument build(NativeTrees.Origin origin, URI base, java.util.function.Function<TreeSink, Long> walk,
            UnaryOperator<TreeSink> screen) {
        try {
            DocumentBuilder db = processor.newDocumentBuilder();
            db.setBaseURI(base);
            db.setLineNumbering(false);
            XdmSink sink = new XdmSink(db.newBuildingStreamWriter());
            long n = walk.apply(screen.apply(sink));
            return new SaxonDocument(sink.document(), n, this);
        } catch (SaxonApiException | XdmSink.BuildFailure e) {
            throw new ProviderException(origin == NativeTrees.Origin.INPUT ? ProviderErrorCode.INPUT_REJECTED
                    : ProviderErrorCode.STYLESHEET_REJECTED, NAME, "the provider tree builder rejected the "
                    + origin.name().toLowerCase() + ": " + Redaction.redact(e.getMessage()), null, e);
        }
    }

    public SaxonDocument load(XmlSource source) {
        return build(NativeTrees.Origin.INPUT, INPUT_BASE, s -> NativeTrees.read(source, policy, NativeTrees.Origin.INPUT, s, NAME),
                s -> s);
    }

    public SaxonDocument load(Node dom) {
        return build(NativeTrees.Origin.INPUT, INPUT_BASE, s -> NativeTrees.replay(dom, policy, NativeTrees.Origin.INPUT, s, NAME),
                s -> s);
    }

    /** The document if this provider instance built it (bound to its instance, policy). */
    SaxonDocument own(ProviderDocument d) {
        if (d instanceof SaxonDocument s) {
            if (s.owner != this) {
                throw new ProviderException(ProviderErrorCode.DOCUMENT_MISMATCH, NAME, "document was loaded by another "
                        + NAME + " provider instance (a document is bound to the instance and policy that loaded it)");
            }
            return s;
        }
        if (d == null) {
            throw new NullPointerException("document");
        }
        throw new ProviderException(ProviderErrorCode.DOCUMENT_MISMATCH, NAME, "document was loaded by provider "
                + d.provider() + ", not " + NAME);
    }

    /** Local part of a Saxon error code, or empty. */
    static String code(QName q) {
        return q == null ? "" : q.getLocalName();
    }

    static String code(SaxonApiException e, List<XmlProcessingError> errors) {
        String c = code(e.getErrorCode());
        if (c.isEmpty() && errors != null) {
            for (XmlProcessingError x : errors) {
                if (!x.isWarning() && x.getErrorCode() != null) {
                    return code(x.getErrorCode());
                }
            }
        }
        return c;
    }

    static String detail(Exception e, List<XmlProcessingError> errors) {
        if (errors != null) {
            for (XmlProcessingError x : errors) {
                if (!x.isWarning()) {
                    return Redaction.redact(x.getMessage());
                }
            }
        }
        return Redaction.redact(e.getMessage());
    }

    /**
     * Maps a Saxon error code: recursion guard to EXECUTION_LIMIT; undeclared variable, missing required or mistyped
     * stylesheet parameter to PARAMETER_INVALID; otherwise static or dynamic by phase.
     */
    static ProviderErrorCode classify(String code, boolean compile, boolean xslt) {
        switch (code) {
            case "SXLM0001":
                return ProviderErrorCode.EXECUTION_LIMIT;
            case "XPST0008", "XTDE0050", "XTTE0590":
                return ProviderErrorCode.PARAMETER_INVALID;
            case "XTSE0010":
                // with external functions disabled Saxon refuses xsl:result-document at compile time
                return compile && xslt ? ProviderErrorCode.XSLT_INVALID : ProviderErrorCode.XSLT_DYNAMIC;
            default:
                if (compile) {
                    return xslt ? ProviderErrorCode.XSLT_INVALID : ProviderErrorCode.XPATH_INVALID;
                }
                return xslt ? ProviderErrorCode.XSLT_DYNAMIC : ProviderErrorCode.XPATH_DYNAMIC;
        }
    }
}
