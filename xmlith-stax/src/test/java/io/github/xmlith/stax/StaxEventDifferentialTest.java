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
package io.github.xmlith.stax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static io.github.xmlith.stax.EventTraces.DOCS;
import static io.github.xmlith.stax.EventTraces.UTF16_DOCS;
import static io.github.xmlith.stax.EventTraces.engine;
import static io.github.xmlith.stax.EventTraces.events;
import static io.github.xmlith.stax.EventTraces.jdk;
import static io.github.xmlith.stax.EventTraces.trace;
import static io.github.xmlith.stax.EventTraces.utf16be;
import static io.github.xmlith.stax.EventTraces.utf16le;
import static io.github.xmlith.stax.EventTraces.utf8;
import static io.github.xmlith.stax.EventTraces.woodstox;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;

/**
 * The StAX event reader against Woodstox (strict profile, including event start locations) and the JDK event
 * reader (normalised profile, see {@link EventTraces}), in both coalescing modes, over UTF-8 bytes, a Reader and
 * UTF-16 (BE/LE with BOM); malformed input fails in all three with the same line and the same events before the
 * failure.
 */
class StaxEventDifferentialTest {

    @Test
    void eventSequencesEqualWoodstoxStrictlyIncludingLocations() throws Exception {
        for (boolean coalescing : new boolean[] {false, true}) {
            for (String d : DOCS) {
                List<String> ref = trace(events(woodstox(coalescing), utf8(d)), true, true);
                assertEquals(ref, trace(events(engine(coalescing), utf8(d)), true, true), "coalescing=" + coalescing + ": " + d);
                assertEquals(ref, trace(engine(coalescing).createXMLEventReader(new StringReader(d)), true, true),
                        "Reader, coalescing=" + coalescing + ": " + d);
            }
        }
    }

    @Test
    void eventSequencesEqualTheJdkUnderTheNamedNormalisations() throws Exception {
        for (boolean coalescing : new boolean[] {false, true}) {
            for (String d : DOCS) {
                List<String> ref = trace(events(jdk(coalescing), utf8(d)), false, false);
                assertEquals(ref, trace(events(engine(coalescing), utf8(d)), false, false), "coalescing=" + coalescing + ": " + d);
            }
        }
    }

    @Test
    void utf16InputEqualsBothReferences() throws Exception {
        for (String d : UTF16_DOCS) {
            for (byte[] b : new byte[][] {utf16be(d), utf16le(d)}) {
                // Woodstox counts columns in UTF-16 units, the kernel in code points: no locations for the surrogate pair.
                // The declared name is reported as declared (UTF-16), as Woodstox does; the JDK reports UTF-16BE/LE.
                assertEquals(trace(events(woodstox(false), b), true, false), trace(events(engine(false), b), true, false), d);
                assertEquals(trace(events(jdk(false), b), false, false), trace(events(engine(false), b), false, false), d);
            }
        }
    }

    /** A malformed document, the category the engine must report, and whether the JDK also rejects it. */
    record Bad(String doc, XmlErrorCategory category) {
    }

    static final Bad[] MALFORMED = {
        new Bad("<r>\n<a></b></r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r>\n<a>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r>text &undefined; more</r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r>\n\n&#0;</r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r>\n<x a='1' a='2'/></r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r><x a='<'/></r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r>\n<p:x/></r>", XmlErrorCategory.NAMESPACE_ERROR),
        new Bad("<r>a ]]> b</r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r><!-- a -- b --></r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r/>\n<s/>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r/>junk", XmlErrorCategory.MALFORMED_XML),
        new Bad("", XmlErrorCategory.MALFORMED_XML),
        new Bad("<?xml version='1.0'?>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r>\u0001</r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<r xmlns:p=''/>", XmlErrorCategory.NAMESPACE_ERROR),
        new Bad("<r xmlns:xml='urn:x'/>", XmlErrorCategory.NAMESPACE_ERROR),
        new Bad("<r>\n<a:b:c/></r>", XmlErrorCategory.NAMESPACE_ERROR),
        new Bad("<r>\n<x p:a='1' xmlns:q='urn:q'/></r>", XmlErrorCategory.NAMESPACE_ERROR),
        new Bad("<r><1x/></r>", XmlErrorCategory.MALFORMED_XML),
        new Bad("<?xml version='1.0'?><?xml version='1.0'?><r/>", XmlErrorCategory.MALFORMED_XML),
    };

    /** Events delivered before the failure (strict profile, no locations) and the failure's line. */
    record Outcome(List<String> before, XMLStreamException error) {
    }

    static Outcome run(XMLInputFactory f, byte[] doc) {
        List<String> before = new ArrayList<>();
        try {
            XMLEventReader r = events(f, doc);
            while (r.hasNext()) {
                before.add(EventTraces.types(List.of(r.nextEvent())));
            }
            return new Outcome(before, null);
        } catch (XMLStreamException e) {
            return new Outcome(before, e);
        }
    }

    @Test
    void malformedInputFailsLikeBothReferences() {
        for (Bad b : MALFORMED) {
            byte[] doc = utf8(b.doc());
            Outcome w = run(woodstox(false), doc);
            Outcome j = run(jdk(false), doc);
            Outcome e = run(engine(false), doc);
            assertNotNull(w.error(), "Woodstox rejects " + b.doc());
            assertNotNull(j.error(), "JDK rejects " + b.doc());
            if (e.error() == null) {
                fail("engine accepted " + b.doc());
            }
            // Woodstox may deliver the valid head of a text run before failing inside it; the kernel validates a whole
            // text run before delivering it. Trailing text events are therefore not compared.
            assertEquals(withoutTrailingText(w.before()), withoutTrailingText(e.before()), "event types before the failure: " + b.doc());
            assertEquals(w.error().getLocation().getLineNumber(), e.error().getLocation().getLineNumber(), "line: " + b.doc());
            assertEquals(j.error().getLocation().getLineNumber(), e.error().getLocation().getLineNumber(), "JDK line: " + b.doc());
            XmlException cause = assertInstanceOf(XmlException.class, e.error().getNestedException(), b.doc());
            assertEquals(b.category(), cause.category(), b.doc() + ": " + cause.getMessage());
            assertTrue(e.error().getLocation().getColumnNumber() >= 1, b.doc());
        }
    }

    static List<String> withoutTrailingText(List<String> types) {
        List<String> l = new ArrayList<>(types);
        while (!l.isEmpty() && (l.get(l.size() - 1).equals("4") || l.get(l.size() - 1).equals("12"))) {
            l.remove(l.size() - 1);
        }
        return l;
    }

    @Test
    void malformedUtf8FailsLikeBothReferences() {
        byte[] doc = {'<', 'r', '>', (byte) 0xC3, '<', '/', 'r', '>'};
        assertNotNull(run(woodstox(false), doc).error());
        assertNotNull(run(jdk(false), doc).error());
        Outcome e = run(engine(false), doc);
        XmlException cause = assertInstanceOf(XmlException.class, e.error().getNestedException());
        assertEquals(XmlErrorCategory.INVALID_ENCODING, cause.category());
    }

    /** Valid XML that both references accept and the secure profile rejects (documented profile restriction). */
    @Test
    void secureProfileRejectsDoctypeAndXml11ThatTheReferencesAccept() {
        String[] profile = {"<!DOCTYPE r><r/>", "<!DOCTYPE r [<!ENTITY e 'x'>]><r/>", "<?xml version='1.1'?><r/>"};
        for (String d : profile) {
            assertEquals(null, run(woodstox(false), utf8(d)).error(), "Woodstox accepts " + d);
            assertEquals(null, run(jdk(false), utf8(d)).error(), "JDK accepts " + d);
            XMLStreamException x = run(engine(false), utf8(d)).error();
            assertNotNull(x, "secure profile rejects " + d);
            XmlException cause = assertInstanceOf(XmlException.class, x.getNestedException(), d);
            assertTrue(cause.category() == XmlErrorCategory.SECURITY_POLICY || cause.category() == XmlErrorCategory.UNSUPPORTED_FEATURE,
                    d + ": " + cause.category());
        }
    }
}
