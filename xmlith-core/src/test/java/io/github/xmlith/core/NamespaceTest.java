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
import static org.junit.jupiter.api.Assertions.assertNull;
import static io.github.xmlith.core.Xml.fails;
import static io.github.xmlith.core.Xml.ok;

import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;

/** Namespaces in XML 1.0 (Third Edition) obligations. */
class NamespaceTest {
    static final String XML_NS = "http://www.w3.org/XML/1998/namespace";

    @Test
    void defaultNamespaceAppliesToElementsNotAttributes() {
        ok("<a xmlns='u' x='1'><b/></a>", "S {u}a {}x=\"1\"", "S {u}b", "E {u}b", "E {u}a");
    }

    @Test
    void prefixedAttributesAndRebinding() {
        ok("<p:a xmlns:p='u1' p:x='1'><p:b xmlns:p='u2' p:y='2'/><p:c/></p:a>",
                "S {u1}a {u1}x=\"1\"", "S {u2}b {u2}y=\"2\"", "E {u2}b", "S {u1}c", "E {u1}c", "E {u1}a");
    }

    @Test
    void defaultUndeclaration() {
        ok("<a xmlns='u'><b xmlns=''><c/></b><d/></a>", "S {u}a", "S {}b", "S {}c", "E {}c", "E {}b", "S {u}d", "E {u}d", "E {u}a");
    }

    @Test
    void declarationOrderDoesNotMatter() {
        ok("<p:a p:x='1' xmlns:p='u'/>", "S {u}a {u}x=\"1\"", "E {u}a");
    }

    @Test
    void namespaceUriValuesAreNormalized() {
        ok("<p:a xmlns:p='urn:x?a=1&amp;b=2'/>", "S {urn:x?a=1&b=2}a", "E {urn:x?a=1&b=2}a");
    }

    @Test
    void xmlPrefixIsPredeclared() {
        ok("<a xml:lang='en' xml:space='preserve'/>", "S {}a {" + XML_NS + "}lang=\"en\" {" + XML_NS + "}space=\"preserve\"", "E {}a");
        ok("<a xmlns:xml='" + XML_NS + "' xml:lang='en'/>", "S {}a {" + XML_NS + "}lang=\"en\"", "E {}a");
    }

    @Test
    void reservedBindings() {
        fails("<a xmlns:xml='urn:other'/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<a xmlns:p='" + XML_NS + "'/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<a xmlns='" + XML_NS + "'/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<a xmlns:xmlns='urn:x'/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<a xmlns:p='http://www.w3.org/2000/xmlns/'/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<a xmlns='http://www.w3.org/2000/xmlns/'/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<xmlns:a/>", XmlErrorCode.RESERVED_NAMESPACE_BINDING);
        fails("<a xmlns:p=''/>", XmlErrorCode.EMPTY_PREFIX_BINDING);
    }

    @Test
    void unboundPrefixes() {
        fails("<p:a/>", XmlErrorCode.UNBOUND_PREFIX);
        fails("<a p:x='1'/>", XmlErrorCode.UNBOUND_PREFIX);
        fails("<a><p:b xmlns:p='u'/><p:c/></a>", XmlErrorCode.UNBOUND_PREFIX);
    }

    @Test
    void invalidQNames() {
        fails("<a:b:c xmlns:a='u'/>", XmlErrorCode.INVALID_QNAME);
        fails("<:a/>", XmlErrorCode.INVALID_QNAME);
        fails("<a:/>", XmlErrorCode.INVALID_QNAME);
        fails("<a x:='1'/>", XmlErrorCode.INVALID_QNAME);
        fails("<p:1a xmlns:p='u'/>", XmlErrorCode.INVALID_QNAME);
        fails("<a xmlns:='u'/>", XmlErrorCode.INVALID_QNAME);
    }

    @Test
    void duplicateExpandedAttributeNames() {
        fails("<a xmlns:p='u' xmlns:q='u' p:x='1' q:x='2'/>", XmlErrorCode.DUPLICATE_EXPANDED_ATTRIBUTE);
        fails("<a xmlns:p='u' xmlns:p='v'/>", XmlErrorCode.DUPLICATE_ATTRIBUTE);
        fails("<a xmlns='u' xmlns='v'/>", XmlErrorCode.DUPLICATE_ATTRIBUTE);
        // default namespace does not apply to attributes: x and p:x differ
        ok("<a xmlns='u' xmlns:p='u' x='1' p:x='2'/>", "S {u}a {}x=\"1\" {u}x=\"2\"", "E {u}a");
    }

    @Test
    void duplicateDetectionWithManyAttributes() {
        StringBuilder sb = new StringBuilder("<a xmlns:p='u' xmlns:q='u'");
        for (int i = 0; i < 40; i++) {
            sb.append(" a").append(i).append("='v'");
        }
        String base = sb.toString();
        Xml.trace(Xml.utf8(base + " p:z='1'/>"));
        fails(base + " a17='dup'/>", XmlErrorCode.DUPLICATE_ATTRIBUTE);
        fails(base + " p:z='1' q:z='2'/>", XmlErrorCode.DUPLICATE_EXPANDED_ATTRIBUTE);
    }

    @Test
    void lexicalNamespaceInformationIsExposed() {
        try (XmlCursor c = Xml.ENGINE.open(XmlSource.bytes(Xml.utf8("<p:a xmlns:p='u' xmlns='d' x='1'><b/></p:a>")))) {
            c.next();
            assertEquals(XmlEvent.START_ELEMENT, c.next());
            assertEquals("p", c.prefix());
            assertEquals("u", c.namespaceUri());
            assertEquals(2, c.namespaceDeclarationCount());
            assertEquals("p", c.namespaceDeclarationPrefix(0));
            assertEquals("u", c.namespaceDeclarationUri(0));
            assertEquals("", c.namespaceDeclarationPrefix(1));
            assertEquals("d", c.namespaceDeclarationUri(1));
            assertEquals(1, c.attributeCount());
            assertEquals("d", c.namespaceUriForPrefix(""));
            assertEquals(XML_NS, c.namespaceUriForPrefix("xml"));
            assertNull(c.namespaceUriForPrefix("zz"));
            assertEquals(XmlEvent.START_ELEMENT, c.next());
            assertEquals(0, c.namespaceDeclarationCount());
            assertEquals("d", c.namespaceUri());
            c.next();
            c.next(); // END p:a
            assertEquals("u", c.namespaceUriForPrefix("p"));
            assertEquals(XmlEvent.END_DOCUMENT, c.next());
        }
    }
}
