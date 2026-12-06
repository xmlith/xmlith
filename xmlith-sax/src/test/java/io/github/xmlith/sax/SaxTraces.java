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

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Callback traces for the SAX differential tests. Normalisations, all named: adjacent {@code characters()} calls
 * are merged and empty ones dropped (SAX allows any chunking; the JDK splits at references, Woodstox reports an empty
 * CDATA section as a zero-length call); error positions are compared by line only (the JDK reports the end of the
 * offending construct, Woodstox and this adapter its start); {@code startEntity}/{@code endEntity} for the five
 * predefined entities are not recorded (optional in SAX: the JDK reports them, the kernel expands predefined entities
 * without boundaries); an attribute lookup by an empty local name ({@code getIndex("", "")}, the xmlns attributes
 * under {@code namespace-prefixes}) is not compared (undefined). Per reference ({@link Profile}): Locator positions
 * at {@code startElement} are compared with Woodstox (both report the start of the tag); {@code getValue(qName)} is not
 * compared with Woodstox (it returns null for prefixed qNames); attributes are sorted only for the
 * {@code namespace-prefixes} comparison.
 */
final class SaxTraces {
    private SaxTraces() {
    }

    static final String LEXICAL = "http://xml.org/sax/properties/lexical-handler";
    static final String NS_PREFIXES = "http://xml.org/sax/features/namespace-prefixes";
    static final String XMLNS_URIS = "http://xml.org/sax/features/xmlns-uris";

    static final String[] DOCS = {
        "<?xml version='1.0' standalone='yes'?><a xmlns='urn:d' xmlns:p='urn:p' p:x='1' y='2'><p:b>t&amp;u&#x41;</p:b>"
            + "<c xmlns=''>x</c><!--c--><?pi d?><?pi2?></a>",
        "<r>\n  <x>one<![CDATA[<two>]]>three<![CDATA[]]></x>\n  <y><![CDATA[a]]><![CDATA[b]]></y>\n</r>",
        "<?pi before?>\n<!-- c -->\n<r xml:lang='en'><q xmlns:z='urn:z'><z:w z:a='v'/></q></r>\n<!-- after -->\n<?pi after?>",
        "<p:r xmlns:p='urn:1'><p:a xmlns:p='urn:2'><p:b/></p:a><p:c/><d xmlns='urn:3'><e xmlns=''/></d></p:r>",
        "<r a='&lt;&gt;&amp;&quot;&apos;&#169;'>&lt;&gt;&amp;&quot;&apos;&#169;&#x20AC;&#38;&#60;</r>",
        "<r>\r\n<a b='x\ty\nz'>line1\r\nline2\rline3&#13;</a>\r\n</r>",
        "<a xmlns:p='urn:p'><b><c xmlns:q='urn:q'><d xmlns:p='urn:p2'><p:e q:f='1'/></d></c></b><p:g/></a>",
        "<r><a/><b></b><c> </c><d>\t</d></r>",
        "<é xmlns:中='urn:cjk'><中:名前 中:属性='値'>テキスト</中:名前></é>",
        "<r>" + "abcdefghij".repeat(2000) + "<x/>" + "0123456789".repeat(1500) + "</r>",
        "<?xml version='1.0' encoding='utf-8'?><r/>",
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?><r><?t?><?t  spaced  data ?><?t a?b?></r>",
        "<r xmlns:a='urn:a' xmlns:b='urn:b' a:k='1' b:k='2' k='3' z='4' m='5'/>",
        "<r>é中😀</r>",
        "<r>mixed <b>bold</b> and <i>italic<!--c--> text</i>.<?p?></r>",
    };

    static final String[] UTF16_DOCS = {
        "<?xml version='1.0' encoding='UTF-16'?><r a='é'>中😀<![CDATA[x]]><s>t</s></r>",
        "<r xmlns='urn:u'><a>é</a><!--ü--></r>",
    };

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] utf16be(String doc) {
        return ("﻿" + doc).getBytes(StandardCharsets.UTF_16BE);
    }

    static byte[] utf16le(String doc) {
        return ("﻿" + doc).getBytes(StandardCharsets.UTF_16LE);
    }

    static XMLReader jdk() throws Exception {
        SAXParserFactory f = SAXParserFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        return f.newSAXParser().getXMLReader();
    }

    static XMLReader woodstox() throws Exception {
        SAXParserFactory f = new com.ctc.wstx.sax.WstxSAXParserFactory();
        f.setNamespaceAware(true);
        return f.newSAXParser().getXMLReader();
    }

    static XMLReader engine() {
        return new XmlEngineXMLReader();
    }

    static InputSource bytes(byte[] b) {
        return new InputSource(new ByteArrayInputStream(b));
    }

    static InputSource chars(String s) {
        return new InputSource(new StringReader(s));
    }

    /** What a comparison records: Locator positions, attributes sorted, lookups by qName. */
    record Profile(boolean locations, boolean sortAttributes, boolean qNameLookup, boolean declaration) {
        static final Profile JDK = new Profile(false, false, true, true);
        static final Profile JDK_SORTED = new Profile(false, true, true, true);
        /** Woodstox does not call {@code ContentHandler.declaration} (added in Java 14). */
        static final Profile WOODSTOX = new Profile(true, false, false, false);
    }

    /** Records every callback as a line; text is merged. */
    static class Recorder extends DefaultHandler2 {
        final List<String> out = new ArrayList<>();
        final boolean locations;
        final boolean sortAttributes;
        final boolean qNameLookup;
        final boolean declaration;
        Locator locator;
        private StringBuilder text;

        Recorder(boolean locations, boolean sortAttributes) {
            this(new Profile(locations, sortAttributes, true, true));
        }

        Recorder(Profile p) {
            this.locations = p.locations();
            this.sortAttributes = p.sortAttributes();
            this.qNameLookup = p.qNameLookup();
            this.declaration = p.declaration();
        }

        @Override
        public void declaration(String version, String encoding, String standalone) {
            if (declaration) {
                add("DECL " + version + " " + encoding + " " + standalone);
            }
        }

        void add(String s) {
            flush();
            out.add(s);
        }

        void flush() {
            if (text != null) {
                if (text.length() > 0) {
                    out.add("T " + text);
                }
                text = null;
            }
        }

        @Override
        public void setDocumentLocator(Locator l) {
            locator = l;
            add("locator");
        }

        @Override
        public void startDocument() {
            add("SD");
        }

        @Override
        public void endDocument() {
            add("ED");
        }

        @Override
        public void startPrefixMapping(String prefix, String uri) {
            add("SPM " + prefix + "=" + uri);
        }

        @Override
        public void endPrefixMapping(String prefix) {
            add("EPM " + prefix);
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes a) {
            StringBuilder sb = new StringBuilder("SE {" + uri + "}" + localName + " q=" + qName);
            List<String> atts = new ArrayList<>();
            for (int i = 0; i < a.getLength(); i++) {
                atts.add(" [" + a.getURI(i) + "|" + a.getLocalName(i) + "|" + a.getQName(i) + "|" + a.getType(i) + "=" + a.getValue(i)
                        + (qNameLookup ? " byQ=" + a.getValue(a.getQName(i)) : "")
                        + (a.getLocalName(i).isEmpty() ? "" : " byName=" + a.getIndex(a.getURI(i), a.getLocalName(i))) + "]");
            }
            if (sortAttributes) {
                Collections.sort(atts);
            }
            atts.forEach(sb::append);
            if (locations) {
                sb.append(" @").append(locator.getLineNumber()).append(':').append(locator.getColumnNumber());
            }
            add(sb.toString());
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            add("EE {" + uri + "}" + localName + " q=" + qName);
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (text == null) {
                text = new StringBuilder();
            }
            text.append(ch, start, length);
        }

        @Override
        public void ignorableWhitespace(char[] ch, int start, int length) {
            add("IWS " + length);
        }

        @Override
        public void processingInstruction(String target, String data) {
            add("PI " + target + " [" + data + "]");
        }

        @Override
        public void comment(char[] ch, int start, int length) {
            add("C " + new String(ch, start, length));
        }

        @Override
        public void startCDATA() {
            add("SCD");
        }

        @Override
        public void endCDATA() {
            add("ECD");
        }

        @Override
        public void startDTD(String name, String publicId, String systemId) {
            add("DTD " + name);
        }

        @Override
        public void startEntity(String name) {
            if (!PREDEFINED.contains(name)) {
                add("ENTITY " + name);
            }
        }

        @Override
        public void endEntity(String name) {
            if (!PREDEFINED.contains(name)) {
                add("END-ENTITY " + name);
            }
        }

        @Override
        public void warning(SAXParseException e) {
            add("WARNING " + e.getLineNumber());
        }

        @Override
        public void error(SAXParseException e) {
            add("ERROR " + e.getLineNumber());
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            add("FATAL line " + e.getLineNumber());
            throw e;
        }
    }

    static final List<String> PREDEFINED = List.of("amp", "lt", "gt", "quot", "apos");

    static List<String> trace(XMLReader r, InputSource in, boolean locations, boolean sortAttributes) throws Exception {
        return trace(r, in, new Profile(locations, sortAttributes, true, true));
    }

    /** Parses with a recorder installed as every handler; a thrown SAXParseException ends the trace. */
    static List<String> trace(XMLReader r, InputSource in, Profile p) throws Exception {
        Recorder h = new Recorder(p);
        r.setContentHandler(h);
        r.setErrorHandler(h);
        r.setProperty(LEXICAL, h);
        try {
            r.parse(in);
        } catch (SAXParseException e) {
            h.add("THROWN line " + e.getLineNumber());
        }
        h.flush();
        return h.out;
    }

    /** Drops trailing text before a failure (the JDK may report the valid head of a text run before failing inside it). */
    static List<String> withoutTextBeforeFailure(List<String> t) {
        List<String> out = new ArrayList<>(t);
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i).startsWith("FATAL") && i > 0 && out.get(i - 1).startsWith("T ")) {
                out.remove(i - 1);
                i -= 2;
            }
        }
        return out;
    }
}
