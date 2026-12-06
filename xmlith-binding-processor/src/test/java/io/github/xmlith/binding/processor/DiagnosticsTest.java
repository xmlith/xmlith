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
package io.github.xmlith.binding.processor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Compile-time diagnostics: every invalid or unsupported mapping is an error located at the offending
 * source line, and no codec is generated for that type. Nothing is ignored silently.
 */
class DiagnosticsTest {
    static final String NI = "import io.github.xmlith.binding.annotation.*;\nimport java.util.*;\nimport java.math.*;\n";
    static final String JI = "import jakarta.xml.bind.annotation.*;\nimport java.util.*;\n";

    static Arguments c(String name, String source, String expected) {
        return Arguments.of(name, source, expected);
    }

    static List<Arguments> cases() {
        return List.of(
                c("inheritance", NI + "class Base {}\n@XmlBound public class T extends Base { @XmlChild public String a; }", "inheritance is not supported"),
                c("abstract", NI + "@XmlBound public abstract class T { @XmlChild public String a; }", "abstract classes cannot be bound"),
                c("no ctor", NI + "@XmlBound public class T { public T(int x) {} @XmlChild public String a; }", "no-argument constructor"),
                c("generic", NI + "@XmlBound public class T<X> { @XmlChild public String a; }", "generic types cannot be bound"),
                c("interface", NI + "@XmlBound public interface T { }", "only classes and records"),
                c("inner", NI + "public class T { @XmlBound public class In { @XmlChild public String a; } }", "inner (non-static) classes"),
                c("prefixes", NI + "@XmlBound(prefixes = {\"p\", \"urn:x\"}) public record T(String a) {}", "prefixes) is reserved"),
                c("unmapped public field", NI + "@XmlBound public class T { public String a; }", "public field 'a' is not mapped"),
                c("unmapped property", NI + "@XmlBound public class T { private String a; public String getA() { return a; } "
                        + "public void setA(String x) { a = x; } }", "public property 'a' is not mapped"),
                c("private no accessor", NI + "@XmlBound public class T { @XmlChild private String a; }", "is not accessible"),
                c("final field", NI + "@XmlBound public class T { @XmlChild public final String a = null; }", "is not accessible"),
                c("map type", NI + "@XmlBound public record T(Map<String, String> m) {}", "collection type java.util.Map is not supported"),
                c("set type", NI + "@XmlBound public record T(Set<String> s) {}", "collection type java.util.Set"),
                c("array", NI + "@XmlBound public record T(String[] a) {}", "arrays"),
                c("char", NI + "@XmlBound public record T(@XmlChild(required = true) char c) {}", "char: use String"),
                c("object", NI + "@XmlBound public record T(Object o) {}", "is not bindable"),
                c("optional", NI + "@XmlBound public record T(Optional<String> o) {}", "is not bindable"),
                c("unbound nested", NI + "class U {}\n@XmlBound public record T(U u) {}", "is not bindable"),
                c("raw list", NI + "@SuppressWarnings(\"rawtypes\") @XmlBound public record T(List l) {}", "raw or wildcard List"),
                c("list of nillable", NI + "@XmlBound public record T(List<io.github.xmlith.binding.Nillable<String>> l) {}",
                        "list items cannot be nil"),
                c("primitive optional", NI + "@XmlBound public record T(long n) {}", "must be required or have a defaultValue"),
                c("nillable plain", NI + "@XmlBound public record T(@XmlChild(nillable = true) String s) {}", "requires the member type Nillable"),
                c("nillable box without flag", NI + "@XmlBound public record T(io.github.xmlith.binding.Nillable<String> s) {}",
                        "requires @XmlChild(nillable = true)"),
                c("bad default", NI + "@XmlBound public record T(@XmlChild(defaultValue = \"1.5\") Integer n) {}", "is not a valid INT"),
                c("bad enum default", NI + "@XmlBound public record T(@XmlChild(defaultValue = \"x\") java.time.DayOfWeek d) {}",
                        "is not a lexical form"),
                c("required and default", NI + "@XmlBound public record T(@XmlChild(required = true, defaultValue = \"1\") Integer n) {}",
                        "cannot have a defaultValue"),
                c("required list", NI + "@XmlBound public record T(@XmlChild(required = true) List<String> l) {}", "required is not supported on a List"),
                c("occurs on single", NI + "@XmlBound public record T(@XmlChild(maxOccurs = 2) String s) {}", "apply to List members only"),
                c("bad occurs", NI + "@XmlBound public record T(@XmlChild(minOccurs = 3, maxOccurs = 2) List<String> l) {}", "invalid minOccurs"),
                c("wrapper on single", NI + "@XmlBound public record T(@XmlWrapper(name = \"w\") String s) {}", "requires a List<T> member"),
                c("conflict", NI + "@XmlBound public record T(@XmlAttr @XmlChild String s) {}", "conflicting mapping annotations"),
                c("bound attribute", NI + "@XmlBound record U(String a) {}\n@XmlBound public record T(@XmlAttr U u) {}", "must have a simple or enum type"),
                c("text and elements", NI + "@XmlBound public record T(@XmlText String t, String e) {}", "cannot be combined with child elements"),
                c("two texts", NI + "@XmlBound public record T(@XmlText String t, @XmlText String u) {}", "more than one @XmlText"),
                c("duplicate element", NI + "@XmlBound public record T(@XmlChild(name = \"x\") String a, @XmlChild(name = \"x\") String b) {}",
                        "is mapped twice"),
                c("duplicate attribute", NI + "@XmlBound public record T(@XmlAttr(name = \"x\") String a, @XmlAttr(name = \"x\") String b) {}",
                        "is mapped twice"),
                c("xsi attribute", NI + "@XmlBound public record T(@XmlAttr(name = \"type\", namespace = "
                        + "\"http://www.w3.org/2001/XMLSchema-instance\") String a) {}", "xsi attributes cannot be mapped"),
                c("bad name", NI + "@XmlBound public record T(@XmlChild(name = \"a b\") String a) {}", "not a valid XML local name"),
                c("colon name", NI + "@XmlBound public record T(@XmlChild(name = \"p:a\") String a) {}", "not a valid XML local name"),
                c("surrogate name", NI + "@XmlBound public record T(@XmlChild(name = \"a\\uD800\") String a) {}", "not a valid XML local name"),
                c("reserved uri", NI + "@XmlBound(namespace = \"http://www.w3.org/2000/xmlns/\") public record T(String a) {}", "reserved namespace"),
                c("stray native", NI + "public class T { @XmlChild public String a; }", "not annotated @XmlBound"),
                c("static mapped", NI + "@XmlBound public class T { @XmlChild public static String a; }", "static members cannot be mapped"),
                c("annotated setter", NI + "@XmlBound public class T { private String a; public String getA() { return a; } "
                        + "@XmlChild public void setA(String x) { a = x; } }", "only allowed on getters"),
                c("mixed models", NI + "@XmlBound public record T(@jakarta.xml.bind.annotation.XmlElement String a) {}",
                        "Jakarta annotation @XmlElement on a native"),
                c("root on member", NI + "@XmlBound public record T(@XmlRoot String a) {}", "not applicable to this kind of declaration"),
                c("jakarta any", JI + "@XmlRootElement public class T { @XmlAnyElement public List<Object> any; }", "@XmlAnyElement is not supported"),
                c("jakarta adapter", JI + "@XmlRootElement public class T { @jakarta.xml.bind.annotation.adapters.XmlJavaTypeAdapter("
                        + "value = jakarta.xml.bind.annotation.adapters.CollapsedStringAdapter.class) public String a; }", "is not supported"),
                c("jakarta id", JI + "@XmlRootElement public class T { @XmlID public String a; }", "@XmlID is not supported"),
                c("jakarta elements", JI + "@XmlRootElement public class T { @XmlElements({}) public List<Object> a; }", "@XmlElements is not supported"),
                c("jakarta mixed", JI + "@XmlRootElement public class T { @XmlMixed public List<String> a; }", "@XmlMixed is not supported"),
                c("jakarta list", JI + "@XmlRootElement public class T { @XmlList public List<String> a; }", "@XmlList is not supported"),
                c("jakarta see also", JI + "@XmlRootElement @XmlSeeAlso({}) public class T { public String a; }", "@XmlSeeAlso is not supported"),
                c("jakarta default", JI + "@XmlRootElement public class T { @XmlElement(defaultValue = \"x\") public String a; }",
                        "defaultValue) is not supported"),
                c("jakarta element type", JI + "@XmlRootElement public class T { @XmlElement(type = String.class) public String a; }",
                        "type) is not supported"),
                c("jakarta inheritance", JI + "class B {}\n@XmlRootElement public class T extends B { public String a; }", "inheritance"),
                c("jakarta record", JI + "@XmlRootElement public record T(String a) {}", "Jakarta-annotated records are not supported"),
                c("jakarta private field", JI + "@XmlRootElement @XmlAccessorType(XmlAccessType.FIELD) public class T { private String a; }",
                        "is not accessible"),
                c("jakarta prop order", JI + "@XmlRootElement @XmlType(propOrder = {\"b\", \"a\"}) public class T { public String a; }",
                        "propOrder names 'b'"),
                c("jakarta prop order missing", JI + "@XmlRootElement @XmlType(propOrder = {\"a\"}) public class T { public String a; "
                        + "public String b; }", "missing from @XmlType.propOrder"),
                c("jakarta enum class", JI + "@XmlEnum(Integer.class) enum E { A }\n@XmlRootElement public class T { public E e; }", "String only"),
                c("jakarta nillable primitive", JI + "@XmlRootElement public class T { @XmlElement(nillable = true) public int a; }",
                        "primitive property cannot be nillable"),
                c("jakarta wrapper nillable", JI + "@XmlRootElement public class T { @XmlElementWrapper(nillable = true) public List<String> a; }",
                        "nillable = true) is not supported"),
                c("jakarta double mapping", JI + "@XmlRootElement public class T { public String a; public String getA() { return a; } "
                        + "@XmlElement public void setA(String x) { a = x; } }", "only supported on getters"),
                c("jakarta unbound type", JI + "class U { public String x; }\n@XmlRootElement public class T { public U u; }", "is not bindable"),
                c("jakarta enum constant native", JI + "enum E { @io.github.xmlith.binding.annotation.XmlEnumName(\"a\") A }\n"
                        + "@XmlRootElement public class T { public E e; }", "not supported on an enum constant"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void invalidMappingIsACompileError(String name, String source, String expected, @TempDir Path dir) throws Exception {
        Compile.Result r = Compile.run(dir, Map.of("T.java", source));
        assertFalse(r.success(), name + ": must not compile");
        assertTrue(r.errors().stream().anyMatch(e -> e.contains(expected)), name + ": expected '" + expected + "' in " + r.errors());
        assertTrue(r.errors().stream().filter(e -> e.contains("[xmlith-binding]")).allMatch(e -> e.startsWith("T.java:")),
                name + ": every binding error is located in the source: " + r.errors());
        assertFalse(r.generatedFiles().contains("TXmlCodec.java"), name + ": no codec generated for an invalid type");
    }

    /** Legacy javax.xml.bind annotations are rejected (a stand-in annotation type with the legacy name is compiled). */
    @org.junit.jupiter.api.Test
    void legacyJaxbAnnotationsAreRejected(@TempDir Path dir) throws Exception {
        Compile.Result r = Compile.run(dir, Map.of("javax/xml/bind/annotation/XmlElement.java",
                "package javax.xml.bind.annotation;\n@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)\n"
                        + "public @interface XmlElement {}\n",
                "T.java", NI + "@XmlBound public record T(String a) { @javax.xml.bind.annotation.XmlElement public static int X = 0; }",
                "U.java", JI + "@XmlRootElement public class U { @javax.xml.bind.annotation.XmlElement public String a; }"));
        assertFalse(r.success());
        assertTrue(r.errors().stream().anyMatch(e -> e.startsWith("U.java:") && e.contains("legacy javax.xml.bind annotations")), r.errors().toString());
    }

    @org.junit.jupiter.api.Test
    void diagnosticsAreDeterministic(@TempDir Path dir) throws Exception {
        String src = NI + "@XmlBound public class T { public String a; @XmlChild private String b; public Map<String,String> m; }";
        Compile.Result a = Compile.run(dir.resolve("a"), Map.of("T.java", src));
        Compile.Result b = Compile.run(dir.resolve("b"), Map.of("T.java", src));
        assertEquals(a.errors(), b.errors());
        assertTrue(a.errors().size() >= 3, a.errors().toString());
    }
}
