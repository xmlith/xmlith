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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import javax.xml.validation.Schema;
import org.junit.jupiter.api.Test;

/**
 * Feature-by-feature semantic equivalence of the native profile with the JDK provider. Every
 * case: native compiles ⇒ JDK compiles; per instance native VALID ⇔ JDK VALID; native INVALID ⇒ JDK INVALID; native
 * REFUSED only where the case marks the instance with a leading '?'.
 */
class NativeDifferentialTest {
    static final String H = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' targetNamespace='urn:t' "
            + "elementFormDefault='qualified'>";
    static final String E = "</xs:schema>";
    static final String NS = " xmlns='urn:t' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'";

    static final List<String> FAILURES = new ArrayList<>();

    /** A simple-typed root element 'v' of the given type definition. */
    static String simple(String restriction) {
        return H + "<xs:element name='v'><xs:simpleType>" + restriction + "</xs:simpleType></xs:element>" + E;
    }

    static String v(String value) {
        return "<v" + NS + ">" + value + "</v>";
    }

    static int cases;

    /** Runs one schema against instances; returns the number of instances checked. */
    static void check(String xsd, String... docs) {
        Schema ref = Oracle.jdk(xsd);
        StringBuilder why = new StringBuilder();
        RecordSchema nat = Oracle.nativeOrNull(xsd, why);
        if (nat != null && ref == null) {
            fail("native accepted a schema the JDK rejects:\n" + xsd);
        }
        if (nat == null) {
            fail("native rejected a schema expected in profile: " + why + "\n" + xsd);
        }
        for (String d0 : docs) {
            boolean mayRefuse = d0.startsWith("?");
            String d = mayRefuse ? d0.substring(1) : d0;
            boolean j = Oracle.jdkValid(ref, d);
            Oracle.Verdict n = Oracle.nativeVerdict(nat, d);
            cases++;
            if (n == Oracle.Verdict.REFUSED) {
                assertTrue(mayRefuse, "unexpected refusal for " + d + " in\n" + xsd);
                continue;
            }
            assertEquals(j ? Oracle.Verdict.VALID : Oracle.Verdict.INVALID, n, "native/JDK disagree on " + d + "\nschema: " + xsd);
        }
    }

    /** The schema must be rejected natively (any code) and the expected code must be among the diagnostics. */
    static void rejected(String xsd, io.github.xmlith.XmlErrorCode code) {
        SchemaException e = org.junit.jupiter.api.Assertions.assertThrows(SchemaException.class,
                () -> RecordSchema.compile(SchemaSource.bytes(xsd.getBytes(java.nio.charset.StandardCharsets.UTF_8), "t.xsd")));
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.code() == code), "expected " + code + " got " + e.diagnostics() + "\n" + xsd);
    }

    @Test
    void stringFamilyAndWhitespace() {
        check(simple("<xs:restriction base='xs:string'><xs:minLength value='2'/><xs:maxLength value='4'/></xs:restriction>"),
                v("ab"), v("abcd"), v("a"), v("abcde"), v(" ab "), v("&#x10000;a"), "?" + v("&#x10000;abc"), v("é"));
        check(simple("<xs:restriction base='xs:token'><xs:length value='3'/></xs:restriction>"), v("abc"), v("  abc  "), v("a b"), v("a  b"),
                v("a\tb"), v("abcd"), v(""));
        check(simple("<xs:restriction base='xs:normalizedString'><xs:length value='3'/></xs:restriction>"), v("a\tb"), v(" a "), v("ab"));
        check(simple("<xs:restriction base='xs:token'><xs:enumeration value='A B'/><xs:enumeration value='C'/></xs:restriction>"),
                v("A B"), v(" A   B "), v("C"), v("c"), v("AB"), v(""));
        check(simple("<xs:restriction base='xs:string'><xs:enumeration value=' x '/></xs:restriction>"), v(" x "), v("x"));
        // (fuzz seed 186909): enumeration literals are normalized by the base type, not by the derived whiteSpace facet
        check(simple("<xs:restriction base='xs:normalizedString'><xs:whiteSpace value='collapse'/><xs:enumeration value='x y'/>"
                + "<xs:enumeration value='  '/><xs:enumeration value=' z '/></xs:restriction>"), v("  "), v(""), v("x y"), v(" x  y "), v("z"), v(" z "));
        check(simple("<xs:restriction base='xs:string'><xs:whiteSpace value='replace'/><xs:enumeration value='a&#9;b'/></xs:restriction>"),
                v("a b"), v("a&#9;b"));
        check(simple("<xs:restriction base='xs:string'><xs:whiteSpace value='collapse'/><xs:maxLength value='3'/></xs:restriction>"),
                v("  abc  "), v("a  b"), v("abcd"));
        check(simple("<xs:restriction base='xs:language'/>"), v("en"), v("en-US"), v("x-private-1"), v("toolongtag"), v("en-"), v("1en"),
                v("en-123456789"), v(""), v(" de-CH "));
        check(simple("<xs:restriction base='xs:NCName'/>"), v("abc"), v("_a.b-c"), v("a:b"), v("1a"), v(""), v("a b"), "?" + v("é"));
        check(simple("<xs:restriction base='xs:Name'/>"), v("a:b"), v(":a"), v("-a"), v("a1"));
        check(simple("<xs:restriction base='xs:NMTOKEN'/>"), v("-a1:"), v("12"), v("a b"), v(""), v(" x "));
        check(H + "<xs:element name='v' type='xs:string'/>" + E, v(""), v("<![CDATA[x]]>y<!--c-->z"), "<v" + NS + "/>", "<v" + NS + "><a/></v>");
    }

    @Test
    void booleanAndDecimalFamily() {
        check(H + "<xs:element name='v' type='xs:boolean'/>" + E, v("true"), v("false"), v("1"), v("0"), v(" true "), v("TRUE"), v("yes"), v(""));
        check(H + "<xs:element name='v' type='xs:decimal'/>" + E, v("1"), v("-1.5"), v("+.5"), v("1."), v("."), v("1e3"), v("--1"), v(" 2.50 "),
                v("0012.3400"), v(""), v("1 2"), v("١"));
        check(H + "<xs:element name='v' type='xs:integer'/>" + E, v("12"), v("-0"), v("+7"), v("1.0"), v("1."), v("99999999999999999999999"));
        for (String t : new String[] {"long", "int", "short", "byte", "unsignedLong", "unsignedInt", "unsignedShort", "unsignedByte",
                "positiveInteger", "negativeInteger", "nonNegativeInteger", "nonPositiveInteger"}) {
            check(H + "<xs:element name='v' type='xs:" + t + "'/>" + E, v("0"), v("1"), v("-1"), v("127"), v("128"), v("-129"), v("255"), v("256"),
                    v("32767"), v("32768"), v("-32769"), v("65535"), v("65536"), v("2147483647"), v("2147483648"), v("-2147483649"),
                    v("4294967295"), v("4294967296"), v("9223372036854775807"), v("9223372036854775808"), v("-9223372036854775809"),
                    v("18446744073709551615"), v("18446744073709551616"), v("+0"), v("-0"), v("1.0"));
        }
        check(simple("<xs:restriction base='xs:decimal'><xs:totalDigits value='5'/><xs:fractionDigits value='2'/></xs:restriction>"),
                v("123.45"), v("1234.5"), v("123.456"), v("123.450"), v("0.05"), v("000123.45"), v("12345"), v("123456"), v("0.001"), v("0"),
                v("-999.99"), v("1200"));
        check(simple("<xs:restriction base='xs:decimal'><xs:totalDigits value='2'/></xs:restriction>"), v("0.05"), v("0.005"), v("99"), v("100"),
                v("1.5"), v("10"), v("0.10"));
        check(simple("<xs:restriction base='xs:decimal'><xs:minExclusive value='0'/><xs:maxInclusive value='10.5'/></xs:restriction>"),
                v("0"), v("0.0000001"), v("10.5"), v("10.50"), v("10.51"), v("-1"), v("-0"));
        check(simple("<xs:restriction base='xs:int'><xs:minInclusive value='-5'/><xs:maxExclusive value='5'/></xs:restriction>"),
                v("-5"), v("-6"), v("4"), v("5"));
        check(simple("<xs:restriction base='xs:decimal'><xs:enumeration value='1.0'/><xs:enumeration value='-2'/></xs:restriction>"),
                v("1"), v("1.00"), v("+1"), v("-2.0"), v("2"), v("01.0"));
        check(simple("<xs:restriction base='xs:integer'><xs:maxInclusive value='100000000000000000000'/></xs:restriction>"),
                v("100000000000000000000"), v("100000000000000000001"), v("-100000000000000000000000"));
    }

    @Test
    void floatAndDouble() {
        for (String t : new String[] {"float", "double"}) {
            check(H + "<xs:element name='v' type='xs:" + t + "'/>" + E, v("1"), v("1.5"), v("-1E4"), v("1e-5"), v(".5e1"), v("1."), v("INF"),
                    v("-INF"), v("NaN"), v("+INF"), v("inf"), v("nan"), v("1e"), v("e1"), v("1e400"), v("-1e400"), v("1e-400"), v("0x1p3"), v("1d"),
                    v(" 2.5 "), v(""), v("+1.5E+3"), v("1.e5"), v(".e5"));
            check(simple("<xs:restriction base='xs:" + t + "'><xs:minInclusive value='0'/><xs:maxExclusive value='1'/></xs:restriction>"),
                    v("0"), v("-0"), v("0.5"), v("1"), v("0.99999"), v("NaN"), v("INF"), v("-1e-50"));
            check(simple("<xs:restriction base='xs:" + t + "'><xs:enumeration value='1.5'/><xs:enumeration value='NaN'/>"
                    + "<xs:enumeration value='0'/></xs:restriction>"), v("1.5"), v("15e-1"), v("NaN"), v("0"), v("-0"), v("2"));
        }
    }

    @Test
    void dateAndTime() {
        check(H + "<xs:element name='v' type='xs:date'/>" + E, v("2024-02-29"), v("2023-02-29"), v("2023-04-31"), v("2023-13-01"),
                v("0000-01-01"), v("0001-01-01"), v("10000-01-01"), v("01000-01-01"), v("999-01-01"), v("2024-01-01Z"), v("2024-01-01+14:00"),
                v("2024-01-01+14:01"), v("2024-01-01-05:30"), v("2024-1-01"), v("2024-01-01T00:00:00"), "?" + v("-0001-01-01"), v(" 2024-01-01 "),
                v("1900-02-29"), v("2000-02-29"), v("2024-01-01+15:00"), v("2024-01-01+05:60"), v("2024-01-01+5:00"));
        check(H + "<xs:element name='v' type='xs:dateTime'/>" + E, v("2024-01-01T00:00:00"), v("2024-01-01T23:59:59.999Z"),
                v("2024-01-01T24:00:00"), v("2024-01-01T24:00:01"), v("2024-01-01T24:00:00.0"), v("2024-01-01T25:00:00"),
                v("2024-01-01T12:60:00"), v("2024-01-01T12:00:60"), v("2024-01-01T12:00"), v("2024-01-01T12:00:00."), v("2024-01-01 12:00:00"),
                v("2024-01-01T12:00:00+01:00"), v("2024-01-01T12:00:00.123456789012Z"));
        check(H + "<xs:element name='v' type='xs:time'/>" + E, v("00:00:00"), v("24:00:00"), v("23:59:59.5"), v("12:00:00Z"), v("12:00"),
                v("1:00:00"), v("12:00:00-14:00"));
    }

    @Test
    void contentModels() {
        String seq = H + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='a' type='xs:int'/>"
                + "<xs:element name='b' minOccurs='0' maxOccurs='3' type='xs:string'/><xs:choice minOccurs='1' maxOccurs='2'>"
                + "<xs:element name='c' type='xs:string'/><xs:sequence><xs:element name='d' type='xs:string'/>"
                + "<xs:element name='e' type='xs:string' minOccurs='0'/></xs:sequence></xs:choice></xs:sequence></xs:complexType></xs:element>" + E;
        String[] docs = {"<r" + NS + "><a>1</a><c/></r>", "<r" + NS + "><a>1</a><b/><b/><b/><c/><d/></r>", "<r" + NS + "><a>1</a><b/><b/><b/><b/><c/></r>",
            "<r" + NS + "><a>1</a></r>", "<r" + NS + "><c/></r>", "<r" + NS + "><a>1</a><d/><e/><d/></r>", "<r" + NS + "><a>1</a><d/><e/><e/></r>",
            "<r" + NS + "><a>1</a><c/><c/><c/></r>", "<r" + NS + "><a>1</a><c/>x</r>", "<r" + NS + ">  <a>1</a>\n<c/> </r>", "<r" + NS + "><a>1</a><x/></r>",
            "<r" + NS + "><a>1</a><c/><b/></r>", "<r xmlns='urn:other'><a>1</a><c/></r>", "<r" + NS + "><a xmlns=''>1</a><c/></r>"};
        check(seq, docs);
        String counts = H + "<xs:element name='r'><xs:complexType><xs:sequence minOccurs='2' maxOccurs='3'><xs:element name='a'/>"
                + "<xs:element name='b' minOccurs='0'/></xs:sequence></xs:complexType></xs:element>" + E;
        check(counts.replace("<xs:element name='a'/>", "<xs:element name='a' type='xs:string'/>").replace("<xs:element name='b' minOccurs='0'/>",
                "<xs:element name='b' minOccurs='0' type='xs:string'/>"), "<r" + NS + "><a/></r>", "<r" + NS + "><a/><a/></r>", "<r" + NS + "><a/><b/><a/></r>",
                "<r" + NS + "><a/><a/><a/></r>", "<r" + NS + "><a/><a/><a/><a/></r>", "<r" + NS + "><a/><b/><b/></r>");
        String huge = H + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='a' type='xs:int' minOccurs='3' maxOccurs='2147483647'/>"
                + "<xs:element name='b' type='xs:int' minOccurs='0'/></xs:sequence></xs:complexType></xs:element>" + E;
        check(huge, "<r" + NS + "><a>1</a><a>1</a></r>", "<r" + NS + "><a>1</a><a>1</a><a>1</a><b>2</b></r>", "<r" + NS + ">" + "<a>1</a>".repeat(500) + "</r>");
        // (fuzz seeds 328892, 614210): empty-only choice branches are refused (OD-V05), never judged
        rejected(H + "<xs:element name='r'><xs:complexType><xs:choice><xs:choice><xs:element name='e' type='xs:decimal'/></xs:choice>"
                + "<xs:sequence maxOccurs='3'><xs:element name='b' minOccurs='0' maxOccurs='0' type='xs:decimal'/></xs:sequence></xs:choice>"
                + "</xs:complexType></xs:element>" + E, io.github.xmlith.XmlErrorCode.SCHEMA_UNSUPPORTED);
        rejected(H + "<xs:element name='r'><xs:complexType><xs:choice><xs:sequence><xs:element name='a' type='xs:int' minOccurs='2' maxOccurs='unbounded'/>"
                + "</xs:sequence><xs:choice maxOccurs='3'><xs:sequence/></xs:choice><xs:element name='d' type='xs:int' maxOccurs='2'/></xs:choice>"
                + "</xs:complexType></xs:element>" + E, io.github.xmlith.XmlErrorCode.SCHEMA_UNSUPPORTED);
        check(H + "<xs:element name='r'><xs:complexType><xs:choice><xs:choice><xs:sequence/></xs:choice></xs:choice></xs:complexType></xs:element>" + E,
                "<r" + NS + "/>", "<r" + NS + "><a/></r>");
        check(H + "<xs:element name='r'><xs:complexType><xs:sequence><xs:sequence/><xs:element name='a' type='xs:int'/><xs:choice minOccurs='0'/></xs:sequence>"
                + "</xs:complexType></xs:element>" + E, "<r" + NS + "><a>1</a></r>", "<r" + NS + "/>");
        check(H + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='a' type='xs:int' minOccurs='0' maxOccurs='0'/><xs:element name='b' type='xs:int'/>"
                + "</xs:sequence></xs:complexType></xs:element>" + E, "<r" + NS + "><b>1</b></r>", "<r" + NS + "><a>1</a><b>1</b></r>", "<r" + NS + "/>");
        // fuzz seed 332511: a maxOccurs=0 particle is absent, not an empty branch
        check(H + "<xs:element name='r'><xs:complexType><xs:choice minOccurs='3' maxOccurs='3'><xs:element name='a' type='xs:int' minOccurs='0' "
                + "maxOccurs='0'/><xs:element name='c' type='xs:int'/></xs:choice></xs:complexType></xs:element>" + E, "<r" + NS + "><c>1</c></r>",
                "<r" + NS + "><c>1</c><c>1</c><c>1</c></r>", "<r" + NS + "/>");
        String all = H + "<xs:element name='r'><xs:complexType><xs:all><xs:element name='a' type='xs:int'/><xs:element name='b' type='xs:int' minOccurs='0'/>"
                + "<xs:element name='c' type='xs:int'/></xs:all></xs:complexType></xs:element>" + E;
        check(all, "<r" + NS + "><a>1</a><c>1</c></r>", "<r" + NS + "><c>1</c><b>1</b><a>1</a></r>", "<r" + NS + "><a>1</a></r>",
                "<r" + NS + "><a>1</a><a>1</a><c>1</c></r>", "<r" + NS + "/>");
        check(all.replace("<xs:all>", "<xs:all minOccurs='0'>"), "<r" + NS + "/>", "<r" + NS + "><b>1</b></r>", "<r" + NS + "><a>1</a><c>1</c></r>");
        String empty = H + "<xs:element name='r'><xs:complexType><xs:attribute name='x' type='xs:int'/></xs:complexType></xs:element>" + E;
        check(empty, "<r" + NS + "/>", "<r" + NS + "></r>", "<r" + NS + "> </r>", "<r" + NS + ">a</r>", "<r" + NS + "><!--c--></r>", "<r" + NS + "><a/></r>");
        String mixed = H + "<xs:element name='r'><xs:complexType mixed='true'><xs:sequence><xs:element name='b' type='xs:int' minOccurs='0'/>"
                + "</xs:sequence></xs:complexType></xs:element>" + E;
        check(mixed, "<r" + NS + ">text<b>1</b>more</r>", "<r" + NS + ">only text</r>", "<r" + NS + "><b>1</b><b>2</b></r>", "<r" + NS + "><b>x</b></r>");
        String rec = H + "<xs:element name='n' type='t:N'/><xs:complexType name='N'><xs:sequence><xs:element name='n' type='t:N' minOccurs='0' maxOccurs='2'/>"
                + "</xs:sequence><xs:attribute name='d' type='xs:int' use='required'/></xs:complexType>" + E;
        check(rec, "<n" + NS + " d='1'><n d='2'><n d='3'/></n><n d='4'/></n>", "<n" + NS + " d='1'><n/></n>", "<n" + NS + " d='1'><n d='2'/><n d='2'/><n d='2'/></n>");
    }

    @Test
    void attributesNilTypeAndValueConstraints() {
        String x = H + "<xs:element name='r'><xs:complexType><xs:sequence>"
                + "<xs:element name='n' type='xs:int' nillable='true' minOccurs='0'/>"
                + "<xs:element name='f' type='xs:decimal' fixed='1.5' minOccurs='0'/>"
                + "<xs:element name='d' type='xs:int' default='7' minOccurs='0'/>"
                + "<xs:element name='s' type='xs:token' fixed='a b' minOccurs='0'/>"
                + "</xs:sequence><xs:attribute name='req' type='xs:int' use='required'/><xs:attribute name='opt' type='xs:boolean'/>"
                + "<xs:attribute name='fx' type='xs:decimal' fixed='2'/><xs:attribute name='df' type='xs:token' default='z'/>"
                + "<xs:attribute name='no' type='xs:int' use='prohibited'/><xs:attribute name='q' form='qualified' type='xs:int'/>"
                + "</xs:complexType></xs:element>" + E;
        String r = "<r" + NS + " req='1'";
        check(x, r + "/>", "<r" + NS + "/>", r + " opt='true' fx='2.00' df='q'/>", r + " fx='3'/>", r + " no='1'/>", r + " zz='1'/>",
                r + " opt='maybe'/>", r + " t:q='1' xmlns:t='urn:t'/>", r + " q='1'/>",
                r + "><n xsi:nil='true'/></r>", r + "><n xsi:nil='1'></n></r>", r + "><n xsi:nil='true'>1</n></r>", r + "><n xsi:nil='true'> </n></r>",
                r + "><n xsi:nil='false'>1</n></r>", r + "><n xsi:nil='false'/></r>", r + "><n xsi:nil='maybe'>1</n></r>",
                r + "><f>1.50</f></r>", r + "><f/></r>", r + "><f>2</f></r>", r + "><f xsi:nil='true'/></r>", r + "><d/></r>", r + "><d>x</d></r>",
                r + "><s>  a   b </s></r>", r + "><s>ab</s></r>", r + "><s/></r>",
                r + "><n xsi:type='xs:int' xmlns:xs='http://www.w3.org/2001/XMLSchema'>1</n></r>",
                "?" + r + "><n xsi:type='xs:long' xmlns:xs='http://www.w3.org/2001/XMLSchema'>1</n></r>",
                r + " xsi:foo='1'/>", r + " xsi:schemaLocation='urn:t x.xsd'/>");
    }

    @Test
    void derivationGroupsAndNamespaces() {
        String d = H + "<xs:complexType name='B'><xs:sequence><xs:element name='a' type='xs:int'/></xs:sequence>"
                + "<xs:attribute name='x' type='xs:int'/></xs:complexType>"
                + "<xs:complexType name='D'><xs:complexContent><xs:extension base='t:B'><xs:sequence><xs:element name='b' type='xs:int'/>"
                + "</xs:sequence><xs:attribute name='y' type='xs:int' use='required'/></xs:extension></xs:complexContent></xs:complexType>"
                + "<xs:complexType name='S'><xs:simpleContent><xs:extension base='t:Price'><xs:attribute name='cur' type='xs:token'/>"
                + "</xs:extension></xs:simpleContent></xs:complexType>"
                + "<xs:simpleType name='Price'><xs:restriction base='t:Base'><xs:maxInclusive value='100'/></xs:restriction></xs:simpleType>"
                + "<xs:simpleType name='Base'><xs:restriction base='xs:decimal'><xs:fractionDigits value='2'/><xs:minInclusive value='0'/></xs:restriction></xs:simpleType>"
                + "<xs:group name='G'><xs:sequence><xs:element name='g1' type='xs:int'/><xs:element name='g2' type='xs:int' minOccurs='0'/></xs:sequence></xs:group>"
                + "<xs:attributeGroup name='AG'><xs:attribute name='ag' type='xs:int' use='required'/></xs:attributeGroup>"
                + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='d' type='t:D'/><xs:element name='p' type='t:S' maxOccurs='3'/>"
                + "<xs:group ref='t:G' maxOccurs='2'/></xs:sequence><xs:attributeGroup ref='t:AG'/></xs:complexType></xs:element>" + E;
        String r = "<r" + NS + " ag='1'>";
        String dd = "<d y='1'><a>1</a><b>2</b></d>";
        check(d, r + dd + "<p>1.5</p><g1>1</g1></r>", r + dd + "<p cur='EUR'>100</p><g1>1</g1><g2>2</g2><g1>3</g1></r>",
                r + "<d><a>1</a><b>2</b></d><p>1</p><g1>1</g1></r>", r + "<d y='1'><b>2</b></d><p>1</p><g1>1</g1></r>",
                r + dd + "<p>100.01</p><g1>1</g1></r>", r + dd + "<p>1.555</p><g1>1</g1></r>", r + dd + "<p>-1</p><g1>1</g1></r>",
                r + dd + "<p>1</p><g1>1</g1><g1>1</g1><g1>1</g1></r>", "<r" + NS + ">" + dd + "<p>1</p><g1>1</g1></r>", r + dd + "<p><x/></p><g1>1</g1></r>");
        String unq = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' targetNamespace='urn:t'>"
                + "<xs:element name='r'><xs:complexType><xs:sequence><xs:element name='a' type='xs:int'/></xs:sequence>"
                + "<xs:attribute name='x' type='xs:int'/></xs:complexType></xs:element>" + E;
        check(unq, "<t:r xmlns:t='urn:t' x='1'><a>1</a></t:r>", "<t:r xmlns:t='urn:t'><t:a>1</t:a></t:r>", "<r xmlns='urn:t'><a>1</a></r>",
                "<r xmlns='urn:t'><a xmlns=''>1</a></r>");
        String noNs = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='r' type='xs:int'/>" + E;
        check(noNs, "<r>1</r>", "<r xmlns='urn:t'>1</r>", "<p:r xmlns:p='urn:x'>1</p:r>");
    }

    @Test
    void p4SchemasCompileNatively() throws Exception {
        for (String s : new String[] {"tx", "orders", "attr", "nest"}) {
            java.nio.file.Path p = java.nio.file.Path.of("../xmlith-benchmarks/src/main/resources/p4/" + s + ".xsd");
            RecordSchema r = RecordSchema.compile(SchemaSource.path(p));
            assertNotNull(r.describe());
            assertTrue(!r.globalElements().isEmpty());
            assertEquals(r.describe(), RecordSchema.compile(SchemaSource.path(p)).describe(), "deterministic describe()");
        }
    }

    /** W3C XSD suite findings (each case failed before the fix). */
    @Test
    void w3cSuiteRegressions() {
        String x = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' targetNamespace='urn:t' "
                + "elementFormDefault='qualified' id='s1'%s>%s</xs:schema>";
        // id on any schema element, collapsed NCName/QName attribute values, xml:lang, annotations with source
        check(String.format(x, " xml:lang='en-GB'", "<xs:annotation id='a1'><xs:documentation source='urn:d' xml:lang='en'>d</xs:documentation>"
                + "</xs:annotation><xs:element name=' v ' type=' xs:int ' id='e1'/>"), v("1"), v("x"));
        // a new bound only has to be a value of the base type; bounds of one step are related
        check(simple("<xs:restriction base='xs:positiveInteger'><xs:maxExclusive value='1'/></xs:restriction>"), v("1"), v("0"));
        check(H + "<xs:simpleType name='b'><xs:restriction base='xs:integer'><xs:minInclusive value='5'/></xs:restriction></xs:simpleType>"
                + "<xs:element name='v'><xs:simpleType><xs:restriction base='t:b'><xs:maxExclusive value='5'/></xs:restriction></xs:simpleType>"
                + "</xs:element>" + E, v("5"), v("4"));
        check(simple("<xs:restriction base='xs:integer'><xs:minExclusive value='5'/><xs:maxExclusive value='5'/></xs:restriction>"), v("5"));
        // xsi:nil (any value) on a non-nillable element is invalid (incorrect acceptance)
        String nn = H + "<xs:element name='v' type='xs:string'/>" + E;
        check(nn, "<v" + NS + " xsi:nil='false'>a</v>", "<v" + NS + " xsi:nil='true'/>", "<v" + NS + " xsi:nil=' 0 '>a</v>", v("a"));
        // validation of an undeclared root by xsi:type is refused, never reported invalid
        String tt = H + "<xs:complexType name='T'><xs:sequence><xs:element name='a' type='xs:string'/></xs:sequence></xs:complexType>"
                + "<xs:element name='v' type='xs:int'/>" + E;
        RecordSchema nat = Oracle.nativeOrNull(tt, new StringBuilder());
        assertEquals(Oracle.Verdict.REFUSED, Oracle.nativeVerdict(nat, "<w" + NS + " xsi:type='T'><a>x</a></w>"));
        io.github.xmlith.XmlErrorCode inv = io.github.xmlith.XmlErrorCode.SCHEMA_INVALID;
        String[] invalid = {
            // attributes in the XML Schema namespace (incorrect acceptance)
            H + "<xs:attribute name='a' xs:type='xs:string'/>" + E,
            // xml:lang must be an xs:language (incorrect acceptance)
            H + "<xs:annotation><xs:documentation xml:lang=''/></xs:annotation>" + E,
            H + "<xs:annotation><xs:documentation xml:lang=' '/></xs:annotation>" + E,
            H.replace("elementFormDefault", "xml:lang='toolonglang' elementFormDefault") + "<xs:element name='v' type='xs:int'/>" + E,
            H + "<xs:annotation><xs:documentation foo='1'/></xs:annotation>" + E,
            // documentation/appinfo allow only source
            H + "<xs:annotation><xs:appinfo foo='1'/></xs:annotation>" + E,
            // ids are NCNames, unique per document
            H + "<xs:element name='v' type='xs:int' id='1x'/>" + E,
            H + "<xs:element name='v' type='xs:int' id='d'/><xs:element name='w' type='xs:int' id='d'/>" + E,
            // bounds of one step
            simple("<xs:restriction base='xs:integer'><xs:minInclusive value='5'/><xs:maxExclusive value='5'/></xs:restriction>"),
            simple("<xs:restriction base='xs:positiveInteger'><xs:maxExclusive value='0'/></xs:restriction>"),
        };
        // lax xml:* attributes elsewhere are not assessed by the reference: accepted
        check(H + "<xs:element name='v' type='xs:int' xml:lang='toolonglang' xml:space='keep'/>" + E, v("1"));
        for (String xsd : invalid) {
            assertTrue(Oracle.jdk(xsd) == null, "the reference must reject:\n" + xsd);
            rejected(xsd, inv);
        }
        io.github.xmlith.XmlErrorCode uns = io.github.xmlith.XmlErrorCode.SCHEMA_UNSUPPORTED;
        rejected(H.replace("elementFormDefault", "finalDefault='#all' elementFormDefault") + "<xs:element name='v' type='xs:int'/>" + E, uns);
        rejected(H.replace("elementFormDefault", "blockDefault='#all' elementFormDefault") + "<xs:element name='v' type='xs:int'/>" + E, uns);
        rejected(H + "<xs:complexType name='S'><xs:simpleContent><xs:extension base='xs:string'/></xs:simpleContent></xs:complexType>"
                + "<xs:complexType name='C'><xs:complexContent><xs:extension base='t:S'/></xs:complexContent></xs:complexType>"
                + "<xs:element name='v' type='t:C'/>" + E, uns);
    }

    @Test
    void rejections() {
        io.github.xmlith.XmlErrorCode inv = io.github.xmlith.XmlErrorCode.SCHEMA_INVALID;
        io.github.xmlith.XmlErrorCode uns = io.github.xmlith.XmlErrorCode.SCHEMA_UNSUPPORTED;
        io.github.xmlith.XmlErrorCode glob = io.github.xmlith.XmlErrorCode.SCHEMA_NATIVE_REQUIRES_DOCUMENT;
        io.github.xmlith.XmlErrorCode nd = io.github.xmlith.XmlErrorCode.SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC;
        String el = "<xs:element name='r'><xs:complexType>";
        rejected(H + el + "<xs:sequence><xs:element name='a' type='xs:ID'/></xs:sequence></xs:complexType></xs:element>" + E, glob);
        rejected(H + el + "<xs:sequence><xs:element name='a' type='xs:int' maxOccurs='9'/></xs:sequence></xs:complexType>"
                + "<xs:key name='k'><xs:selector xpath='t:a'/><xs:field xpath='.'/></xs:key></xs:element>" + E, glob);
        rejected(H + "<xs:simpleType name='M'><xs:restriction base='xs:IDREF'/></xs:simpleType>" + E, glob);
        rejected(H + el + "<xs:sequence><xs:any/></xs:sequence></xs:complexType></xs:element>" + E, uns);
        rejected(simple("<xs:restriction base='xs:string'><xs:pattern value='[a-z]+'/></xs:restriction>"), uns);
        rejected(H + "<xs:simpleType name='L'><xs:list itemType='xs:int'/></xs:simpleType>" + E, uns);
        rejected(H + "<xs:element name='r'/>" + E, uns);
        rejected(H + "<xs:element name='r' type='xs:anyURI'/>" + E, uns);
        rejected(H + "<xs:element name='r' type='xs:int' substitutionGroup='t:x'/>" + E, uns);
        rejected(H + el + "<xs:sequence><xs:element name='a' type='xs:int' minOccurs='0'/><xs:element name='a' type='xs:int'/></xs:sequence>"
                + "</xs:complexType></xs:element>" + E, nd);
        rejected(H + el + "<xs:choice><xs:element name='a' type='xs:int'/><xs:sequence><xs:element name='a' type='xs:int'/>"
                + "<xs:element name='b' type='xs:int'/></xs:sequence></xs:choice></xs:complexType></xs:element>" + E, nd);
        rejected(H + el + "<xs:sequence maxOccurs='2'><xs:element name='a' type='xs:int' maxOccurs='2'/></xs:sequence></xs:complexType></xs:element>" + E, nd);
        rejected(H + el + "<xs:sequence maxOccurs='unbounded'><xs:element name='a' type='xs:int' minOccurs='0'/></xs:sequence></xs:complexType></xs:element>" + E, uns);
        rejected(H + el + "<xs:sequence><xs:element name='a' type='xs:int'/><xs:element name='a' type='xs:string'/></xs:sequence>"
                + "</xs:complexType></xs:element>" + E, inv);
        rejected(simple("<xs:restriction base='xs:int'><xs:maxLength value='3'/></xs:restriction>"), inv);
        rejected(simple("<xs:restriction base='xs:int'><xs:minInclusive value='5'/><xs:maxInclusive value='4'/></xs:restriction>"), inv);
        rejected(simple("<xs:restriction base='xs:byte'><xs:maxInclusive value='200'/></xs:restriction>"), inv);
        rejected(simple("<xs:restriction base='xs:integer'><xs:fractionDigits value='1'/></xs:restriction>"), inv);
        rejected(simple("<xs:restriction base='xs:decimal'><xs:totalDigits value='2'/><xs:fractionDigits value='3'/></xs:restriction>"), inv);
        rejected(simple("<xs:restriction base='xs:token'><xs:whiteSpace value='preserve'/></xs:restriction>"), inv);
        rejected(simple("<xs:restriction base='xs:int'><xs:enumeration value='x'/></xs:restriction>"), inv);
        rejected(H + "<xs:element name='r' type='xs:int' default='x'/>" + E, inv);
        rejected(H + "<xs:element name='r' type='t:Missing'/>" + E, inv);
        rejected(H + "<xs:element name='r' type='xs:int'/><xs:element name='r' type='xs:int'/>" + E, inv);
        rejected(H + "<xs:element name='r' type='xs:int' minOccurs='1'/>" + E, inv);
        rejected(H + "<xs:complexType name='A'><xs:complexContent><xs:extension base='t:A'/></xs:complexContent></xs:complexType>" + E, inv);
        rejected(H + "<xs:group name='G'><xs:sequence><xs:group ref='t:G'/></xs:sequence></xs:group>" + E, inv);
        rejected(H + el + "<xs:sequence><xs:element name='a' type='xs:int'/></xs:sequence></xs:complexType></xs:element>x" + E, inv);
        rejected(H + "<xs:element name='r' type='xs:int'><xs:annotation/><xs:annotation/></xs:element>" + E, inv);
        rejected(H + "<xs:element name='r' type='u:int' xmlns:u='urn:u'/>" + E, inv);
        rejected(H + el + "<xs:attribute name='a' type='xs:int'/><xs:sequence/></xs:complexType></xs:element>" + E, inv);
        rejected(H + el + "<xs:sequence><xs:element name='a' type='xs:int' maxOccurs='2147483648'/></xs:sequence></xs:complexType></xs:element>" + E, uns);
        rejected(H + el + "<xs:sequence><xs:all><xs:element name='a' type='xs:int'/></xs:all></xs:sequence></xs:complexType></xs:element>" + E, inv);
    }
}
