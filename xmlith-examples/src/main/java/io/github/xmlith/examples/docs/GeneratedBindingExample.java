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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.RecordStream;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.docs.binding.PurchaseOrder;
import io.github.xmlith.examples.docs.binding.PurchaseOrder.Status;

/** Documentation example: generated binding (docs/guides/generated-binding.md). */
public final class GeneratedBindingExample {

    public static void main(String[] args) throws Exception {
        // tag::read-write[]
        XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(GeneratedBindingExample.class.getClassLoader()));

        byte[] xml = """
                <order xmlns="urn:example:shop" id="o-1">
                  <total>12.50</total>
                  <quantity>3</quantity>
                  <note>Leave at the door</note>
                  <placed>2026-12-06</placed>
                  <status>open</status>
                  <tag>new</tag>
                  <tag>gift-wrap</tag>
                </order>
                """.getBytes(StandardCharsets.UTF_8);
        PurchaseOrder order = binder.read(xml, PurchaseOrder.class);

        byte[] written = binder.writeBytes(order, PurchaseOrder.class);
        // end::read-write[]
        check(new BigDecimal("12.50"), order.total());
        check(3, order.quantity());
        check(1, order.priority());
        check(null, order.gift());
        check(Status.OPEN, order.status());
        check(List.of("new", "gift-wrap"), order.tags());
        check("<?xml version=\"1.0\" encoding=\"UTF-8\"?><order xmlns=\"urn:example:shop\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" id=\"o-1\"><total>12.50</total>"
                + "<quantity>3</quantity><priority>1</priority><note>Leave at the door</note><placed>2026-12-06</placed>"
                + "<status>open</status><tag>new</tag><tag>gift-wrap</tag></order>", new String(written, StandardCharsets.UTF_8));
        check(order, binder.read(written, PurchaseOrder.class));

        // tag::presence[]
        Function<String, PurchaseOrder> read = body -> binder.read(("<order xmlns='urn:example:shop' id='o-2'"
                + " xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><total>0</total>" + body + "</order>")
                .getBytes(StandardCharsets.UTF_8), PurchaseOrder.class);

        PurchaseOrder absent = read.apply("");
        PurchaseOrder zeroAndFalse = read.apply("<quantity>0</quantity><gift>false</gift>");
        PurchaseOrder nil = read.apply("<discount xsi:nil='true'/>");
        PurchaseOrder zeroDiscount = read.apply("<discount>0.00</discount>");
        PurchaseOrder emptyNote = read.apply("<note/>");
        PurchaseOrder spacedNote = read.apply("<note>  two  spaces  </note>");
        // end::presence[]
        check(null, absent.quantity());
        check(null, absent.gift());
        check(null, absent.discount());
        check(null, absent.note());
        check(List.of(), absent.tags());
        check(0, zeroAndFalse.quantity());
        check(Boolean.FALSE, zeroAndFalse.gift());
        check(true, nil.discount().isNil());
        check(Nillable.of(new BigDecimal("0.00")), zeroDiscount.discount());
        check("", emptyNote.note());
        check("  two  spaces  ", spacedNote.note());
        check(new BigDecimal("0"), absent.total());

        // tag::presence-errors[]
        Function<String, XmlErrorCode> failure = body -> {
            try {
                read.apply(body);
                return null;
            } catch (XmlException e) {
                return e.code();
            }
        };
        XmlErrorCode emptyNumber = failure.apply("<quantity/>");
        XmlErrorCode emptyDecimal = failure.apply("<discount/>");
        XmlErrorCode nilNotAllowed = failure.apply("<note xsi:nil='true'/>");
        XmlErrorCode nilWithContent = failure.apply("<discount xsi:nil='true'>1</discount>");
        XmlErrorCode notABoolean = failure.apply("<gift>yes</gift>");
        // end::presence-errors[]
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, emptyNumber);
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, emptyDecimal);
        check(XmlErrorCode.BIND_NIL, nilNotAllowed);
        check(XmlErrorCode.BIND_NIL, nilWithContent);
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, notABoolean);
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, failure.apply("<gift/>"));
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, failure.apply("<priority/>"));
        check(XmlErrorCode.BIND_NIL, failure.apply("<quantity xsi:nil='true'/>"));
        check(XmlErrorCode.NUMERIC_OVERFLOW, failure.apply("<quantity>2147483648</quantity>"));
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, failure.apply("<quantity>1.0</quantity>"));
        check(7, read.apply("<quantity> 7 </quantity>").quantity());
        check(1, absent.priority());

        // tag::presence-write[]
        String absentXml = new String(binder.writeBytes(absent, PurchaseOrder.class), StandardCharsets.UTF_8);
        String zeroXml = new String(binder.writeBytes(zeroAndFalse, PurchaseOrder.class), StandardCharsets.UTF_8);
        String nilXml = new String(binder.writeBytes(nil, PurchaseOrder.class), StandardCharsets.UTF_8);
        String emptyNoteXml = new String(binder.writeBytes(emptyNote, PurchaseOrder.class), StandardCharsets.UTF_8);
        // end::presence-write[]
        String prefix = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><order xmlns=\"urn:example:shop\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" id=\"o-2\"><total>0</total>";
        check(prefix + "<priority>1</priority></order>", absentXml);
        check(prefix + "<quantity>0</quantity><gift>false</gift><priority>1</priority></order>", zeroXml);
        check(prefix + "<priority>1</priority><discount xsi:nil=\"true\"/></order>", nilXml);
        check(prefix + "<priority>1</priority><note/></order>", emptyNoteXml);

        // tag::decimals[]
        PurchaseOrder precise = read.apply("<discount>12345678901234567890.123456789000</discount>");
        BigDecimal discount = precise.discount().value();

        XmlErrorCode exponent = failure.apply("<discount>1.5E3</discount>");

        PurchaseOrder fromCode = new PurchaseOrder("o-3", new BigDecimal("1E+3"), null, null, 1, null, null, null, null, null, null, List.of());
        String plain = new String(binder.writeBytes(fromCode, PurchaseOrder.class), StandardCharsets.UTF_8);
        // end::decimals[]
        check("12345678901234567890.123456789000", discount.toPlainString());
        check(12, discount.scale());
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, exponent);
        check(true, plain.contains("<total>1000</total>"));

        // tag::temporal[]
        PurchaseOrder dated = read.apply("<placed>2026-12-06</placed><updated>2026-12-06T10:15:30</updated>"
                + "<paid>2026-12-06T10:15:30.5+01:00</paid>");
        String datedXml = new String(binder.writeBytes(dated, PurchaseOrder.class), StandardCharsets.UTF_8);

        XmlErrorCode zoneOnLocal = failure.apply("<updated>2026-12-06T10:15:30Z</updated>");
        XmlErrorCode missingZone = failure.apply("<paid>2026-12-06T10:15:30</paid>");

        PurchaseOrder farFuture = new PurchaseOrder("o-4", BigDecimal.ONE, null, null, 1, null, null, LocalDate.of(10_000, 1, 1), null, null, null, List.of());
        XmlErrorCode yearOutOfRange;
        try {
            binder.writeBytes(farFuture, PurchaseOrder.class);
            yearOutOfRange = null;
        } catch (XmlException e) {
            yearOutOfRange = e.code();
        }
        // end::temporal[]
        check(LocalDate.of(2026, 12, 6), dated.placed());
        check(LocalDateTime.of(2026, 12, 6, 10, 15, 30), dated.updated());
        check(OffsetDateTime.of(2026, 12, 6, 10, 15, 30, 500_000_000, ZoneOffset.ofHours(1)), dated.paid());
        check(true, datedXml.contains("<placed>2026-12-06</placed><updated>2026-12-06T10:15:30</updated>"
                + "<paid>2026-12-06T10:15:30.5+01:00</paid>"));
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, zoneOnLocal);
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, missingZone);
        check(XmlErrorCode.BIND_INVALID_VALUE, yearOutOfRange);
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, failure.apply("<placed>2026-12-06Z</placed>"));
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, failure.apply("<updated>2026-12-06T24:00:00</updated>"));
        check(LocalDateTime.of(2026, 12, 6, 10, 15, 30, 123_456_789), read.apply("<updated>2026-12-06T10:15:30.123456789</updated>").updated());
        check(XmlErrorCode.INVALID_LEXICAL_VALUE, failure.apply("<updated>2026-12-06T10:15:30.1234567891</updated>"));
        PurchaseOrder oddOffset = new PurchaseOrder("o-7", BigDecimal.ONE, null, null, 1, null, null, null, null,
                OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.ofTotalSeconds(3601)), null, List.of());
        try {
            binder.writeBytes(oddOffset, PurchaseOrder.class);
            throw new AssertionError("offset with seconds must be rejected");
        } catch (XmlException e) {
            check(XmlErrorCode.BIND_INVALID_VALUE, e.code());
        }

        // tag::unicode[]
        String text = "Grüße 😀 café \"quoted\" <tag> & line1\r\nline2";
        PurchaseOrder unicode = new PurchaseOrder("o-5", BigDecimal.ONE, null, null, 1, null, text, null, null, null, null, List.of());
        byte[] unicodeXml = binder.writeBytes(unicode, PurchaseOrder.class);
        PurchaseOrder back = binder.read(unicodeXml, PurchaseOrder.class);

        PurchaseOrder fromReference = read.apply("<note>&#x1F600;&#233;</note>");

        ByteArrayOutputStream utf16 = new ByteArrayOutputStream();
        binder.write(unicode, PurchaseOrder.class, utf16, XmlWriterOptions.defaults().withEncoding("UTF-16"));
        PurchaseOrder fromUtf16 = binder.read(utf16.toByteArray(), PurchaseOrder.class);

        PurchaseOrder control = new PurchaseOrder("o-6", BigDecimal.ONE, null, null, 1, null, "bell \u0007", null, null, null, null, List.of());
        XmlErrorCode notXmlCharacter;
        try {
            binder.writeBytes(control, PurchaseOrder.class);
            notXmlCharacter = null;
        } catch (XmlException e) {
            notXmlCharacter = e.code();
        }
        // end::unicode[]
        check(text, back.note());
        check("😀é", fromReference.note());
        check(text, fromUtf16.note());
        check(XmlErrorCode.WRITER_INVALID_CHARACTER, notXmlCharacter);
        check(true, new String(unicodeXml, StandardCharsets.UTF_8).contains(
                "<note>Grüße 😀 cafe\u0301 \"quoted\" &lt;tag&gt; &amp; line1&#13;\nline2</note>"));

        // tag::streaming[]
        byte[] feed = """
                <feed>
                  <batch>
                    <order xmlns="urn:example:shop" id="a"><total>1.00</total></order>
                    <order xmlns="urn:example:shop" id="b"><total>2.00</total></order>
                  </batch>
                </feed>
                """.getBytes(StandardCharsets.UTF_8);
        List<String> ids = new ArrayList<>();
        try (RecordStream<PurchaseOrder> records = binder.stream(XmlSource.bytes(feed), PurchaseOrder.class,
                List.of(XmlName.local("feed"), XmlName.local("batch")))) {
            while (records.hasNext()) {
                ids.add(records.next().id());
            }
        }
        // end::streaming[]
        check(List.of("a", "b"), ids);

        // tag::strict[]
        XmlErrorCode unknownElement = failure.apply("<colour>red</colour>");
        XmlErrorCode outOfOrder = failure.apply("<note>n</note><quantity>1</quantity>");
        XmlErrorCode duplicate = failure.apply("<note>a</note><note>b</note>");
        XmlErrorCode polymorphic = failure.apply("<note xsi:type='other'>n</note>");
        // end::strict[]
        check(XmlErrorCode.BIND_UNKNOWN_ELEMENT, unknownElement);
        check(XmlErrorCode.BIND_ORDER, outOfOrder);
        check(XmlErrorCode.BIND_DUPLICATE, duplicate);
        check(XmlErrorCode.BIND_UNSUPPORTED, polymorphic);
    }

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
