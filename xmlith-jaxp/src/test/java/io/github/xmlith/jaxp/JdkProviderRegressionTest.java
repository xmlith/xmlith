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
package io.github.xmlith.jaxp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static io.github.xmlith.jaxp.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import io.github.xmlith.XmlSource;

/**
 * Regression tests on the JDK route: caller DOMs and parameters with invalid characters are rejected, retained messages
 * are bounded, and world-writable module roots and documents from another provider instance are refused.
 */
class JdkProviderRegressionTest {
    static final JdkProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());

    static Document dom() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        return f.newDocumentBuilder().newDocument();
    }

    /** A caller DOM text node holding U+0000 must be rejected, not exposed through XPath. */
    @Test
    void callerDomWithNulIsRejected() throws Exception {
        Document d = dom();
        Element r = d.createElementNS("urn:x", "r");
        r.appendChild(d.createTextNode("a\u0000b"));
        d.appendChild(r);
        ProviderDocument loaded;
        try {
            loaded = JDK.load(d);
        } catch (ProviderException e) {
            assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code());
            return;
        }
        String v = JDK.compileXPath("string(/*)", XPathOptions.none()).evaluateString(loaded, Params.none());
        fail("caller DOM with U+0000 accepted; XPath returned " + v.chars().mapToObj(Integer::toHexString).toList());
    }

    /** A lone surrogate in a caller DOM attribute must be rejected. */
    @Test
    void callerDomWithLoneSurrogateIsRejected() throws Exception {
        Document d = dom();
        Element r = d.createElementNS(null, "r");
        r.setAttributeNS(null, "a", "x\uDC00");
        d.appendChild(r);
        ProviderException e = assertThrows(ProviderException.class, () -> JDK.load(d));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, e.code());
    }

    /** A parameter holding an unpaired high surrogate must never reach the provider. */
    @Test
    void unpairedSurrogateParameterIsRejected() {
        ProviderDocument doc = JDK.load(XmlSource.bytes(b("<r/>")));
        CompiledXPath x = JDK.compileXPath("$v", XPathOptions.builder().variable("v", ParamType.STRING).build());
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

    /** MaxOutputBytes(8) bounds the principal output, but a 100,000-character xsl:message was retained whole
     * (the message text comes from a parameter: XSLTC cannot compile a 100,000-character literal). */
    @Test
    void retainedMessageCharactersAreBounded() {
        JdkProvider p = JdkProvider.create(ProviderPolicy.builder().maxOutputBytes(8).build());
        CompiledStylesheet s = p.compileStylesheet(XmlSource.bytes(b("<xsl:stylesheet version='1.0' "
                + "xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output method='text'/><xsl:param name='m'/><xsl:template match='/'>ok<xsl:message>"
                + "<xsl:value-of select='$m'/></xsl:message></xsl:template></xsl:stylesheet>")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformResult r = s.transform(p.load(XmlSource.bytes(b("<r/>"))), Params.none().with("m", "M".repeat(100_000)),
                OutputTarget.stream(out));
        long retained = r.messages().stream().mapToLong(String::length).sum();
        assertTrue(retained < 100_000, "retained " + retained + " message characters with no independent limit");
    }

    /** A group/world-writable approved module root is an attacker-writable directory and must be refused. */
    @Test
    void worldWritableModuleRootIsRefused(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectory(dir.resolve("xsl"));
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxrwxrwx"));
        try {
            ProviderPolicy.builder().stylesheetModules(root).build();
        } catch (IllegalArgumentException e) {
            return;
        }
        fail("world-writable stylesheet module root accepted");
    }

    /**
     * Focused hardening: a document materialized under a permissive policy was accepted by a provider instance whose
     * policy would have refused it (maxNodes 10); a document is bound to the instance (and policy) that loaded it.
     */
    @Test
    void documentFromAnotherProviderInstanceIsRefused() {
        ProviderDocument big = JDK.load(XmlSource.bytes(b("<r>" + "<i/>".repeat(100) + "</r>")));
        JdkProvider strict = JdkProvider.create(ProviderPolicy.builder().maxNodes(10).build());
        assertThrows(ProviderException.class, () -> strict.load(XmlSource.bytes(b("<r>" + "<i/>".repeat(100) + "</r>"))));
        try {
            double n = strict.compileXPath("count(//i)", XPathOptions.none()).evaluateNumber(big, Params.none());
            fail("document of another provider instance evaluated under a stricter policy: " + n);
        } catch (ProviderException e) {
            assertEquals(ProviderErrorCode.DOCUMENT_MISMATCH, e.code());
        }
    }
}
