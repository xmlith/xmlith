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
import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import jakarta.xml.bind.JAXBContext;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.binding.ValidatingBinder;

/** Documentation example: replacing validate-then-unmarshal with validation and binding in one pass. */
public final class ValidateAndBindExample {
    private ValidateAndBindExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XSD = ("<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='book'><xs:complexType>"
            + "<xs:sequence><xs:element name='title' type='xs:string'/><xs:element name='price' minOccurs='0'><xs:simpleType>"
            + "<xs:restriction base='xs:decimal'><xs:fractionDigits value='2'/></xs:restriction></xs:simpleType></xs:element>"
            + "</xs:sequence><xs:attribute name='id' type='xs:string' use='required'/></xs:complexType></xs:element></xs:schema>")
            .getBytes(StandardCharsets.UTF_8);
    static final byte[] VALID = "<book id='1'><title>T</title><price>1.25</price></book>".getBytes(StandardCharsets.UTF_8);
    static final byte[] INVALID = "<book id='2'><title>T</title><price>1.255</price></book>".getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        // tag::before[]
        SchemaFactory schemas = SchemaFactory.newDefaultInstance();
        schemas.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        Schema xsd = schemas.newSchema(new StreamSource(new ByteArrayInputStream(XSD)));
        xsd.newValidator().validate(new StreamSource(new ByteArrayInputStream(VALID)));          // pass 1
        Book before = (Book) JAXBContext.newInstance(Book.class).createUnmarshaller()
                .unmarshal(new ByteArrayInputStream(VALID));                                       // pass 2
        // end::before[]

        // tag::after[]
        // once per application: compiled schema and binder are immutable and thread-safe
        RecordSchema schema = RecordSchema.compile(SchemaSource.bytes(XSD, "book.xsd"));
        ValidatingBinder binder = ValidatingBinder.of(XmlEngine.secure(),
                CodecRegistry.load(Book.class.getClassLoader()), schema);
        Book book = binder.read(XmlSource.bytes(VALID), Book.class);   // one pass: valid object, or an exception
        try {
            binder.read(XmlSource.bytes(INVALID), Book.class);         // price has three fraction digits
        } catch (XmlException e) {
            // e.code().category() == XmlErrorCategory.DOCUMENT_VALIDATION; no object is returned
        }
        // end::after[]
        check(book.equals(before), "same object " + book);
        XmlErrorCategory category = null;
        try {
            binder.read(XmlSource.bytes(INVALID), Book.class);
        } catch (XmlException e) {
            category = e.code().category();
        }
        check(category == XmlErrorCategory.DOCUMENT_VALIDATION, "invalid: " + category);
        System.out.println("ValidateAndBindExample OK");
    }
}
