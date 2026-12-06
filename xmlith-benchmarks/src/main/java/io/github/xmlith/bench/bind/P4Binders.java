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
package io.github.xmlith.bench.bind;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.Unmarshaller;
import java.io.ByteArrayInputStream;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.validation.Schema;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.binding.ValidatingBinder;
import io.github.xmlith.bench.P4Fixtures;
import io.github.xmlith.bench.P4Rows;

/** P4-v1 validation + binding rows over the P2-v1 model classes. */
public final class P4Binders {
    private P4Binders() {
    }

    public static final List<String> ROWS = List.of("BIND_ONLY", "VALIDATE_THEN_BIND", "FUSED", "JAXB_VALIDATING");

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static P2Binders.Reader reader(String row, String fixture) throws Exception {
        Class model = P2Binders.modelOf(fixture);
        String schemaName = P4Fixtures.schemaOf(fixture);
        byte[] xsd = P4Fixtures.schema(schemaName);
        XmlEngine engine = XmlEngine.secure();
        switch (row) {
            case "BIND_ONLY" -> {
                XmlBinder b = XmlBinder.of(engine, P2Binders.REGISTRY);
                return xml -> b.read(xml, model);
            }
            case "VALIDATE_THEN_BIND" -> {
                XmlBinder b = XmlBinder.of(engine, P2Binders.REGISTRY);
                RecordSchema s = RecordSchema.compile(SchemaSource.bytes(xsd, schemaName + ".xsd"));
                return xml -> {
                    s.validate(engine, XmlSource.bytes(xml), RecordSelection.document(), ValidationOptions.failFast()).requireValid();
                    return b.read(xml, model);
                };
            }
            case "FUSED" -> {
                ValidatingBinder f = ValidatingBinder.of(engine, P2Binders.REGISTRY, RecordSchema.compile(SchemaSource.bytes(xsd, schemaName + ".xsd")));
                return xml -> f.read(XmlSource.bytes(xml), model);
            }
            case "JAXB_VALIDATING" -> {
                JAXBContext ctx = P2Binders.jaxb(model);
                Schema schema = P4Rows.jdkSchema(xsd);
                SAXParserFactory spf = SAXParserFactory.newDefaultNSInstance();
                spf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                spf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                spf.setFeature("http://xml.org/sax/features/external-general-entities", false);
                spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                return xml -> {
                    XMLReader r = spf.newSAXParser().getXMLReader();
                    Unmarshaller u = ctx.createUnmarshaller();
                    u.setSchema(schema);
                    return u.unmarshal(new SAXSource(r, new InputSource(new ByteArrayInputStream(xml))));
                };
            }
            default -> throw new IllegalArgumentException(row);
        }
    }
}
