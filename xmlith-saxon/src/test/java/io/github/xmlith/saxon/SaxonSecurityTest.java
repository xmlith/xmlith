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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.saxon.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.xml.transform.stream.StreamSource;
import net.sf.saxon.lib.Feature;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmNode;
import net.sf.saxon.s9api.Xslt30Transformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.CompiledStylesheet;
import io.github.xmlith.jaxp.OutputTarget;
import io.github.xmlith.jaxp.ParamType;
import io.github.xmlith.jaxp.Params;
import io.github.xmlith.jaxp.ProviderDocument;
import io.github.xmlith.jaxp.ProviderErrorCode;
import io.github.xmlith.jaxp.ProviderException;
import io.github.xmlith.jaxp.ProviderPolicy;
import io.github.xmlith.jaxp.XPathOptions;
import io.github.xmlith.saxon.internal.SaxonSecurity;

/** Negative tests for every restriction of the Saxon route, including doc(), unparsed-text(),
 *  collection(), result documents and Saxon's own parser, with the provider configuration tested on its own. */
class SaxonSecurityTest {
    static final SaxonProvider SAXON = SaxonProvider.create(ProviderPolicy.secureDefaults());
    static final String XSL = "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='3.0'";
    static final String CANARY_PROPERTY = "xmlith.saxon.test.canary";

    @TempDir
    Path dir;
    Canaries c;

    @BeforeEach
    void setUp() throws Exception {
        c = new Canaries(dir);
    }

    @AfterEach
    void tearDown() {
        c.close();
    }

    static ProviderDocument input() {
        return SAXON.load(XmlSource.bytes(b("<r><v>1</v></r>")));
    }

    ProviderException xpathFails(String expr) {
        return assertThrows(ProviderException.class,
                () -> SAXON.compileXPath(expr, XPathOptions.none()).evaluateString(input(), Params.none()), expr);
    }

    ProviderException xsltFails(String body, ByteArrayOutputStream out) {
        return assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(XmlSource.bytes(b(XSL + ">" + body
                + "</xsl:stylesheet>"))).transform(input(), Params.none(), OutputTarget.stream(out)), body);
    }

    @Test
    void dtdAndEntitiesInStylesheetAreRejectedByTheNativeParser() {
        for (String dt : new String[] {"<!DOCTYPE x SYSTEM '" + c.httpBase + "s.dtd'>",
                "<!DOCTYPE x [<!ENTITY e SYSTEM '" + c.fileUri + "'>]>", "<!DOCTYPE x [<!ENTITY e 'v'>]>"}) {
            ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(XmlSource.bytes(b(dt + XSL
                    + "><xsl:template match='/'>&e;</xsl:template></xsl:stylesheet>"))));
            assertEquals(ProviderErrorCode.STYLESHEET_REJECTED, e.code());
            assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, e.nativeCode());
            c.assertUntouched(e.getMessage());
        }
    }

    @Test
    void importAndIncludeAreDenied() {
        for (String href : new String[] {"other.xsl", c.fileUri, c.httpBase + "x.xsl", "/etc/hosts"}) {
            for (String el : new String[] {"import", "include"}) {
                ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(XmlSource.bytes(b(XSL
                        + "><xsl:" + el + " href='" + href + "'/><xsl:template match='/'>x</xsl:template></xsl:stylesheet>"))));
                assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), el + " " + href);
                c.assertUntouched(e.getMessage());
            }
        }
    }

    @Test
    void documentAccessFunctionsAreDeniedInXPath() {
        String f = "'" + c.fileUri + "'";
        String h = "'" + c.httpBase + "d.xml'";
        for (String expr : new String[] {"string(doc(" + f + "))", "string(doc(" + h + "))", "string(doc('relative.xml'))",
                "string(doc-available(" + f + "))", "unparsed-text(" + f + ")", "unparsed-text(" + h + ")",
                "string-join(unparsed-text-lines(" + f + "))", "string(unparsed-text-available(" + f + "))",
                "string(json-doc(" + f + "))", "string(count(collection(" + f + ")))", "string(count(uri-collection(" + f + ")))",
                "string(transform(map{'stylesheet-location': " + h + "})?output)"}) {
            ProviderException e = xpathFails(expr);
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), expr + " -> " + e.getMessage());
            c.assertUntouched(e.getMessage());
        }
        // with no default collection nothing is resolved either
        assertEquals(ProviderErrorCode.XPATH_DYNAMIC, xpathFails("string(count(collection()))").code());
    }

    @Test
    void documentAccessIsDeniedInXslt() {
        String f = "'" + c.fileUri + "'";
        for (String body : new String[] {
                "<xsl:template match='/'><xsl:copy-of select=\"document(" + f + ")\"/></xsl:template>",
                "<xsl:template match='/'><xsl:copy-of select='doc(\"" + c.httpBase + "d.xml\")'/></xsl:template>",
                "<xsl:template match='/'><xsl:value-of select=\"unparsed-text(" + f + ")\"/></xsl:template>",
                "<xsl:template match='/'><xsl:value-of select=\"count(collection(" + f + "))\"/></xsl:template>",
                "<xsl:template match='/'><xsl:source-document href='" + c.fileUri + "'><xsl:value-of select='.'/>"
                        + "</xsl:source-document></xsl:template>",
                "<xsl:template match='/'><xsl:evaluate xpath=\"'doc(" + f.replace("'", "''") + ")'\"/></xsl:template>",
                "<xsl:template match='/'>x<xsl:if test=\"doc-available(" + f + ")\">y</xsl:if></xsl:template>"}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ProviderException e = xsltFails(body, out);
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), body + " -> " + e.getMessage());
            assertEquals(0, out.size(), "a swallowed denial (doc-available) still fails the run and publishes nothing");
            c.assertUntouched(e.getMessage(), out.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void providerSideParsingRefusesDtds() {
        String[] docs = {"<!DOCTYPE r [<!ENTITY e SYSTEM \"" + c.fileUri + "\">]><r>&e;</r>",
            "<!DOCTYPE r SYSTEM \"" + c.httpBase + "x.dtd\"><r>&x;</r>",
            "<!DOCTYPE r [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;\">]><r>&b;</r>"};
        XPathOptions o = XPathOptions.builder().variable("x", ParamType.STRING).build();
        for (String fn : new String[] {"parse-xml", "parse-xml-fragment"}) {
            for (String d : docs) {
                ProviderException e = assertThrows(ProviderException.class,
                        () -> SAXON.compileXPath("string(" + fn + "($x))", o).evaluateString(input(), Params.none().with("x", d)));
                c.assertUntouched(e.getMessage());
            }
            assertEquals("plain", SAXON.compileXPath("string(" + fn + "($x))", o).evaluateString(input(),
                    Params.none().with("x", "<r>plain</r>")), "provider-side parsing works without a DOCTYPE");
        }
        String sheet = XSL + "><xsl:template match='/'><out>&q;</out></xsl:template></xsl:stylesheet>";
        ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileXPath(
                "string(transform(map{'stylesheet-text': $x, 'source-node': ., 'delivery-format': 'raw'})?output)", o)
                .evaluateString(input(), Params.none().with("x", "<!DOCTYPE x [<!ENTITY q \"" + Canaries.SECRET + "\">]>" + sheet)));
        c.assertUntouched(e.getMessage());
    }

    @Test
    void environmentAndSystemPropertiesAreNotExposed() {
        assertEquals("", SAXON.compileXPath("string(environment-variable('PATH'))", XPathOptions.none())
                .evaluateString(input(), Params.none()));
        assertEquals(0.0, SAXON.compileXPath("count(available-environment-variables())", XPathOptions.none())
                .evaluateNumber(input(), Params.none()));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/><xsl:template match='/'>"
                + "[<xsl:value-of select=\"system-property('user.home')\"/>]</xsl:template></xsl:stylesheet>")))
                .transform(input(), Params.none(), OutputTarget.stream(out));
        assertEquals("[]", out.toString(StandardCharsets.UTF_8));
    }

    @Test
    void javaAndExtensionCallsAreDenied() {
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class, () -> SAXON.compileXPath(
                "Q{java:java.lang.System}setProperty('" + CANARY_PROPERTY + "', 'ran')", XPathOptions.none())).code());
        for (String ns : new String[] {"java:java.lang.System", "http://saxon.sf.net/java-type",
                "http://xml.apache.org/xalan/java/java.lang.System"}) {
            assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(
                    XmlSource.bytes(b(XSL + " xmlns:j='" + ns + "'><xsl:template match='/'><xsl:value-of select=\"j:setProperty('"
                            + CANARY_PROPERTY + "', 'ran')\"/></xsl:template></xsl:stylesheet>")))).code(), ns);
        }
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(
                XmlSource.bytes(b(XSL + "><xsl:template match='/'><xsl:value-of select=\"Q{java:java.lang.System}setProperty('"
                        + CANARY_PROPERTY + "', 'ran')\"/></xsl:template></xsl:stylesheet>")))).code());
        assertNull(System.getProperty(CANARY_PROPERTY));
    }

    @Test
    void secondaryResultDocumentsAreDenied() {
        Path target = dir.resolve("secondary.xml");
        assertEquals(ProviderErrorCode.SECONDARY_OUTPUT_DENIED, assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(
                XmlSource.bytes(b(XSL + "><xsl:template match='/'><xsl:result-document href='" + target.toUri() + "'><x/>"
                        + "</xsl:result-document></xsl:template></xsl:stylesheet>")))).code());
        assertFalse(Files.exists(target));
    }


    @Test
    void securedProcessorEnforcesWithoutScreening() throws Exception {
        Processor p = SaxonSecurity.secure(SaxonSecurity.Knobs.DEFAULT);
        Path target = dir.resolve("rd.xml");
        String[] sheets = {
            XSL + "><xsl:template match='/'><xsl:result-document href='" + target.toUri() + "'><x/></xsl:result-document>"
                    + "</xsl:template></xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:result-document href='rel.xml'><x/></xsl:result-document></xsl:template>"
                    + "</xsl:stylesheet>",
            XSL + " xmlns:j='java:java.lang.System'><xsl:template match='/'><xsl:value-of select=\"j:setProperty('"
                    + CANARY_PROPERTY + "', 'ran')\"/></xsl:template></xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:copy-of select=\"doc('" + c.fileUri + "')\"/></xsl:template></xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:copy-of select=\"doc('" + c.httpBase + "x.xml')\"/></xsl:template></xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:value-of select=\"unparsed-text('" + c.fileUri + "')\"/></xsl:template>"
                    + "</xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:value-of select=\"count(collection('" + c.fileUri + "'))\"/></xsl:template>"
                    + "</xsl:stylesheet>",
            XSL + "><xsl:import href='" + c.httpBase + "x.xsl'/></xsl:stylesheet>",
        };
        XdmNode src = p.newDocumentBuilder().build(new StreamSource(new StringReader("<r/>")));
        for (String s : sheets) {
            StringWriter w = new StringWriter();
            Throwable t = assertThrows(Throwable.class, () -> {
                Xslt30Transformer tr = p.newXsltCompiler().compile(new StreamSource(new StringReader(s), "xmlith:/sheet"))
                        .load30();
                tr.transform(src.asSource(), p.newSerializer(w));
            }, s);
            c.assertUntouched(w.toString(), String.valueOf(t.getMessage()));
        }
        XPathCompiler xc = p.newXPathCompiler();
        for (String expr : new String[] {"Q{java:java.lang.System}setProperty('" + CANARY_PROPERTY + "', 'ran')",
                "unparsed-text('" + c.fileUri + "')", "doc('" + c.httpBase + "y.xml')"}) {
            assertThrows(Exception.class, () -> {
                XPathSelector sel = xc.compile(expr).load();
                sel.setContextItem(src);
                sel.evaluate();
            }, expr);
        }
        assertNull(System.getProperty(CANARY_PROPERTY));
        assertFalse(Files.exists(target));
        try (var l = Files.list(dir)) {
            assertEquals(List.of(c.file), l.toList(), "no file created by any route");
        }
        c.assertUntouched();
    }


    static SaxonSecurity.Knobs refusing(Feature<?> refused, boolean ignoreInstead) {
        return new SaxonSecurity.Knobs() {
            @Override
            public <T> void set(Processor p, Feature<T> f, T value) {
                if (f == refused) {
                    if (ignoreInstead) {
                        return;
                    }
                    throw new IllegalArgumentException("Unknown configuration property " + f.name);
                }
                p.setConfigurationProperty(f, value);
            }

            @Override
            public <T> T get(Processor p, Feature<T> f) {
                return p.getConfigurationProperty(f);
            }
        };
    }

    @Test
    void processorRefusingOrIgnoringASettingIsRejected() {
        Map<String, SaxonSecurity.Knobs> fakes = new LinkedHashMap<>();
        fakes.put("refuses ALLOW_EXTERNAL_FUNCTIONS", refusing(Feature.ALLOW_EXTERNAL_FUNCTIONS, false));
        fakes.put("ignores ALLOW_EXTERNAL_FUNCTIONS", refusing(Feature.ALLOW_EXTERNAL_FUNCTIONS, true));
        fakes.put("refuses ALLOWED_PROTOCOLS", refusing(Feature.ALLOWED_PROTOCOLS, false));
        fakes.put("ignores ALLOWED_PROTOCOLS", refusing(Feature.ALLOWED_PROTOCOLS, true));
        fakes.put("ignores SOURCE_PARSER_CLASS", refusing(Feature.SOURCE_PARSER_CLASS, true));
        fakes.put("ignores STYLE_PARSER_CLASS", refusing(Feature.STYLE_PARSER_CLASS, true));
        fakes.put("ignores UNPARSED_TEXT_URI_RESOLVER", refusing(Feature.UNPARSED_TEXT_URI_RESOLVER, true));
        fakes.put("ignores ENVIRONMENT_VARIABLE_RESOLVER", refusing(Feature.ENVIRONMENT_VARIABLE_RESOLVER, true));
        fakes.put("refuses XINCLUDE", refusing(Feature.XINCLUDE, false));
        fakes.forEach((label, k) -> {
            ProviderException e = assertThrows(ProviderException.class,
                    () -> SaxonProvider.create(ProviderPolicy.secureDefaults(), k), label);
            assertEquals(ProviderErrorCode.PROVIDER_INSECURE, e.code(), label);
        });
        SaxonProvider.create(ProviderPolicy.secureDefaults(), refusing(null, false)); // control
    }


    @Test
    void expressionBounds() {
        SaxonProvider small = SaxonProvider.create(ProviderPolicy.builder().maxExpressionChars(20).maxExpressionNesting(4).build());
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> small.compileXPath("1+1+1+1+1+1+1+1+1+1+1", XPathOptions.none())).code());
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> small.compileXPath("(((((1)))))", XPathOptions.none())).code());
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> small.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:template match='/'><xsl:value-of select='((((((1))))))'/>"
                        + "</xsl:template></xsl:stylesheet>")))).code());
        // with the bridge's bounds lifted, a pathological expression must still end as a ProviderException, never an Error
        SaxonProvider wide = SaxonProvider.create(ProviderPolicy.builder().maxExpressionChars(2_000_000)
                .maxExpressionNesting(1_000_000).build());
        String deep = "(".repeat(300_000) + "1" + ")".repeat(300_000);
        try {
            assertEquals(1.0, wide.compileXPath(deep, XPathOptions.none()).evaluateNumber(wide.load(XmlSource.bytes(b("<r/>"))),
                    Params.none()));
        } catch (ProviderException e) {
            assertTrue(Set.of(ProviderErrorCode.EXPRESSION_LIMIT, ProviderErrorCode.XPATH_INVALID, ProviderErrorCode.EXECUTION_LIMIT)
                    .contains(e.code()), e.code().name());
        }
    }

    @Test
    void stylesheetSizeIsBounded() {
        SaxonProvider p = SaxonProvider.create(ProviderPolicy.builder().maxStylesheetBytes(64).build());
        assertEquals(ProviderErrorCode.STYLESHEET_LIMIT, assertThrows(ProviderException.class, () -> p.compileStylesheet(
                XmlSource.bytes(b(XSL + "><xsl:template match='/'>0123456789</xsl:template></xsl:stylesheet>")))).code());
    }

    @Test
    void denialsAreAttributedPerRunUnderConcurrency() throws Exception {
        CompiledStylesheet denied = SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:template match='/'>"
                + "<xsl:copy-of select=\"doc('" + c.fileUri + "')\"/></xsl:template></xsl:stylesheet>")));
        CompiledStylesheet swallowed = SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/>"
                + "<xsl:template match='/'>ok<xsl:if test=\"unparsed-text-available('" + c.fileUri + "')\">!</xsl:if>"
                + "</xsl:template></xsl:stylesheet>")));
        CompiledStylesheet fine = SAXON.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/>"
                + "<xsl:template match='/'>ok</xsl:template></xsl:stylesheet>")));
        ProviderDocument shared = input();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                final CompiledStylesheet s = i % 3 == 0 ? denied : i % 3 == 1 ? swallowed : fine;
                fs.add(pool.submit(() -> {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    try {
                        s.transform(shared, Params.none(), OutputTarget.stream(out));
                        return "OK:" + out.toString(StandardCharsets.UTF_8);
                    } catch (ProviderException e) {
                        return e.code().name() + (out.size() == 0 ? "" : ":LEAK");
                    }
                }));
            }
            for (int i = 0; i < fs.size(); i++) {
                assertEquals(i % 3 == 2 ? "OK:ok" : "RESOLUTION_DENIED", fs.get(i).get(), "run " + i);
            }
        } finally {
            pool.shutdownNow();
        }
        c.assertUntouched();
    }

    /** Regression: without an opaque base URI Saxon resolved relative references against the working directory and the
     *  absolute path appeared in diagnostics (House rule). */
    @Test
    void diagnosticsNeverCarryLocalPaths() {
        String cwd = System.getProperty("user.dir");
        for (String expr : new String[] {"unparsed-text('relative.txt')", "string(doc('relative.xml'))", "string(doc('" + dir.toUri()
                + "x.xml'))", "error(xs:QName('err:X'), '" + dir + "')"}) {
            ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileXPath(expr,
                    XPathOptions.builder().namespaces(io.github.xmlith.project.Namespaces.of("xs", "http://www.w3.org/2001/XMLSchema",
                            "err", "http://www.w3.org/2005/xqt-errors")).build()).evaluateString(input(), Params.none()), expr);
            assertFalse(e.getMessage().contains(cwd), e.getMessage());
            assertFalse(e.getMessage().contains(dir.toString()), e.getMessage());
        }
        ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileStylesheet(XmlSource.bytes(b(XSL
                + "><xsl:include href='sub/inc.xsl'/></xsl:stylesheet>"))));
        assertFalse(e.getMessage().contains(cwd), e.getMessage());
    }

    @Test
    void xpathParametersCannotSmuggleResources() {
        XPathOptions o = XPathOptions.builder().variable("u", ParamType.STRING).build();
        ProviderException e = assertThrows(ProviderException.class, () -> SAXON.compileXPath("string(doc($u))", o)
                .evaluateString(input(), Params.none().with("u", c.fileUri)));
        assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code());
        c.assertUntouched(e.getMessage());
        // and the selector-level resolver is the deny-all one, also when a parameter value is a URI
        assertEquals("x", SAXON.compileXPath("$u", o).evaluateString(input(), Params.none().with("u", "x")));
    }

    /**
     * Focused review: the XSLT 3.0 / XPath 3.1 resource doors not covered above - fn:transform (location, text and
     * node stylesheets), json-doc, xsl:source-document, xsl:evaluate, xsl:use-package - never reach the canaries and fail.
     */
    @Test
    void xslt3AndXpath31ResourceDoorsAreDenied() {
        String f = c.fileUri;
        String h = c.httpBase + "x.xml";
        for (String expr : new String[] {"json-doc('" + f + "')", "json-doc('" + h + "')",
                "transform(map{'stylesheet-location':'" + h + "'})?output",
                "transform(map{'stylesheet-text':\"<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='3.0'>"
                        + "<xsl:template name='xsl:initial-template'><xsl:sequence select='unparsed-text(&quot;" + f
                        + "&quot;)'/></xsl:template></xsl:stylesheet>\", 'initial-template':QName('http://www.w3.org/1999/XSL/Transform',"
                        + "'initial-template')})?output"}) {
            ProviderException e = xpathFails(expr);
            assertFalse(e.getMessage().contains(Canaries.SECRET), expr);
        }
        for (String body : new String[] {
                "<xsl:template match='/'><xsl:source-document href='" + f + "'><xsl:copy-of select='.'/></xsl:source-document></xsl:template>",
                "<xsl:template match='/'><xsl:evaluate xpath=\"'unparsed-text(&quot;" + f + "&quot;)'\"/></xsl:template>",
                "<xsl:template match='/'><xsl:sequence select=\"transform(map{'stylesheet-location':'" + h + "'})?output\"/></xsl:template>",
                "<xsl:use-package name='urn:p'/><xsl:template match='/'>x</xsl:template>"}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ProviderException e = xsltFails(body, out);
            assertFalse(out.toString(java.nio.charset.StandardCharsets.UTF_8).contains(Canaries.SECRET), body);
            assertFalse(e.getMessage().contains(Canaries.SECRET), body);
        }
        assertEquals(0, c.hits.get(), "no HTTP request");
    }
}
