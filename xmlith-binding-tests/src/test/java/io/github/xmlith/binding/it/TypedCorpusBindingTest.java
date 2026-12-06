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
package io.github.xmlith.binding.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.binding.it.model.CorpusRow;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransformPlan;

/**
 * Generated binding over the shared corpus: for every row, the bound values (null = MISSING,
 * {@code Nillable.nil()} = NIL, defaults applied) equal the record transform's typed values, cell by cell (decimals
 * including scale, doubles by raw bits). Lexical errors are binding errors as well.
 */
class TypedCorpusBindingTest {
    static final XmlEngine E = XmlEngine.secure();
    static final XmlBinder B = XmlBinder.of(E, CodecRegistry.load(TypedCorpusBindingTest.class.getClassLoader()));

    /** Semantic cells of one row from the record transform: "MISSING", "NIL" or the typed value (doubles as raw bits). */
    static List<List<Object>> transformRows() {
        TransformPlan p = TypedCorpus.plan();
        List<List<Object>> rows = new ArrayList<>();
        try (XmlCursor c = E.open(XmlSource.bytes(TypedCorpus.feedBytes()))) {
            p.execute(c, Bindings.none(), null, new RecordSink() {
                public void open(OutputShape s) {
                }

                public void accept(RecordView r) {
                    List<Object> row = new ArrayList<>();
                    for (int f = 0; f < r.shape().size(); f++) {
                        if (r.count(f) == 0) {
                            row.add("MISSING");
                        } else if (r.isNullAt(f, 0)) {
                            row.add("NIL");
                        } else {
                            row.add(switch (r.shape().column(f).type()) {
                                case STRING -> r.getString(f, 0);
                                case INT -> (int) r.getLong(f, 0);
                                case LONG -> r.getLong(f, 0);
                                case BIG_INTEGER -> r.getBigInteger(f, 0);
                                case DECIMAL -> r.getDecimal(f, 0);
                                case DOUBLE -> Double.doubleToRawLongBits(r.getDouble(f, 0));
                                case BOOLEAN -> r.getBoolean(f, 0);
                                case DATE -> r.getDate(f, 0);
                                case DATE_TIME -> r.getDateTime(f, 0);
                                case OFFSET_DATE_TIME -> r.getOffsetDateTime(f, 0);
                            });
                        }
                    }
                    rows.add(row);
                }

                public void finish() {
                }

                public void abort(XmlException e) {
                }
            });
        }
        return rows;
    }

    static Object cell(Object v) {
        if (v == null) {
            return "MISSING";
        }
        if (v instanceof Nillable<?> n) {
            return n.isNil() ? "NIL" : n.value();
        }
        return v instanceof Double d ? Double.doubleToRawLongBits(d) : v;
    }

    static String row(TypedCorpus.Row r) {
        return "<r xmlns:xsi='" + TypedCorpus.XSI + "' id='" + r.id() + "'>" + r.xml() + "</r>";
    }

    @Test
    void bindingEqualsTheRecordTransformOnEveryCorpusRow() {
        List<List<Object>> expected = transformRows();
        assertEquals(TypedCorpus.ROWS.size(), expected.size());
        for (int i = 0; i < TypedCorpus.ROWS.size(); i++) {
            CorpusRow b = B.read(row(TypedCorpus.ROWS.get(i)).getBytes(StandardCharsets.UTF_8), CorpusRow.class);
            List<Object> got = List.of(cell(b.id()), cell(b.s()), cell(b.s2()), cell(b.i()), cell(b.l()), cell(b.bi()), cell(b.d()), cell(b.dr()),
                    cell(b.dt()), cell(b.f()), cell(b.b()), cell(b.dd()), cell(b.ts()), cell(b.ot()), cell(b.df()));
            assertEquals(expected.get(i), got, "row " + TypedCorpus.ROWS.get(i).id());
        }
    }

    /** Lexical (schema-level) corpus errors are binding errors too; mapping-only errors (precision, rescale, unit) are not. */
    @Test
    void lexicalErrorsAreBindingErrors() {
        for (TypedCorpus.Bad bad : TypedCorpus.ERRORS) {
            String xml = "<r xmlns:xsi='" + TypedCorpus.XSI + "' id='9'>" + bad.xml() + "</r>";
            if (bad.mappingOnly()) {
                B.read(xml.getBytes(StandardCharsets.UTF_8), CorpusRow.class); // binds: the value is representable in Java
            } else {
                assertThrows(XmlException.class, () -> B.read(xml.getBytes(StandardCharsets.UTF_8), CorpusRow.class), bad.name());
            }
        }
    }
}
