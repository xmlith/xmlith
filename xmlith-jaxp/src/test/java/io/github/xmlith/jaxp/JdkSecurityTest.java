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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.jaxp.Canaries.b;

import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.xml.XMLConstants;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Templates;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jaxp.internal.JdkFactories;
import io.github.xmlith.jaxp.internal.JdkSecurity;

/** Negative tests for every restriction of the JDK route (spec security matrix). */
class JdkSecurityTest {
    static final JdkProvider JDK = JdkProvider.create(ProviderPolicy.secureDefaults());
    static final String XSL = "<xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='1.0'";
    static final String CANARY_PROPERTY = "xmlith.jaxp.test.canary";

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

    ProviderException compileFails(String sheet) {
        return assertThrows(ProviderException.class, () -> JDK.compileStylesheet(XmlSource.bytes(b(sheet))));
    }

    ProviderException runFails(String sheet, ByteArrayOutputStream out) {
        CompiledStylesheet s = JDK.compileStylesheet(XmlSource.bytes(b(sheet)));
        return assertThrows(ProviderException.class,
                () -> s.transform(JDK.load(XmlSource.bytes(b("<r/>"))), Params.none(), OutputTarget.stream(out)));
    }

    @Test
    void dtdAndEntitiesInStylesheetAreRejectedByTheNativeParser() {
        for (String dt : new String[] {"<!DOCTYPE x SYSTEM '" + c.httpBase + "s.dtd'>",
                "<!DOCTYPE x [<!ENTITY e SYSTEM '" + c.fileUri + "'>]>", "<!DOCTYPE x [<!ENTITY e 'v'>]>"}) {
            ProviderException e = compileFails(dt + XSL + "><xsl:template match='/'>&e;</xsl:template></xsl:stylesheet>");
            assertEquals(ProviderErrorCode.STYLESHEET_REJECTED, e.code());
            assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, e.nativeCode());
            c.assertUntouched(e.getMessage());
        }
    }

    @Test
    void importAndIncludeAreDenied() {
        for (String href : new String[] {"other.xsl", c.fileUri, c.httpBase + "x.xsl", "/etc/hosts", "jar:file:/x.jar!/a.xsl"}) {
            for (String el : new String[] {"import", "include"}) {
                ProviderException e = compileFails(XSL + "><xsl:" + el + " href='" + href + "'/><xsl:template match='/'>x"
                        + "</xsl:template></xsl:stylesheet>");
                assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), el + " " + href);
                c.assertUntouched(e.getMessage());
            }
        }
    }

    @Test
    void documentFunctionIsDenied() {
        for (String arg : new String[] {"'" + c.fileUri + "'", "'" + c.httpBase + "d.xml'", "'relative.xml'", "''"}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ProviderException e = runFails(XSL + "><xsl:template match='/'><xsl:copy-of select=\"document(" + arg + ")\"/>"
                    + "</xsl:template></xsl:stylesheet>", out);
            assertEquals(ProviderErrorCode.RESOLUTION_DENIED, e.code(), arg);
            assertEquals(0, out.size());
            c.assertUntouched(e.getMessage(), out.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void javaExtensionNamespacesAreDenied() {
        String call = "<xsl:template match='/'><xsl:value-of select=\"j:setProperty('" + CANARY_PROPERTY + "', 'ran')\"/>"
                + "</xsl:template></xsl:stylesheet>";
        for (String ns : new String[] {"http://xml.apache.org/xalan/java/java.lang.System", "http://xml.apache.org/xslt/java",
                "xalan://java.lang.System", "http://xml.apache.org/xalan/xsltc/java", "java:java.lang.System"}) {
            assertEquals(ProviderErrorCode.EXTENSION_DENIED, compileFails(XSL + " xmlns:j='" + ns + "'>" + call).code(), ns);
        }
        assertNull(System.getProperty(CANARY_PROPERTY));
    }

    @Test
    void extensionElementsAndSecondaryOutputAreDenied() {
        Path target = dir.resolve("secondary.txt");
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, compileFails(XSL + " xmlns:redirect='http://xml.apache.org/xalan/redirect'"
                + " extension-element-prefixes='redirect'><xsl:template match='/'><redirect:write file='" + target + "'>x"
                + "</redirect:write></xsl:template></xsl:stylesheet>").code());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, compileFails(XSL + " xmlns:xsltc='http://xml.apache.org/xalan/xsltc'>"
                + "<xsl:template match='/'><xsltc:output file='" + target + "'>x</xsltc:output></xsl:template></xsl:stylesheet>").code());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, compileFails(XSL + " xmlns:exsl='http://exslt.org/common'"
                + " extension-element-prefixes='exsl'><xsl:template match='/'><exsl:document href='" + target + "'>x"
                + "</exsl:document></xsl:template></xsl:stylesheet>").code());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, compileFails(XSL + " xmlns:e='urn:e'><xsl:template match='/'>"
                + "<out xsl:extension-element-prefixes='e'/></xsl:template></xsl:stylesheet>").code());
        assertEquals(ProviderErrorCode.SECONDARY_OUTPUT_DENIED, compileFails(XSL.replace("1.0", "2.0") + "><xsl:template match='/'>"
                + "<xsl:result-document href='" + target + "'>x</xsl:result-document></xsl:template></xsl:stylesheet>").code());
        assertFalse(Files.exists(target));
    }

    @Test
    void xpathExtensionFunctionsAreDenied() {
        CompiledXPath x = JDK.compileXPath("f:call()", XPathOptions.builder()
                .namespaces(io.github.xmlith.project.Namespaces.of("f", "urn:f")).build());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class,
                () -> x.evaluateString(JDK.load(XmlSource.bytes(b("<r/>"))), Params.none())).code());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class,
                () -> JDK.compileXPath("j:getProperty('user.home')", XPathOptions.builder()
                        .namespaces(io.github.xmlith.project.Namespaces.of("j", "http://xml.apache.org/xalan/java/java.lang.System"))
                        .build())).code());
    }


    static Document dom(String s) {
        return JDK.toDom(XmlSource.bytes(b(s)));
    }

    /** XSLTC refuses system-property() for names outside the XSLT namespace (a run-time error): nothing is exposed. */
    @Test
    void systemPropertiesAreNotExposed() {
        for (String name : new String[] {"user.home", "user.dir", "java.version"}) {
            CompiledStylesheet s = JDK.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/>"
                    + "<xsl:template match='/'>[<xsl:value-of select=\"system-property('" + name + "')\"/>]</xsl:template>"
                    + "</xsl:stylesheet>")));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            String seen;
            try {
                s.transform(JDK.load(XmlSource.bytes(b("<r/>"))), Params.none(), OutputTarget.stream(out));
                seen = out.toString(StandardCharsets.UTF_8);
                assertEquals("[]", seen, name);
            } catch (ProviderException e) {
                assertEquals(ProviderErrorCode.XSLT_DYNAMIC, e.code(), name);
                assertEquals(0, out.size());
                seen = e.getMessage();
            }
            assertFalse(seen.contains(System.getProperty(name)), seen);
        }
        ByteArrayOutputStream vendor = new ByteArrayOutputStream();
        JDK.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/><xsl:template match='/'>"
                + "<xsl:value-of select=\"system-property('xsl:version')\"/></xsl:template></xsl:stylesheet>")))
                .transform(JDK.load(XmlSource.bytes(b("<r/>"))), Params.none(), OutputTarget.stream(vendor));
        assertEquals("1.0", vendor.toString(StandardCharsets.UTF_8), "XSLT-namespace properties still work");
    }

    static final ErrorListener QUIET = new ErrorListener() {
        @Override
        public void warning(TransformerException e) {
        }

        @Override
        public void error(TransformerException e) throws TransformerException {
            throw e;
        }

        @Override
        public void fatalError(TransformerException e) throws TransformerException {
            throw e;
        }
    };

    /** The secured factory alone (no screen, pass-through resolver) still refuses Java calls, redirect and files. */
    @Test
    void securedFactoryEnforcesWithoutScreeningOrResolver() throws Exception {
        TransformerFactory tf = JdkSecurity.transformerFactory(JdkFactories.DEFAULT, ProviderPolicy.secureDefaults(),
                (href, base) -> null, QUIET);
        Path target = dir.resolve("redirected.txt");
        String[] sheets = {
            XSL + " xmlns:j='http://xml.apache.org/xalan/java/java.lang.System'><xsl:template match='/'>"
                    + "<xsl:value-of select=\"j:setProperty('" + CANARY_PROPERTY + "', 'ran')\"/></xsl:template></xsl:stylesheet>",
            XSL + " xmlns:redirect='http://xml.apache.org/xalan/redirect' extension-element-prefixes='redirect'>"
                    + "<xsl:template match='/'><redirect:write file='" + target + "'>x</redirect:write></xsl:template></xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:copy-of select=\"document('" + c.fileUri + "')\"/></xsl:template></xsl:stylesheet>",
            XSL + "><xsl:template match='/'><xsl:copy-of select=\"document('" + c.httpBase + "d.xml')\"/></xsl:template>"
                    + "</xsl:stylesheet>",
        };
        for (String s : sheets) {
            StringWriter w = new StringWriter();
            Throwable t = assertThrows(Throwable.class, () -> {
                Templates tp = tf.newTemplates(new DOMSource(dom(s), "xmlith:/stylesheet"));
                tp.newTransformer().transform(new DOMSource(dom("<r/>")), new StreamResult(w));
            });
            c.assertUntouched(w.toString(), String.valueOf(t.getMessage()));
        }
        // import over the network with a pass-through resolver: ACCESS_EXTERNAL_STYLESHEET="" refuses it
        assertThrows(TransformerException.class, () -> tf.newTemplates(new DOMSource(dom(XSL + "><xsl:import href='"
                + c.httpBase + "x.xsl'/></xsl:stylesheet>"), "xmlith:/stylesheet")));
        assertNull(System.getProperty(CANARY_PROPERTY));
        assertFalse(Files.exists(target));
        c.assertUntouched();
    }

    /**
     * Provider behaviour that differs by JDK release, recorded so docs/interop/xpath-xslt.md stays true: with secure
     * processing and {@code jdk.xml.enableExtensionFunctions=false}, JDK 21 refuses a function returned by an explicitly
     * set {@code XPathFunctionResolver}; JDK 25 invokes it. The bridge therefore never relies on the factory for the
     * XPath API: every bridge XPath object carries the bridge's own deny-all resolver (read back), and callers cannot
     * register functions. The bridge route is denied on every release.
     */
    @Test
    void xpathExtensionFunctionsDependOnTheBridgeResolverNotOnTheFactory() throws Exception {
        boolean invokedWithFactoryOnly = invokesRegisteredFunction();
        int feature = Runtime.version().feature();
        if (feature == 21) {
            assertFalse(invokedWithFactoryOnly, "JDK 21: secure processing refuses explicitly registered XPath functions");
        } else if (feature >= 25) {
            assertTrue(invokedWithFactoryOnly, "JDK 25: explicitly registered XPath functions run despite secure processing; "
                    + "if this changes, update docs/compat/jaxp-providers.md");
        }
        CompiledXPath x = JDK.compileXPath("f:x()", XPathOptions.builder()
                .namespaces(io.github.xmlith.project.Namespaces.of("f", "urn:f")).build());
        assertEquals(ProviderErrorCode.EXTENSION_DENIED, assertThrows(ProviderException.class,
                () -> x.evaluateString(JDK.load(XmlSource.bytes(b("<r/>"))), Params.none())).code());
    }

    private static boolean invokesRegisteredFunction() throws Exception {
        AtomicBoolean called = new AtomicBoolean();
        XPath xp = JdkSecurity.xpathFactory(JdkFactories.DEFAULT, ProviderPolicy.secureDefaults()).newXPath();
        xp.setNamespaceContext(new javax.xml.namespace.NamespaceContext() {
            @Override
            public String getNamespaceURI(String p) {
                return "urn:f";
            }

            @Override
            public String getPrefix(String u) {
                return null;
            }

            @Override
            public java.util.Iterator<String> getPrefixes(String u) {
                return null;
            }
        });
        xp.setXPathFunctionResolver((name, arity) -> args -> {
            called.set(true);
            return "x";
        });
        try {
            xp.evaluate("f:x()", dom("<r/>"));
        } catch (javax.xml.xpath.XPathExpressionException refused) {
            // refused by the provider
        }
        return called.get();
    }


    @Test
    void providerRefusingOrIgnoringASettingIsRejected() {
        ProviderPolicy p = ProviderPolicy.secureDefaults();
        java.util.Map<String, JdkFactories> fakes = new java.util.LinkedHashMap<>();
        fakes.put("refuses ACCESS_EXTERNAL_STYLESHEET", FakeFactories.transformer(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "", false));
        fakes.put("refuses ACCESS_EXTERNAL_DTD", FakeFactories.transformer(XMLConstants.ACCESS_EXTERNAL_DTD, "", false));
        fakes.put("refuses xpathTotalOpLimit", FakeFactories.transformer(JdkSecurity.XPATH_TOTAL_OPERATOR_LIMIT, "", false));
        fakes.put("ignores secure processing", FakeFactories.transformer("", XMLConstants.FEATURE_SECURE_PROCESSING, false));
        fakes.put("ignores extension-function switch", FakeFactories.transformer("", JdkSecurity.ENABLE_EXTENSION_FUNCTIONS, false));
        fakes.put("drops the URIResolver", FakeFactories.transformer("", "", true));
        fakes.put("XPathFactory without setProperty", FakeFactories.xpathWithoutProperties());
        fakes.forEach((label, f) -> {
            ProviderException e = assertThrows(ProviderException.class, () -> JdkProvider.create(p, f), label);
            assertEquals(ProviderErrorCode.PROVIDER_INSECURE, e.code(), label);
        });
        // control: the same fakes with nothing refused are accepted
        JdkProvider.create(p, FakeFactories.transformer("", "", false));
    }


    @Test
    void stylesheetExpressionComplexityIsBounded() {
        JdkProvider p = JdkProvider.create(ProviderPolicy.builder().xpathTotalOperatorLimit(20).build());
        String sheet = XSL + "><xsl:template match='/'>" + "<xsl:value-of select='1+1+1+1+1'/>".repeat(6)
                + "</xsl:template></xsl:stylesheet>";
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, assertThrows(ProviderException.class,
                () -> p.compileStylesheet(XmlSource.bytes(b(sheet)))).code(), "at least 24 accumulated operators > 20");
        JdkProvider.create(ProviderPolicy.builder().xpathTotalOperatorLimit(100).build()).compileStylesheet(XmlSource.bytes(b(sheet)));
        String nested = XSL + "><xsl:template match='/'><xsl:value-of select='" + "(".repeat(65) + "1" + ")".repeat(65)
                + "'/></xsl:template></xsl:stylesheet>";
        assertEquals(ProviderErrorCode.EXPRESSION_LIMIT, compileFails(nested).code());
    }

    @Test
    void runawayRecursionIsAnExecutionLimit() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ProviderException e = runFails(XSL + "><xsl:template match='/'><xsl:call-template name='r'/></xsl:template>"
                + "<xsl:template name='r'><xsl:call-template name='r'/></xsl:template></xsl:stylesheet>", out);
        assertEquals(ProviderErrorCode.EXECUTION_LIMIT, e.code());
        assertEquals(0, out.size());
        // the provider is still usable afterwards
        assertTrue(JDK.compileXPath("true()", XPathOptions.none()).evaluateBoolean(JDK.load(XmlSource.bytes(b("<r/>"))),
                Params.none()));
    }

    @Test
    void denialsAreAttributedPerRunUnderConcurrency() throws Exception {
        CompiledStylesheet denied = JDK.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:template match='/'>"
                + "<xsl:copy-of select=\"document('" + c.fileUri + "')\"/></xsl:template></xsl:stylesheet>")));
        CompiledStylesheet fine = JDK.compileStylesheet(XmlSource.bytes(b(XSL + "><xsl:output method='text'/>"
                + "<xsl:template match='/'>ok</xsl:template></xsl:stylesheet>")));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                final boolean deny = i % 2 == 0;
                fs.add(pool.submit(() -> {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ProviderDocument d = JDK.load(XmlSource.bytes(b("<r/>")));
                    try {
                        (deny ? denied : fine).transform(d, Params.none(), OutputTarget.stream(out));
                        return "OK:" + out.toString(StandardCharsets.UTF_8);
                    } catch (ProviderException e) {
                        return e.code().name();
                    }
                }));
            }
            for (int i = 0; i < fs.size(); i++) {
                assertEquals(i % 2 == 0 ? "RESOLUTION_DENIED" : "OK:ok", fs.get(i).get());
            }
        } finally {
            pool.shutdownNow();
        }
        c.assertUntouched();
    }
}
