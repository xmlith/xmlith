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
package io.github.xmlith.examples;

import java.nio.charset.StandardCharsets;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.binding.ValidatingBinder;

/** Validation and binding in one pass: never a partially validated object (replaces validate-then-unmarshal). */
public final class Ex03ValidateAndBind {
    static final String XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='book'><xs:complexType><xs:sequence>"
            + "<xs:element name='title' type='xs:string'/><xs:element name='price' minOccurs='0'><xs:simpleType><xs:restriction base='xs:decimal'>"
            + "<xs:fractionDigits value='2'/></xs:restriction></xs:simpleType></xs:element></xs:sequence>"
            + "<xs:attribute name='id' type='xs:string' use='required'/></xs:complexType></xs:element></xs:schema>";

    public static String run() {
        RecordSchema schema = RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "book.xsd"));
        ValidatingBinder vb = ValidatingBinder.of(XmlEngine.secure(), CodecRegistry.load(Ex03ValidateAndBind.class.getClassLoader()), schema);
        Book ok = vb.read(XmlSource.bytes("<book id='1'><title>T</title><price>1.25</price></book>".getBytes(StandardCharsets.UTF_8)), Book.class);
        String rejected;
        try {
            vb.read(XmlSource.bytes("<book id='2'><title>T</title><price>1.255</price></book>".getBytes(StandardCharsets.UTF_8)), Book.class);
            rejected = "accepted?!";
        } catch (XmlException e) {
            rejected = e.code().category().name();
        }
        return "valid=" + ok + " invalid=" + rejected;
    }

    public static void main(String[] args) {
        System.out.println(run());
    }
}
