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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.StaleViewException;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/** Reusable sessions reset all document state and never expose earlier documents. */
class SessionTest {

    static List<String> fresh(String xml) {
        return Xml.trace(Xml.utf8(xml));
    }

    static List<String> viaSession(XmlSession s, String xml, boolean streaming) {
        byte[] b = Xml.utf8(xml);
        XmlSource src = streaming ? XmlSource.inputStream(new ChunkedInputStream(b, 3), true) : XmlSource.bytes(b);
        try (XmlCursor c = s.open(src)) {
            return NativeEvents.trace(c);
        }
    }

    static final String[] DOCS = {
        "<a xmlns='u1' xmlns:p='u2' p:x='1' y='&amp;'>t<p:b/>é\r\n<![CDATA[c]]><!--k--><?pi d?></a>",
        "<b xmlns:p='other'><p:c p:x='2'/>text</b>",
        "<?xml version='1.0'?><r><a><a><a/></a></a></r>",
        "<x y='&#x10000;'>\r\r\n&lt;</x>",
        "<p:a xmlns:p='u2'/>",
    };

    @Test
    void everyDocumentMatchesAFreshParseInAnyOrder() {
        SplittableRandom rnd = new SplittableRandom(7);
        try (XmlSession s = Xml.ENGINE.newSession()) {
            for (int i = 0; i < 200; i++) {
                String d = DOCS[rnd.nextInt(DOCS.length)];
                assertEquals(fresh(d), viaSession(s, d, rnd.nextBoolean()), d);
            }
            assertEquals(200, s.documents());
            assertEquals(1, s.workspacesCreated());
        }
    }

    @Test
    void namespaceBindingsDoNotLeakBetweenDocuments() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            viaSession(s, "<a xmlns:p='u'><p:b/></a>", false);
            // p is unbound in the next document: must fail exactly as a fresh parse does
            XmlException x = assertThrows(XmlException.class, () -> viaSession(s, "<p:b/>", false));
            assertEquals(XmlErrorCode.UNBOUND_PREFIX, x.code());
            try (XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<r/>")))) {
                c.next();
                c.next();
                assertNull(c.namespaceUriForPrefix("p"));
            }
        }
    }

    @Test
    void quotaDepthAndLocationsRestartPerDocument() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxDistinctNames(2).maxDepth(2).build());
        try (XmlSession s = e.newSession()) {
            for (int i = 0; i < 5; i++) {
                assertEquals(fresh("<a><b/></a>"), viaSession(s, "<a><b/></a>", i % 2 == 0));
                assertEquals(fresh("<c><d/></c>"), viaSession(s, "<c><d/></c>", false)); // new names: quota restarted
            }
            XmlException x = assertThrows(XmlException.class, () -> viaSession(s, "<a><a><a/></a></a>", false));
            assertEquals(XmlErrorCode.DEPTH_LIMIT, x.code());
            try (XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("\n\n<z/>")))) {
                c.next();
                c.next();
                XmlLocation l = c.location();
                assertEquals(3, l.line());
                assertEquals(1, l.column());
                assertEquals(2, l.byteOffset());
            }
        }
    }

    @Test
    void failedDocumentDoesNotAffectTheNext() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            for (String bad : new String[] {"<a><b></a>", "<a x='1' x='2'/>", "<a>&undefined;</a>", "<a xmlns:p='u'><p:b>"}) {
                assertThrows(XmlException.class, () -> viaSession(s, bad, false));
                assertEquals(fresh(DOCS[0]), viaSession(s, DOCS[0], true));
            }
            assertEquals(1, s.workspacesCreated());
        }
    }

    @Test
    void oneOpenCursorAtATime() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<a/>")));
            c.next();
            assertThrows(IllegalStateException.class, () -> s.open(XmlSource.bytes(Xml.utf8("<b/>"))));
            c.close();
            try (XmlCursor c2 = s.open(XmlSource.bytes(Xml.utf8("<b/>")))) {
                c2.next();
            }
        }
    }

    @Test
    void openRejectedWhileBusyClosesHandedOverInput() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<a/>")));
            ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<b/>"), 2);
            assertThrows(IllegalStateException.class, () -> s.open(XmlSource.inputStream(in, true)));
            assertEquals(1, in.closeCount()); // handed over with closeWithCursor: a failed open closes it
            c.close();
        }
    }

    @Test
    void viewsOfAnEarlierLeaseStayStaleAndNeverSeeLaterData() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            XmlCursor c1 = s.open(XmlSource.bytes(Xml.utf8("<a x='first'>one</a>")));
            c1.next();
            c1.next();
            ValueView attr = c1.attributeValue(0);
            c1.next();
            ValueView text = c1.text();
            c1.close();
            try (XmlCursor c2 = s.open(XmlSource.bytes(Xml.utf8("<a x='second'>two</a>")))) {
                c2.next();
                c2.next();
                c2.next();
                assertThrows(StaleViewException.class, attr::asString);
                assertThrows(StaleViewException.class, text::asString);
                assertEquals("two", c2.text().asString());
            }
            assertThrows(StaleViewException.class, text::asString);
            assertFalse(((CursorImpl) c1).holdsWorkspace());
        }
    }

    @Test
    void completedCursorKeepsOnlyMinimalState() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            byte[] doc = Xml.utf8("<a>\n</a>");
            CursorImpl c = (CursorImpl) s.open(XmlSource.bytes(doc));
            NativeEvents.trace(c);
            assertFalse(c.holdsWorkspace());
            assertEquals(XmlEvent.END_DOCUMENT, c.event());
            assertEquals(0, c.depth());
            assertEquals(2, c.location().line());
            assertThrows(IllegalStateException.class, c::localName);
            // the workspace went back to the session and no longer references the caller's array
            CursorImpl next = (CursorImpl) s.open(XmlSource.bytes(Xml.utf8("<b/>")));
            assertFalse(next.parser().retains(doc));
            next.close();
        }
    }

    @Test
    void largeBuffersAreNotRetainedAcrossLeases() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            String big = "<a b='" + "&amp;".repeat(100_000) + "'>" + "x\r\n".repeat(100_000) + "</a>";
            viaSession(s, big, true);
            CursorImpl c = (CursorImpl) s.open(XmlSource.bytes(Xml.utf8("<r/>")));
            assertTrue(c.parser().retainedArrayBytes() < 200_000, "retained " + c.parser().retainedArrayBytes());
            assertTrue(c.parser().retainedArrayBytes() <= c.parser().memoryBudget().used());
            c.close();
        }
    }

    @Test
    void reservationsAreReleasedAtEveryLeaseEndAndRetakenAtOpen() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            for (int i = 0; i < 3; i++) {
                CursorImpl c = (CursorImpl) s.open(XmlSource.inputStream(new ChunkedInputStream(Xml.utf8(DOCS[0]), 5), true));
                var p = c.parser();
                for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                    assertTrue(p.retainedArrayBytes() <= p.memoryBudget().used());
                }
                assertEquals(0, p.memoryBudget().used());
                c.close();
            }
        }
    }

    @Test
    void closedSessionRejectsOpenAndClosesTheActiveCursor() {
        XmlSession s = Xml.ENGINE.newSession();
        ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<a><b/></a>"), 2);
        XmlCursor c = s.open(XmlSource.inputStream(in, true));
        c.next();
        s.close();
        s.close();
        assertEquals(1, in.closeCount());
        assertThrows(IllegalStateException.class, c::next);
        assertThrows(IllegalStateException.class, () -> s.open(XmlSource.bytes(Xml.utf8("<a/>"))));
    }

    @Test
    void tinyBudgetSessionsStillWork() {
        XmlEngine e = Xml.withLimits(XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build());
        try (XmlSession s = e.newSession()) {
            for (int i = 0; i < 20; i++) {
                assertEquals(fresh(DOCS[i % DOCS.length]), viaSession(s, DOCS[i % DOCS.length], i % 3 != 0));
            }
        }
    }

    @Test
    void sessionStringCacheIsBoundedAndAccounted() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            long maxRetained = 0;
            for (int d = 0; d < 3000; d++) {
                String doc = "<n" + d + " a" + d + "='v' xmlns:p" + d + "='urn:" + d + "'><p" + d + ":x/></n" + d + ">";
                CursorImpl c = (CursorImpl) s.open(XmlSource.bytes(Xml.utf8(doc)));
                var p = c.parser();
                for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                    assertTrue(p.retainedArrayBytes() <= p.memoryBudget().used());
                    maxRetained = Math.max(maxRetained, p.retainedArrayBytes());
                }
                if (d % 500 == 0) {
                    assertEquals(fresh(doc), viaSession(s, doc, true));
                }
            }
            // two caches of at most 1,024 entries / 16 KiB pool plus default tables
            assertTrue(maxRetained < 400_000, "retained " + maxRetained);
            assertEquals(1, s.workspacesCreated());
        }
    }

    @Test
    void cachedNamesAreEqualStringsAcrossDocuments() {
        try (XmlSession s = Xml.ENGINE.newSession()) {
            String first = null;
            // the cache exists from the first reset on: the 2nd document caches the name, the 3rd reuses it
            for (int i = 0; i < 2; i++) {
                try (XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<héllo/>")))) {
                    c.next();
                    c.next();
                    first = c.localName();
                }
            }
            try (XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<héllo/>")))) {
                c.next();
                c.next();
                assertEquals("héllo", c.localName());
                assertTrue(first == c.localName(), "the session reuses the cached String instance");
            }
            try (XmlCursor c = s.open(XmlSource.bytes(Xml.utf8("<hello/>")))) {
                c.next();
                c.next();
                assertEquals("hello", c.localName());
            }
        }
    }
}
