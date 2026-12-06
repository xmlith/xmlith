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
package io.github.xmlith.examples.docs;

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

/** Documentation example: migrating SAX handlers to the SAX2 adapter, then to the native cursor. */
public final class FromSaxExample {
    private FromSaxExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<orders><order id='1'/><order id='2'/></orders>".getBytes(StandardCharsets.UTF_8);

    // tag::before[]
    static List<String> ids(SAXParserFactory factory, byte[] xml) throws Exception {
        factory.setNamespaceAware(true);
        List<String> ids = new ArrayList<>();
        XMLReader reader = factory.newSAXParser().getXMLReader();
        reader.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(String uri, String local, String qName, Attributes atts) {
                if (local.equals("order")) {
                    ids.add(atts.getValue("id"));
                }
            }
        });
        reader.parse(new InputSource(new ByteArrayInputStream(xml)));
        return ids;
    }
    // end::before[]

    public static void main(String[] args) throws Exception {
        // tag::swap-factory[]
        List<String> before = ids(SAXParserFactory.newDefaultInstance(), XML); // the JDK's SAX parser
        List<String> after = ids(new XmlEngineSAXParserFactory(), XML);        // the only change: the factory
        // end::swap-factory[]
        check(before.equals(List.of("1", "2")) && after.equals(before), "same ids " + after);

        // tag::cursor[]
        List<String> ids = new ArrayList<>();
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(XML))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT && c.localName().equals("order")) {
                    int id = c.attributeIndex("", "id");
                    ids.add(c.attributeValue(id).asString());
                }
            }
        }
        // end::cursor[]
        check(ids.equals(before), "cursor ids " + ids);
        System.out.println("FromSaxExample OK");
    }
}
