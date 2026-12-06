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
package io.github.xmlith.bench;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationError;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;

/** P4-v1 validation rows (docs/performance/methodology.md). Compiled schemas are created once per row, outside timing. */
public final class P4Rows {
    private P4Rows() {
    }

    public static final List<String> ROWS = List.of("NATIVE", "BRIDGE", "PROVIDER_DIRECT", "JDK_STREAM");
    public static final int SPARSE_MAX_ERRORS = 10_000;

    /** Verdict and error sites (line numbers) for the equivalence preflight. */
    public record Result(boolean valid, SortedSet<Long> lines, long managedHighWater) {
    }

    public interface Row {
        Result validate(byte[] xml) throws Exception;
    }

    static ValidationOptions options(String fixture) {
        return P4Fixtures.sparse(fixture) ? ValidationOptions.collect(SPARSE_MAX_ERRORS) : ValidationOptions.failFast();
    }

    static Result of(ValidationReport r) {
        if (r.status() == ValidationReport.Status.FAILED) {
            throw new IllegalStateException("validation run FAILED: " + r.failure());
        }
        SortedSet<Long> lines = new TreeSet<>();
        for (ValidationError e : r.errors()) {
            lines.add(e.location().line());
        }
        return new Result(r.isValid(), lines, r.managedHighWater());
    }

    public static Schema jdkSchema(byte[] xsd) throws SAXException {
        SchemaFactory f = SchemaFactory.newDefaultInstance();
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        try {
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (SAXException e) {
            throw new IllegalStateException(e);
        }
        return f.newSchema(new StreamSource(new ByteArrayInputStream(xsd)));
    }

    public static Row row(String row, String fixture) throws Exception {
        String schemaName = P4Fixtures.schemaOf(fixture);
        byte[] xsd = P4Fixtures.schema(schemaName);
        ValidationOptions o = options(fixture);
        XmlEngine engine = XmlEngine.secure();
        switch (row) {
            case "NATIVE" -> {
                RecordSchema s = RecordSchema.compile(SchemaSource.bytes(xsd, schemaName + ".xsd"));
                return xml -> of(s.validate(engine, XmlSource.bytes(xml), RecordSelection.document(), o));
            }
            case "BRIDGE" -> {
                DocumentValidator d = DocumentValidator.compile(SchemaSource.bytes(xsd, schemaName + ".xsd"));
                return xml -> of(d.validate(engine, XmlSource.bytes(xml), o));
            }
            case "PROVIDER_DIRECT" -> {
                DocumentValidator d = DocumentValidator.compile(SchemaSource.bytes(xsd, schemaName + ".xsd"));
                return xml -> of(d.validateWithProvider(XmlSource.bytes(xml), o));
            }
            case "JDK_STREAM" -> {
                Schema s = jdkSchema(xsd);
                int max = P4Fixtures.sparse(fixture) ? SPARSE_MAX_ERRORS : 1;
                return xml -> {
                    Validator v = s.newValidator();
                    v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                    v.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
                    SortedSet<Long> lines = new TreeSet<>();
                    int[] n = {0};
                    v.setErrorHandler(new ErrorHandler() {
                        @Override
                        public void warning(SAXParseException e) {
                        }

                        @Override
                        public void error(SAXParseException e) throws SAXException {
                            lines.add((long) e.getLineNumber());
                            if (++n[0] >= max) {
                                throw e;
                            }
                        }

                        @Override
                        public void fatalError(SAXParseException e) throws SAXException {
                            throw e;
                        }
                    });
                    try {
                        v.validate(new StreamSource(new ByteArrayInputStream(xml)));
                    } catch (SAXParseException stop) {
                        // first error (fail fast) or bound reached; already recorded
                    }
                    return new Result(lines.isEmpty(), lines, -1);
                };
            }
            default -> throw new IllegalArgumentException(row);
        }
    }
}
