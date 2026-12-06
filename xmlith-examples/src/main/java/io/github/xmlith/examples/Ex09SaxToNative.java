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
package io.github.xmlith.examples;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.sax.XmlEngineSAXParserFactory;

/**
 * Migration: SAX -> native. (1) The existing ContentHandler runs unchanged on the native kernel through the opt-in SAX2
 * adapter (secure profile: DTDs and external entities refused); (2) the pull-based native cursor replaces callbacks.
 */
public final class Ex09SaxToNative {
    static final byte[] XML = "<orders><order id='1'/><order id='2'/></orders>".getBytes(StandardCharsets.UTF_8);

    static List<String> ids(SAXParserFactory f) throws Exception {
        f.setNamespaceAware(true);
        List<String> ids = new ArrayList<>();
        XMLReader r = f.newSAXParser().getXMLReader();
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(String uri, String local, String qName, Attributes atts) {
                if (local.equals("order")) {
                    ids.add(atts.getValue("id"));
                }
            }
        });
        r.parse(new InputSource(new ByteArrayInputStream(XML)));
        return ids;
    }

    public static String run() throws Exception {
        List<String> jdk = ids(SAXParserFactory.newDefaultInstance());
        List<String> nativeSax = ids(new XmlEngineSAXParserFactory()); // explicit object; never registered globally
        List<String> cursor = new ArrayList<>();
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(XML))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT && c.localName().equals("order")) {
                    cursor.add(c.attributeValue(0).asString());
                }
            }
        }
        String doctype;
        try {
            XMLReader r = new XmlEngineSAXParserFactory().newSAXParser().getXMLReader();
            r.parse(new InputSource(new ByteArrayInputStream("<!DOCTYPE r [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><r>&x;</r>"
                    .getBytes(StandardCharsets.UTF_8))));
            doctype = "accepted?!";
        } catch (org.xml.sax.SAXParseException e) {
            doctype = "rejected";
        }
        return "jdk=" + jdk + " native-sax=" + nativeSax + " cursor=" + cursor + " xxe=" + doctype;
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run());
    }
}
