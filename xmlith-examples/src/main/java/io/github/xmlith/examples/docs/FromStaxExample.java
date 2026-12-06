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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.stax.XmlEngineInputFactory;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: migrating a StAX extraction loop in three steps. */
public final class FromStaxExample {
    private FromStaxExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<orders><order id='1'><total>9.50</total></order><order id='2'><total>3.00</total></order></orders>"
            .getBytes(StandardCharsets.UTF_8);

    // tag::before[]
    static List<String> totals(XMLInputFactory factory, byte[] xml) throws Exception {
        List<String> totals = new ArrayList<>();
        XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("total")) {
                totals.add(r.getElementText());
            }
        }
        r.close();
        return totals;
    }
    // end::before[]

    public static void main(String[] args) throws Exception {
        // tag::swap-factory[]
        List<String> before = totals(XMLInputFactory.newDefaultFactory(), XML); // the JDK's StAX
        List<String> after = totals(new XmlEngineInputFactory(), XML);          // the only change: the factory
        // end::swap-factory[]
        check(before.equals(List.of("9.50", "3.00")) && after.equals(before), "same values " + after);

        // tag::cursor[]
        XmlEngine engine = XmlEngine.secure();   // immutable; create once and share
        List<String> totals = new ArrayList<>();
        try (XmlCursor c = engine.open(XmlSource.bytes(XML))) {
            boolean inTotal = false;
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                switch (e) {
                    case START_ELEMENT -> inTotal = c.localName().equals("total");
                    case TEXT -> {
                        if (inTotal) {
                            totals.add(c.text().asString()); // a view: copy (asString) to keep it
                        }
                    }
                    case END_ELEMENT -> inTotal = false;
                    default -> {
                    }
                }
            }
        }
        // end::cursor[]
        check(totals.equals(before), "cursor totals " + totals);

        // tag::declarative[]
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("total", "total", FieldType.DECIMAL)
                .toNdjson();                     // compile once, run many times
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformReport report = Pipeline.run(engine, plan, XmlSource.bytes(XML), OutputTarget.stream(out),
                PipelineOptions.staged());
        // {"id":1,"total":9.50}
        // {"id":2,"total":3.00}
        // end::declarative[]
        check(report.committed(), "committed");
        check(out.toString(StandardCharsets.UTF_8).equals("{\"id\":1,\"total\":9.50}\n{\"id\":2,\"total\":3.00}\n"), "ndjson " + out);
        System.out.println("FromStaxExample OK");
    }
}
