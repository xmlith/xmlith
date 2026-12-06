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
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.sax.XmlEngineSAXParserFactory;
import io.github.xmlith.sax.XmlEngineXMLReader;

/** Documentation example: the opt-in SAX2 adapter (handlers, features, lexical events, secure profile). */
public final class SaxExample {
    private SaxExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = "<orders><!-- two orders --><order id='1'/><order id='2'><![CDATA[gift]]></order></orders>"
            .getBytes(StandardCharsets.UTF_8);

    /** An ordinary SAX2 handler, unchanged from the JDK version. */
    static final class Handler extends DefaultHandler2 {
        final List<String> ids = new ArrayList<>();
        final List<String> comments = new ArrayList<>();
        int cdataSections;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts) {
            if (localName.equals("order")) {
                ids.add(atts.getValue("id"));
            }
        }

        @Override
        public void comment(char[] ch, int start, int length) {
            comments.add(new String(ch, start, length));
        }

        @Override
        public void startCDATA() {
            cdataSections++;
        }
    }

    public static void main(String[] args) throws Exception {
        // tag::parser-factory[]
        SAXParserFactory factory = new XmlEngineSAXParserFactory(); // explicit object; nothing is registered globally
        SAXParser parser = factory.newSAXParser();                  // namespace-aware by default
        Handler handler = new Handler();
        parser.parse(new ByteArrayInputStream(XML), handler);
        // handler.ids == [1, 2]
        // end::parser-factory[]
        check(handler.ids.equals(List.of("1", "2")), "ids " + handler.ids);

        // tag::reader[]
        XMLReader reader = new XmlEngineXMLReader();
        Handler lexical = new Handler();
        reader.setContentHandler(lexical);
        reader.setErrorHandler(lexical);
        reader.setProperty("http://xml.org/sax/properties/lexical-handler", lexical);
        reader.setFeature("http://xml.org/sax/features/namespace-prefixes", true);   // supported: true or false
        reader.setProperty(XmlEngineXMLReader.LIMITS,                                 // "io.github.xmlith.limits"
                XmlLimits.secureDefaults().toBuilder().maxAttributes(64).build());
        reader.parse(new InputSource(new ByteArrayInputStream(XML)));                // the stream is closed at the end
        // lexical.comments == [" two orders "], lexical.cdataSections == 1
        // end::reader[]
        check(lexical.ids.equals(List.of("1", "2")) && lexical.comments.equals(List.of(" two orders ")) && lexical.cdataSections == 1,
                "lexical " + lexical.comments + " " + lexical.cdataSections);

        // tag::pitfall[]
        SAXParserFactory lookedUp = XmlEngineSAXParserFactory.newInstance(); // inherited static lookup:
        // returns the JDK's (or a configured provider's) factory, not the Xmlith adapter
        // end::pitfall[]
        check(!(lookedUp instanceof XmlEngineSAXParserFactory), "static lookup is not the adapter");

        // tag::secure[]
        // portable hardening code keeps working: the secure value is accepted (a no-op)
        reader.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        reader.setFeature("http://xml.org/sax/features/external-general-entities", false);
        try {
            reader.setFeature("http://xml.org/sax/features/validation", true);
        } catch (SAXNotSupportedException e) {
            // any other value is refused, never silently ignored
        }
        try {
            reader.parse(new InputSource(new ByteArrayInputStream(
                    "<!DOCTYPE r [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><r>&x;</r>".getBytes(StandardCharsets.UTF_8))));
        } catch (SAXParseException e) {
            // fatal error; e.getException() is the native XmlException (DOCTYPE_PROHIBITED)
        }
        // end::secure[]
        boolean validationRefused = false;
        try {
            reader.setFeature("http://xml.org/sax/features/validation", true);
        } catch (SAXNotSupportedException e) {
            validationRefused = true;
        }
        check(validationRefused, "validation=true refused");
        XmlErrorCode code = null;
        try {
            reader.parse(new InputSource(new ByteArrayInputStream("<!DOCTYPE r><r/>".getBytes(StandardCharsets.UTF_8))));
        } catch (SAXParseException e) {
            code = e.getException() instanceof XmlException x ? x.code() : null;
        }
        check(code == XmlErrorCode.DOCTYPE_PROHIBITED, "DOCTYPE_PROHIBITED: " + code);
        boolean networkRefused = false;
        try {
            reader.parse(new InputSource("http://example.com/doc.xml"));
        } catch (SAXParseException e) {
            throw new AssertionError("system id refused before parsing, not as a fatal error", e);
        } catch (org.xml.sax.SAXException e) {
            networkRefused = true;
        }
        check(networkRefused, "network system id refused");
        System.out.println("SaxExample OK");
    }
}
