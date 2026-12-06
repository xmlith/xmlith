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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import javax.xml.namespace.QName;
import javax.xml.stream.Location;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.Characters;
import javax.xml.stream.events.Comment;
import javax.xml.stream.events.EndElement;
import javax.xml.stream.events.Namespace;
import javax.xml.stream.events.ProcessingInstruction;
import javax.xml.stream.events.StartDocument;
import javax.xml.stream.events.StartElement;
import javax.xml.stream.events.XMLEvent;

/**
 * Event traces for the StAX event differential tests. Two named comparison profiles:
 * <ul>
 * <li><b>strict</b> (against Woodstox): attribute and namespace order, the CDATA flag of each text event, the
 *     namespaces an EndElement takes out of scope, and (optionally) the start location of every event.</li>
 * <li><b>jdk</b> (against the JDK event reader), with exactly these normalisations: adjacent text events are merged
 *     and the CDATA flag ignored (the JDK splits text at references and reports CDATA as plain characters);
 *     attributes and namespace declarations are compared as sorted sets (the JDK {@code StartElementEvent} keeps
 *     attributes in a {@code HashMap}); EndElement namespaces are omitted (the JDK reports none); an absent version
 *     ({@code null} from the JDK) is read as the documented default {@code 1.0}; the encoding name is not compared
 *     (the JDK reports the detected encoding, for example UTF-16BE for a document declaring UTF-16); a {@code null}
 *     namespace URI (the JDK's value for {@code xmlns=""}) is read as {@code ""}; the predefined {@code xml} prefix
 *     is not looked up (the JDK's {@code StartElement.getNamespaceURI("xml")} returns null; it is always bound).</li>
 * </ul>
 * In both profiles a {@code null} lookup of the default prefix reads as {@code ""} (Woodstox returns null when no
 * default namespace was ever declared; the JDK and this adapter return the NamespaceContext convention {@code ""}).
 * Both profiles merge adjacent text of the same kind (a reference may split long text) and drop whitespace outside
 * the document element (the kernel does not report it). Locations are never part of the JDK profile (the JDK reports
 * the end of each event, Woodstox and this adapter the start).
 */
final class EventTraces {
    private EventTraces() {
    }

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
        "<r>é中</r>",
        "<r>mixed <b>bold</b> and <i>italic<!--c--> text</i>.<?p?></r>",
    };

    /** Documents that also go through UTF-16 (BE and LE, both with a BOM). */
    static final String[] UTF16_DOCS = {
        "<?xml version='1.0' encoding='UTF-16'?><r a='é'>中😀<![CDATA[x]]><s>t</s></r>",
        "<r xmlns='urn:u'><a>é</a><!--ü--></r>",
    };

    static byte[] utf16be(String doc) {
        return ("﻿" + doc).getBytes(StandardCharsets.UTF_16BE);
    }

    static byte[] utf16le(String doc) {
        return ("﻿" + doc).getBytes(StandardCharsets.UTF_16LE);
    }

    static XMLInputFactory woodstox(boolean coalescing) {
        XMLInputFactory f = new com.ctc.wstx.stax.WstxInputFactory();
        f.setProperty(XMLInputFactory.IS_COALESCING, coalescing);
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        return f;
    }

    static XMLInputFactory jdk(boolean coalescing) {
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.IS_COALESCING, coalescing);
        return f;
    }

    static XMLInputFactory engine(boolean coalescing) {
        XMLInputFactory f = new XmlEngineInputFactory();
        f.setProperty(XMLInputFactory.IS_COALESCING, coalescing);
        return f;
    }

    static XMLEventReader events(XMLInputFactory f, byte[] doc) throws XMLStreamException {
        return f.createXMLEventReader(new ByteArrayInputStream(doc));
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String qn(QName n) {
        return "{" + n.getNamespaceURI() + "}" + (n.getPrefix().isEmpty() ? "" : n.getPrefix() + ":") + n.getLocalPart();
    }

    static String loc(Location l) {
        return " @" + l.getLineNumber() + ":" + l.getColumnNumber();
    }

    /** Reads the whole document (closing the reader) into a trace under the given profile. */
    static List<String> trace(XMLEventReader r, boolean strict, boolean locations) throws XMLStreamException {
        List<String> out = new ArrayList<>();
        StringBuilder text = null;
        boolean textCdata = false;
        String textLoc = "";
        int depth = 0;
        try {
            while (r.hasNext()) {
                XMLEvent e = r.nextEvent();
                if (e.isCharacters()) {
                    Characters c = e.asCharacters();
                    if (depth == 0 && c.isWhiteSpace()) {
                        continue;
                    }
                    boolean cd = strict && c.isCData();
                    if (text != null && cd == textCdata) {
                        text.append(c.getData());
                        continue;
                    }
                    flush(out, text, textCdata, textLoc);
                    text = new StringBuilder(c.getData());
                    textCdata = cd;
                    textLoc = locations ? loc(e.getLocation()) : "";
                    continue;
                }
                flush(out, text, textCdata, textLoc);
                text = null;
                String at = locations && e.getEventType() != XMLStreamConstants.START_DOCUMENT
                        && e.getEventType() != XMLStreamConstants.END_DOCUMENT ? loc(e.getLocation()) : "";
                switch (e.getEventType()) {
                    case XMLStreamConstants.START_DOCUMENT -> {
                        StartDocument sd = (StartDocument) e;
                        out.add("SD v=" + (sd.getVersion() == null ? "1.0" : sd.getVersion()) + " encSet=" + sd.encodingSet()
                                + (sd.encodingSet() && strict ? " enc=" + sd.getCharacterEncodingScheme() : "") + " saSet=" + sd.standaloneSet()
                                + " sa=" + sd.isStandalone());
                    }
                    case XMLStreamConstants.START_ELEMENT -> {
                        depth++;
                        out.add(startElement(e.asStartElement(), strict) + at);
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        depth--;
                        EndElement ee = e.asEndElement();
                        StringBuilder sb = new StringBuilder("EE " + qn(ee.getName()));
                        if (strict) {
                            for (Iterator<Namespace> it = ee.getNamespaces(); it.hasNext(); ) {
                                Namespace n = it.next();
                                sb.append(" out:").append(n.getPrefix()).append('=').append(n.getNamespaceURI());
                            }
                        }
                        out.add(sb + at);
                    }
                    case XMLStreamConstants.COMMENT -> out.add("C " + ((Comment) e).getText() + at);
                    case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                        ProcessingInstruction pi = (ProcessingInstruction) e;
                        out.add("PI " + pi.getTarget() + " [" + pi.getData() + "]" + at);
                    }
                    case XMLStreamConstants.END_DOCUMENT -> out.add("ED");
                    default -> out.add("? " + e.getEventType());
                }
            }
            flush(out, text, textCdata, textLoc);
        } finally {
            r.close();
        }
        return out;
    }

    private static void flush(List<String> out, StringBuilder text, boolean cdata, String at) {
        if (text != null) {
            out.add((cdata ? "CD " : "T ") + text + at);
        }
    }

    static String startElement(StartElement se, boolean strict) {
        StringBuilder sb = new StringBuilder("SE " + qn(se.getName()));
        List<String> ns = new ArrayList<>();
        List<String> prefixes = new ArrayList<>();
        prefixes.add(se.getName().getPrefix());
        for (Iterator<Namespace> it = se.getNamespaces(); it.hasNext(); ) {
            Namespace n = it.next();
            String uri = n.getNamespaceURI() == null && !strict ? "" : n.getNamespaceURI();
            ns.add(" xmlns:" + n.getPrefix() + "=" + uri + (n.isDefaultNamespaceDeclaration() ? "(default)" : ""));
            prefixes.add(n.getPrefix());
        }
        List<String> atts = new ArrayList<>();
        for (Iterator<Attribute> it = se.getAttributes(); it.hasNext(); ) {
            Attribute a = it.next();
            atts.add(" @" + qn(a.getName()) + "=" + a.getValue() + " t=" + a.getDTDType() + " spec=" + a.isSpecified()
                    + " byName=" + (se.getAttributeByName(a.getName()) != null));
            prefixes.add(a.getName().getPrefix());
        }
        if (!strict) {
            Collections.sort(ns);
            Collections.sort(atts);
        }
        ns.forEach(sb::append);
        atts.forEach(sb::append);
        prefixes.add("unbound");
        for (String p : prefixes.stream().distinct().sorted().toList()) {
            if (!strict && p.equals("xml")) {
                continue;
            }
            String v = se.getNamespaceURI(p);
            sb.append(" ctx(").append(p).append(")=").append(p.isEmpty() && v == null ? "" : v);
        }
        return sb.toString();
    }

    /** The first event types of a reader, as a compact string (diagnostics). */
    static String types(List<XMLEvent> evs) {
        StringBuilder sb = new StringBuilder();
        for (XMLEvent e : evs) {
            sb.append(e.getEventType()).append(' ');
        }
        return sb.toString().trim();
    }

    static ByteArrayOutputStream bytes() {
        return new ByteArrayOutputStream();
    }
}
