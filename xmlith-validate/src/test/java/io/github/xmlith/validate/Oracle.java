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
package io.github.xmlith.validate;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Differential reference: the JDK provider with secure-processing limits off (OD-V02: the 5,000-node expansion
 * limit is a resource limit, not a validity rule). Test schemas only.
 */
final class Oracle {
    static final XmlEngine ENGINE = XmlEngine.secure();

    enum Verdict { VALID, INVALID, REFUSED, FAILED }

    private Oracle() {
    }

    /**
     * Semantic-oracle configuration (OD-V02): the content-model expansion limit is a resource limit, not a validity
     * rule. JDK 24+ keeps {@code jdk.xml.maxOccurLimit} at 5,000 even with secure processing off, so it is lifted
     * explicitly (fresh-checkout JDK 25 run).
     */
    static void semantic(SchemaFactory f) throws SAXException {
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, false);
        f.setProperty("jdk.xml.maxOccurLimit", 0);
    }

    static Schema jdk(String xsd) {
        try {
            SchemaFactory f = SchemaFactory.newDefaultInstance();
            semantic(f);
            f.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                }

                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            return f.newSchema(new StreamSource(new StringReader(xsd)));
        } catch (SAXException e) {
            return null;
        }
    }

    static boolean jdkValid(Schema s, String xml) {
        try {
            s.newValidator().validate(new StreamSource(new StringReader(xml)));
            return true;
        } catch (SAXException e) {
            return false;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static RecordSchema nativeOrNull(String xsd, StringBuilder why) {
        try {
            return RecordSchema.compile(SchemaSource.bytes(xsd.getBytes(StandardCharsets.UTF_8), "t.xsd"));
        } catch (SchemaException e) {
            if (why != null) {
                why.append(e.getMessage());
            }
            return null;
        }
    }

    static Verdict nativeVerdict(RecordSchema s, String xml) {
        ValidationReport r = s.validate(ENGINE, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), RecordSelection.document(),
                ValidationOptions.collect(100));
        return verdict(r);
    }

    static Verdict verdict(ValidationReport r) {
        if (r.status() == ValidationReport.Status.FAILED) {
            return Verdict.FAILED;
        }
        if (r.isValid()) {
            return Verdict.VALID;
        }
        boolean allRefusal = !r.errors().isEmpty() && r.errors().stream().allMatch(e -> e.code().isRefusal());
        boolean anyRefusal = r.errors().stream().anyMatch(e -> e.code().isRefusal());
        if (allRefusal || anyRefusal && r.errors().stream().noneMatch(e -> !e.code().isRefusal())) {
            return Verdict.REFUSED;
        }
        return anyRefusal ? Verdict.REFUSED : Verdict.INVALID;
    }
}
