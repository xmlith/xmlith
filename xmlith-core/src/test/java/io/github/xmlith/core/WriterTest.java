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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import javax.xml.stream.XMLInputFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.Copier;
import io.github.xmlith.testkit.FixtureGenerator;
import io.github.xmlith.testkit.NativeEvents;
import io.github.xmlith.testkit.StaxEvents;

/** Writer grammar, escaping and semantic round trip, verified with the JDK parser as independent oracle. */
class WriterTest {

    static String write(XmlWriterOptions o, Consumer<XmlWriter> body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XmlWriter w = Xml.ENGINE.newWriter(out, o, false)) {
            body.accept(w);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    static String write(Consumer<XmlWriter> body) {
        return write(XmlWriterOptions.defaults(), body);
    }

    static String jdkDigest(byte[] xml) throws Exception {
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, false);
        CanonicalDigest d = new CanonicalDigest();
        StaxEvents.pump(f.createXMLStreamReader(new ByteArrayInputStream(xml)), d);
        return d.hex();
    }

    static XmlErrorCode code(Consumer<XmlWriter> body) {
        XmlException e = assertThrows(XmlException.class, () -> write(body));
        assertEquals(XmlErrorCategory.WRITER_ERROR, e.category());
        return e.code();
    }

    @Test
    void exactOutput() {
        assertEquals("<?xml version=\"1.0\" encoding=\"UTF-8\"?><r a=\"1\"><e/>t<![CDATA[c]]><!--m--><?p d?></r>", write(w -> {
            w.writeXmlDeclaration();
            w.writeStartElement("r");
            w.writeAttribute("a", "1");
            w.writeStartElement("e");
            w.writeEndElement();
            w.writeText("t");
            w.writeCData("c");
            w.writeComment("m");
            w.writeProcessingInstruction("p", "d");
            w.writeEndDocument();
        }));
        assertEquals("<r></r>", write(XmlWriterOptions.defaults().withSelfClosingEmpty(false), w -> {
            w.writeStartElement("r");
            w.writeEndDocument();
        }));
    }

    @Test
    void escapingRoundTripsThroughAnIndependentParser() throws Exception {
        String text = "a<b>c&d]]>e\r\nf\tg\"h'i é 😀";
        String attr = "x\ty\nz\r<&>\"' 😀";
        String out = write(w -> {
            w.writeStartElement("r");
            w.writeAttribute("v", attr);
            w.writeText(text);
            w.writeEndDocument();
        });
        var f = XMLInputFactory.newDefaultFactory();
        var r = f.createXMLStreamReader(new ByteArrayInputStream(out.getBytes(StandardCharsets.UTF_8)));
        r.nextTag();
        assertEquals(attr, r.getAttributeValue(null, "v"));
        StringBuilder sb = new StringBuilder();
        while (r.next() != javax.xml.stream.XMLStreamConstants.END_ELEMENT) {
            sb.append(r.getText());
        }
        assertEquals(text, sb.toString());
    }

    @Test
    void cdataContainingTerminatorOrCarriageReturn() throws Exception {
        assertEquals(XmlErrorCode.WRITER_INVALID_CONTENT, code(w -> {
            w.writeStartElement("r");
            w.writeCData("a]]>b");
        }));
        String out = write(XmlWriterOptions.defaults().withSplitCData(true), w -> {
            w.writeStartElement("r");
            w.writeCData("a]]>b\rc");
            w.writeEndDocument();
        });
        var t = Xml.trace(out.getBytes(StandardCharsets.UTF_8));
        assertEquals("T a]]>b\\rc", t.get(2));
    }

    @Test
    void grammarViolationsAreRejected() {
        assertEquals(XmlErrorCode.WRITER_STATE, code(w -> {
            w.writeStartElement("r");
            w.writeText("x");
            w.writeAttribute("late", "1");
        }));
        assertEquals(XmlErrorCode.WRITER_DUPLICATE_ATTRIBUTE, code(w -> {
            w.writeStartElement("r");
            w.writeAttribute("a", "1");
            w.writeAttribute("a", "2");
        }));
        assertEquals(XmlErrorCode.WRITER_DUPLICATE_ATTRIBUTE, code(w -> {
            w.writeStartElement("r");
            w.writeNamespace("p", "u");
            w.writeNamespace("q", "u");
            w.writeAttribute("u", "a", "p", "1");
            w.writeAttribute("u", "a", "q", "2");
        }));
        assertEquals(XmlErrorCode.WRITER_STATE, code(w -> {
            w.writeStartElement("r");
            w.writeEndElement();
            w.writeStartElement("s");
        }));
        assertEquals(XmlErrorCode.WRITER_STATE, code(w -> {
            w.writeStartElement("r");
            w.writeEndElement();
            w.writeEndElement();
        }));
        assertEquals(XmlErrorCode.WRITER_STATE, code(XmlWriter::writeEndDocument));
        assertEquals(XmlErrorCode.WRITER_STATE, code(w -> w.writeText("x")));
        assertEquals(XmlErrorCode.WRITER_STATE, code(w -> {
            w.writeComment("c");
            w.writeXmlDeclaration();
        }));
        assertEquals(XmlErrorCode.WRITER_INVALID_NAME, code(w -> w.writeStartElement("1a")));
        assertEquals(XmlErrorCode.WRITER_INVALID_NAME, code(w -> w.writeStartElement("a:b")));
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, code(w -> {
            w.writeStartElement("r");
            w.writeText("\u0001");
        }));
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, code(w -> {
            w.writeStartElement("r");
            w.writeText("\uD800x");
        }));
        assertEquals(XmlErrorCode.WRITER_INVALID_CHARACTER, code(w -> {
            w.writeStartElement("r");
            w.writeAttribute("a", "￾");
        }));
        assertEquals(XmlErrorCode.WRITER_INVALID_CONTENT, code(w -> w.writeComment("a--b")));
        assertEquals(XmlErrorCode.WRITER_INVALID_CONTENT, code(w -> w.writeComment("a-")));
        assertEquals(XmlErrorCode.WRITER_INVALID_CONTENT, code(w -> w.writeProcessingInstruction("p", "a?>b")));
        assertEquals(XmlErrorCode.WRITER_INVALID_NAME, code(w -> w.writeProcessingInstruction("xml", "a")));
        assertEquals(XmlErrorCode.WRITER_STATE, code(w -> w.writeCData("x")));
    }

    /** Regression: prolog/epilog whitespace is written raw (a character reference is illegal outside the root). */
    @Test
    void whitespaceOutsideRootIsWrittenRaw() {
        String out = write(w -> {
            w.writeText(" \r\n\t");
            w.writeStartElement("r");
            w.writeEndElement();
            w.writeText("\r\n");
            w.writeEndDocument();
        });
        assertEquals(" \r\n\t<r/>\r\n", out);
        assertEquals(java.util.List.of("D", "S {}r", "E {}r", "Z 1 0"), Xml.trace(out.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void writerFailureIsTerminal() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        XmlWriter w = Xml.ENGINE.newWriter(out);
        assertThrows(XmlException.class, () -> w.writeStartElement("1"));
        assertThrows(IllegalStateException.class, () -> w.writeStartElement("ok"));
        w.close();
        w.close();
    }

    @Test
    void namespacesWithoutRepairMustBeDeclared() {
        assertEquals(XmlErrorCode.WRITER_NAMESPACE, code(w -> {
            w.writeStartElement("u", "a", "p");
            w.writeText("x");
        }));
        assertEquals(XmlErrorCode.WRITER_NAMESPACE, code(w -> {
            w.writeStartElement("r");
            w.writeAttribute("u", "a", "", "1");
            w.writeText("x");
        }));
        assertEquals(XmlErrorCode.WRITER_NAMESPACE, code(w -> {
            w.writeStartElement("r");
            w.writeNamespace("xml", "urn:x");
        }));
        assertEquals(XmlErrorCode.WRITER_NAMESPACE, code(w -> {
            w.writeStartElement("r");
            w.writeNamespace("p", "");
        }));
        assertEquals(XmlErrorCode.WRITER_NAMESPACE, code(w -> {
            w.writeStartElement("r");
            w.writeAttribute("xmlns", "u");
        }));
        assertEquals(XmlErrorCode.WRITER_NAMESPACE, code(w -> {
            w.writeStartElement("u", "a", "");
            w.writeNamespace("", "u");
            w.writeStartElement("b");
            w.writeEndDocument();
        }));
        assertEquals("<p:a xmlns:p=\"u\" p:x=\"1\"><b/></p:a>", write(w -> {
            w.writeStartElement("u", "a", "p");
            w.writeAttribute("u", "x", "p", "1");
            w.writeNamespace("p", "u");
            w.writeStartElement("b");
            w.writeEndDocument();
        }));
    }

    @Test
    void namespaceRepairIsDeterministic() {
        XmlWriterOptions repair = XmlWriterOptions.defaults().withRepairNamespaces(true);
        String out = write(repair, w -> {
            w.writeStartElement("u", "a", "p");
            w.writeAttribute("v", "x", "", "1");
            w.writeAttribute("http://www.w3.org/XML/1998/namespace", "lang", "", "en");
            w.writeStartElement("", "b", "");
            w.writeStartElement("w", "c", "");
            w.writeEndDocument();
        });
        assertEquals("<p:a xmlns:p=\"u\" xmlns:ns0=\"v\" ns0:x=\"1\" xml:lang=\"en\"><b><c xmlns=\"w\"/></b></p:a>", out);
        assertEquals(out, write(repair, w -> {
            w.writeStartElement("u", "a", "p");
            w.writeAttribute("v", "x", "", "1");
            w.writeAttribute("http://www.w3.org/XML/1998/namespace", "lang", "", "en");
            w.writeStartElement("", "b", "");
            w.writeStartElement("w", "c", "");
            w.writeEndDocument();
        }));
        assertEquals(List.of("D", "S {u}a {http://www.w3.org/XML/1998/namespace}lang=\"en\" {v}x=\"1\"", "S {}b", "S {w}c", "E {w}c",
                "E {}b", "E {u}a", "Z 3 2"), Xml.trace(out.getBytes(StandardCharsets.UTF_8)));
    }

    /** Regression (writer fuzz seed 101): repair must not rebind a prefix already used on the same element. */
    @Test
    void repairNeverRebindsAPrefixInUseOnTheElement() {
        XmlWriterOptions repair = XmlWriterOptions.defaults().withRepairNamespaces(true);
        String out = write(repair, w -> {
            w.writeStartElement("", "r", "");
            w.writeNamespace("p", "u1");
            w.writeStartElement("", "c", "");
            w.writeAttribute("u1", "a", "p", "1");
            w.writeAttribute("u2", "a", "p", "2");
            w.writeEndDocument();
        });
        assertEquals(java.util.List.of("D", "S {}r", "S {}c {u1}a=\"1\" {u2}a=\"2\"", "E {}c", "E {}r", "Z 2 2"),
                Xml.trace(out.getBytes(StandardCharsets.UTF_8)), out);
        String out2 = write(repair, w -> {
            w.writeStartElement("u1", "r", "p");
            w.writeNamespace("p", "u1");
            w.writeStartElement("u1", "e", "p");
            w.writeAttribute("u2", "x", "p", "1");
            w.writeEndDocument();
        });
        assertEquals(java.util.List.of("D", "S {u1}r", "S {u1}e {u2}x=\"1\"", "E {u1}e", "E {u1}r", "Z 2 1"),
                Xml.trace(out2.getBytes(StandardCharsets.UTF_8)), out2);
    }

    @Test
    void outputBudget() {
        XmlException e = assertThrows(XmlException.class, () -> write(XmlWriterOptions.defaults().withMaxOutputBytes(10), w -> {
            w.writeStartElement("r");
            w.writeText("0123456789".repeat(2000));
            w.writeEndDocument();
        }));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, e.code());
        assertEquals(XmlErrorCategory.LIMIT_EXCEEDED, e.category());
    }

    @ParameterizedTest
    @EnumSource(FixtureGenerator.Shape.class)
    void semanticRoundTripParseWriteParse(FixtureGenerator.Shape shape) throws Exception {
        for (long seed = 1; seed <= 4; seed++) {
            byte[] in = FixtureGenerator.generateBytes(shape, seed, 48 * 1024);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(in)); XmlWriter w = Xml.ENGINE.newWriter(out)) {
                Copier.copy(c, w);
            }
            byte[] written = out.toByteArray();
            String expected = jdkDigest(in);
            // independent oracle reads what our writer produced
            assertEquals(expected, jdkDigest(written), shape + " seed " + seed);
            // and our parser agrees
            try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(written))) {
                assertEquals(expected, NativeEvents.digest(c));
            }
        }
    }

    private static final class List {
        static java.util.List<String> of(String... s) {
            return java.util.List.of(s);
        }
    }
}
