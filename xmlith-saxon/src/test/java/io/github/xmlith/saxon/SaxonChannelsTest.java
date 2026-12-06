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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static io.github.xmlith.saxon.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.stream.StreamSource;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.XdmNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.saxon.internal.SaxonSecurity;

/**
 * Less obvious Saxon channels (collation classes, serialization parameter documents, compile-time swallowed denials) and
 * the JDK route's negative tests repeated on the Saxon route (destinations, extension elements, caller DOM, input bytes).
 */
class SaxonChannelsTest {
    static final SaxonProvider SAXON = SaxonProvider.create(ProviderPolicy.secureDefaults());
    static final String XSL = "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='3.0'";
    static final String COLLATION = "http://saxon.sf.net/collation?class=" + CanaryCollator.class.getName();

    @TempDir
    Path dir;
    Canaries c;

    @BeforeEach
    void setUp() throws Exception {
        c = new Canaries(dir);
        CanaryCollator.instantiated = false;
    }

    @AfterEach
    void tearDown() {
        c.close();
    }

    static ProviderDocument input() {
        return SAXON.load(XmlSource.bytes(b("<r><v>b</v><v>a</v></r>")));
    }

    @Test
    void collationUriNamingAClassIsNeverInstantiated() {
        Throwable x = null;
        try {
            SAXON.compileXPath("compare('a', 'b', '" + COLLATION + "')", XPathOptions.none()).evaluateNumber(input(), Params.none());
        } catch (ProviderException e) {
            x = e;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/><xsl:template match='/'>"
                    + "<xsl:for-each select='//v'><xsl:sort select='.' collation='" + COLLATION + "'/><xsl:value-of select='.'/>"
                    + "</xsl:for-each></xsl:template></xsl:stylesheet>"))).transform(input(), Params.none(), OutputTarget.stream(out));
        } catch (ProviderException e) {
            x = e;
        }
        assertFalse(CanaryCollator.instantiated, "a stylesheet-named Java class was instantiated through a collation URI");
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, x == null ? null : ((ProviderException) x).code());
        // the secured processor alone
        Processor p = SaxonSecurity.secure(SaxonSecurity.Knobs.DEFAULT);
        assertThrows(Exception.class, () -> {
            var sel = p.newXPathCompiler().compile("compare('a', 'b', '" + COLLATION + "')").load();
            sel.evaluate();
        });
        assertFalse(CanaryCollator.instantiated);
    }

    /** The serialization parameter document is resolved lazily, at serialization, through the deny-all resolver. */
    @Test
    void serializationParameterDocumentIsDenied() {
        for (String href : new String[] {c.fileUri, c.httpBase + "params.xml", "params.xml"}) {
            CompiledStylesheet s = SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output parameter-document='" + href
                    + "'/><xsl:template match='/'>x</xsl:template></xsl:stylesheet>")));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ProviderException e = assertThrows(ProviderException.class,
                    () -> s.transform(input(), Params.none(), OutputTarget.stream(out)), href);
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), e.getMessage());
            assertEquals(0, out.size());
            c.assertUntouched(e.getMessage());
        }
    }

    @Test
    void compileTimeSwallowedDenialFailsTheCompilation() {
        ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(XmlSource.bytes(b(XSL
                + "><xsl:template match='/' use-when=\"doc-available('" + c.fileUri + "')\">x</xsl:template>"
                + "<xsl:template match='/' use-when=\"not(doc-available('" + c.fileUri + "'))\">y</xsl:template>"
                + "</xsl:stylesheet>"))));
        assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), e.getMessage());
        c.assertUntouched(e.getMessage());
    }

    @Test
    void extensionElementPrefixesAreDenied() {
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(
                XmlSource.bytes(b(XSL + " xmlns:saxon='http://saxon.sf.net/' extension-element-prefixes='saxon'>"
                        + "<xsl:template match='/'>x</xsl:template></xsl:stylesheet>")))).code());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(
                XmlSource.bytes(b(XSL + " xmlns:e='urn:e'><xsl:template match='/'><out xsl:extension-element-prefixes='e'/>"
                        + "</xsl:template></xsl:stylesheet>")))).code());
    }

    @Test
    void unsafeOutputDestinationsAreRejected() throws Exception {
        CompiledStylesheet s = SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:template match='/'>x</xsl:template>"
                + "</xsl:stylesheet>")));
        assertEquals(ProviderErrorCode.OUTPUT_REJECTED, assertThrows(ProviderException.class,
                () -> s.transform(input(), Params.none(), OutputTarget.file(dir, true))).code());
        assertEquals(ProviderErrorCode.OUTPUT_REJECTED, assertThrows(ProviderException.class,
                () -> s.transform(input(), Params.none(), OutputTarget.file(dir.resolve("missing/out.xml"), true))).code());
        Path link = dir.resolve("link.xml");
        Files.createSymbolicLink(link, c.file);
        assertEquals(ProviderErrorCode.OUTPUT_REJECTED, assertThrows(ProviderException.class,
                () -> s.transform(input(), Params.none(), OutputTarget.file(link, true))).code());
        c.assertUntouched();
        assertEquals("<c>" + Canaries.SECRET + "</c>", Files.readString(c.file), "the link target is untouched");
    }

    @Test
    void callerDomWithDtdNodesAndOversizedInputAreRejected() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        var impl = f.newDocumentBuilder().getDOMImplementation();
        Document withType = impl.createDocument(null, "r", impl.createDocumentType("r", null, c.httpBase + "r.dtd"));
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> SAXON.load(withType)).code());
        Document entityRef = f.newDocumentBuilder().newDocument();
        Element r = entityRef.createElementNS(null, "r");
        r.appendChild(entityRef.createEntityReference("ext"));
        entityRef.appendChild(r);
        assertEquals(ProviderErrorCode.INPUT_REJECTED, assertThrows(ProviderException.class, () -> SAXON.load(entityRef)).code());
        Document deep = f.newDocumentBuilder().newDocument();
        deep.setStrictErrorChecking(false);
        org.w3c.dom.Node cur = deep;
        for (int i = 0; i < 300; i++) {
            cur = cur.appendChild(deep.createElementNS(XMLConstants.NULL_NS_URI, "e"));
        }
        assertEquals(ProviderErrorCode.INPUT_LIMIT, assertThrows(ProviderException.class, () -> SAXON.load(deep)).code());
        SaxonProvider small = SaxonProvider.create(ProviderPolicy.builder()
                .inputLimits(XmlLimits.builder().maxInputBytes(16).build()).build());
        ProviderException e = assertThrows(ProviderException.class, () -> small.load(XmlSource.bytes(b("<r>0123456789abcdef</r>"))));
        assertEquals(ProviderErrorCode.INPUT_LIMIT, e.code());
        c.assertUntouched();
    }

    @Test
    void securedProcessorBuildsNoDocumentFromAnUnscreenedSourceUri() throws Exception {
        // a StreamSource with only a system id must not be fetched by the processor's own document builder either
        Processor p = SaxonSecurity.secure(SaxonSecurity.Knobs.DEFAULT);
        assertThrows(Exception.class, () -> p.newDocumentBuilder().build(new StreamSource(c.httpBase + "doc.xml")));
        XdmNode ok = p.newDocumentBuilder().build(new StreamSource(new StringReader("<r/>")));
        StringWriter w = new StringWriter();
        p.newSerializer(w).serializeNode(ok);
        c.assertUntouched(w.toString());
    }
}
