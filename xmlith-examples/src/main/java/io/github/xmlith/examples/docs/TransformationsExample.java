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
package io.github.xmlith.examples.docs;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.XmlRecordOptions;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;

/** Documentation example: transformations (docs/guides/transformations.md). */
public final class TransformationsExample {

    // tag::input[]
    static final byte[] ORDERS = """
            <o:orders xmlns:o="urn:example:orders" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <o:order id="1" currency="EUR">
                <o:customer>Ada</o:customer>
                <o:line sku="A-1" qty="2"><o:price>9.50</o:price></o:line>
                <o:line sku="B-7" qty="1"><o:price>0.99</o:price><o:discount xsi:nil="true"/></o:line>
              </o:order>
              <o:order id="2" currency="USD">
                <o:customer>Grace</o:customer>
                <o:line sku="C-3" qty="3"><o:price>120.00</o:price><o:discount>10.00</o:discount></o:line>
              </o:order>
            </o:orders>
            """.getBytes(StandardCharsets.UTF_8);
    // end::input[]

    public static void main(String[] args) throws Exception {
        // tag::ndjson[]
        XmlEngine engine = XmlEngine.secure();
        Namespaces ns = Namespaces.of("o", "urn:example:orders");

        TransformPlan plan = Transform.records("/o:orders/o:order", ns)
                .filter("@currency = 'EUR' or @currency = 'USD'")
                .required("id", "@id", FieldType.LONG)
                .required("customer", "o:customer", FieldType.STRING)
                .field("currency", "@currency", FieldType.STRING)
                .toNdjson();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformReport report = Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.stream(out), PipelineOptions.staged());
        // end::ndjson[]
        check(true, report.committed());
        check(2L, report.emitted());
        check("{\"id\":1,\"customer\":\"Ada\",\"currency\":\"EUR\"}\n{\"id\":2,\"customer\":\"Grace\",\"currency\":\"USD\"}\n",
                out.toString(StandardCharsets.UTF_8));

        // tag::groups[]
        TransformPlan nested = Transform.records("/o:orders/o:order", ns)
                .required("id", "@id", FieldType.LONG)
                .group("lines", "o:line", 1, 100, line -> line
                        .required("sku", "@sku", FieldType.STRING)
                        .required("qty", "@qty", FieldType.INT)
                        .required("price", "o:price", FieldType.DECIMAL)
                        .field(FieldSpec.of("discount", "o:discount", FieldType.DECIMAL).nillable())
                        .derive("total", "@qty * o:price", FieldType.DECIMAL))
                .toJson(JsonOptions.jsonArray());

        ByteArrayOutputStream json = new ByteArrayOutputStream();
        Pipeline.run(engine, nested, XmlSource.bytes(ORDERS), OutputTarget.stream(json), PipelineOptions.staged());
        // end::groups[]
        check("[{\"id\":1,\"lines\":[{\"sku\":\"A-1\",\"qty\":2,\"price\":9.50,\"discount\":null,\"total\":19.00},"
                + "{\"sku\":\"B-7\",\"qty\":1,\"price\":0.99,\"discount\":null,\"total\":0.99}]},"
                + "{\"id\":2,\"lines\":[{\"sku\":\"C-3\",\"qty\":3,\"price\":120.00,\"discount\":10.00,\"total\":360.00}]}]",
                json.toString(StandardCharsets.UTF_8).trim());

        // tag::csv[]
        TransformPlan csv = Transform.records("/o:orders/o:order", ns)
                .required("id", "@id", FieldType.LONG)
                .group("lines", "o:line", 1, 100, line -> line
                        .required("sku", "@sku", FieldType.STRING)
                        .required("price", "o:price", FieldType.DECIMAL))
                .explode("lines")                                          // one CSV row per line item
                .toCsv(CsvOptions.rfc4180());

        ByteArrayOutputStream rows = new ByteArrayOutputStream();
        Pipeline.run(engine, csv, XmlSource.bytes(ORDERS), OutputTarget.stream(rows), PipelineOptions.staged());
        // end::csv[]
        check("id,sku,price\r\n1,A-1,9.50\r\n1,B-7,0.99\r\n2,C-3,120.00\r\n", rows.toString(StandardCharsets.UTF_8));

        // tag::xml[]
        TransformPlan asXml = Transform.records("/o:orders/o:order", ns)
                .required("id", "@id", FieldType.LONG)
                .required("customer", "o:customer", FieldType.STRING)
                .toXml(XmlRecordOptions.of("customers", "customer"));

        ByteArrayOutputStream xmlOut = new ByteArrayOutputStream();
        Pipeline.run(engine, asXml, XmlSource.bytes(ORDERS), OutputTarget.stream(xmlOut), PipelineOptions.staged());
        // end::xml[]
        check("<?xml version=\"1.0\" encoding=\"UTF-8\"?><customers><customer><id>1</id><customer>Ada</customer></customer>"
                + "<customer><id>2</id><customer>Grace</customer></customer></customers>", xmlOut.toString(StandardCharsets.UTF_8).trim());

        // tag::rewrite[]
        TransformPlan rewrite = Transform.rewrite(ns)
                .rename("/o:orders/o:order", "o:purchase")
                .remove("//o:discount")
                .removeAttribute("/o:orders/o:order", "currency")
                .compile();

        ByteArrayOutputStream rewritten = new ByteArrayOutputStream();
        Pipeline.run(engine, rewrite, XmlSource.bytes(ORDERS), OutputTarget.stream(rewritten), PipelineOptions.staged());
        // end::rewrite[]
        String rewrittenXml = rewritten.toString(StandardCharsets.UTF_8);
        check(true, rewrittenXml.contains("<o:purchase id=\"1\">") && !rewrittenXml.contains("discount")
                && !rewrittenXml.contains("currency") && rewrittenXml.contains("<o:line sku=\"B-7\" qty=\"1\"><o:price>0.99</o:price></o:line>"));

        // tag::staged-file[]
        Path dir = Files.createTempDirectory("xmlith-transformations");
        Path target = dir.resolve("orders.ndjson");
        TransformReport first = Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.path(target), PipelineOptions.staged());

        byte[] truncated = "<o:orders xmlns:o='urn:example:orders'><o:order id='3'><o:customer>X</o:customer></o:order>"
                .getBytes(StandardCharsets.UTF_8);
        Path other = dir.resolve("broken.ndjson");
        TransformReport failed = Pipeline.run(engine, plan, XmlSource.bytes(truncated), OutputTarget.path(other), PipelineOptions.staged());
        boolean nothingPublished = Files.notExists(other);                // STAGED: all or nothing

        XmlErrorCode exists;
        try {
            Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.path(target), PipelineOptions.staged());
            exists = null;
        } catch (XmlException e) {
            exists = e.code();                                            // OUTPUT_EXISTS, thrown before any input is read
        }
        TransformReport replaced = Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.path(target).replaceExisting(),
                PipelineOptions.staged());
        // end::staged-file[]
        check(true, first.committed());
        check(TransformReport.Status.FAILED, failed.status());
        check(XmlErrorCode.UNCLOSED_ELEMENT, failed.failure().code());
        check(true, nothingPublished);
        check(XmlErrorCode.OUTPUT_EXISTS, exists);
        check(true, replaced.committed());

        // tag::on-error[]
        byte[] mixed = """
                <o:orders xmlns:o="urn:example:orders">
                  <o:order id="1"><o:customer>Ada</o:customer></o:order>
                  <o:order id="two"><o:customer>Grace</o:customer></o:order>
                </o:orders>
                """.getBytes(StandardCharsets.UTF_8);
        TransformPlan lenient = Transform.records("/o:orders/o:order", ns)
                .onError(OnError.REJECT_RECORD)                                // count and skip records that fail conversion
                .required("id", "@id", FieldType.LONG)
                .required("customer", "o:customer", FieldType.STRING)
                .toNdjson();
        ByteArrayOutputStream kept = new ByteArrayOutputStream();
        TransformReport partial = Pipeline.run(engine, lenient, XmlSource.bytes(mixed), OutputTarget.stream(kept), PipelineOptions.staged());
        long rejected = partial.rejected();                                // 1
        XmlErrorCode firstRejection = partial.firstRejection().code();
        // end::on-error[]
        check(true, partial.committed());
        check(1L, rejected);
        check(XmlErrorCode.TRANSFORM_CONVERSION, firstRejection);
        check("{\"id\":1,\"customer\":\"Ada\"}\n", kept.toString(StandardCharsets.UTF_8));

        // tag::validate[]
        RecordSchema schema = RecordSchema.compile(SchemaSource.bytes("""
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:example:orders"
                           xmlns="urn:example:orders" elementFormDefault="qualified">
                  <xs:element name="order">
                    <xs:complexType>
                      <xs:sequence><xs:element name="customer" type="xs:string"/></xs:sequence>
                      <xs:attribute name="id" type="xs:long" use="required"/>
                    </xs:complexType>
                  </xs:element>
                </xs:schema>
                """.getBytes(StandardCharsets.UTF_8), "order.xsd"));
        TransformPlan simple = Transform.records("/o:orders/o:order", ns)
                .required("customer", "o:customer", FieldType.STRING)
                .toNdjson();
        ByteArrayOutputStream valid = new ByteArrayOutputStream();
        TransformReport validated = Pipeline.run(engine, simple, XmlSource.bytes(mixed), OutputTarget.stream(valid),
                PipelineOptions.staged().validate(schema, ValidationOptions.quarantine(10)));
        // end::validate[]
        check(true, validated.committed());
        check(ValidationReport.Status.VALID_WITH_REJECTS, validated.validation().status());
        check("{\"customer\":\"Ada\"}\n", valid.toString(StandardCharsets.UTF_8));
    }

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
