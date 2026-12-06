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
package io.github.xmlith.examples.readme;

import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.arrow.ArrowOptions;
import io.github.xmlith.arrow.ArrowTypedSink;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The examples shown in the repository README. {@link #main} runs every example and fails on an unexpected result;
 * {@code tools/docs/check-snippets.py} keeps the README code blocks identical to the tagged regions below.
 */
public final class ReadmeExamples {
    static final byte[] ORDERS = ("<orders>"
            + "<order id='1'><customer>Ada</customer><total>9.50</total></order>"
            + "<order id='2'><customer>Linus</customer><total>3.00</total></order>"
            + "</orders>").getBytes(StandardCharsets.UTF_8);

    private ReadmeExamples() {
    }

    static List<Long> parse(byte[] xml) {
        // tag::parse[]
        XmlEngine engine = XmlEngine.secure(); // secure defaults: no DTDs or external entities, explicit resource limits
        List<Long> ids = new ArrayList<>();
        try (XmlCursor cursor = engine.open(XmlSource.bytes(xml))) {
            for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
                if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("order")) {
                    ids.add(cursor.attributeValue(cursor.attributeIndex("", "id")).asLong());
                }
            }
        }
        // end::parse[]
        return ids;
    }

    static String write() {
        XmlEngine engine = XmlEngine.secure();
        // tag::write[]
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = engine.newWriter(out)) {
            w.writeStartElement("order");
            w.writeAttribute("id", "3");
            w.writeStartElement("total");
            w.writeText("12.00");
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndDocument();
        }
        // end::write[]
        return out.toString(StandardCharsets.UTF_8);
    }

    static Order bind() {
        // tag::binding[]
        XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Order.class.getClassLoader()));
        Order order = binder.read("<order id='7'><customer>Ada</customer><total>12.50</total></order>"
                .getBytes(StandardCharsets.UTF_8), Order.class);
        byte[] xml = binder.writeBytes(order, Order.class); // generated codec: no reflection at run time
        // end::binding[]
        Order again = binder.read(xml, Order.class);
        check(again.equals(order), "binding round trip: " + order + " vs " + again);
        return order;
    }

    static String extract() {
        // tag::extract[]
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("customer", "customer", FieldType.STRING)
                .field("total", "total", FieldType.DECIMAL)
                .toNdjson();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Pipeline.run(XmlEngine.secure(), plan, XmlSource.bytes(ORDERS), OutputTarget.stream(out), PipelineOptions.provisional());
        // out: {"id":1,"customer":"Ada","total":9.50}
        //      {"id":2,"customer":"Linus","total":3.00}
        // end::extract[]
        return out.toString(StandardCharsets.UTF_8);
    }

    static boolean[] validate() {
        // tag::validate[]
        RecordSchema schema = RecordSchema.compile(SchemaSource.bytes("""
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:element name="total">
                    <xs:simpleType>
                      <xs:restriction base="xs:decimal"><xs:fractionDigits value="2"/></xs:restriction>
                    </xs:simpleType>
                  </xs:element>
                </xs:schema>""".getBytes(StandardCharsets.UTF_8), "total.xsd"));
        ValidationReport ok = schema.validate(XmlEngine.secure(), XmlSource.bytes("<total>9.50</total>".getBytes(StandardCharsets.UTF_8)),
                RecordSelection.document(), ValidationOptions.collect(10));
        ValidationReport bad = schema.validate(XmlEngine.secure(), XmlSource.bytes("<total>9.505</total>".getBytes(StandardCharsets.UTF_8)),
                RecordSelection.document(), ValidationOptions.collect(10));
        // ok.isValid() == true, bad.isValid() == false (three fraction digits)
        // end::validate[]
        return new boolean[] {ok.isValid(), bad.isValid()};
    }

    static List<String> query() {
        // tag::query[]
        QueryPlan totals = Query.compile("/orders/order/total", Namespaces.none());
        List<String> values = new ArrayList<>();
        totals.stream(XmlEngine.secure(), XmlSource.bytes(ORDERS), Bindings.none(), v -> values.add(v.asString()));
        // values: [9.50, 3.00]; totals.strategy() == STREAMABLE (single pass, no document tree)
        // end::query[]
        check(totals.strategy().name().equals("STREAMABLE"), "strategy " + totals.strategy());
        return values;
    }

    static TransformReport largeFile(Path dir) throws Exception {
        Path input = dir.resolve("orders.xml");
        StringBuilder b = new StringBuilder("<orders>");
        for (int i = 0; i < 20_000; i++) {
            b.append("<order id='").append(i).append("'><customer>c").append(i % 97).append("</customer><total>")
                    .append(i % 1000).append(".25</total></order>");
        }
        Files.writeString(input, b.append("</orders>"));
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none()).required("id", "@id", FieldType.LONG)
                .field("total", "total", FieldType.DECIMAL).toNdjson();
        Path output = dir.resolve("orders.ndjson");
        // tag::parallel[]
        TransformReport report = Pipeline.run(XmlEngine.secure(), plan, XmlSource.path(input), OutputTarget.path(output),
                PipelineOptions.staged().parallel(ParallelOptions.workers(4))); // bounded workers; output order preserved
        // report.committed() == true: output.ndjson was published atomically after the whole document succeeded
        // end::parallel[]
        return report;
    }

    static TypedReport arrow(Path dir) {
        // tag::arrow[]
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("total", "total", FieldType.DECIMAL)
                .toSink();
        BatchSchema schema = TypedMapping.of(plan).decimal("total", 10, 2).build();
        TypedReport report = Pipeline.runTyped(XmlEngine.secure(), plan, XmlSource.bytes(ORDERS), schema,
                ArrowTypedSink.file(dir.resolve("orders.arrow"), ArrowOptions.defaults()),
                PipelineOptions.staged(), TypedOptions.defaults());
        // end::arrow[]
        return report;
    }

    public static void main(String[] args) throws Exception {
        check(parse(ORDERS).equals(List.of(1L, 2L)), "parse");
        check(write().equals("<order id=\"3\"><total>12.00</total></order>"), "write: " + write());
        check(bind().equals(new Order(7, "Ada", new BigDecimal("12.50"))), "bind");
        String ndjson = extract();
        check(ndjson.equals("{\"id\":1,\"customer\":\"Ada\",\"total\":9.50}\n{\"id\":2,\"customer\":\"Linus\",\"total\":3.00}\n"),
                "extract: " + ndjson);
        boolean[] v = validate();
        check(v[0] && !v[1], "validate");
        check(query().equals(List.of("9.50", "3.00")), "query: " + query());
        Path dir = Files.createTempDirectory("xmlith-readme");
        TransformReport r = largeFile(dir);
        check(r.committed() && r.emitted() == 20_000, "parallel: " + r);
        TypedReport a = arrow(dir);
        check(a.rows() == 2, "arrow rows " + a.rows());
        String hostile = "<!DOCTYPE a [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><a>&x;</a>";
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(hostile.getBytes(StandardCharsets.UTF_8)))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // read to the end
            }
            check(false, "DTD must be rejected by the secure engine");
        } catch (XmlException expected) {
            check(expected.code().name().equals("DOCTYPE_PROHIBITED"), "code " + expected.code());
        }
        System.out.println("readme examples: ok");
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }
}
