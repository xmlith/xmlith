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

import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;
import io.github.xmlith.GzipLimits;
import io.github.xmlith.StaleViewException;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.XmlSession;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;

/** Documentation example: native parser (docs/guides/native-parser.md). */
public final class NativeParserExample {

    public static void main(String[] args) throws Exception {
        // tag::cursor[]
        XmlEngine engine = XmlEngine.secure();
        byte[] xml = """
                <orders xmlns="urn:example:orders">
                  <order id="1"><total>9.50</total><placed>2026-12-06</placed></order>
                  <order id="2"><total>3.00</total><placed>2026-12-07</placed></order>
                </orders>
                """.getBytes(StandardCharsets.UTF_8);

        List<String> totals = new ArrayList<>();
        try (XmlCursor cursor = engine.open(XmlSource.bytes(xml))) {
            String id = null;
            for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
                if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("order")) {
                    id = cursor.attributeValue(cursor.attributeIndex("", "id")).asString();
                } else if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("total")) {
                    cursor.next();                                  // the TEXT event inside <total>
                    BigDecimal total = cursor.text().asDecimal();   // exact, no binary floating point
                    totals.add(id + "=" + total);
                }
            }
        }
        // end::cursor[]
        check(List.of("1=9.50", "2=3.00"), totals);

        // tag::typed-values-input[]
        byte[] values = "<v count=' 42 ' flag='1' day='2026-12-06' ratio='INF'>1.0</v>".getBytes(StandardCharsets.UTF_8);
        // end::typed-values-input[]
        try (XmlCursor c = engine.open(XmlSource.bytes(values))) {
            // tag::typed-values[]
            c.next();                                               // START_DOCUMENT
            c.next();                                               // START_ELEMENT <v>
            long count = c.attributeValue(c.attributeIndex("", "count")).asLong();          // 42: XML whitespace trimmed
            boolean flag = c.attributeValue(c.attributeIndex("", "flag")).asBoolean();      // true
            LocalDate day = c.attributeValue(c.attributeIndex("", "day")).asLocalDate();    // 2026-12-06
            double ratio = c.attributeValue(c.attributeIndex("", "ratio")).asDouble();      // Infinity
            c.next();                                               // TEXT "1.0"
            XmlErrorCode notAnInt;
            try {
                c.text().asInt();                                   // "1.0" is not an integer: no implicit coercion
                notAnInt = null;
            } catch (XmlException e) {
                notAnInt = e.code();                                // INVALID_LEXICAL_VALUE; the cursor stays usable
            }
            BigDecimal asDecimal = c.text().asDecimal();            // 1.0 (scale 1)
            // end::typed-values[]
            check(42L, count);
            check(true, flag);
            check(LocalDate.of(2026, 12, 6), day);
            check(Double.POSITIVE_INFINITY, ratio);
            check(XmlErrorCode.INVALID_LEXICAL_VALUE, notAnInt);
            check(new BigDecimal("1.0"), asDecimal);
            check(XmlEvent.END_ELEMENT, c.next());
        }

        // tag::namespaces-input[]
        byte[] ns = "<p:doc xmlns:p='urn:example:p' xmlns='urn:example:default'><item p:code='A'/></p:doc>"
                .getBytes(StandardCharsets.UTF_8);
        // end::namespaces-input[]
        try (XmlCursor c = engine.open(XmlSource.bytes(ns))) {
            // tag::namespaces[]
            c.next();
            c.next();                                               // <p:doc>
            String docUri = c.namespaceUri();                       // urn:example:p
            String docPrefix = c.prefix();                          // p
            int declarations = c.namespaceDeclarationCount();       // 2 (namespace declarations are not attributes)
            int attributes = c.attributeCount();                    // 0
            c.next();                                               // <item>
            String itemUri = c.namespaceUri();                      // urn:example:default
            String code = c.attributeValue(c.attributeIndex("urn:example:p", "code")).asString();   // A
            // end::namespaces[]
            check("urn:example:p", docUri);
            check("p", docPrefix);
            check(2, declarations);
            check(0, attributes);
            check("urn:example:default", itemUri);
            check("A", code);
        }

        try (XmlCursor c = engine.open(XmlSource.bytes("<a>first</a>".getBytes(StandardCharsets.UTF_8)))) {
            // tag::views[]
            c.next();
            c.next();
            c.next();                                               // TEXT "first"
            ValueView view = c.text();                              // borrowed: valid until the cursor moves
            String kept = view.asString();                          // an owned copy survives the view
            c.next();                                               // END_ELEMENT: the view is now stale
            boolean stale;
            try {
                view.asString();
                stale = false;
            } catch (StaleViewException e) {
                stale = true;                                       // never returns data of a later event
            }
            // end::views[]
            check("first", kept);
            check(true, stale);
        }

        // tag::skip[]
        byte[] doc = "<root><skip><deep><deeper/></deep></skip><keep>yes</keep></root>".getBytes(StandardCharsets.UTF_8);
        String keep = null;
        try (XmlCursor c = engine.open(XmlSource.bytes(doc))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT && c.localName().equals("skip")) {
                    c.skipSubtree();                                // consumed with full well-formedness checks
                } else if (e == XmlEvent.START_ELEMENT && c.localName().equals("keep")) {
                    c.next();
                    keep = c.text().asString();
                }
            }
        }
        // end::skip[]
        check("yes", keep);

        // tag::limits[]
        XmlEngine strict = XmlEngine.builder()
                .limits(XmlLimits.secureDefaults().toBuilder().maxDepth(3).build())
                .build();
        XmlException failure = null;
        try (XmlCursor c = strict.open(XmlSource.bytes("<a><b><c><d/></c></b></a>".getBytes(StandardCharsets.UTF_8)))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // consume
            }
        } catch (XmlException e) {
            failure = e;
        }
        XmlErrorCode code = failure.code();                         // DEPTH_LIMIT
        XmlErrorCategory category = failure.category();             // LIMIT_EXCEEDED
        long limit = failure.limit();                               // 3, the configured value
        long column = failure.location().column();                  // where the limit was crossed
        // end::limits[]
        check(XmlErrorCode.DEPTH_LIMIT, code);
        check(XmlErrorCategory.LIMIT_EXCEEDED, category);
        check(3L, limit);
        check(true, column > 0);

        // tag::secure[]
        XmlErrorCode doctype = parseFailure(engine, "<!DOCTYPE a [<!ENTITY x 'y'>]><a>&x;</a>");   // DOCTYPE_PROHIBITED
        XmlErrorCode entity = parseFailure(engine, "<a>&x;</a>");                                // UNDECLARED_ENTITY
        XmlErrorCode trailing = parseFailure(engine, "<a/><b/>");                                // MULTIPLE_ROOTS
        // end::secure[]
        check(XmlErrorCode.DOCTYPE_PROHIBITED, doctype);
        check(XmlErrorCode.UNDECLARED_ENTITY, entity);
        check(XmlErrorCode.MULTIPLE_ROOTS, trailing);

        // tag::sources[]
        Path dir = Files.createTempDirectory("xmlith-native-parser");
        Path file = dir.resolve("orders.xml");
        Files.write(file, xml);
        Path gz = dir.resolve("orders.xml.gz");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write(xml);
        }

        int fromPath = countElements(engine, XmlSource.path(file));                     // opened and closed by the cursor
        int fromStream = countElements(engine, XmlSource.inputStream(Files.newInputStream(file), true));  // closed with the cursor
        int fromGzip = countElements(engine, XmlSource.gzip(XmlSource.path(gz), GzipLimits.secureDefaults()));
        // end::sources[]
        check(7, fromPath);
        check(7, fromStream);
        check(7, fromGzip);

        // tag::session[]
        List<String> messages = List.of("<m>1</m>", "<m>2</m>", "<m>3</m>");
        long sum = 0;
        try (XmlSession session = engine.newSession()) {             // not shared; one open cursor at a time
            for (String message : messages) {
                try (XmlCursor c = session.open(XmlSource.bytes(message.getBytes(StandardCharsets.UTF_8)))) {
                    c.next();
                    c.next();
                    c.next();
                    sum += c.text().asLong();
                }
            }
        }
        // end::session[]
        check(6L, sum);

        // tag::projection[]
        RecordPlan plan = RecordPlan.builder(Namespaces.of("o", "urn:example:orders"))
                .records("/o:orders/o:order")
                .field(Field.of("id", "@id", FieldType.LONG).required())
                .field(Field.of("total", "o:total", FieldType.DECIMAL).required())
                .field(Field.of("placed", "o:placed", FieldType.DATE))
                .filter(Filter.gt("total", new BigDecimal("5.00")))
                .build();

        List<String> selected = new ArrayList<>();
        try (RecordReader reader = plan.open(engine, XmlSource.bytes(xml))) {
            while (reader.next()) {
                selected.add(reader.record().getLong(0) + " " + reader.record().getDecimal(1) + " " + reader.record().getDate(2));
            }
        }
        // end::projection[]
        check(List.of("1 9.50 2026-12-06"), selected);
    }

    // tag::parse-failure[]
    static XmlErrorCode parseFailure(XmlEngine engine, String text) {
        try (XmlCursor c = engine.open(XmlSource.bytes(text.getBytes(StandardCharsets.UTF_8)))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // consume
            }
            return null;
        } catch (XmlException e) {
            return e.code();
        }
    }
    // end::parse-failure[]

    // tag::count-elements[]
    static int countElements(XmlEngine engine, XmlSource source) {
        int elements = 0;
        try (XmlCursor c = engine.open(source)) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT) {
                    elements++;
                }
            }
        }
        return elements;
    }
    // end::count-elements[]

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
