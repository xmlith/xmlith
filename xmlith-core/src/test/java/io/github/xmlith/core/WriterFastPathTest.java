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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;

/**
 * (Experiment 1): writer fast paths (ASCII escaping, name output, validated-name/URI caches, char[] text,
 * allocation-free loops) produce exactly the bytes of the reference escaping rules, keep the output limit byte-exact,
 * and never let a cached name excuse an invalid one.
 */
class WriterFastPathTest {
    static final XmlEngine E = XmlEngine.secure();

    /** Reference text / attribute escaping of the writer. */
    static String ref(String s, boolean attr) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            switch (cp) {
                case '<' -> b.append("&lt;");
                case '&' -> b.append("&amp;");
                case '>' -> b.append("&gt;");
                case '\r' -> b.append("&#13;");
                case '"' -> b.append(attr ? "&quot;" : "\"");
                case '\t' -> b.append(attr ? "&#9;" : "\t");
                case '\n' -> b.append(attr ? "&#10;" : "\n");
                default -> b.appendCodePoint(cp);
            }
        }
        return b.toString();
    }

    static String random(Random r) {
        String alphabet = "abcXYZ019 <>&\"'\t\r\n]\u007f\u0080é߿ࠀ中￯😀";
        StringBuilder b = new StringBuilder();
        for (int i = 0, n = r.nextInt(40); i < n; i++) {
            b.appendCodePoint(alphabet.codePointAt(alphabet.offsetByCodePoints(0, r.nextInt(alphabet.codePointCount(0, alphabet.length())))));
        }
        return b.toString();
    }

    @Test
    void outputEqualsTheReferenceEscapingForRandomContent() {
        Random r = new Random(311);
        for (int i = 0; i < 3000; i++) {
            String text = random(r);
            String attr = random(r);
            char[] chars = ("..." + text + "...").toCharArray();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (XmlWriter w = E.newWriter(o, XmlWriterOptions.defaults(), false)) {
                w.writeStartElement("urn:a", "ré", "");
                w.writeNamespace("", "urn:a");
                w.writeAttribute("a", attr);
                w.writeText(text);
                w.writeText(chars, 3, chars.length - 6);
                w.writeStartElement("urn:a", "ré", "");
                w.writeEndElement();
                w.writeEndElement();
                w.writeEndDocument();
            }
            String expected = "<ré xmlns=\"urn:a\" a=\"" + ref(attr, true) + "\">" + ref(text, false) + ref(text, false)
                    + "<ré/></ré>";
            assertEquals(expected, o.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void outputLimitIsByteExactOnTheFastPaths() {
        String text = "abcdefghij".repeat(30) + "&<" + "中".repeat(5);
        String full;
        {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (XmlWriter w = E.newWriter(o, XmlWriterOptions.defaults(), false)) {
                w.writeStartElement("element");
                w.writeAttribute("attr", text);
                w.writeText(text.toCharArray(), 0, text.length());
                w.writeEndElement();
            }
            full = o.toString(StandardCharsets.UTF_8);
        }
        int total = full.getBytes(StandardCharsets.UTF_8).length;
        for (int limit = 1; limit < total; limit++) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            int lim = limit;
            XmlException x = assertThrows(XmlException.class, () -> {
                XmlWriter w = E.newWriter(o, XmlWriterOptions.defaults().withMaxOutputBytes(lim), false);
                w.writeStartElement("element");
                w.writeAttribute("attr", text);
                w.writeText(text.toCharArray(), 0, text.length());
                w.writeEndElement();
                w.close();
            }, "limit " + limit);
            assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, x.code());
            assertTrue(o.size() <= limit, "never more than the limit");
        }
    }

    @Test
    void validatedNameCacheNeverExcusesAnInvalidName() {
        // names that collide in the 128-entry cache with a cached valid name are still validated
        String valid = "a";
        java.util.List<String> colliding = new java.util.ArrayList<>();
        for (int i = 0; colliding.size() < 5 && i < 100_000; i++) {
            String s = "1x" + i; // invalid: starts with a digit
            if ((s.hashCode() & 127) == (valid.hashCode() & 127)) {
                colliding.add(s);
            }
        }
        assertEquals(5, colliding.size());
        for (String bad : colliding) {
            for (boolean attribute : new boolean[] {false, true}) {
                XmlWriter w = E.newWriter(new ByteArrayOutputStream(), XmlWriterOptions.defaults(), false);
                w.writeStartElement(valid); // caches "a" in the colliding slot
                w.writeAttribute(valid, "v");
                XmlException x = assertThrows(XmlException.class, () -> {
                    if (attribute) {
                        w.writeAttribute(bad, "v");
                    } else {
                        w.writeStartElement(bad);
                    }
                }, bad);
                assertEquals(XmlErrorCode.WRITER_INVALID_NAME, x.code());
            }
        }
        // URIs: an invalid URI is rejected after valid ones were cached
        XmlWriter w = E.newWriter(new ByteArrayOutputStream(), XmlWriterOptions.defaults(), false);
        w.writeStartElement("urn:ok", "e", "");
        w.writeNamespace("", "urn:ok");
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, assertThrows(XmlException.class,
                () -> w.writeStartElement("urn:\u0001", "e", "")).code());
    }

    @Test
    void charArrayTextValidatesAndBoundsChecks() {
        try (XmlWriter w = E.newWriter(new ByteArrayOutputStream(), XmlWriterOptions.defaults(), false)) {
            w.writeStartElement("e");
            assertThrows(IndexOutOfBoundsException.class, () -> w.writeText(new char[3], 2, 2));
            assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, assertThrows(XmlException.class,
                    () -> w.writeText(new char[] {'a', '\uD800'}, 0, 2)).code());
        } catch (XmlException ignored) {
            // failed writer
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (XmlWriter w = E.newWriter(o, XmlWriterOptions.defaults(), false)) {
            w.writeText(new char[] {' ', '\n'}, 0, 2); // prolog whitespace path
            w.writeStartElement("e");
            w.writeEndElement();
        }
        assertEquals(" \n<e/>", o.toString(StandardCharsets.UTF_8));
    }

    /** One random document written through writeSimpleElement (with fallback) or through the general API only. */
    static byte[] simpleDoc(long seed, boolean fast, long limit, boolean selfClosing) {
        Random r = new Random(seed);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        XmlWriterOptions opt = XmlWriterOptions.defaults().withMaxOutputBytes(limit).withSelfClosingEmpty(selfClosing);
        io.github.xmlith.core.internal.Utf8XmlWriter w = (io.github.xmlith.core.internal.Utf8XmlWriter) E.newWriter(o, opt, false);
        String[] uris = {"", "urn:a", "urn:b"};
        try {
            w.writeStartElement("urn:a", "root", "");
            w.writeNamespace("", "urn:a");
            int depth = 1;
            for (int i = 0; i < 60; i++) {
                int op = r.nextInt(10);
                String uri = uris[r.nextInt(3)];
                if (op < 2 && depth < 6) {
                    w.writeStartElement(uri, "e" + r.nextInt(3), "");
                    if (r.nextBoolean()) {
                        w.writeNamespace("", uri);
                    }
                    depth++;
                } else if (op < 4 && depth > 1) {
                    w.writeEndElement();
                    depth--;
                } else {
                    String text = random(r);
                    String local = "s" + r.nextInt(4) + (r.nextInt(10) == 0 ? "\u00e9" : "");
                    boolean done = false;
                    if (fast) {
                        if (r.nextBoolean()) {
                            done = w.writeSimpleElement(uri, local, text);
                        } else {
                            char[] c = ("##" + text).toCharArray();
                            done = w.writeSimpleElement(uri, local, c, 2, c.length - 2);
                        }
                    } else {
                        r.nextBoolean();
                    }
                    if (!done) {
                        w.writeStartElement(uri, local, "");
                        if (!uri.equals("urn:a")) {
                            w.writeNamespace("", uri); // a non-default namespace needs a declaration in strict mode
                        }
                        if (!text.isEmpty()) {
                            w.writeText(text);
                        }
                        w.writeEndElement();
                    }
                }
            }
            while (depth-- > 0) {
                w.writeEndElement();
            }
            w.writeEndDocument();
            w.close();
        } catch (XmlException x) {
            return ("FAILED " + x.code() + " after " + o.size()).getBytes(StandardCharsets.UTF_8);
        }
        return o.toByteArray();
    }

    @Test
    void simpleElementFastPathIsByteIdenticalToTheGeneralApi() {
        for (long seed = 0; seed < 400; seed++) {
            for (boolean selfClosing : new boolean[] {true, false}) {
                byte[] general = simpleDoc(seed, false, Long.MAX_VALUE, selfClosing);
                byte[] fast = simpleDoc(seed, true, Long.MAX_VALUE, selfClosing);
                long s = seed;
                assertEquals(new String(general, StandardCharsets.UTF_8), new String(fast, StandardCharsets.UTF_8), () -> "seed " + s);
                if (seed % 20 == 0 && general.length > 10) {
                    for (long limit : new long[] {1, 7, general.length / 3, general.length / 2, general.length - 1}) {
                        assertEquals(new String(simpleDoc(seed, false, limit, selfClosing), StandardCharsets.UTF_8),
                                new String(simpleDoc(seed, true, limit, selfClosing), StandardCharsets.UTF_8), () -> "seed " + s + " limit " + limit);
                    }
                }
            }
        }
        // invalid names and characters fail the same way
        io.github.xmlith.core.internal.Utf8XmlWriter w = (io.github.xmlith.core.internal.Utf8XmlWriter) E.newWriter(new ByteArrayOutputStream(),
                XmlWriterOptions.defaults(), false);
        w.writeStartElement("r");
        assertEquals(XmlErrorCode.WRITER_INVALID_NAME, assertThrows(XmlException.class, () -> w.writeSimpleElement("", "1bad", "x")).code());
        io.github.xmlith.core.internal.Utf8XmlWriter w2 = (io.github.xmlith.core.internal.Utf8XmlWriter) E.newWriter(new ByteArrayOutputStream(),
                XmlWriterOptions.defaults(), false);
        w2.writeStartElement("r");
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, assertThrows(XmlException.class, () -> w2.writeSimpleElement("", "ok", "\u0001")).code());
        io.github.xmlith.core.internal.Utf8XmlWriter w3 = (io.github.xmlith.core.internal.Utf8XmlWriter) E.newWriter(new ByteArrayOutputStream(),
                XmlWriterOptions.defaults(), false);
        assertEquals(false, w3.writeSimpleElement("", "top", "x"), "no open element: not applicable, nothing written");
    }
}
