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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.docs.binding.CatalogBook;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaException;
import io.github.xmlith.validate.SchemaLimits;
import io.github.xmlith.validate.SchemaResolver;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationException;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;
import io.github.xmlith.validate.binding.ValidatedRecordStream;
import io.github.xmlith.validate.binding.ValidatingBinder;

/** Documentation example: XSD validation (docs/guides/xsd-validation.md). */
public final class XsdValidationExample {

    // tag::schema[]
    static final String XSD = """
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:example:catalog"
                       xmlns="urn:example:catalog" elementFormDefault="qualified">
              <xs:element name="catalog">
                <xs:complexType>
                  <xs:sequence>
                    <xs:element ref="book" maxOccurs="unbounded"/>
                  </xs:sequence>
                </xs:complexType>
              </xs:element>
              <xs:element name="book">
                <xs:complexType>
                  <xs:sequence>
                    <xs:element name="title" type="xs:string"/>
                    <xs:element name="price" type="Money"/>
                  </xs:sequence>
                  <xs:attribute name="isbn" type="xs:string" use="required"/>
                </xs:complexType>
              </xs:element>
              <xs:simpleType name="Money">
                <xs:restriction base="xs:decimal">
                  <xs:minInclusive value="0"/>
                  <xs:fractionDigits value="2"/>
                </xs:restriction>
              </xs:simpleType>
            </xs:schema>
            """;
    // end::schema[]

    // tag::catalog[]
    static final String CATALOG = """
            <catalog xmlns="urn:example:catalog">
              <book isbn="1"><title>XML basics</title><price>12.50</price></book>
              <book isbn="2"><title>Streaming</title><price>9.999</price></book>
              <book isbn="3"><title>Schemas</title><price>-1</price></book>
            </catalog>
            """;
    // end::catalog[]

    public static void main(String[] args) throws Exception {
        // tag::compile[]
        XmlEngine engine = XmlEngine.secure();
        RecordSchema schema = RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "catalog.xsd"));
        // end::compile[]
        check(List.of(new XmlName("urn:example:catalog", "book", ""), new XmlName("urn:example:catalog", "catalog", "")),
                sortedByLocalName(schema.globalElements()));

        // tag::document[]
        ValidationReport report = schema.validate(engine, XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
                RecordSelection.document(), ValidationOptions.collect(10));

        ValidationReport.Status status = report.status();                     // INVALID
        List<String> problems = new ArrayList<>();
        for (ValidationError e : report.errors()) {
            problems.add(e.code() + " " + e.path() + " line " + e.location().line());
        }
        // end::document[]
        check(ValidationReport.Status.INVALID, status);
        check(ValidationReport.DocumentValidation.INVALID, report.documentValidation());
        check(true, report.documentWellFormed());
        check(List.of("VALUE_DIGITS /catalog/book/price line 3", "VALUE_RANGE /catalog/book/price line 4"), problems);

        // tag::records[]
        RecordSelection books = RecordSelection.records(
                List.of(new XmlName("urn:example:catalog", "catalog", "")),
                new XmlName("urn:example:catalog", "book", ""));
        ValidationReport perRecord = schema.validate(engine, XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
                books, ValidationOptions.quarantine(100));

        ValidationReport.Status recordStatus = perRecord.status();            // VALID_WITH_REJECTS
        long seen = perRecord.recordsSeen();                                  // 3
        long valid = perRecord.recordsValid();                                // 1
        long quarantined = perRecord.recordsQuarantined();                    // 2
        long firstBadRecord = perRecord.errors().get(0).recordOrdinal();      // 2 (1-based)
        // end::records[]
        check(ValidationReport.Status.VALID_WITH_REJECTS, recordStatus);
        check(ValidationReport.DocumentValidation.NOT_ASSESSED, perRecord.documentValidation());
        check(3L, seen);
        check(1L, valid);
        check(2L, quarantined);
        check(2L, firstBadRecord);

        // tag::require-valid[]
        XmlErrorCode thrown;
        try {
            schema.validate(engine, XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
                    RecordSelection.document(), ValidationOptions.failFast()).requireValid();
            thrown = null;
        } catch (ValidationException e) {
            thrown = e.code();                                                // DOCUMENT_INVALID; e.report() has the details
        }
        // end::require-valid[]
        check(XmlErrorCode.DOCUMENT_INVALID, thrown);

        // tag::malformed[]
        ValidationReport broken = schema.validate(engine,
                XmlSource.bytes("<catalog xmlns='urn:example:catalog'><book>".getBytes(StandardCharsets.UTF_8)),
                RecordSelection.document(), ValidationOptions.collect(10));
        ValidationReport.Status brokenStatus = broken.status();               // FAILED, never INVALID
        XmlErrorCode cause = broken.failure().code();                         // UNCLOSED_ELEMENT
        // end::malformed[]
        check(ValidationReport.Status.FAILED, brokenStatus);
        check(XmlErrorCode.UNCLOSED_ELEMENT, cause);

        // tag::bind[]
        ValidatingBinder binder = ValidatingBinder.of(engine, CodecRegistry.load(XsdValidationExample.class.getClassLoader()), schema);

        CatalogBook book = binder.read(XmlSource.bytes(
                "<book xmlns='urn:example:catalog' isbn='7'><title>T</title><price>1.25</price></book>".getBytes(StandardCharsets.UTF_8)),
                CatalogBook.class);

        List<String> accepted = new ArrayList<>();
        ValidationReport streamReport;
        try (ValidatedRecordStream<CatalogBook> stream = binder.stream(XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
                CatalogBook.class, List.of(new XmlName("urn:example:catalog", "catalog", "")), ValidationOptions.quarantine(100))) {
            while (stream.hasNext()) {
                accepted.add(stream.next().isbn());                           // validated and fully constructed
            }
            streamReport = stream.report();                                   // VALID_WITH_REJECTS: books 2 and 3 excluded
        }
        // end::bind[]
        check(ValidationReport.Status.VALID_WITH_REJECTS, streamReport.status());
        check(2L, streamReport.recordsQuarantined());
        check("T", book.title());
        check(List.of("1"), accepted);
        XmlErrorCode bindInvalid;
        try {
            binder.read(XmlSource.bytes("<book xmlns='urn:example:catalog' isbn='8'><title>T</title><price>1.255</price></book>"
                    .getBytes(StandardCharsets.UTF_8)), CatalogBook.class);
            bindInvalid = null;
        } catch (ValidationException e) {
            bindInvalid = e.code();
            check(ValidationCode.VALUE_DIGITS, e.report().errors().get(0).code());
        }
        check(XmlErrorCode.DOCUMENT_INVALID, bindInvalid);

        // tag::refusal[]
        String withPattern = """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:element name="code">
                    <xs:simpleType>
                      <xs:restriction base="xs:string"><xs:pattern value="[A-Z]{3}"/></xs:restriction>
                    </xs:simpleType>
                  </xs:element>
                </xs:schema>
                """;
        SchemaSource source = SchemaSource.bytes(withPattern.getBytes(StandardCharsets.UTF_8), "code.xsd");
        XmlErrorCode refused;
        try {
            RecordSchema.compile(source);
            refused = null;
        } catch (SchemaException e) {
            refused = e.code();                                               // SCHEMA_UNSUPPORTED: xs:pattern is not native
        }

        DocumentValidator full = DocumentValidator.compile(source);           // JDK XSD 1.0 provider, secured
        ValidationReport ok = full.validate(engine, XmlSource.bytes("<code>ABC</code>".getBytes(StandardCharsets.UTF_8)),
                ValidationOptions.collect(10));
        ValidationReport bad = full.validate(engine, XmlSource.bytes("<code>abc</code>".getBytes(StandardCharsets.UTF_8)),
                ValidationOptions.collect(10));
        // end::refusal[]
        check(XmlErrorCode.SCHEMA_UNSUPPORTED, refused);
        check(ValidationReport.Status.VALID, ok.status());
        check(ValidationReport.Status.INVALID, bad.status());
        check(ValidationCode.PROVIDER_CONSTRAINT, bad.errors().get(0).code());

        // tag::resolver[]
        Path schemas = Files.createTempDirectory("xmlith-schemas");
        Files.writeString(schemas.resolve("types.xsd"), """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:simpleType name="Sku"><xs:restriction base="xs:string"><xs:maxLength value="8"/></xs:restriction></xs:simpleType>
                </xs:schema>
                """);
        Path main = schemas.resolve("item.xsd");
        Files.writeString(main, """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                  <xs:include schemaLocation="types.xsd"/>
                  <xs:element name="sku" type="Sku"/>
                </xs:schema>
                """);

        XmlErrorCode denied;
        try {
            RecordSchema.compile(SchemaSource.path(main));                    // default: every reference is denied
            denied = null;
        } catch (SchemaException e) {
            denied = e.code();                                                // SCHEMA_RESOLUTION_DENIED
        }

        SchemaResolver resolver = SchemaResolver.offline().approvedRoot(schemas).build();
        RecordSchema items = RecordSchema.compile(SchemaSource.path(main), resolver, SchemaLimits.defaults());
        // end::resolver[]
        check(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, denied);
        check(ValidationReport.Status.VALID, items.validate(engine, XmlSource.bytes("<sku>AB-1</sku>".getBytes(StandardCharsets.UTF_8)),
                RecordSelection.document(), ValidationOptions.failFast()).status());
        check(ValidationReport.Status.INVALID, items.validate(engine, XmlSource.bytes("<sku>TOO-LONG-1</sku>".getBytes(StandardCharsets.UTF_8)),
                RecordSelection.document(), ValidationOptions.failFast()).status());
    }

    static List<XmlName> sortedByLocalName(List<XmlName> names) {
        List<XmlName> sorted = new ArrayList<>(names);
        sorted.sort(java.util.Comparator.comparing(XmlName::localName));
        return sorted;
    }

    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
