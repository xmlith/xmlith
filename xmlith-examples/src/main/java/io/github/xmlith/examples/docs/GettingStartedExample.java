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
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.core.XmlEngine;

/** Documentation example: getting started (docs/getting-started.md). */
public final class GettingStartedExample {

    public static void main(String[] args) throws Exception {
        // tag::parse[]
        XmlEngine engine = XmlEngine.secure();                     // immutable and thread-safe: create once, share

        byte[] xml = """
                <cart>
                  <item sku="A-1"><price>9.50</price></item>
                  <item sku="B-7"><price>0.99</price></item>
                </cart>
                """.getBytes(StandardCharsets.UTF_8);

        BigDecimal sum = BigDecimal.ZERO;
        int items = 0;
        try (XmlCursor cursor = engine.open(XmlSource.bytes(xml))) {   // one cursor per document, one thread
            for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
                if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("item")) {
                    items++;
                } else if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("price")) {
                    cursor.next();                                 // the TEXT event
                    sum = sum.add(cursor.text().asDecimal());      // exact decimal arithmetic
                }
            }
        }
        // end::parse[]
        check(2, items);
        check(new BigDecimal("10.49"), sum);

        // tag::write[]
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = engine.newWriter(out)) {
            w.writeStartElement("summary");
            w.writeAttribute("items", Integer.toString(items));
            w.writeText(sum.toPlainString());
            w.writeEndDocument();
        }
        String summary = out.toString(StandardCharsets.UTF_8);    // <summary items="2">10.49</summary>
        // end::write[]
        check("<summary items=\"2\">10.49</summary>", summary);

        // tag::errors[]
        XmlException failure = null;
        try (XmlCursor cursor = engine.open(XmlSource.bytes("<!DOCTYPE cart><cart/>".getBytes(StandardCharsets.UTF_8)))) {
            while (cursor.next() != XmlEvent.END_DOCUMENT) {
                // a document is well-formed only once END_DOCUMENT is reached
            }
        } catch (XmlException e) {
            failure = e;
        }
        XmlErrorCode code = failure.code();                       // DOCTYPE_PROHIBITED
        String where = failure.location().toString();             // [offset 0, line 1, column 1]
        // end::errors[]
        check(XmlErrorCode.DOCTYPE_PROHIBITED, code);
        check("[offset 0, line 1, column 1]", where);
    }

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
