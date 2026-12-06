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

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.testkit.ChunkedInputStream;

/**
 * A caller that never reads values, skips subtrees or filters records must never bypass
 * well-formedness checks. Each document's only defect sits in a value or a skipped region.
 */
class UnreadValueValidationTest {

    static Map<String, byte[]> cases() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        String[][] docs = {
            {"attr-invalid-charref", "<r><rec><e a='x&#0;y'/></rec></r>"},
            {"attr-undefined-entity", "<r><rec><e a='&undef;'/></rec></r>"},
            {"attr-lt", "<r><rec><e a='a<b'/></rec></r>"},
            {"attr-control", "<r><rec><e a='a\u0001b'/></rec></r>"},
            {"attr-unterminated-ref", "<r><rec><e a='&amp'/></rec></r>"},
            {"text-invalid-charref", "<r><rec><e>x&#xFFFE;y</e></rec></r>"},
            {"text-surrogate-charref", "<r><rec><e>&#xD800;</e></rec></r>"},
            {"text-undefined-entity", "<r><rec><e>&nbsp;</e></rec></r>"},
            {"text-control", "<r><rec><e>x\u0002y</e></rec></r>"},
            {"text-cdata-end", "<r><rec><e>x]]>y</e></rec></r>"},
            {"comment-double-hyphen", "<r><rec><!-- a -- b --></rec></r>"},
            {"cdata-control", "<r><rec><![CDATA[a\u0004b]]></rec></r>"},
            {"pi-control", "<r><rec><?p a\u0005b?></rec></r>"},
            {"pi-reserved-target", "<r><rec><?xml v?></rec></r>"},
            {"dup-attr", "<r><rec><e a='1' a='2'/></rec></r>"},
            {"dup-expanded-attr", "<r xmlns:p='u' xmlns:q='u'><rec><e p:a='1' q:a='2'/></rec></r>"},
            {"unbound-prefix-attr", "<r><rec><e p:a='1'/></rec></r>"},
            {"mismatched-end-in-skipped", "<r><rec><e><f></e></f></rec></r>"},
            {"doctype-inside", "<r><rec><!DOCTYPE x></rec></r>"},
        };
        for (String[] d : docs) {
            m.put(d[0], d[1].getBytes(StandardCharsets.UTF_8));
        }
        m.put("text-bad-utf8", bytes("<r><rec><e>x", new byte[] {(byte) 0xC3, 0x28}, "</e></rec></r>"));
        m.put("attr-overlong-utf8", bytes("<r><rec><e a='", new byte[] {(byte) 0xC0, (byte) 0xAF}, "'/></rec></r>"));
        m.put("text-truncated-utf8", bytes("<r><rec><e>", new byte[] {(byte) 0xE2, (byte) 0x82}, "</e></rec></r>"));
        return m;
    }

    static byte[] bytes(String a, byte[] mid, String b) {
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[x.length + mid.length + y.length];
        System.arraycopy(x, 0, out, 0, x.length);
        System.arraycopy(mid, 0, out, x.length, mid.length);
        System.arraycopy(y, 0, out, x.length + mid.length, y.length);
        return out;
    }

    static Iterable<String> names() {
        return cases().keySet();
    }

    static XmlSource[] sources(byte[] doc) {
        return new XmlSource[] {XmlSource.bytes(doc), XmlSource.inputStream(new ChunkedInputStream(doc, 1), true),
            XmlSource.inputStream(new ChunkedInputStream(doc, 3, 7), true)};
    }

    /** Structure-only consumer: event types only, never a value, name or attribute. */
    @ParameterizedTest
    @MethodSource("names")
    void eventsOnly(String name) {
        for (XmlSource src : sources(cases().get(name))) {
            assertThrows(XmlException.class, () -> {
                try (XmlCursor c = Xml.ENGINE.open(src)) {
                    while (c.next() != XmlEvent.END_DOCUMENT) {
                        // nothing read
                    }
                }
            }, name);
        }
    }

    /** Record filter: every <rec> is skipped without reading anything inside it. */
    @ParameterizedTest
    @MethodSource("names")
    void skippedRecords(String name) {
        for (XmlSource src : sources(cases().get(name))) {
            assertThrows(XmlException.class, () -> {
                try (XmlCursor c = Xml.ENGINE.open(src)) {
                    for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                        if (e == XmlEvent.START_ELEMENT && c.depth() == 2) {
                            c.skipSubtree();
                        }
                    }
                }
            }, name);
        }
    }

    /** Session reuse must not change any of this. */
    @ParameterizedTest
    @MethodSource("names")
    void sessionEventsOnly(String name) {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            for (XmlSource src : sources(cases().get(name))) {
                assertThrows(XmlException.class, () -> {
                    try (XmlCursor c = s.open(src)) {
                        while (c.next() != XmlEvent.END_DOCUMENT) {
                            // nothing read
                        }
                    }
                }, name);
            }
        }
    }
}
