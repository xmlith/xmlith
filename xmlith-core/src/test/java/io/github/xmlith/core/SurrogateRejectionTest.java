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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlSource;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;

/**
 * Configuration strings with unpaired surrogates (filter constants, namespace binding URIs, attribute namespace URIs) are
 * rejected. Broader tests are in {@link UnicodeConfigurationTest}.
 */
class SurrogateRejectionTest {
    static final byte[] QUESTION_MARK = "<r><x>?</x></r>".getBytes(StandardCharsets.UTF_8);

    static int count(RecordPlan p, byte[] doc) {
        int n = 0;
        try (RecordReader r = p.open(Xml.ENGINE, XmlSource.bytes(doc))) {
            while (r.next()) {
                n++;
            }
        }
        return n;
    }

    /** A STRING filter constant with an unpaired high surrogate matched a literal '?' (UTF-8 replacement). */
    @Test
    void unpairedHighSurrogateFilterConstantIsRejected() {
        RecordPlan.Builder b = RecordPlan.builder(Namespaces.none()).records("/r")
                .field(Field.of("x", "x", FieldType.STRING)).filter(Filter.eq("x", "\uD800"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> count(b.build(), QUESTION_MARK),
                "a malformed constant must be rejected at plan compilation, not replaced by '?'");
        assertTrue(e.getMessage().contains("surrogate"), e.getMessage());
    }

    /** Same for an unpaired low surrogate. */
    @Test
    void unpairedLowSurrogateFilterConstantIsRejected() {
        RecordPlan.Builder b = RecordPlan.builder(Namespaces.none()).records("/r")
                .field(Field.of("x", "x", FieldType.STRING)).filter(Filter.eq("x", "\uDC00"));
        assertThrows(IllegalArgumentException.class, () -> count(b.build(), QUESTION_MARK));
    }

    /** Audit: a namespace binding URI with an unpaired surrogate selected elements in namespace "urn:?". */
    @Test
    void namespaceBindingUriWithUnpairedSurrogateIsRejected() {
        byte[] doc = "<r xmlns:p='urn:?'><p:x>1</p:x></r>".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> count(RecordPlan.builder(Namespaces.of("p", "urn:\uD800"))
                .records("/r").field(Field.of("x", "p:x", FieldType.STRING).required()).build(), doc),
                "the binding URI must be rejected, not silently matched against 'urn:?'");
    }

    /** Audit: a namespaced attribute field (separate UTF-8 conversion in the attribute matcher). */
    @Test
    void attributeNamespaceUriWithUnpairedSurrogateIsRejected() {
        byte[] doc = "<r xmlns:p='urn:?' p:a='1'/>".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> count(RecordPlan.builder(Namespaces.of("p", "urn:\uDFFF"))
                .records("/r").field(Field.of("a", "@p:a", FieldType.STRING).required()).build(), doc));
    }
}
