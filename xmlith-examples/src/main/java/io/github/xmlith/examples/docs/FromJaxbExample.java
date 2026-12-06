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
import java.nio.charset.StandardCharsets;
import jakarta.xml.bind.JAXBContext;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.jaxb.JaxbRiBridge;

/** Documentation example: migrating JAXB unmarshalling to generated codecs or the explicit RI bridge. */
public final class FromJaxbExample {
    private FromJaxbExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<book id='b1'><title>XML &amp; you</title><price>12.50</price></book>".getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        // tag::before[]
        JAXBContext context = JAXBContext.newInstance(Book.class);
        Book before = (Book) context.createUnmarshaller().unmarshal(new ByteArrayInputStream(XML));
        // end::before[]

        // tag::after[]
        // once per application: the binder is immutable and thread-safe
        XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Book.class.getClassLoader()));
        Book after = binder.read(XML, Book.class);
        // end::after[]
        check(after.equals(before), "codec equals RI: " + after);

        // tag::bridge[]
        Book viaBridge = JaxbRiBridge.of(context).read(XML, Book.class); // the RI itself, on the native secure parser
        // end::bridge[]
        check(viaBridge.equals(before), "bridge equals RI");
        System.out.println("FromJaxbExample OK");
    }
}
