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
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.XmlEngine;

/** Documentation example: native writer (docs/guides/native-writer.md). */
public final class NativeWriterExample {

    public static void main(String[] args) throws Exception {
        // tag::basic[]
        XmlEngine engine = XmlEngine.secure();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = engine.newWriter(out)) {
            w.writeXmlDeclaration();
            w.writeStartElement("order");
            w.writeAttribute("id", "42");
            w.writeAttribute("note", "tabs\tand \"quotes\"");
            w.writeStartElement("item");
            w.writeText("a < b & c");
            w.writeEndElement();
            w.writeStartElement("empty");
            w.writeEndElement();
            w.writeComment(" generated ");
            w.writeEndDocument();                       // closes open elements, checks a root was written
        }
        String xml = out.toString(StandardCharsets.UTF_8);
        // end::basic[]
        check("<?xml version=\"1.0\" encoding=\"UTF-8\"?><order id=\"42\" note=\"tabs&#9;and &quot;quotes&quot;\">"
                + "<item>a &lt; b &amp; c</item><empty/><!-- generated --></order>", xml);

        // tag::namespaces[]
        ByteArrayOutputStream nsOut = new ByteArrayOutputStream();
        try (XmlWriter w = engine.newWriter(nsOut)) {
            w.writeStartElement("urn:example:orders", "orders", "o");
            w.writeNamespace("o", "urn:example:orders");   // explicit declaration (namespace repair is off by default)
            w.writeStartElement("urn:example:orders", "order", "o");
            w.writeAttribute("urn:example:meta", "source", "m", "web");
            w.writeNamespace("m", "urn:example:meta");
            w.writeEndDocument();
        }
        // end::namespaces[]
        check("<o:orders xmlns:o=\"urn:example:orders\"><o:order xmlns:m=\"urn:example:meta\" m:source=\"web\"/></o:orders>",
                nsOut.toString(StandardCharsets.UTF_8));

        // tag::repair[]
        XmlWriterOptions repairing = XmlWriterOptions.defaults().withRepairNamespaces(true);
        ByteArrayOutputStream repaired = new ByteArrayOutputStream();
        try (XmlWriter w = engine.newWriter(repaired, repairing, false)) {
            w.writeStartElement("urn:example:orders", "orders", "");      // xmlns="urn:example:orders" is added
            w.writeAttribute("urn:example:meta", "source", "m", "web");   // xmlns:m="urn:example:meta" is added
            w.writeEndDocument();
        }
        // end::repair[]
        check("<orders xmlns=\"urn:example:orders\" xmlns:m=\"urn:example:meta\" m:source=\"web\"/>",
                repaired.toString(StandardCharsets.UTF_8));

        // tag::options[]
        XmlWriterOptions options = XmlWriterOptions.defaults()
                .withSelfClosingEmpty(false)          // <a></a> instead of <a/>
                .withSplitCData(true)                 // "]]>" inside CDATA is split instead of rejected
                .withEncoding("UTF-16")               // UTF-8 (default), UTF-16, UTF-16BE or UTF-16LE
                .withMaxOutputBytes(1024 * 1024);     // output budget
        ByteArrayOutputStream utf16 = new ByteArrayOutputStream();
        try (XmlWriter w = engine.newWriter(utf16, options, false)) {
            w.writeXmlDeclaration();
            w.writeStartElement("a");
            w.writeCData("x ]]> y");
            w.writeStartElement("b");
            w.writeEndDocument();
        }
        // end::options[]
        byte[] bytes = utf16.toByteArray();
        check(true, (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF);   // UTF-16: big-endian with byte order mark
        check("<?xml version=\"1.0\" encoding=\"UTF-16\"?><a><![CDATA[x ]]]]><![CDATA[> y]]><b></b></a>",
                utf16.toString(StandardCharsets.UTF_16));

        // tag::errors[]
        XmlErrorCode badCharacter = writeFailure(engine, w -> w.writeText("bell \u0007"));
        XmlErrorCode badName = writeFailure(engine, w -> w.writeStartElement("1st"));
        XmlErrorCode unbound = writeFailure(engine, w -> w.writeStartElement("urn:x", "a", "x"));
        XmlErrorCode lateAttribute = writeFailure(engine, w -> {
            w.writeText("text");
            w.writeAttribute("late", "no");
        });
        // end::errors[]
        check(XmlErrorCode.WRITER_INVALID_CHARACTER, badCharacter);
        check(XmlErrorCode.WRITER_INVALID_NAME, badName);
        check(XmlErrorCode.WRITER_NAMESPACE, unbound);
        check(XmlErrorCode.WRITER_STATE, lateAttribute);

        // tag::copy[]
        byte[] input = "<doc><p>Grüße &amp; welcome</p><!-- note --><p><![CDATA[<raw>]]></p></doc>".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream copy = new ByteArrayOutputStream();
        try (XmlCursor c = engine.open(XmlSource.bytes(input)); XmlWriter w = engine.newWriter(copy)) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                switch (e) {
                    case START_ELEMENT -> {
                        w.writeStartElement(c.localName());
                        for (int i = 0; i < c.attributeCount(); i++) {
                            w.writeAttribute(c.attributeLocalName(i), c.attributeValue(i).asString());
                        }
                    }
                    case TEXT -> w.writeText(c.text());              // value view: no intermediate String
                    case CDATA -> w.writeCData(c.text().asString());
                    case COMMENT -> w.writeComment(c.text().asString());
                    case END_ELEMENT -> w.writeEndElement();
                    default -> { }
                }
            }
            w.writeEndDocument();
        }
        // end::copy[]
        check("<doc><p>Grüße &amp; welcome</p><!-- note --><p><![CDATA[<raw>]]></p></doc>", copy.toString(StandardCharsets.UTF_8));
    }

    interface WriterAction {
        void accept(XmlWriter w);
    }

    // tag::write-failure[]
    static XmlErrorCode writeFailure(XmlEngine engine, WriterAction action) {
        try (XmlWriter w = engine.newWriter(new ByteArrayOutputStream())) {
            w.writeStartElement("root");
            action.accept(w);
            w.writeEndDocument();
            return null;
        } catch (XmlException e) {
            return e.code();
        }
    }
    // end::write-failure[]

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
