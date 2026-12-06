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
import jakarta.xml.bind.JAXBContext;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.jaxb.JaxbRiBridge;

/** Documentation example: generated codecs for a Jakarta-annotated model, and the explicit JAXB RI bridge. */
public final class JaxbExample {
    private JaxbExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<book id='b1'><title>XML &amp; you</title><price>12.50</price></book>".getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        // tag::codecs[]
        // Book carries ordinary jakarta.xml.bind annotations; xmlith-binding-processor generated its codec at compile time
        XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Book.class.getClassLoader()));
        Book book = binder.read(XML, Book.class);
        byte[] written = binder.writeBytes(book, Book.class);
        // end::codecs[]
        check(book.id.equals("b1") && book.title.equals("XML & you") && book.price.toPlainString().equals("12.50"), "codec " + book);
        check(binder.read(written, Book.class).equals(book), "round trip");

        // tag::bridge[]
        JAXBContext context = JAXBContext.newInstance(Book.class);
        JaxbRiBridge bridge = JaxbRiBridge.of(context);     // the JAXB RI, fed by the native secure parser
        Book viaRi = bridge.read(XML, Book.class);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bridge.write(viaRi, out);                           // marshalled through the native writer; out stays open
        JaxbRiBridge strict = bridge.strict();              // every RI validation event fails the call
        // end::bridge[]
        check(viaRi.equals(book), "bridge equals codec");
        check(binder.read(out.toByteArray(), Book.class).equals(book), "bridge output read natively");
        check(strict.read(XML, Book.class).equals(book), "strict accepts a clean document");

        // tag::secure[]
        byte[] xxe = "<!DOCTYPE book [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><book id='1'><title>&x;</title></book>"
                .getBytes(StandardCharsets.UTF_8);
        try {
            bridge.read(xxe, Book.class);
        } catch (XmlException e) {
            // e.code().category() == XmlErrorCategory.SECURITY_POLICY: rejected before the RI sees an event
        }
        // end::secure[]
        XmlErrorCategory category = null;
        try {
            bridge.read(xxe, Book.class);
        } catch (XmlException e) {
            category = e.code().category();
        }
        check(category == XmlErrorCategory.SECURITY_POLICY, "bridge rejects DOCTYPE: " + category);
        category = null;
        try {
            binder.read(xxe, Book.class);
        } catch (XmlException e) {
            category = e.code().category();
        }
        check(category == XmlErrorCategory.SECURITY_POLICY, "codec rejects DOCTYPE: " + category);

        byte[] unknown = "<book id='b1'><title>T</title><extra>x</extra></book>".getBytes(StandardCharsets.UTF_8);
        check(bridge.read(unknown, Book.class).title.equals("T"), "RI default: unknown elements skipped");
        boolean strictFailed = false;
        try {
            strict.read(unknown, Book.class);
        } catch (XmlException e) {
            strictFailed = true;
        }
        check(strictFailed, "strict fails on unknown content");
        System.out.println("JaxbExample OK");
    }
}
