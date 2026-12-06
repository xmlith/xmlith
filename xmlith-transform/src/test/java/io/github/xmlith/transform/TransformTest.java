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
package io.github.xmlith.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;

/** Output formats and record contracts of the transform DSL, executed directly (no publication layer). */
class TransformTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.of("t", "urn:t", "xsi", "http://www.w3.org/2001/XMLSchema-instance");

    record Out(String text, TransformStats stats) {
    }

    static Out run(TransformPlan p, String xml) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (XmlCursor c = E.open(XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)))) {
            TransformStats s = p.execute(c, Bindings.none(), null, bo, 1L << 30);
            return new Out(bo.toString(StandardCharsets.UTF_8), s);
        }
    }

    static XmlErrorCode fails(TransformPlan p, String xml) {
        return assertThrows(XmlException.class, () -> run(p, xml)).code();
    }

    static final String DOC = "<r xmlns:t='urn:t' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'>"
            + "<t:o id='1' st='open'><t:n>A &amp; \"B\"</t:n><t:amt> 0050.10 </t:amt><t:q>3</t:q><t:tag>x</t:tag><t:tag>y</t:tag>"
            + "<t:l sku='s1' qty='2'><t:p>1.25</t:p></t:l><t:l sku='s2' qty='3'><t:p>2</t:p><t:d xsi:nil='true'/></t:l></t:o>"
            + "<t:o id='2' st='shut'><t:n>line sep\ttab</t:n><t:amt>-0.00</t:amt><t:q>7</t:q></t:o>"
            + "</r>";

    static RecordTransform orders() {
        return Transform.records("/r/t:o", NS)
                .required("id", "@id", FieldType.LONG)
                .field("name", "t:n", FieldType.STRING)
                .required("amount", "t:amt", FieldType.DECIMAL)
                .field(FieldSpec.of("tags", "t:tag", FieldType.STRING).many(5))
                .group("lines", "t:l", 0, 10, g -> g.required("sku", "@sku", FieldType.STRING).required("qty", "@qty", FieldType.INT)
                        .required("price", "t:p", FieldType.DECIMAL).field(FieldSpec.of("disc", "t:d", FieldType.DECIMAL).nillable())
                        .derive("total", "@qty * t:p", FieldType.DECIMAL))
                .derive("big", "t:q > 5", FieldType.BOOLEAN)
                .constant("src", "x");
    }

    @Test
    void ndjsonAndJsonArray() {
        String nd = run(orders().toNdjson(), DOC).text();
        String l1 = "{\"id\":1,\"name\":\"A & \\\"B\\\"\",\"amount\":50.10,\"tags\":[\"x\",\"y\"],\"lines\":[{\"sku\":\"s1\",\"qty\":2,"
                + "\"price\":1.25,\"disc\":null,\"total\":2.50},{\"sku\":\"s2\",\"qty\":3,\"price\":2,\"disc\":null,\"total\":6}],\"big\":false,"
                + "\"src\":\"x\"}\n";
        String l2 = "{\"id\":2,\"name\":\"line\\u2028sep\\ttab\",\"amount\":0.00,\"tags\":[],\"lines\":[],\"big\":true,\"src\":\"x\"}\n";
        assertEquals(l1 + l2, nd);
        String arr = run(orders().toJson(JsonOptions.jsonArray()), DOC).text();
        assertEquals("[" + l1.strip() + "," + l2.strip() + "]", arr);
    }

    @Test
    void missingNullOmitDefault() {
        RecordTransform t = Transform.records("/r/t:o", NS).required("id", "@id", FieldType.LONG)
                .field("a", "t:nope", FieldType.STRING)
                .field(FieldSpec.of("b", "t:nope", FieldType.STRING).missing(MissingPolicy.OMIT))
                .field(FieldSpec.of("c", "t:nope", FieldType.INT).defaultValue(" 007 "))
                .field("e", "t:n", FieldType.STRING);
        String out = run(t.toNdjson(), "<r xmlns:t='urn:t'><t:o id='1'><t:n/></t:o></r>").text();
        assertEquals("{\"id\":1,\"a\":null,\"c\":7,\"e\":\"\"}\n", out);
        String csv = run(Transform.records("/r/t:o", NS).field("a", "t:nope", FieldType.STRING).field("e", "t:n", FieldType.STRING)
                .toCsv(CsvOptions.rfc4180()), "<r xmlns:t='urn:t'><t:o><t:n/></t:o></r>").text();
        assertEquals("a,e\r\n,\"\"\r\n", csv, "null is empty, the empty string is \"\"");
    }

    @Test
    void csvRules() {
        String doc = "<r xmlns:t='urn:t'><t:o id='1'><t:n>a,b</t:n><t:m> lead</t:m><t:f>=SUM(A1)</t:f><t:tag>x</t:tag><t:tag>y</t:tag>"
                + "<t:l sku='s1'/><t:l sku='s2'/></t:o><t:o id='2'><t:n>q\"q</t:n></t:o></r>";
        RecordTransform t = Transform.records("/r/t:o", NS).required("id", "@id", FieldType.LONG).field("n", "t:n", FieldType.STRING)
                .field("m", "t:m", FieldType.STRING).field("f", "t:f", FieldType.STRING)
                .field(FieldSpec.of("tags", "t:tag", FieldType.STRING).many(5).join("|"))
                .group("l", "t:l", 0, 5, g -> g.field("sku", "@sku", FieldType.STRING)).explode("l");
        assertEquals("id,n,m,f,tags,sku\r\n1,\"a,b\",\" lead\",=SUM(A1),x|y,s1\r\n1,\"a,b\",\" lead\",=SUM(A1),x|y,s2\r\n"
                + "2,\"q\"\"q\",,,,\r\n", run(t.toCsv(CsvOptions.rfc4180()), doc).text());
        assertEquals("id;n;m;f;tags;sku\n1;a,b;\" lead\";'=SUM(A1);x|y;s1\n1;a,b;\" lead\";'=SUM(A1);x|y;s2\n2;\"q\"\"q\";;;;\n",
                run(t.toCsv(CsvOptions.rfc4180().withDelimiter(';').withLineSeparator("\n").withFormulaNeutralization()), doc).text());
        // no silent flattening
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .field(FieldSpec.of("tags", "t:tag", FieldType.STRING).many(5)).toCsv(CsvOptions.rfc4180())).code());
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .group("l", "t:l", 0, 5, g -> g.field("sku", "@sku", FieldType.STRING)).toCsv(CsvOptions.rfc4180())).code());
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .field(FieldSpec.of("tags", "t:tag", FieldType.STRING).many(5).first()).toCsv(CsvOptions.rfc4180())).code());
        assertEquals("tags\r\nx\r\n\r\n", run(Transform.records("/r/t:o", NS).lossy()
                .field(FieldSpec.of("tags", "t:tag", FieldType.STRING).many(5).first()).toCsv(CsvOptions.rfc4180()), doc).text());
        assertEquals(XmlErrorCode.TRANSFORM_VALUE, fails(Transform.records("/r/t:o", NS)
                .field(FieldSpec.of("tags", "t:tag", FieldType.STRING).many(5).join("x")).toCsv(CsvOptions.rfc4180()), doc));
    }

    @Test
    void xmlRecords() {
        String out = run(orders().toXml(XmlRecordOptions.of("orders", "order")), DOC).text();
        assertTrue(out.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?><orders><order><id>1</id><name>A &amp; \"B\"</name>"
                + "<amount>50.10</amount><tags>x</tags><tags>y</tags><lines><sku>s1</sku><qty>2</qty><price>1.25</price><total>2.50</total>"
                + "</lines>"), out);
        assertTrue(out.endsWith("<big>true</big><src>x</src></order></orders>"), out);
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .field("not a name", "@id", FieldType.STRING).toXml(XmlRecordOptions.of("r", "o"))).code());
    }

    @Test
    void contractsAndErrorPolicies() {
        String doc = "<r xmlns:t='urn:t' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><t:o id='1'><t:n>x<t:b/>y</t:n></t:o>"
                + "<t:o id='x'/><t:o id='3'><t:n xsi:nil='true'/></t:o><t:o id='4'><t:n>a</t:n><t:n>b</t:n></t:o></r>";
        RecordTransform base = Transform.records("/r/t:o", NS).required("id", "@id", FieldType.LONG).field("n", "t:n", FieldType.STRING);
        assertEquals(XmlErrorCode.TRANSFORM_MIXED_CONTENT, fails(base.toNdjson(), doc));
        Out q = run(Transform.records("/r/t:o", NS).onError(OnError.REJECT_RECORD).required("id", "@id", FieldType.LONG)
                .field("n", "t:n", FieldType.STRING).toNdjson(), doc);
        assertEquals("", q.text(), "every record violates its contract");
        assertEquals(4, q.stats().rejected());
        assertEquals(XmlErrorCode.TRANSFORM_MIXED_CONTENT, q.stats().firstRejection().code());
        Out c = run(Transform.records("/r/t:o", NS).onError(OnError.REJECT_RECORD).required("id", "@id", FieldType.LONG)
                .field(FieldSpec.of("n", "t:n", FieldType.STRING).concatText().nillable().many(2)).toNdjson(), doc);
        assertEquals("{\"id\":1,\"n\":[\"xy\"]}\n{\"id\":3,\"n\":[null]}\n{\"id\":4,\"n\":[\"a\",\"b\"]}\n", c.text());
        assertEquals(1, c.stats().rejected());
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, c.stats().firstRejection().code());
        assertEquals(XmlErrorCode.TRANSFORM_REQUIRED, fails(Transform.records("/r/t:o", NS).required("x", "@nope", FieldType.STRING).toNdjson(),
                "<r xmlns:t='urn:t'><t:o/></r>"));
        assertEquals(XmlErrorCode.TRANSFORM_NIL, fails(base.toNdjson(), "<r xmlns:t='urn:t' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'>"
                + "<t:o id='1'><t:n xsi:nil='true'/></t:o></r>"));
        assertEquals(XmlErrorCode.TRANSFORM_CARDINALITY, fails(base.toNdjson(), "<r xmlns:t='urn:t'><t:o id='1'><t:n/><t:n/></t:o></r>"));
        assertEquals(XmlErrorCode.TRANSFORM_VALUE, fails(Transform.records("/r/t:o", NS).field("d", "t:d", FieldType.DOUBLE).toNdjson(),
                "<r xmlns:t='urn:t'><t:o><t:d>NaN</t:d></t:o></r>"));
        assertEquals("{\"d\":\"NaN\"}\n", run(Transform.records("/r/t:o", NS).field("d", "t:d", FieldType.DOUBLE)
                .toJson(JsonOptions.ndjson().withNonFiniteAsString()), "<r xmlns:t='urn:t'><t:o><t:d>NaN</t:d></t:o></r>").text());
    }

    @Test
    void filterSeesEveryRecordAfterTheContract() {
        String doc = "<r xmlns:t='urn:t'><t:o id='1' c='USD'/><t:o id='2' c='EUR'/><t:o c='USD'/></r>";
        RecordTransform t = Transform.records("/r/t:o", NS).filter("@c = 'USD'").required("id", "@id", FieldType.LONG);
        // the third record violates the contract although it would pass the filter; the second is filtered although valid
        assertEquals(XmlErrorCode.TRANSFORM_REQUIRED, fails(t.toNdjson(), doc));
        Out o = run(Transform.records("/r/t:o", NS).filter("@c = 'USD'").required("id", "@id", FieldType.LONG).onError(OnError.REJECT_RECORD)
                .toNdjson(), doc);
        assertEquals("{\"id\":1}\n", o.text());
        assertEquals(1, o.stats().filtered());
        assertEquals(1, o.stats().rejected());
        // a filtered record's values are not converted
        Out f = run(Transform.records("/r/t:o", NS).filter("@c = 'USD'").field("n", "@id", FieldType.LONG).toNdjson(),
                "<r xmlns:t='urn:t'><t:o id='1' c='USD'/><t:o id='bad' c='EUR'/></r>");
        assertEquals("{\"n\":1}\n", f.text());
    }

    @Test
    void malformedInputFails() {
        for (String bad : new String[] {"<r xmlns:t='urn:t'><t:o id='1'/></r>trailing", "<r xmlns:t='urn:t'><t:o id='1'/><t:o>",
            "<r xmlns:t='urn:t'><t:o id='1'/><x><y></x></r>"}) {
            XmlException e = assertThrows(XmlException.class, () -> run(Transform.records("/r/t:o", NS).field("id", "@id", FieldType.LONG)
                    .toNdjson(), bad));
            assertEquals(io.github.xmlith.XmlErrorCategory.MALFORMED_XML, e.code().category(), bad);
        }
    }

    @Test
    void compileRefusals() {
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, assertThrows(XmlException.class, () -> Transform.records("//t:o", NS)
                .field("a", "@id", FieldType.STRING).toNdjson()).code());
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .field("a", "@id", FieldType.STRING).field("a", "@x", FieldType.STRING).toNdjson()).code());
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .filter("t:n").toNdjson()).code());
        assertEquals(XmlErrorCode.QUERY_UNSUPPORTED, assertThrows(XmlException.class, () -> Transform.records("/r/t:o", NS)
                .field("a", "../x", FieldType.STRING).toNdjson()).code());
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, assertThrows(XmlException.class, () -> Transform.rewrite(NS)
                .filterRecords("/r/t:o", "t:n = 'x'").compile()).code());
        assertTrue(orders().toNdjson().explain().contains("output shape: {id: LONG, name: STRING?, amount: DECIMAL, tags: STRING[]?"));
    }

    @Test
    void rewritePreservesEverythingElse() {
        String doc = "<?xml version='1.0'?><!--c0--><r xmlns='urn:d' xmlns:t='urn:t' a='1'><t:o id='1' st='x'>mixed <b>bold</b> tail"
                + "<![CDATA[<cd>]]><?pi data?><!--c1--></t:o><t:o id='2'><t:drop>gone<x/></t:drop>kept</t:o><other>&amp;</other></r>";
        TransformPlan p = Transform.rewrite(Namespaces.of("t", "urn:t", "n", "urn:new")).rename("/r/t:o", "n:order").remove("//t:drop")
                .removeAttribute("//t:o", "st").renameAttribute("//t:o", "id", "n:key").filterRecords("/r/t:o", "@id != '9'").compile();
        // the default-namespace document element has no prefix in the rule: '/r' would not match {urn:d}r, so bind it
        TransformPlan p2 = Transform.rewrite(Namespaces.of("d", "urn:d", "t", "urn:t", "n", "urn:new")).rename("/d:r/t:o", "n:order")
                .remove("//t:drop").removeAttribute("//t:o", "st").renameAttribute("//t:o", "id", "n:key").compile();
        String unmatched = run(p, doc).text();
        assertTrue(unmatched.contains("<t:o xmlns:n=\"urn:new\" n:key=\"1\">") && !unmatched.contains("n:order"), "'/r' does not match {urn:d}r: " + unmatched);
        Out o = run(p2, doc);
        assertEquals(1, o.stats().removed());
        String x = o.text();
        assertTrue(x.contains("<n:order xmlns:n=\"urn:new\" n:key=\"1\">mixed <b>bold</b> tail<![CDATA[<cd>]]><?pi data?><!--c1--></n:order>"),
                x);
        assertTrue(x.contains("<n:order xmlns:n=\"urn:new\" n:key=\"2\">kept</n:order><other>&amp;</other>"), x);
        assertTrue(x.contains("<!--c0-->"), x);
        assertEquals(XmlErrorCode.TRANSFORM_INVALID, fails(Transform.rewrite(NS).remove("/r").compile(), "<r/>"));
        String dropped = run(Transform.rewrite(NS).dropComments().dropProcessingInstructions().compile(), doc).text();
        assertTrue(!dropped.contains("<!--") && !dropped.contains("<?pi"), dropped);
    }
}
