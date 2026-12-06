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

import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.core.internal.ByteInput;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.FixtureGenerator;
import io.github.xmlith.testkit.NativeEvents;

/**
 * Window compaction and growth at every input position: tiny initial windows force
 * {@code Parser.more()} to compact and grow inside every token type.
 * Regression for (index not shifted across compaction in the start-tag whitespace check).
 */
class WindowBoundaryTest {

    static String result(byte[] xml, int window, int... chunks) {
        try (XmlCursor c = new CursorImpl(io.github.xmlith.core.internal.Sources.parser(XmlLimits.secureDefaults(),
                ByteInput.of(new ChunkedInputStream(xml, chunks), true), window))) {
            return NativeEvents.digest(c);
        } catch (XmlException e) {
            return e.code() + " @" + e.location().byteOffset();
        } catch (java.io.IOException e) {
            return "SOURCE_IO_ERROR";
        }
    }

    static String reference(byte[] xml) {
        try (XmlCursor c = Xml.ENGINE.open(io.github.xmlith.XmlSource.bytes(xml))) {
            return NativeEvents.digest(c);
        } catch (XmlException e) {
            return e.code() + " @" + e.location().byteOffset();
        }
    }

    static final List<String> DOCS = List.of(
            "<?xml version='1.0' encoding='UTF-8'?>\n<r xmlns='u' xmlns:p='v' a='1' p:b=\"2&amp;3\"  c='x&#10;y'>"
                    + "<p:e f='é𝄞'/> text &lt;&#x1F600; é\r\nmore<![CDATA[cd]]ata]]><!-- com - ment --><?pi da?ta?>"
                    + "<deep><deeper attr = 'v' >x</deeper ></deep></r>",
            "<a b='1' c='2' d='3' e='4' f='5'>\n  <g h='6'/>\n</a>");

    @Test
    void everyWindowSizeAndChunkingMatchesInMemoryParse() {
        for (String s : DOCS) {
            byte[] b = Xml.utf8(s);
            String ref = reference(b);
            for (int window = 8; window <= 72; window++) {
                for (int[] chunks : new int[][]{{1}, {3}, {window}, {5, 1, 64}}) {
                    assertEquals(ref, result(b, window, chunks), "window " + window + " chunks " + chunks[0]);
                }
            }
        }
    }

    @Test
    void generatedShapesWithSmallWindows() {
        for (FixtureGenerator.Shape shape : FixtureGenerator.Shape.values()) {
            byte[] b = FixtureGenerator.generateBytes(shape, 7, 24 * 1024);
            String ref = reference(b);
            for (int window : new int[]{8, 9, 13, 64, 100, 1000, 4096}) {
                assertEquals(ref, result(b, window, 4093, 1, 17), shape + " window " + window);
            }
        }
    }

    @Test
    void truncatedUtf8AfterCompaction() {
        byte[] head = Xml.utf8("<abcdefghij>xyz");
        for (byte[] tail : new byte[][]{{(byte) 0xC3}, {(byte) 0xE2, (byte) 0x82}, {(byte) 0xF0, (byte) 0x9F, (byte) 0x98}}) {
            byte[] b = new byte[head.length + tail.length];
            System.arraycopy(head, 0, b, 0, head.length);
            System.arraycopy(tail, 0, b, head.length, tail.length);
            String ref = reference(b);
            for (int window = 8; window <= 24; window++) {
                assertEquals(ref, result(b, window, 1), "window " + window);
                assertEquals(ref, result(b, window, 5), "window " + window);
            }
        }
    }

    @Test
    void invalidDocumentsFailIdenticallyAtEveryWindowSize() {
        // includes truncation inside end tags, markup declarations and UTF-8 sequences after compaction
        for (String s : List.of("<a b='1'c='2'/>", "<a>x]]>y</a>", "<a><b></c></a>", "<a b='1' b='2'/>",
                "<abcdefghij>xyz</abc", "<abcdefghij>xyz</abcdefghij", "<abcdefghij>xyz</abX", "<abcdefghij>xyz<!-",
                "<abcdefghij>xyz<!DOC", "<abcdefghij>xyz\r", "<abcdefghij/>  <!",
                "<abcdefghij/>  <!DOCTY", "<abcdefghij>xyz</abcdefghi>")) {
            byte[] b = Xml.utf8(s);
            String ref = reference(b);
            for (int window = 8; window <= 24; window++) {
                for (int[] ch : new int[][]{{1}, {7}, {3, 1}, {window}}) {
                    assertEquals(ref, result(b, window, ch), s + " window " + window + " chunk " + ch[0]);
                }
            }
        }
    }
}
