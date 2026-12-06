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
package io.github.xmlith.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/** Secure document validation bridge: semantics, routes, security controls (each tested independently). */
class DocumentValidatorTest {
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final String XS = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'";

    @TempDir
    Path dir;

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static DocumentValidator dv(String xsd) {
        return DocumentValidator.compile(SchemaSource.bytes(b(xsd), "t.xsd"));
    }

    static ValidationReport bridge(DocumentValidator v, String xml, ValidationOptions o) {
        return v.validate(ENGINE, XmlSource.bytes(b(xml)), o);
    }

    static ValidationReport direct(DocumentValidator v, String xml, ValidationOptions o) {
        return v.validateWithProvider(XmlSource.bytes(b(xml)), o);
    }

    Path write(String name, String content) throws IOException {
        Path p = dir.resolve(name);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
        return p;
    }

    static XmlErrorCode compileCode(Runnable r) {
        return assertThrows(SchemaException.class, r::run).code();
    }

    static final String QTY = XS + "><xs:element name='q'><xs:simpleType><xs:restriction base='xs:int'><xs:maxInclusive value='10'/>"
            + "</xs:restriction></xs:simpleType></xs:element></xs:schema>";


    @Test
    void validAndInvalidOnBothRoutes() {
        DocumentValidator v = dv(QTY);
        for (ValidationReport r : List.of(bridge(v, "<q>7</q>", ValidationOptions.failFast()), direct(v, "<q>7</q>", ValidationOptions.failFast()))) {
            assertEquals(ValidationReport.Status.VALID, r.status());
            assertEquals(ValidationReport.DocumentValidation.VALID, r.documentValidation());
            assertTrue(r.documentWellFormed());
        }
        for (ValidationReport r : List.of(bridge(v, "<q>12345</q>", ValidationOptions.collect(10)), direct(v, "<q>12345</q>", ValidationOptions.collect(10)))) {
            assertEquals(ValidationReport.Status.INVALID, r.status());
            ValidationError e = r.errors().get(0);
            assertEquals(ValidationCode.PROVIDER_CONSTRAINT, e.code());
            assertTrue(e.constraint().startsWith("cvc-"), e.constraint());
            assertFalse(e.diagnostic().contains("12345"), "diagnostic must be redacted: " + e.diagnostic());
            assertEquals(1, e.location().line());
        }
        assertEquals("/q", bridge(v, "<q>12345</q>", ValidationOptions.failFast()).errors().get(0).path());
    }

    @Test
    void providerIdentity() {
        ProviderInfo p = dv(QTY).provider();
        assertTrue(p.qualified());
        assertEquals("1.0", p.xsdVersion());
        assertTrue(p.capabilities().contains("IDENTITY_CONSTRAINTS"));
        assertTrue(p.factoryClass().contains("xerces"), p.factoryClass());
    }

    @Test
    void policies() {
        DocumentValidator v = dv(XS + "><xs:element name='r'><xs:complexType><xs:sequence><xs:element name='q' maxOccurs='unbounded'>"
                + "<xs:simpleType><xs:restriction base='xs:int'><xs:maxInclusive value='10'/></xs:restriction></xs:simpleType></xs:element>"
                + "</xs:sequence></xs:complexType></xs:element></xs:schema>");
        String doc = "<r><q>11</q><q>12</q><q>13</q><q>14</q><q>15</q></r>";
        ValidationReport ff = bridge(v, doc, ValidationOptions.failFast());
        assertEquals(1, ff.errors().size());
        assertEquals(ValidationReport.Status.INVALID, ff.status());
        ValidationReport c = bridge(v, doc, ValidationOptions.collect(3));
        assertEquals(3, c.errors().size());
        assertTrue(c.errorLimitReached());
        ValidationReport all = bridge(v, doc, ValidationOptions.collect(1000));
        assertFalse(all.errorLimitReached());
        assertTrue(all.errors().size() >= 5);
        assertEquals(all.errors().size(), direct(v, doc, ValidationOptions.collect(1000)).errors().size());
        assertThrows(IllegalArgumentException.class, () -> bridge(v, doc, ValidationOptions.quarantine(10)));
        assertThrows(ValidationException.class, ff::requireValid);
    }

    @Test
    void malformedIsFailedNotInvalid() {
        DocumentValidator v = dv(QTY);
        ValidationReport r = bridge(v, "<q>1</p>", ValidationOptions.collect(10));
        assertEquals(ValidationReport.Status.FAILED, r.status());
        assertEquals(XmlErrorCode.MISMATCHED_END_TAG, r.failure().code());
        assertEquals(ValidationReport.DocumentValidation.INCOMPLETE, r.documentValidation());
        ValidationReport d = direct(v, "<q>1</p>", ValidationOptions.collect(10));
        assertEquals(ValidationReport.Status.FAILED, d.status());
        // trailing garbage after a valid root: never VALID
        assertEquals(ValidationReport.Status.FAILED, bridge(v, "<q>1</q><x/>", ValidationOptions.failFast()).status());
        assertEquals(ValidationReport.Status.FAILED, direct(v, "<q>1</q><x/>", ValidationOptions.failFast()).status());
    }

    @Test
    void doctypeInInstanceRejectedOnBothRoutes() {
        DocumentValidator v = dv(QTY);
        String doc = "<!DOCTYPE q [<!ENTITY e 'x'>]><q>1</q>";
        assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, bridge(v, doc, ValidationOptions.failFast()).failure().code());
        assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, direct(v, doc, ValidationOptions.failFast()).failure().code());
        String ext = "<!DOCTYPE q SYSTEM 'http://127.0.0.1:1/x.dtd'><q>1</q>";
        assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, direct(v, ext, ValidationOptions.failFast()).failure().code());
    }

    @Test
    void doctypeInSchemaDocumentRejected() {
        assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, compileCode(() -> dv("<!DOCTYPE xs:schema []>" + QTY)));
    }

    @Test
    void directRouteInputBounded() {
        DocumentValidator v = dv(QTY);
        ValidationReport r = v.validateWithProvider(XmlSource.bytes(b("<q>1</q>" + " ".repeat(100))), ValidationOptions.failFast(),
                XmlLimits.builder().maxInputBytes(50).build());
        assertEquals(XmlErrorCode.INPUT_SIZE_LIMIT, r.failure().code());
    }


    @Test
    void globalIdentityConstraintsDefaultsFixedNilImports() throws IOException {
        DocumentValidator keys = dv(XS + "><xs:element name='r'><xs:complexType><xs:sequence>"
                + "<xs:element name='a' maxOccurs='unbounded'><xs:complexType><xs:attribute name='id' type='xs:string'/></xs:complexType></xs:element>"
                + "<xs:element name='ref' minOccurs='0' maxOccurs='unbounded'><xs:complexType><xs:attribute name='to' type='xs:string'/></xs:complexType></xs:element>"
                + "</xs:sequence></xs:complexType>"
                + "<xs:key name='k'><xs:selector xpath='a'/><xs:field xpath='@id'/></xs:key>"
                + "<xs:keyref name='kr' refer='k'><xs:selector xpath='ref'/><xs:field xpath='@to'/></xs:keyref></xs:element></xs:schema>");
        assertTrue(bridge(keys, "<r><a id='1'/><a id='2'/><ref to='2'/></r>", ValidationOptions.failFast()).isValid());
        assertFalse(bridge(keys, "<r><a id='1'/><a id='1'/></r>", ValidationOptions.failFast()).isValid());
        ValidationReport dangling = bridge(keys, "<r><a id='1'/><ref to='9'/></r>", ValidationOptions.collect(10));
        assertEquals(ValidationReport.Status.INVALID, dangling.status());
        DocumentValidator ids = dv(XS + "><xs:element name='r'><xs:complexType><xs:sequence><xs:element name='e' maxOccurs='unbounded'>"
                + "<xs:complexType><xs:attribute name='id' type='xs:ID'/><xs:attribute name='r' type='xs:IDREF'/></xs:complexType></xs:element>"
                + "</xs:sequence></xs:complexType></xs:element></xs:schema>");
        assertTrue(bridge(ids, "<r><e id='a'/><e r='a'/></r>", ValidationOptions.failFast()).isValid());
        assertFalse(bridge(ids, "<r><e id='a'/><e id='a'/></r>", ValidationOptions.failFast()).isValid());
        assertFalse(bridge(ids, "<r><e r='zz'/></r>", ValidationOptions.failFast()).isValid());
        DocumentValidator fixed = dv(XS + "><xs:element name='r'><xs:complexType><xs:sequence>"
                + "<xs:element name='d' type='xs:int' default='5' minOccurs='0'/><xs:element name='n' type='xs:int' nillable='true' minOccurs='0'/>"
                + "<xs:element name='m' type='xs:int' minOccurs='0'/></xs:sequence>"
                + "<xs:attribute name='u' type='xs:token' fixed='EA'/></xs:complexType></xs:element></xs:schema>");
        String xsi = " xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'";
        assertTrue(bridge(fixed, "<r u='EA'><d/></r>", ValidationOptions.failFast()).isValid(), "empty element takes the default");
        assertFalse(bridge(fixed, "<r u='EB'/>", ValidationOptions.failFast()).isValid());
        assertTrue(bridge(fixed, "<r" + xsi + "><n xsi:nil='true'/></r>", ValidationOptions.failFast()).isValid());
        assertFalse(bridge(fixed, "<r" + xsi + "><m xsi:nil='true'/></r>", ValidationOptions.failFast()).isValid());
        assertFalse(bridge(fixed, "<r" + xsi + "><n xsi:nil='true'>3</n></r>", ValidationOptions.failFast()).isValid());
        // namespace import through the offline catalog
        write("lib/addr.xsd", XS + " targetNamespace='urn:addr' elementFormDefault='qualified'><xs:element name='city' type='xs:token'/></xs:schema>");
        Path main = write("main.xsd", XS + " xmlns:a='urn:addr' targetNamespace='urn:main' elementFormDefault='qualified'>"
                + "<xs:import namespace='urn:addr' schemaLocation='lib/addr.xsd'/>"
                + "<xs:element name='p'><xs:complexType><xs:sequence><xs:element ref='a:city'/></xs:sequence></xs:complexType></xs:element></xs:schema>");
        DocumentValidator imp = DocumentValidator.compile(SchemaSource.path(main), SchemaResolver.offline().approvedRoot(dir).build(),
                ProviderSelection.jdk(), SchemaLimits.defaults());
        assertEquals(2, imp.schemaDocuments().size());
        assertTrue(bridge(imp, "<p xmlns='urn:main' xmlns:a='urn:addr'><a:city>Bern</a:city></p>", ValidationOptions.failFast()).isValid());
        assertFalse(bridge(imp, "<p xmlns='urn:main'><city>Bern</city></p>", ValidationOptions.failFast()).isValid());
        for (String id : imp.schemaDocuments()) {
            assertFalse(id.contains(dir.toString()), "opaque system ids only: " + id);
        }
    }


    @Test
    void denyAllRejectsEveryReference() throws IOException {
        write("inc.xsd", XS + "><xs:element name='x' type='xs:int'/></xs:schema>");
        Path main = write("main.xsd", XS + "><xs:include schemaLocation='inc.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> DocumentValidator.compile(SchemaSource.path(main))));
        Path imp = write("imp.xsd", XS + "><xs:import namespace='urn:x' schemaLocation='inc.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> DocumentValidator.compile(SchemaSource.path(imp))));
        Path red = write("red.xsd", XS + "><xs:redefine schemaLocation='inc.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> DocumentValidator.compile(SchemaSource.path(red))));
    }

    DocumentValidator offline(Path main, SchemaResolver r, SchemaLimits l) {
        return DocumentValidator.compile(SchemaSource.path(main), r, ProviderSelection.jdk(), l);
    }

    @Test
    void traversalAndSymlinkEscapeDenied() throws IOException {
        Path root = Files.createDirectories(dir.resolve("root"));
        write("outside.xsd", XS + "><xs:element name='x' type='xs:int'/></xs:schema>");
        SchemaResolver r = SchemaResolver.offline().approvedRoot(root).build();
        Path trav = write("root/trav.xsd", XS + "><xs:include schemaLocation='../outside.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(trav, r, SchemaLimits.defaults())));
        Path enc = write("root/enc.xsd", XS + "><xs:include schemaLocation='%2e%2e/outside.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(enc, r, SchemaLimits.defaults())));
        Path abs = write("root/abs.xsd", XS + "><xs:include schemaLocation='" + dir.resolve("outside.xsd").toUri() + "'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(abs, r, SchemaLimits.defaults())));
        Files.createSymbolicLink(root.resolve("link.xsd"), dir.resolve("outside.xsd"));
        Path sym = write("root/sym.xsd", XS + "><xs:include schemaLocation='link.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(sym, r, SchemaLimits.defaults())));
        Files.createSymbolicLink(root.resolve("dirlink"), dir);
        Path symdir = write("root/symdir.xsd", XS + "><xs:include schemaLocation='dirlink/outside.xsd'/></xs:schema>");
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(symdir, r, SchemaLimits.defaults())));
        // allowed: relative inside the root, and an absolute file: URI inside the root
        write("root/ok/inc.xsd", XS + "><xs:element name='y' type='xs:int'/></xs:schema>");
        Path ok = write("root/ok.xsd", XS + "><xs:include schemaLocation='ok/inc.xsd'/></xs:schema>");
        assertEquals(2, offline(ok, r, SchemaLimits.defaults()).schemaDocuments().size());
        Path okAbs = write("root/okabs.xsd", XS + "><xs:include schemaLocation='" + root.toRealPath().resolve("ok/inc.xsd").toUri() + "'/></xs:schema>");
        assertEquals(2, offline(okAbs, r, SchemaLimits.defaults()).schemaDocuments().size());
        assertThrows(IllegalArgumentException.class, () -> SchemaResolver.offline().approvedRoot(root).location("x", dir.resolve("outside.xsd")).build());
    }

    @Test
    void networkNeverAccessed() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger hits = new AtomicInteger();
        byte[] body = b(XS + "><xs:element name='x' type='xs:int'/></xs:schema>");
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/x.xsd";
            Path root = Files.createDirectories(dir.resolve("net"));
            SchemaResolver r = SchemaResolver.offline().approvedRoot(root).build();
            Path inc = write("net/inc.xsd", XS + "><xs:include schemaLocation='" + url + "'/></xs:schema>");
            assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(inc, r, SchemaLimits.defaults())));
            Path imp = write("net/imp.xsd", XS + "><xs:import namespace='urn:n' schemaLocation='" + url + "'/></xs:schema>");
            assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(imp, r, SchemaLimits.defaults())));
            Path https = write("net/https.xsd", XS + "><xs:include schemaLocation='https://127.0.0.1:1/x.xsd'/></xs:schema>");
            assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, compileCode(() -> offline(https, r, SchemaLimits.defaults())));
            // instance hints are never followed, on either route
            DocumentValidator v = dv(XS + "><xs:element name='q' type='xs:int'/></xs:schema>");
            String doc = "<q xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:noNamespaceSchemaLocation='" + url + "'>1</q>";
            assertTrue(bridge(v, doc, ValidationOptions.failFast()).isValid());
            assertTrue(direct(v, doc, ValidationOptions.failFast()).isValid());
            String doc2 = "<q xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:schemaLocation='urn:z " + url + "'>1</q>";
            assertTrue(bridge(v, doc2, ValidationOptions.failFast()).isValid());
            // an undeclared root with an instance hint: invalid, still no fetch
            String doc3 = "<x xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' xsi:noNamespaceSchemaLocation='" + url + "'>1</x>";
            assertFalse(bridge(v, doc3, ValidationOptions.failFast()).isValid());
            assertFalse(direct(v, doc3, ValidationOptions.failFast()).isValid());
            assertEquals(0, hits.get(), "no HTTP request may be made");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cyclesDetectedAndOptionallyAllowed() throws IOException {
        Path root = Files.createDirectories(dir.resolve("cyc"));
        write("cyc/a.xsd", XS + "><xs:include schemaLocation='b.xsd'/><xs:element name='a' type='xs:int'/></xs:schema>");
        write("cyc/b.xsd", XS + "><xs:include schemaLocation='a.xsd'/><xs:element name='b' type='xs:int'/></xs:schema>");
        Path self = write("cyc/self.xsd", XS + "><xs:include schemaLocation='self.xsd'/><xs:element name='s' type='xs:int'/></xs:schema>");
        SchemaResolver strict = SchemaResolver.offline().approvedRoot(root).build();
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_CYCLE, compileCode(() -> offline(root.resolve("a.xsd"), strict, SchemaLimits.defaults())));
        assertEquals(XmlErrorCode.SCHEMA_RESOLUTION_CYCLE, compileCode(() -> offline(self, strict, SchemaLimits.defaults())));
        SchemaResolver lenient = SchemaResolver.offline().approvedRoot(root).allowCycles(true).build();
        DocumentValidator v = offline(root.resolve("a.xsd"), lenient, SchemaLimits.defaults());
        assertEquals(2, v.schemaDocuments().size());
        assertTrue(bridge(v, "<b>1</b>", ValidationOptions.failFast()).isValid());
        // diamond: d is loaded once
        write("cyc/d.xsd", XS + "><xs:element name='d' type='xs:int'/></xs:schema>");
        write("cyc/l.xsd", XS + "><xs:include schemaLocation='d.xsd'/></xs:schema>");
        write("cyc/r.xsd", XS + "><xs:include schemaLocation='d.xsd'/></xs:schema>");
        Path top = write("cyc/top.xsd", XS + "><xs:include schemaLocation='l.xsd'/><xs:include schemaLocation='r.xsd'/></xs:schema>");
        assertEquals(4, offline(top, strict, SchemaLimits.defaults()).schemaDocuments().size());
    }

    @Test
    void schemaBounds() throws IOException {
        Path root = Files.createDirectories(dir.resolve("lim"));
        write("lim/c.xsd", XS + "><xs:element name='c' type='xs:int'/></xs:schema>");
        write("lim/b.xsd", XS + "><xs:include schemaLocation='c.xsd'/></xs:schema>");
        Path a = write("lim/a.xsd", XS + "><xs:include schemaLocation='b.xsd'/></xs:schema>");
        SchemaResolver r = SchemaResolver.offline().approvedRoot(root).build();
        assertEquals(3, offline(a, r, SchemaLimits.defaults()).schemaDocuments().size());
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, compileCode(() -> offline(a, r, SchemaLimits.defaults().withMaxDocuments(2))));
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, compileCode(() -> offline(a, r, SchemaLimits.defaults().withMaxResolutionDepth(1))));
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, compileCode(() -> offline(a, r, SchemaLimits.defaults().withMaxDocumentBytes(60))));
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, compileCode(() -> offline(a, r, SchemaLimits.defaults().withMaxTotalBytes(200))));
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, compileCode(() -> DocumentValidator.compile(SchemaSource.bytes(b(QTY), "q.xsd"),
                SchemaResolver.denyAll(), ProviderSelection.jdk(), SchemaLimits.defaults().withMaxDocumentBytes(50))));
    }

    @Test
    void hostileSchemaComplexity() {
        // huge maxOccurs on a repeated group: the provider's secure-processing expansion limit (5,000 nodes) applies and
        // is reported as a limit, not as invalidity; a single repeated leaf is compiled without expansion (bounded time)
        XmlErrorCode big = compileCode(() -> dv(XS + "><xs:element name='r'><xs:complexType><xs:sequence minOccurs='0' maxOccurs='1000000'>"
                + "<xs:element name='a'/><xs:element name='b'/></xs:sequence></xs:complexType></xs:element></xs:schema>"));
        assertEquals(XmlErrorCode.SCHEMA_LIMIT, big);
        long t0 = System.nanoTime();
        dv(XS + "><xs:element name='r'><xs:complexType><xs:sequence><xs:element name='a' minOccurs='0' maxOccurs='1000000'/>"
                + "</xs:sequence></xs:complexType></xs:element></xs:schema>");
        assertTrue(System.nanoTime() - t0 < 5_000_000_000L, "single repeated leaf compiles in bounded time");
        // deep nesting of model groups: bounded by the secure parser's depth limit before the provider sees it
        String deep = "<xs:sequence>".repeat(400) + "</xs:sequence>".repeat(400);
        XmlErrorCode d = compileCode(() -> dv(XS + "><xs:element name='r'><xs:complexType>" + deep + "</xs:complexType></xs:element></xs:schema>"));
        assertEquals(XmlErrorCode.DEPTH_LIMIT, d);
        assertEquals(XmlErrorCode.SCHEMA_INVALID, compileCode(() -> dv(XS + "><xs:element name='r' type='nope'/></xs:schema>")));
        assertEquals(XmlErrorCode.SCHEMA_INVALID, compileCode(() -> dv("<notaschema/>")));
    }

    @Test
    void insecureProviderRejected() {
        SchemaException e = assertThrows(SchemaException.class, () -> DocumentValidator.compile(SchemaSource.bytes(b(QTY), "q.xsd"),
                SchemaResolver.denyAll(), ProviderSelection.of(InsecureSchemaFactory.class.getName(), getClass().getClassLoader()),
                SchemaLimits.defaults()));
        assertEquals(XmlErrorCode.SCHEMA_PROVIDER_INSECURE, e.code());
    }

    @Test
    void bridgeMemoryIsBudgeted() {
        DocumentValidator v = dv(XS + "><xs:element name='s' type='xs:string'/></xs:schema>");
        XmlEngine small = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build()).build();
        ValidationReport r = v.validate(small, XmlSource.bytes(b("<s>" + "x".repeat(40_000) + "</s>")), ValidationOptions.failFast());
        assertEquals(ValidationReport.Status.FAILED, r.status());
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, r.failure().code());
        assertTrue(v.validate(ENGINE, XmlSource.bytes(b("<s>" + "x".repeat(40_000) + "</s>")), ValidationOptions.failFast()).isValid());
    }

    @Test
    void concurrentReuseOfOneCompiledSchema() throws Exception {
        DocumentValidator v = dv(QTY);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                int seed = t;
                fs.add(pool.submit(() -> {
                    int bad = 0;
                    for (int i = 0; i < 300; i++) {
                        int n = (i * 7 + seed) % 20;
                        ValidationReport r = (i % 2 == 0) ? bridge(v, "<q>" + n + "</q>", ValidationOptions.failFast())
                                : direct(v, "<q>" + n + "</q>", ValidationOptions.failFast());
                        if (r.isValid() != (n <= 10)) {
                            bad++;
                        }
                    }
                    return bad;
                }));
            }
            for (Future<Integer> f : fs) {
                assertEquals(0, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void bridgePreservesNamespacesTextOrderAndLocations() {
        DocumentValidator v = dv(XS + " targetNamespace='urn:t' xmlns:t='urn:t' elementFormDefault='qualified'>"
                + "<xs:element name='r'><xs:complexType mixed='true'><xs:sequence><xs:element name='a' type='xs:QName' maxOccurs='unbounded'/>"
                + "</xs:sequence><xs:attribute name='x' type='xs:QName'/></xs:complexType></xs:element>"
                + "<xs:element name='s'><xs:simpleType><xs:restriction base='xs:string'><xs:length value='6'/></xs:restriction></xs:simpleType></xs:element>"
                + "</xs:schema>");
        // QName values need in-scope prefixes delivered as prefix mappings
        assertTrue(bridge(v, "<p:r xmlns:p='urn:t' xmlns:q='urn:q' x='q:z'>t<p:a>q:y</p:a>u<p:a xmlns:w='urn:w'>w:v</p:a></p:r>",
                ValidationOptions.failFast()).isValid());
        assertFalse(bridge(v, "<p:r xmlns:p='urn:t'><p:a>nope:y</p:a></p:r>", ValidationOptions.failFast()).isValid());
        // text split by CDATA, comments and PIs is one value of length 6
        assertTrue(bridge(v, "<s xmlns='urn:t'>ab<![CDATA[cd]]><!--c--><?pi x?>ef</s>", ValidationOptions.failFast()).isValid());
        // oracle difference OD-V01: the JDK provider counts UTF-16 code units for length facets (XSD 1.0 counts
        // characters); both routes report the provider's judgement identically
        String supp = "<s xmlns='urn:t'>&#x10000;ab&amp;de</s>";
        assertFalse(bridge(v, supp, ValidationOptions.failFast()).isValid());
        assertFalse(direct(v, supp, ValidationOptions.failFast()).isValid());
        assertTrue(bridge(v, "<s xmlns='urn:t'>&#x10000;a&amp;de</s>", ValidationOptions.failFast()).isValid());
        ValidationReport r = bridge(v, "<s xmlns='urn:t'>\n\nabc</s>", ValidationOptions.failFast());
        assertFalse(r.isValid());
        assertEquals(3, r.errors().get(0).location().line(), "locator reports the provider's position");
    }
}
