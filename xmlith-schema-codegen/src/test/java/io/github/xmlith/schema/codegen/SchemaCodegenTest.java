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
package io.github.xmlith.schema.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;

/**
 * Schema -> generated sources -> compile (with the binding processor) -> read -> write -> independent validation of the
 * written XML against the same schema (JDK validator) -> semantic comparison.
 */
class SchemaCodegenTest {
    static byte[] resource(String name) throws Exception {
        try (var in = SchemaCodegenTest.class.getResourceAsStream("/xsd/" + name)) {
            return in.readAllBytes();
        }
    }

    static void validate(byte[] xsd, byte[] xml) throws Exception {
        SchemaFactory f = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        javax.xml.validation.Validator v = f.newSchema(new StreamSource(new ByteArrayInputStream(xsd))).newValidator();
        v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        v.validate(new StreamSource(new ByteArrayInputStream(xml)));
    }

    static ClassLoader compile(Path src, Path classes) throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.walk(src)) {
            files = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        Files.createDirectories(classes);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> dc = new DiagnosticCollector<>();
        try (StandardJavaFileManager fm = javac.getStandardFileManager(dc, Locale.ROOT, null)) {
            JavaCompiler.CompilationTask t = javac.getTask(null, fm, dc, List.of("-d", classes.toString(), "-classpath",
                    System.getProperty("java.class.path"), "--release", "21", "-Xlint:all", "-Xlint:-processing", "-Werror"), null,
                    fm.getJavaFileObjectsFromPaths(files));
            t.setProcessors(List.of(new io.github.xmlith.binding.processor.BindingProcessor()));
            boolean ok = t.call();
            assertTrue(ok, dc.getDiagnostics().toString());
        }
        return new URLClassLoader(new URL[] {classes.toUri().toURL()}, SchemaCodegenTest.class.getClassLoader());
    }

    @Test
    void schemaToCodeToXmlToValidation(@TempDir Path dir) throws Exception {
        byte[] xsd = resource("orders.xsd");
        byte[] xml = resource("order1.xml");
        validate(xsd, xml); // the sample instance is valid
        for (boolean pojos : new boolean[] {false, true}) {
            Path out = dir.resolve(pojos ? "pojo" : "rec");
            SchemaCodegen.Result r = SchemaCodegen.generate(dir.resolve("orders.xsd").getFileSystem().getPath(
                    Files.write(dir.resolve("orders.xsd"), xsd).toString()), out.resolve("src"), new SchemaCodegen.Options("gen.orders", pojos, false));
            assertTrue(r.ok(), r.diagnostics().toString());
            assertEquals(List.of("gen/orders/Address.java", "gen/orders/Comment.java", "gen/orders/Node.java",
                    "gen/orders/PurchaseOrderType.java", "gen/orders/PurchaseOrderTypeFlags.java", "gen/orders/PurchaseOrderTypeItems.java",
                    "gen/orders/PurchaseOrderTypeItemsItem.java", "gen/orders/Money.java", "gen/orders/Status.java").stream().sorted().toList(),
                    List.copyOf(r.sources().keySet()));
            assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().contains("xs:pattern is not enforced")), r.diagnostics().toString());
            assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().contains("xs:token is bound as String")));
            ClassLoader cl = compile(out.resolve("src"), out.resolve("classes"));
            XmlBinder b = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(cl));
            @SuppressWarnings("unchecked")
            Class<Object> po = (Class<Object>) cl.loadClass("gen.orders.PurchaseOrderType");
            Object v = b.read(xml, po);
            byte[] written = b.writeBytes(v, po);
            validate(xsd, written); // independent validator accepts what the generated binding writes
            Object again = b.read(written, po);
            assertEquals(new String(written, StandardCharsets.UTF_8), new String(b.writeBytes(again, po), StandardCharsets.UTF_8));
            String w = new String(written, StandardCharsets.UTF_8);
            assertTrue(w.contains("status=\"in-progress\"") && w.contains("<discount xsi:nil=\"true\"/>") && w.contains("<price currency=\"EUR\">188.93</price>")
                    && w.contains("<default>d</default>") && w.contains("<first-line>A</first-line><firstLine>B</firstLine>"), w);
            if (!pojos) {
                assertEquals(again, v, "records: semantic equality after write/read");
                // defaults: attribute default applies when absent
                Object min = b.read(("<purchaseOrder xmlns='urn:example:orders'><shipTo><name>n</name><street>s</street><city>c</city>"
                        + "</shipTo><items><item partNum='111-AB'><productName>p</productName><quantity>1</quantity><USPrice>1</USPrice></item>"
                        + "</items></purchaseOrder>").getBytes(StandardCharsets.UTF_8), po);
                assertEquals("OPEN", String.valueOf(po.getMethod("status").invoke(min)));
                assertEquals(5, po.getMethod("priority").invoke(min));
                // recursion within policy: a recursive named type
                @SuppressWarnings("unchecked")
                Class<Object> node = (Class<Object>) cl.loadClass("gen.orders.Node");
                byte[] tree = "<tree xmlns='urn:example:orders' label='r'><child label='a'><child/></child><child/></tree>".getBytes(StandardCharsets.UTF_8);
                validate(xsd, tree);
                validate(xsd, b.writeBytes(b.read(tree, node), node));
            }
        }
    }

    @Test
    void generationIsByteIdenticalAndConfinedToTheOutputDirectory(@TempDir Path dir) throws Exception {
        byte[] xsd = resource("orders.xsd");
        SchemaCodegen.Result a = SchemaCodegen.generate(xsd, "orders.xsd", SchemaCodegen.Options.records("gen.orders"));
        SchemaCodegen.Result b = SchemaCodegen.generate(xsd, "orders.xsd", SchemaCodegen.Options.records("gen.orders"));
        assertEquals(a.sources(), b.sources());
        assertEquals(a.diagnostics(), b.diagnostics());
        for (String src : a.sources().values()) {
            assertTrue(src.startsWith(SchemaCodegen.MARKER), "marker header");
            assertFalse(src.matches("(?s).*20[0-9]{2}-[0-9]{2}-[0-9]{2}T.*"), "no timestamps");
        }
        Path out = dir.resolve("out");
        SchemaCodegen.write(a, out);
        SchemaCodegen.write(a, out); // regenerating over its own output is allowed
        Path foreign = out.resolve("gen/orders/Address.java");
        Files.writeString(foreign, "// my hand-written class\n");
        assertTrue(assertThrows(java.io.IOException.class, () -> SchemaCodegen.write(a, out)).getMessage().contains("not generated"));
        // symbolic link leaving the output directory
        Path out2 = dir.resolve("out2");
        Path outside = Files.createDirectories(dir.resolve("outside"));
        Files.createDirectories(out2.resolve("gen"));
        Files.createSymbolicLink(out2.resolve("gen/orders"), outside);
        assertThrows(java.io.IOException.class, () -> SchemaCodegen.write(a, out2));
        try (Stream<Path> s = Files.list(outside)) {
            assertEquals(0, s.count(), "nothing written through the link");
        }
        // invalid package names (path traversal) are rejected before anything is generated
        for (String p : List.of("../evil", "a/b", "a..b", "class", "", "a.b.", "x y")) {
            SchemaCodegen.Result r = SchemaCodegen.generate(xsd, "orders.xsd", SchemaCodegen.Options.records(p));
            assertFalse(r.ok(), p);
            assertTrue(r.sources().isEmpty());
        }
    }

    static String schema(String body) {
        return "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' targetNamespace='urn:t' elementFormDefault='qualified'>\n"
                + body + "\n</xs:schema>";
    }

    @Test
    void unsupportedConstructsAreLocatedDeterministicErrors() {
        Map<String, String> cases = new java.util.LinkedHashMap<>();
        cases.put("<xs:import namespace='urn:x' schemaLocation='http://example.com/x.xsd'/>", "xs:import");
        cases.put("<xs:include schemaLocation='other.xsd'/>", "xs:include");
        cases.put("<xs:complexType name='A'><xs:choice><xs:element name='a' type='xs:string'/></xs:choice></xs:complexType>", "xs:choice");
        cases.put("<xs:complexType name='A'><xs:sequence><xs:any/></xs:sequence></xs:complexType>", "xs:any");
        cases.put("<xs:complexType name='A'><xs:anyAttribute/></xs:complexType>", "xs:anyAttribute");
        cases.put("<xs:complexType name='A' mixed='true'><xs:sequence/></xs:complexType>", "@mixed");
        cases.put("<xs:complexType name='A' abstract='true'/>", "@abstract");
        cases.put("<xs:complexType name='B'/><xs:complexType name='A'><xs:complexContent><xs:extension base='t:B'/></xs:complexContent>"
                + "</xs:complexType>", "xs:complexContent");
        cases.put("<xs:group name='g'><xs:sequence/></xs:group>", "top-level xs:group");
        cases.put("<xs:attribute name='a' type='xs:string'/>", "top-level xs:attribute");
        cases.put("<xs:simpleType name='L'><xs:list itemType='xs:int'/></xs:simpleType>", "xs:simpleType/xs:list");
        cases.put("<xs:simpleType name='U'><xs:union memberTypes='xs:int xs:string'/></xs:simpleType>", "xs:simpleType/xs:union");
        cases.put("<xs:element name='e' type='xs:QName'/>", "built-in type xs:QName");
        cases.put("<xs:element name='e' type='x:Unknown'/>", "undeclared prefix");
        cases.put("<xs:element name='e' type='t:Missing'/>", "is not defined in this schema");
        cases.put("<xs:complexType name='A'><xs:sequence maxOccurs='2'><xs:element name='a' type='xs:string'/></xs:sequence></xs:complexType>",
                "occurrence constraints on xs:sequence");
        cases.put("<xs:element name='e' substitutionGroup='t:x' type='xs:string'/>", "@substitutionGroup");
        cases.put("<xs:element name='e'/>", "");
        cases.put("<xs:complexType name='A'><xs:sequence><xs:element name='a' type='xs:string' maxOccurs='2' nillable='true'/>"
                + "</xs:sequence></xs:complexType>", "nillable or default on a repeated element");
        cases.put("<xs:complexType name='A'/><xs:element name='a' type='t:A'/><xs:element name='b' type='t:A'/>", "used by two global elements");
        cases.put("<xs:complexType name='A'/><xs:complexType name='A'/>", "duplicate top-level");
        cases.put("<xs:notation name='n' public='x'/>", "top-level xs:notation");
        for (Map.Entry<String, String> e : cases.entrySet()) {
            SchemaCodegen.Result r = SchemaCodegen.generate(schema(e.getKey()).getBytes(StandardCharsets.UTF_8), "s.xsd",
                    SchemaCodegen.Options.records("p"));
            if (e.getValue().isEmpty()) {
                assertTrue(r.ok(), "global element without type is skipped? " + r.diagnostics());
                continue;
            }
            assertFalse(r.ok(), e.getKey());
            assertTrue(r.errors().stream().anyMatch(d -> d.message().contains(e.getValue()) && d.line() >= 2), e.getKey() + " -> " + r.errors());
            assertTrue(r.sources().isEmpty(), "nothing generated on error");
            assertEquals(r.diagnostics(), SchemaCodegen.generate(schema(e.getKey()).getBytes(StandardCharsets.UTF_8), "s.xsd",
                    SchemaCodegen.Options.records("p")).diagnostics(), "deterministic");
        }
        // the schema itself is read with the secure profile: DTDs and external entities are refused
        SchemaCodegen.Result dtd = SchemaCodegen.generate(("<!DOCTYPE xs:schema SYSTEM 'http://example.com/x.dtd'>" + schema(""))
                .getBytes(StandardCharsets.UTF_8), "s.xsd", SchemaCodegen.Options.records("p"));
        assertFalse(dtd.ok());
        assertTrue(dtd.errors().get(0).message().contains("secure profile"), dtd.errors().toString());
    }

    @Test
    void namesAreStableValidJavaIdentifiers() {
        assertEquals("class_", JavaNames.member("class"));
        assertEquals("firstLine", JavaNames.member("first-line"));
        assertEquals("_2nd", JavaNames.member("2nd"));
        assertEquals("Foo", JavaNames.type("foo"));
        assertEquals("FooBar", JavaNames.type("foo.bar"));
        assertEquals("Record", JavaNames.type("record"));
        assertEquals("var_", JavaNames.member("var"));
        assertEquals("IN_PROGRESS", JavaNames.constant("in-progress"));
        assertEquals("V_2ND", JavaNames.constant("2nd"));
        assertEquals("CLASS", JavaNames.constant("class"));
        assertEquals("V_", JavaNames.constant("--"));
        assertEquals("été", JavaNames.member("été"));
        JavaNames.Scope s = new JavaNames.Scope();
        assertEquals(List.of("a", "A2", "a3"), List.of(s.unique("a"), s.unique("A"), s.unique("a")), "case-insensitive uniqueness");
        List<String> all = new ArrayList<>();
        for (String x : List.of("a b", "a·b", "a-", "-", "̀x", "x̀")) {
            String m = JavaNames.member(x);
            assertTrue(javax.lang.model.SourceVersion.isName(m), x + " -> " + m);
            all.add(m);
        }
    }
}
