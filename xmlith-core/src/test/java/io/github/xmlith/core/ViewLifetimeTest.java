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

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.StaleViewException;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.CursorImpl;

/** Generation identifiers never revive an expired view; callback reentrancy contract. */
class ViewLifetimeTest {

    static CursorImpl open(String xml) {
        return (CursorImpl) Xml.ENGINE.open(XmlSource.bytes(Xml.utf8(xml)));
    }

    static void assertStale(ValueView v) {
        assertThrows(StaleViewException.class, v::asString);
        assertThrows(StaleViewException.class, v::utf8Length);
        assertThrows(StaleViewException.class, v::copyUtf8);
        assertThrows(StaleViewException.class, () -> v.readUtf8((b, o, l) -> { }));
        assertThrows(StaleViewException.class, () -> v.contentEquals("x"));
        assertThrows(StaleViewException.class, v::asLong);
    }

    /**
     * Reproduction of the review's simulated collision: with 32-bit generations, advancing the
     * cursor 2^32 times revived an expired view. The seam advances the generation counter without
     * producing billions of events.
     */
    @Test
    void generationRolloverAcross32BitsDoesNotReviveViews() {
        CursorImpl c = open("<r a='first'><x>one</x><x>two</x></r>");
        c.next();
        c.next();
        ValueView attr = c.attributeValue(0);
        long g = c.generation();
        c.next(); // <x>
        c.next(); // TEXT one
        ValueView text = c.text();
        // place the counter so that the next advances land exactly 2^32 past the views' generations
        c.advanceGenerationForTest((g + (1L << 32)) - c.generation() - 1);
        c.next(); // END x
        assertStale(attr);
        c.next(); // <x>
        c.next(); // TEXT two
        assertStale(text);
        assertEquals("two", c.text().asString());
        c.close();
    }

    @Test
    void generationSpaceExhaustionFailsTheCursorInsteadOfWrapping() {
        CursorImpl c = open("<r>a<b/>c</r>");
        c.next();
        c.next();
        c.next();
        ValueView v = c.text();
        c.advanceGenerationForTest(Long.MAX_VALUE - c.generation());
        assertThrows(IllegalStateException.class, c::next);
        assertStale(v);
        assertThrows(IllegalStateException.class, c::next);
        c.close();
    }

    @Test
    void normalizationCacheIsKeyedByGenerationNotReusedAcrossEvents() {
        // CDATA with CR is normalized lazily into the shared scratch buffer
        CursorImpl c = open("<r><![CDATA[a\r\nb]]><x/><![CDATA[c\r\nd]]></r>");
        c.next();
        c.next();
        assertEquals(XmlEvent.CDATA, c.next());
        ValueView first = c.text();
        assertEquals("a\nb", first.asString());
        c.next();
        c.next();
        assertEquals(XmlEvent.CDATA, c.next());
        assertEquals("c\nd", c.text().asString());
        assertStale(first);
        c.close();
    }

    @Test
    void viewsFromFailedCompletedAndClosedCursorsStayStale() {
        CursorImpl failed = open("<r>text<</r>");
        failed.next();
        failed.next();
        failed.next();
        ValueView v1 = failed.text();
        assertThrows(XmlException.class, failed::next);
        assertStale(v1);

        CursorImpl completed = open("<r>last</r>");
        completed.next();
        completed.next();
        completed.next();
        ValueView v2 = completed.text();
        completed.next();
        assertEquals(XmlEvent.END_DOCUMENT, completed.next());
        assertStale(v2);
        completed.close();
        assertStale(v2);

        CursorImpl closed = open("<r a='v'/>");
        closed.next();
        closed.next();
        ValueView v3 = closed.attributeValue(0);
        closed.close();
        assertStale(v3);
    }

    @Test
    void viewsOfOneCursorNeverReadAnotherCursorsData() {
        CursorImpl a = open("<r>alpha</r>");
        CursorImpl b = open("<r>beta</r>");
        a.next();
        a.next();
        a.next();
        ValueView va = a.text();
        a.close();
        b.next();
        b.next();
        b.next();
        assertStale(va);
        assertEquals("beta", b.text().asString());
        b.close();
    }


    @Test
    void advancingInsideABorrowedBufferCallbackIsRejected() {
        CursorImpl c = open("<r>abc<x/></r>");
        c.next();
        c.next();
        c.next();
        ValueView v = c.text();
        List<String> seen = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> v.readUtf8((b, o, l) -> {
            seen.add(new String(b, o, l, java.nio.charset.StandardCharsets.UTF_8));
            c.next();
        }));
        assertEquals(List.of("abc"), seen);
        // the cursor did not move: the view is still live and the next event is <x>
        assertEquals("abc", v.asString());
        assertEquals(XmlEvent.START_ELEMENT, c.next());
        c.close();
    }

    @Test
    void closingInsideACallbackIsRejectedAndSkipSubtreeToo() {
        CursorImpl c = open("<r><![CDATA[a\rb]]><x/></r>");
        c.next();
        c.next();
        c.next();
        ValueView v = c.text();
        assertThrows(IllegalStateException.class, () -> v.readUtf8((b, o, l) -> c.close()));
        assertEquals("a\nb", v.asString());
        c.next();
        assertEquals(XmlEvent.START_ELEMENT, c.event());
        c.close();
    }

    @Test
    void readingOtherAccessorsInsideACallbackKeepsTheBorrowedBufferIntact() {
        CursorImpl c = open("<r><![CDATA[a\rb]]></r>");
        c.next();
        c.next();
        c.next();
        ValueView v = c.text();
        String[] inside = new String[2];
        v.readUtf8((b, o, l) -> {
            inside[0] = v.asString(); // same value, same cache entry
            inside[1] = new String(b, o, l, java.nio.charset.StandardCharsets.UTF_8);
        });
        assertEquals("a\nb", inside[0]);
        assertEquals("a\nb", inside[1]);
        assertTrue(c.depth() == 1);
        c.close();
    }
}
