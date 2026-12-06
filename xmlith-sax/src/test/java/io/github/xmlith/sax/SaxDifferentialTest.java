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
package io.github.xmlith.sax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.sax.SaxTraces.DOCS;
import static io.github.xmlith.sax.SaxTraces.NS_PREFIXES;
import static io.github.xmlith.sax.SaxTraces.UTF16_DOCS;
import static io.github.xmlith.sax.SaxTraces.XMLNS_URIS;
import static io.github.xmlith.sax.SaxTraces.bytes;
import static io.github.xmlith.sax.SaxTraces.chars;
import static io.github.xmlith.sax.SaxTraces.engine;
import static io.github.xmlith.sax.SaxTraces.jdk;
import static io.github.xmlith.sax.SaxTraces.trace;
import static io.github.xmlith.sax.SaxTraces.utf16be;
import static io.github.xmlith.sax.SaxTraces.utf16le;
import static io.github.xmlith.sax.SaxTraces.utf8;
import static io.github.xmlith.sax.SaxTraces.withoutTextBeforeFailure;
import static io.github.xmlith.sax.SaxTraces.woodstox;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;

/**
 * The SAX2 adapter against JDK SAX ({@code SAXParserFactory.newDefaultInstance()}, namespace-aware) and Woodstox
 * SAX on the same documents as the StAX event tests: identical callback sequences (content, prefix mappings and their
 * order, attributes with qName/type, PIs, comments, CDATA boundaries), Locator start positions equal to Woodstox's,
 * malformed input failing like the JDK (same callbacks before the failure, same line, then fatalError and the thrown
 * exception, no endDocument).
 */
class SaxDifferentialTest {

    @Test
    void callbackSequencesEqualTheJdk() throws Exception {
        for (String d : DOCS) {
            List<String> ref = trace(jdk(), bytes(utf8(d)), false, false);
            assertEquals(ref, trace(engine(), bytes(utf8(d)), false, false), d);
            assertEquals(ref, trace(engine(), chars(d), false, false), "character stream: " + d);
        }
    }

    @Test
    void callbackSequencesAndLocatorPositionsEqualWoodstox() throws Exception {
        for (String d : DOCS) {
            assertEquals(trace(woodstox(), bytes(utf8(d)), SaxTraces.Profile.WOODSTOX), trace(engine(), bytes(utf8(d)),
                    SaxTraces.Profile.WOODSTOX), d);
        }
    }

    @Test
    void utf16InputEqualsTheJdk() throws Exception {
        for (String d : UTF16_DOCS) {
            for (byte[] b : new byte[][] {utf16be(d), utf16le(d)}) {
                assertEquals(trace(jdk(), bytes(b), false, false), trace(engine(), bytes(b), false, false), d);
            }
        }
    }

    /**
     * {@code namespace-prefixes} (and {@code xmlns-uris}) against the JDK. Attributes are compared as sorted sets: the
     * adapter reports the xmlns attributes before the other attributes (the kernel reports declarations separately),
     * the JDK in document order.
     */
    @Test
    void namespacePrefixesEqualTheJdk() throws Exception {
        for (boolean uris : new boolean[] {false, true}) {
            for (String d : DOCS) {
                XMLReader j = jdk();
                j.setFeature(NS_PREFIXES, true);
                j.setFeature(XMLNS_URIS, uris);
                XMLReader e = engine();
                e.setFeature(NS_PREFIXES, true);
                e.setFeature(XMLNS_URIS, uris);
                assertEquals(trace(j, bytes(utf8(d)), false, true), trace(e, bytes(utf8(d)), false, true), "xmlns-uris=" + uris + ": " + d);
            }
        }
    }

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
        new Bad("<?xml encoding='UTF-8'?><r/>", XmlErrorCategory.MALFORMED_XML),
    };

    @Test
    void malformedInputFailsLikeTheJdk() throws Exception {
        for (Bad b : MALFORMED) {
            List<String> ref = withoutTextBeforeFailure(trace(jdk(), bytes(utf8(b.doc())), false, false));
            assertTrue(ref.get(ref.size() - 1).startsWith("THROWN"), "JDK rejects " + b.doc() + ": " + ref);
            assertEquals(ref, withoutTextBeforeFailure(trace(engine(), bytes(utf8(b.doc())), false, false)), b.doc());
            SAXParseException x = assertThrows(SAXParseException.class, () -> engine().parse(bytes(utf8(b.doc()))), b.doc());
            XmlException cause = assertInstanceOf(XmlException.class, x.getException(), b.doc());
            assertEquals(b.category(), cause.category(), b.doc() + ": " + cause.getMessage());
            assertTrue(x.getColumnNumber() >= 1 && x.getLineNumber() >= 1, b.doc());
            assertTrue(x.getMessage().contains(cause.code().name()), x.getMessage());
        }
    }

    /**
     * Woodstox SAX on the same malformed set: equal callbacks before the failure (Woodstox profile, trailing text
     * dropped) and the same line, except the documents named in {@link #WOODSTOX_DIFFERS} with the reason.
     */
    @Test
    void malformedInputFailsLikeWoodstoxExceptNamedWoodstoxDeviations() throws Exception {
        java.util.Map<String, String> differs = new java.util.TreeMap<>();
        for (Bad b : MALFORMED) {
            List<String> w = withoutTextBeforeFailure(trace(woodstox(), bytes(utf8(b.doc())), SaxTraces.Profile.WOODSTOX));
            List<String> e = withoutTextBeforeFailure(trace(engine(), bytes(utf8(b.doc())), SaxTraces.Profile.WOODSTOX));
            if (!w.equals(e)) {
                differs.put(b.doc(), w + " vs " + e);
            }
        }
        assertEquals(WOODSTOX_DIFFERS.keySet(), differs.keySet(), differs.toString());
    }

    /** Documents where Woodstox SAX deviates; on each the adapter matches the JDK ({@link #malformedInputFailsLikeTheJdk}). */
    static final java.util.Map<String, String> WOODSTOX_DIFFERS = java.util.Map.of(
            "<?xml encoding='UTF-8'?><r/>", "fails before setDocumentLocator/startDocument, without a position (line -1)",
            "<r>\n\n&#0;</r>", "reports the start of the text run (line 1), not the invalid reference (line 3)",
            "<r>text &undefined; more</r>", "reports startEntity(\"undefined\") before failing (and accepts the document when no"
                    + " LexicalHandler is set)");

    /** Without Locator positions: Woodstox counts columns in UTF-16 units, the kernel in code points (the emoji). */
    @Test
    void utf16InputEqualsWoodstox() throws Exception {
        SaxTraces.Profile noPositions = new SaxTraces.Profile(false, false, false, false);
        for (String d : UTF16_DOCS) {
            for (byte[] b : new byte[][] {utf16be(d), utf16le(d)}) {
                assertEquals(trace(woodstox(), bytes(b), noPositions), trace(engine(), bytes(b), noPositions), d);
            }
        }
    }

    @Test
    void malformedUtf8FailsLikeTheJdk() throws Exception {
        byte[] doc = {'<', 'r', '>', (byte) 0xC3, '<', '/', 'r', '>'};
        assertThrows(SAXParseException.class, () -> jdk().parse(bytes(doc)));
        SAXParseException x = assertThrows(SAXParseException.class, () -> engine().parse(bytes(doc)));
        assertEquals(XmlErrorCategory.INVALID_ENCODING, ((XmlException) x.getException()).category());
    }

    /** Valid XML that the JDK accepts and the secure profile rejects (documented restriction): fatalError, no DTD events. */
    @Test
    void secureProfileRejectsDoctypeAndXml11ThatTheJdkAccepts() throws Exception {
        for (String d : new String[] {"<!DOCTYPE r><r/>", "<!DOCTYPE r [<!ENTITY e 'x'>]><r>&e;</r>", "<?xml version='1.1'?><r/>",
            "<!DOCTYPE r SYSTEM 'http://example.invalid/x.dtd'><r/>"}) {
            XMLReader j = jdk();
            j.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            j.setContentHandler(new DefaultHandler());
            j.parse(bytes(utf8(d))); // accepted by the JDK
            List<String> t = trace(engine(), bytes(utf8(d)), false, false);
            assertEquals(List.of("locator", "SD", "FATAL line 1", "THROWN line 1"), t, d);
            SAXParseException x = assertThrows(SAXParseException.class, () -> engine().parse(bytes(utf8(d))));
            XmlErrorCategory c = ((XmlException) x.getException()).category();
            assertTrue(c == XmlErrorCategory.SECURITY_POLICY || c == XmlErrorCategory.UNSUPPORTED_FEATURE, d + ": " + c);
        }
    }
}
