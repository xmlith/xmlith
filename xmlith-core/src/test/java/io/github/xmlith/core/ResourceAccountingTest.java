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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.testkit.ChunkedInputStream;

/**
 * (reservation completeness) and (no retained document state after completion,
 * failure or close), plus linear location resolution. Ownership is checked deterministically by
 * inspecting what the parser still references, not by GC observation.
 */
class ResourceAccountingTest {

    /** Small retained metadata allowed after release (END_DOCUMENT location, counters, empty arrays). */
    static final long RETAINED_AFTER_RELEASE = 1024;

    static CursorImpl streaming(XmlEngine e, String xml, int chunk) {
        return (CursorImpl) e.open(XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(xml), chunk), true));
    }

    /** Drives the cursor, checking after every event that every retained engine array is reserved. */
    static void drive(CursorImpl c, Consumer<CursorImpl> perEvent) {
        Parser p = c.parser();
        for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
            assertTrue(p.retainedArrayBytes() <= p.memoryBudget().used(),
                    () -> "unreserved engine memory: retained " + p.retainedArrayBytes() + " > reserved " + p.memoryBudget().used());
            perEvent.accept(c);
        }
    }

    static void assertReleased(CursorImpl c, byte[] callerArray) {
        Parser p = c.parser();
        assertEquals(0, p.memoryBudget().used(), "reservations released exactly once");
        assertTrue(p.retainedArrayBytes() <= RETAINED_AFTER_RELEASE, () -> "retained " + p.retainedArrayBytes());
        if (callerArray != null) {
            assertFalse(p.retains(callerArray), "caller-owned input still referenced");
        }
    }

    static String bigDocument() {
        StringBuilder sb = new StringBuilder("<r xmlns:a='urn:a'>");
        for (int i = 0; i < 3000; i++) {
            sb.append("<a:n").append(i).append(" xmlns:b='urn:b").append(i).append("' b:x='v&amp;").append(i)
                    .append("' y='1\t2'>t&lt;").append(i).append("\r\n</a:n").append(i).append('>');
        }
        sb.append("<big>").append("z".repeat(300_000)).append("</big><![CDATA[c\r\nd]]></r>");
        return sb.toString();
    }

    @Test
    void everyRetainedArrayIsReservedWhileParsing() {
        for (int chunk : new int[] {1, 7, 4096, 1 << 20}) {
            CursorImpl c = streaming(Xml.ENGINE, bigDocument(), chunk);
            drive(c, x -> { });
            assertReleased(c, null);
            c.close();
            assertReleased(c, null);
        }
    }

    @Test
    void completedInMemoryCursorDropsCallerArrayButKeepsEndLocation() {
        byte[] doc = Xml.utf8("<r>\n<a>x</a>\n</r>\n");
        CursorImpl c = (CursorImpl) Xml.ENGINE.open(XmlSource.bytes(doc));
        drive(c, x -> { });
        assertEquals(XmlEvent.END_DOCUMENT, c.event());
        XmlLocation end = c.location();
        assertEquals(doc.length, end.byteOffset());
        assertEquals(4, end.line());
        assertEquals(1, end.column());
        assertReleased(c, doc);
        assertEquals(0, c.depth());
        c.close();
        assertReleased(c, doc);
    }

    @Test
    void failedCursorReleasesEverything() {
        byte[] doc = Xml.utf8("<r>" + "x".repeat(100_000) + "<a></b></r>");
        CursorImpl c = (CursorImpl) Xml.ENGINE.open(XmlSource.bytes(doc));
        assertThrows(XmlException.class, () -> drive(c, x -> { }));
        assertReleased(c, doc);
        c.close();
        assertReleased(c, doc);

        CursorImpl s = streaming(Xml.ENGINE, "<r>" + "x".repeat(200_000) + "<a></b></r>", 999);
        assertThrows(XmlException.class, () -> drive(s, x -> { }));
        assertReleased(s, null);
    }

    @Test
    void closedEarlyCursorReleasesEverything() {
        byte[] doc = Xml.utf8("<r><a>" + "x".repeat(100_000) + "</a></r>");
        CursorImpl c = (CursorImpl) Xml.ENGINE.open(XmlSource.bytes(doc));
        c.next();
        c.next();
        c.next();
        c.next();
        ValueView text = c.text();
        c.close();
        assertReleased(c, doc);
        assertThrows(io.github.xmlith.StaleViewException.class, text::asString);
    }

    @Test
    void completedCursorNamespaceQueryNeedsNoDocumentTables() {
        CursorImpl c = (CursorImpl) Xml.ENGINE.open(XmlSource.bytes(Xml.utf8("<p:r xmlns:p='u'/>")));
        drive(c, x -> { });
        assertEquals("http://www.w3.org/XML/1998/namespace", c.namespaceUriForPrefix("xml"));
        assertEquals(null, c.namespaceUriForPrefix("p"));
        c.close();
    }

    @Test
    void highWaterIsRecordedAndBoundedByTheLimit() {
        XmlLimits l = XmlLimits.builder().maxWorkingMemoryBytes(256 * 1024).build();
        // a 100 KB token needs a 128 KiB window; growing 64 -> 128 KiB holds both arrays during the copy
        CursorImpl c = streaming(Xml.withLimits(l), "<r>" + "x".repeat(100_000) + "</r>", 4096);
        drive(c, x -> { });
        long hw = c.parser().memoryBudget().highWater();
        assertTrue(hw > 192 * 1024 && hw <= 256 * 1024, "high water " + hw);
        assertEquals(hw, c.managedHighWater());
    }


    static void failsWithin(XmlLimits limits, String xml, int chunk) {
        CursorImpl c = streaming(Xml.withLimits(limits), xml, chunk);
        XmlException x = assertThrows(XmlException.class, () -> drive(c, y -> { }));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, x.code(), x.getMessage());
        assertEquals(limits.maxWorkingMemoryBytes(), x.limit());
        assertReleased(c, null);
    }

    static final XmlLimits TIGHT = XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build();

    @Test
    void manyDistinctNamesUnderTightBudget() {
        StringBuilder sb = new StringBuilder("<r>");
        for (int i = 0; i < 20_000; i++) {
            sb.append("<name_with_some_length_").append(i).append("/>");
        }
        failsWithin(TIGHT, sb.append("</r>").toString(), 512);
    }

    @Test
    void manyNamespaceUrisUnderTightBudget() {
        StringBuilder sb = new StringBuilder("<r>");
        for (int i = 0; i < 20_000; i++) {
            sb.append("<e xmlns:p").append(i).append("='urn:some:long:namespace:").append(i).append("'/>");
        }
        failsWithin(TIGHT, sb.append("</r>").toString(), 512);
    }

    @Test
    void deepNestingWithRebindingUnderTightBudget() {
        XmlLimits l = TIGHT.toBuilder().maxDepth(100_000).build();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20_000; i++) {
            sb.append("<e xmlns='urn:").append(i % 7).append("' xmlns:q='urn:q").append(i % 5).append("'>");
        }
        failsWithin(l, sb.toString(), 512);
    }

    @Test
    void largeDirtyValuesUnderTightBudget() {
        failsWithin(TIGHT.toBuilder().maxAttributeValueLength(1 << 20).build(),
                "<r a='" + "&amp;".repeat(40_000) + "'/>", 512);
        failsWithin(TIGHT, "<r>" + "a\r\n".repeat(40_000) + "</r>", 512);
    }

    @Test
    void manyAttributesUnderTightBudget() {
        XmlLimits l = TIGHT.toBuilder().maxAttributes(100_000).build();
        StringBuilder sb = new StringBuilder("<r");
        for (int i = 0; i < 6000; i++) {
            sb.append(" a").append(i).append("='").append(i).append('\'');
        }
        failsWithin(l, sb.append("/>").toString(), 512);
    }


    /** Additional review item: location() on every event of a single-line document must be linear. */
    @Test
    void locationOnEveryEventOfASingleLineDocumentIsLinear() {
        int n = 50_000;
        String doc = "<r>" + "<a>é</a>".repeat(n) + "</r>";
        for (XmlSource src : new XmlSource[] {XmlSource.bytes(Xml.utf8(doc)),
            XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(doc), 1000), true)}) {
            CursorImpl c = (CursorImpl) Xml.ENGINE.open(src);
            long lastCol = 0;
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                XmlLocation loc = c.location();
                assertEquals(1, loc.line());
                assertTrue(loc.column() >= lastCol);
                lastCol = loc.column();
            }
            long work = c.parser().locationWork();
            assertTrue(work <= 4L * Xml.utf8(doc).length, "location work " + work + " for " + doc.length() + " chars");
            c.close();
        }
    }

    @Test
    void locationsStayExactWhenQueriedOutOfOrderWithinAnEvent() {
        CursorImpl c = (CursorImpl) Xml.ENGINE.open(XmlSource.bytes(Xml.utf8("<r>ab<x/>é<y/>\n<z/></r>")));
        c.next();
        c.next();
        c.next();
        assertEquals(4, c.location().column());
        c.next();
        assertEquals(6, c.location().column());
        assertEquals(6, c.location().column());
        c.next();
        c.next();
        assertEquals(10, c.location().column());
        c.next();
        c.next();
        c.next();
        c.next();
        XmlLocation z = c.location();
        assertEquals(2, z.line());
        assertEquals(1, z.column());
        c.close();
    }

    /** Naive reference: line/column of every event offset, compared for random line ends and multibyte text. */
    @Test
    void locationsMatchANaiveReferenceEverywhere() {
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(42);
        String[] pieces = {"\n", "\r", "\r\n", "é", "𝄞", "abcdefghij", " ", "<e/>", "<f>x</f>", "\r\n\r\n", "\n\r"};
        for (int d = 0; d < 200; d++) {
            StringBuilder sb = new StringBuilder("<r>");
            int n = rnd.nextInt(1, 60);
            for (int k = 0; k < n; k++) {
                sb.append(pieces[rnd.nextInt(pieces.length)]);
            }
            byte[] doc = Xml.utf8(sb.append("</r>\n").toString());
            for (int chunk : new int[] {0, 1, 3, 17}) {
                XmlSource src = chunk == 0 ? XmlSource.bytes(doc) : XmlSource.inputStream(new ChunkedInputStream(doc, chunk), true);
                CursorImpl c = (CursorImpl) Xml.ENGINE.open(src);
                for (XmlEvent e = c.next(); ; e = c.next()) {
                    XmlLocation l = c.location();
                    if (l.line() >= 0) {
                        assertEquals(naive(doc, (int) l.byteOffset()), List.of(l.line(), l.column()),
                                "doc " + d + " chunk " + chunk + " offset " + l.byteOffset());
                    } else {
                        assertTrue(chunk > 0, "in-memory locations are always available");
                    }
                    if (e == XmlEvent.END_DOCUMENT) {
                        assertTrue(l.line() > 0, "END_DOCUMENT location kept");
                        break;
                    }
                }
                c.close();
            }
        }
    }

    static List<Long> naive(byte[] b, int off) {
        long line = 1;
        int ls = 0;
        for (int i = 0; i < off; i++) {
            if (b[i] == '\n' && (i == 0 || b[i - 1] != '\r')) {
                line++;
                ls = i + 1;
            } else if (b[i] == '\n') {
                ls = i + 1;
            } else if (b[i] == '\r') {
                line++;
                ls = i + 1;
            }
        }
        long col = 1;
        for (int i = ls; i < off; i++) {
            if ((b[i] & 0xC0) != 0x80) {
                col++;
            }
        }
        return List.of(line, col);
    }

    /** Error locations agree with the naive reference for random malformed documents, in memory and streamed. */
    @Test
    void errorLocationsMatchANaiveReference() {
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(99);
        String[] pieces = {"\n", "\r", "\r\n", "é", "abc", " ", "<e a='1\n2'/>", "<f>x\r\ny</f>", "<!--c\nd-->", "<?p a\nb?>",
            "<![CDATA[x\r\ny]]>", "<g\n h='v'\r\n/>"};
        String[] bad = {"\u0001", "&bad;", "<", "]]>", "</x>", "&#0;"};
        int checked = 0;
        for (int d = 0; d < 300; d++) {
            StringBuilder sb = new StringBuilder("<r>\n");
            int n = rnd.nextInt(1, 40);
            int at = rnd.nextInt(n);
            for (int k = 0; k < n; k++) {
                if (k == at) {
                    sb.append(bad[rnd.nextInt(bad.length)]);
                }
                sb.append(pieces[rnd.nextInt(pieces.length)]);
            }
            byte[] doc = Xml.utf8(sb.append("</r>").toString());
            for (int chunk : new int[] {0, 1, 5, 64}) {
                XmlSource src = chunk == 0 ? XmlSource.bytes(doc) : XmlSource.inputStream(new ChunkedInputStream(doc, chunk), true);
                XmlException x = null;
                try (CursorImpl c = (CursorImpl) Xml.ENGINE.open(src)) {
                    while (c.next() != XmlEvent.END_DOCUMENT) {
                        // drive
                    }
                } catch (XmlException e) {
                    x = e;
                }
                if (x == null) {
                    continue; // the injected text happened to be well-formed in that context
                }
                XmlLocation l = x.location();
                if (l.line() >= 0) {
                    assertEquals(naive(doc, (int) l.byteOffset()), List.of(l.line(), l.column()),
                            "doc " + d + " chunk " + chunk + " " + x.getMessage());
                    checked++;
                } else {
                    assertTrue(chunk > 0 || l.byteOffset() < 0, "in-memory error locations are available: " + x.getMessage());
                }
            }
        }
        assertTrue(checked > 500, "checked " + checked);
    }
}
