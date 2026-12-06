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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.StaleViewException;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/** Cursor contract: lifecycle, accessor preconditions, stale views, typed values, sources, locations. */
class CursorContractTest {

    static XmlCursor open(String xml) {
        return Xml.ENGINE.open(XmlSource.bytes(Xml.utf8(xml)));
    }

    @Test
    void eventSequenceAndAccessors() {
        try (XmlCursor c = open("<r a='1'>t<![CDATA[c]]><!--m--><?p d?><e/></r>")) {
            assertEquals(null, c.event());
            assertEquals(XmlEvent.START_DOCUMENT, c.next());
            assertEquals(0, c.depth());
            assertEquals(XmlEvent.START_ELEMENT, c.next());
            assertEquals(1, c.depth());
            assertEquals(new XmlName("", "r", ""), c.name());
            assertEquals(1, c.attributeCount());
            assertEquals("a", c.attributeLocalName(0));
            assertEquals(0, c.attributeIndex("", "a"));
            assertEquals(-1, c.attributeIndex("x", "a"));
            assertEquals(XmlEvent.TEXT, c.next());
            assertEquals("t", c.text().asString());
            assertEquals(XmlEvent.CDATA, c.next());
            assertEquals("c", c.text().asString());
            assertEquals(XmlEvent.COMMENT, c.next());
            assertEquals("m", c.text().asString());
            assertEquals(XmlEvent.PROCESSING_INSTRUCTION, c.next());
            assertEquals("p", c.piTarget());
            assertEquals("d", c.text().asString());
            assertEquals(XmlEvent.START_ELEMENT, c.next());
            assertEquals(2, c.depth());
            assertEquals(XmlEvent.END_ELEMENT, c.next());
            assertEquals("e", c.localName());
            assertEquals(2, c.depth());
            assertEquals(XmlEvent.END_ELEMENT, c.next());
            assertEquals(1, c.depth());
            assertEquals(XmlEvent.END_DOCUMENT, c.next());
            assertEquals(0, c.depth());
            assertThrows(IllegalStateException.class, c::next);
        }
    }

    @Test
    void accessorsForWrongEventThrow() {
        try (XmlCursor c = open("<r>t</r>")) {
            assertThrows(IllegalStateException.class, c::name);
            c.next();
            assertThrows(IllegalStateException.class, c::name);
            assertThrows(IllegalStateException.class, c::text);
            c.next();
            assertThrows(IllegalStateException.class, c::text);
            assertThrows(IndexOutOfBoundsException.class, () -> c.attributeValue(0));
            c.next();
            assertThrows(IllegalStateException.class, c::localName);
            assertThrows(IllegalStateException.class, c::attributeCount);
            assertThrows(IllegalStateException.class, c::piTarget);
        }
    }

    @Test
    void staleViewsAreDetectedNeverReused() {
        try (XmlCursor c = open("<r a='first'>one<b x='second'/>two</r>")) {
            c.next();
            c.next();
            ValueView attr = c.attributeValue(0);
            assertEquals("first", attr.asString());
            c.next();
            ValueView text = c.text();
            assertThrows(StaleViewException.class, attr::asString);
            assertThrows(StaleViewException.class, attr::copyUtf8);
            assertThrows(StaleViewException.class, attr::asLong);
            assertThrows(StaleViewException.class, attr::utf8Length);
            assertThrows(StaleViewException.class, () -> attr.readUtf8((b, o, l) -> { }));
            assertThrows(StaleViewException.class, () -> attr.contentEquals("first"));
            assertEquals("one", text.asString());
            byte[] owned = text.copyUtf8();
            String ownedString = text.asString();
            c.next();
            assertThrows(StaleViewException.class, text::asString);
            assertArrayEquals(Xml.utf8("one"), owned);
            assertEquals("one", ownedString);
            ValueView x = c.attributeValue(0);
            c.close();
            assertThrows(StaleViewException.class, x::asString);
        }
    }

    @Test
    void viewIsStaleAfterFailure() {
        XmlCursor c = open("<r>ok<</r>");
        c.next();
        c.next();
        c.next();
        ValueView v = c.text();
        assertThrows(XmlException.class, c::next);
        assertThrows(StaleViewException.class, v::asString);
        c.close();
    }

    @Test
    void failureIsTerminalAndPreserved() {
        XmlCursor c = open("<r></x>");
        c.next();
        c.next();
        XmlException first = assertThrows(XmlException.class, c::next);
        assertEquals(XmlErrorCode.MISMATCHED_END_TAG, first.code());
        assertEquals(XmlErrorCategory.MALFORMED_XML, first.category());
        IllegalStateException again = assertThrows(IllegalStateException.class, c::next);
        assertSame(first, again.getCause());
        assertThrows(IllegalStateException.class, c::event);
        assertThrows(IllegalStateException.class, c::location);
        c.close();
        c.close(); // idempotent
    }

    @Test
    void closeIsIdempotentAndClosesOwnedStreams() {
        ChunkedInputStream owned = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        XmlCursor c = Xml.ENGINE.open(XmlSource.inputStream(owned, true));
        c.next();
        c.close();
        c.close();
        assertTrue(owned.isClosed());
        assertThrows(IllegalStateException.class, c::next);

        ChunkedInputStream borrowed = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        try (XmlCursor c2 = Xml.ENGINE.open(XmlSource.inputStream(borrowed, false))) {
            NativeEvents.trace(c2);
        }
        assertFalse(borrowed.isClosed());
    }

    @Test
    void completedCursorReleasesOwnedInput() {
        ChunkedInputStream owned = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        XmlCursor c = Xml.ENGINE.open(XmlSource.inputStream(owned, true));
        NativeEvents.trace(c);
        assertTrue(owned.isClosed());
        assertEquals(XmlEvent.END_DOCUMENT, c.event());
        c.close();
    }

    @Test
    void ioErrorsAreSourceErrors() {
        InputStream broken = new InputStream() {
            int n;

            @Override
            public int read() throws IOException {
                if (n++ < 3) {
                    return '<';
                }
                throw new IOException("disk on fire");
            }
        };
        XmlException x = Xml.failure(() -> {
            try (XmlCursor c = Xml.ENGINE.open(XmlSource.inputStream(broken, true))) {
                NativeEvents.trace(c);
            }
        });
        assertEquals(XmlErrorCode.SOURCE_IO_ERROR, x.code());
    }

    @Test
    void allSourceKindsProduceTheSameEvents(@TempDir Path dir) throws IOException {
        byte[] doc = Xml.utf8("<?xml version='1.0'?><r xmlns='u' a='&amp;'>é\r\n<b/>𝄞</r>");
        List<String> ref = Xml.trace(doc);
        Path f = dir.resolve("d.xml");
        Files.write(f, doc);
        byte[] padded = new byte[doc.length + 10];
        System.arraycopy(doc, 0, padded, 5, doc.length);
        ByteBuffer direct = ByteBuffer.allocateDirect(doc.length);
        direct.put(doc).flip();
        for (XmlSource s : List.of(XmlSource.path(f), XmlSource.bytes(padded, 5, doc.length), XmlSource.byteBuffer(direct),
                XmlSource.byteBuffer(ByteBuffer.wrap(padded, 5, doc.length)),
                XmlSource.inputStream(new ByteArrayInputStream(doc), true),
                XmlSource.channel(Channels.newChannel(new ByteArrayInputStream(doc)), true))) {
            try (XmlCursor c = Xml.ENGINE.open(s)) {
                assertEquals(ref, NativeEvents.trace(c), s.getClass().getSimpleName());
            }
        }
        assertEquals(0, direct.position()); // caller's buffer position untouched
    }

    @Test
    void typedConversions() {
        try (XmlCursor c = open("<r i=' 42 ' n='-9223372036854775808' o='9223372036854775808' b=' true ' z='0'"
                + " d='-012.3400' e='1e3' f='' g='+.5' h='12345678901234567890.123'/>")) {
            c.next();
            c.next();
            assertEquals(42, c.attributeValue(0).asInt());
            assertEquals(Long.MIN_VALUE, c.attributeValue(1).asLong());
            assertEquals(XmlErrorCode.NUMERIC_OVERFLOW, assertThrows(XmlException.class, () -> c.attributeValue(2).asLong()).code());
            assertEquals(XmlErrorCode.NUMERIC_OVERFLOW, assertThrows(XmlException.class, () -> c.attributeValue(1).asInt()).code());
            assertTrue(c.attributeValue(3).asBoolean());
            assertFalse(c.attributeValue(4).asBoolean());
            assertEquals(new BigDecimal("-12.3400"), c.attributeValue(5).asDecimal());
            assertEquals(4, c.attributeValue(5).asDecimal().scale());
            assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, assertThrows(XmlException.class, () -> c.attributeValue(6).asDecimal()).code());
            assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, assertThrows(XmlException.class, () -> c.attributeValue(7).asLong()).code());
            assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, assertThrows(XmlException.class, () -> c.attributeValue(0).asBoolean()).code());
            assertEquals(new BigDecimal("0.5"), c.attributeValue(8).asDecimal());
            assertEquals(new BigDecimal("12345678901234567890.123"), c.attributeValue(9).asDecimal());
            // conversion errors do not fail the cursor
            assertEquals(XmlEvent.END_ELEMENT, c.next());
        }
    }

    @Test
    void valueViewContent() {
        try (XmlCursor c = open("<r a='x&amp;y é'>a&lt;b\r\nc</r>")) {
            c.next();
            c.next();
            ValueView a = c.attributeValue(0);
            assertEquals(6, a.utf8Length()); // "x&y é" = 5 chars, 6 bytes
            assertTrue(a.contentEquals("x&y é"));
            assertFalse(a.contentEquals("x&y e"));
            assertFalse(a.contentEquals("x&y é!"));
            c.next();
            ValueView t = c.text();
            assertEquals("a<b\nc", t.asString());
            StringBuilder seen = new StringBuilder();
            t.readUtf8((b, o, l) -> seen.append(new String(b, o, l, java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals("a<b\nc", seen.toString());
            assertEquals(5, t.utf8Length());
        }
    }

    @Test
    void skipSubtreeValidatesSkippedContent() {
        try (XmlCursor c = open("<r><skip a='1'><x>t</x><y/></skip><k/></r>")) {
            c.next();
            c.next();
            c.next();
            c.skipSubtree();
            assertEquals(XmlEvent.END_ELEMENT, c.event());
            assertEquals("skip", c.localName());
            c.next();
            assertEquals("k", c.localName());
        }
        try (XmlCursor c = open("<r><skip><x>&bad;</x></skip></r>")) {
            c.next();
            c.next();
            c.next();
            assertEquals(XmlErrorCode.UNDECLARED_ENTITY, assertThrows(XmlException.class, c::skipSubtree).code());
        }
    }

    @Test
    void locationsAreOneBasedCodePointColumns() {
        String doc = "<r>\n  <a/>\r\n\té<b/>\r<c x='1'\n/></r>";
        try (XmlCursor c = open(doc)) {
            assertEquals(new XmlLocation(0, 1, 1), loc(c, XmlEvent.START_DOCUMENT));
            assertEquals(new XmlLocation(0, 1, 1), loc(c, XmlEvent.START_ELEMENT));
            assertEquals(new XmlLocation(3, 1, 4), loc(c, XmlEvent.TEXT));
            assertEquals(new XmlLocation(6, 2, 3), loc(c, XmlEvent.START_ELEMENT));
            c.next(); // END a
            assertEquals(new XmlLocation(10, 2, 7), loc(c, XmlEvent.TEXT));
            assertEquals(new XmlLocation(15, 3, 3), loc(c, XmlEvent.START_ELEMENT)); // after tab and é (2 bytes)
            c.next();
            assertEquals(new XmlLocation(19, 3, 7), loc(c, XmlEvent.TEXT));
            assertEquals(new XmlLocation(20, 4, 1), loc(c, XmlEvent.START_ELEMENT));
        }
        XmlException x = Xml.failure(() -> Xml.trace(Xml.utf8("<r>\n\n  <a>\n</b>")));
        assertEquals(4, x.location().line());
        assertEquals(1, x.location().column());
        assertEquals(11, x.location().byteOffset());
    }

    @Test
    void locationsSurviveStreamingWindowCompaction() {
        StringBuilder sb = new StringBuilder("<r>\n");
        for (int i = 0; i < 20_000; i++) {
            sb.append("  <item n='").append(i).append("'>é</item>\n");
        }
        sb.append("  <bad></r>");
        XmlException mem = Xml.failure(() -> Xml.trace(Xml.utf8(sb.toString())));
        XmlException str = Xml.failure(() -> {
            try (XmlCursor c = Xml.ENGINE.open(XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(sb.toString()), 4093, 1, 17), true))) {
                NativeEvents.trace(c);
            }
        });
        assertEquals(mem.location(), str.location());
        assertEquals(20_002, mem.location().line());
    }

    private static XmlLocation loc(XmlCursor c, XmlEvent expected) {
        assertEquals(expected, c.next());
        return c.location();
    }
}
