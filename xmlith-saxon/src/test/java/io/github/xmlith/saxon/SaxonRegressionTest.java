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
package io.github.xmlith.saxon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.CompiledXPath;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.TransformResult;
import io.github.xmlith.jaxp.XPathOptions;

/**
 * Regression tests on the Saxon route: caller DOMs and parameters with invalid characters are rejected and retained
 * messages are bounded.
 */
class SaxonRegressionTest {
    static final SaxonProvider SAXON = SaxonProvider.create(ProviderPolicy.secureDefaults());

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void callerDomWithNulIsRejected() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        Document d = f.newDocumentBuilder().newDocument();
        Element r = d.createElementNS("urn:x", "r");
        r.appendChild(d.createTextNode("a\u0000b"));
        d.appendChild(r);
        ProviderDocument loaded;
        try {
            loaded = SAXON.load(d);
        } catch (ProviderException e) {
            assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code());
            return;
        }
        String v = SAXON.compileXPath("string(/*)", XPathOptions.none()).evaluateString(loaded, Params.none());
        fail("caller DOM with U+0000 accepted; XPath returned " + v.chars().mapToObj(Integer::toHexString).toList());
    }

    @Test
    void unpairedSurrogateParameterIsRejected() {
        ProviderDocument doc = SAXON.load(XmlSource.bytes(b("<r/>")));
        CompiledXPath x = SAXON.compileXPath("$v", XPathOptions.builder().variable("v", ParamType.STRING).build());
        String out;
        try {
            out = x.evaluateString(doc, Params.none().with("v", "\uD800"));
        } catch (IllegalArgumentException e) {
            return;
        } catch (ProviderException e) {
            assertEquals(ProviderErrorCode.PARAMETER_INVALID, e.code());
            return;
        }
        fail("unpaired surrogate parameter accepted; XPath returned " + out.chars().mapToObj(Integer::toHexString).toList());
    }

    @Test
    void retainedMessageCharactersAreBounded() {
        SaxonProvider p = SaxonProvider.create(ProviderPolicy.builder().maxOutputBytes(8).build());
        CompiledStylesheet s = p.compileStylesheet(XmlSource.bytes(b("<xsl:stylesheet version='3.0' "
                + "xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/><xsl:template match='/'>ok<xsl:message>"
                + "M".repeat(100_000) + "</xsl:message></xsl:template></xsl:stylesheet>")));
        TransformResult r = s.transform(p.load(XmlSource.bytes(b("<r/>"))), Params.none(),
                OutputTarget.stream(new ByteArrayOutputStream()));
        long retained = r.messages().stream().mapToLong(String::length).sum();
        assertTrue(retained < 100_000, "retained " + retained + " message characters with no independent limit");
    }
}
