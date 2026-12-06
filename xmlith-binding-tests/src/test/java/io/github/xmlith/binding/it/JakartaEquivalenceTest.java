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
package io.github.xmlith.binding.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.Marshaller;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.binding.it.jakarta.Item;
import io.github.xmlith.binding.it.jakarta.Note;
import io.github.xmlith.binding.it.jakarta.Shop;
import io.github.xmlith.binding.it.jakarta.Status;
import io.github.xmlith.core.XmlEngine;

/**
 * Jakarta subset against JAXB RI 4.x on the same classes: documents written by either side are read to equal
 * object graphs by both, for 300 random models, plus the declared semantics and documented divergences.
 */
class JakartaEquivalenceTest {
    static final XmlBinder B = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(JakartaEquivalenceTest.class.getClassLoader()));
    static final JAXBContext JAXB;

    static {
        try {
            JAXB = JAXBContext.newInstance(Shop.class);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String str(Random r) {
        String alphabet = "abc XYZ 0189 <>&\"' é中😀.-_";
        StringBuilder b = new StringBuilder();
        int n = r.nextInt(8);
        for (int i = 0; i < n; i++) {
            int cp = alphabet.codePointAt(alphabet.offsetByCodePoints(0, r.nextInt(alphabet.codePointCount(0, alphabet.length()))));
            b.appendCodePoint(cp);
        }
        return b.toString();
    }

    static Shop random(Random r) {
        Shop s = new Shop();
        s.id = r.nextBoolean() ? str(r) : null;
        s.version = r.nextBoolean() ? r.nextInt() : null;
        s.title = r.nextInt(4) == 0 ? null : str(r);
        s.count = r.nextBoolean() ? new BigInteger(80, r).subtract(BigInteger.ONE.shiftLeft(79)) : null;
        for (int i = 0, n = r.nextInt(4); i < n; i++) {
            Item it = new Item();
            it.sku = str(r);
            it.name = str(r);
            it.price = r.nextBoolean() ? null : new BigDecimal(BigInteger.valueOf(r.nextLong()), r.nextInt(6));
            it.qty = r.nextInt(1000) - 500;
            it.status = r.nextInt(4) == 0 ? null : Status.values()[r.nextInt(3)];
            s.items.add(it);
        }
        if (r.nextBoolean()) {
            s.tags = new ArrayList<>();
            for (int i = 0, n = 1 + r.nextInt(3); i < n; i++) {
                s.tags.add(str(r));
            }
        }
        if (r.nextBoolean()) {
            s.note = new Note();
            s.note.setLang(r.nextBoolean() ? "en" : null);
            s.note.setText(str(r));
        }
        s.rating = r.nextBoolean() ? r.nextDouble() * 1e6 : null;
        if (r.nextBoolean()) {
            s.flags = new ArrayList<>(List.of(r.nextBoolean(), r.nextBoolean()));
        }
        return s;
    }

    static byte[] jaxbWrite(Shop s) throws Exception {
        Marshaller m = JAXB.createMarshaller();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        m.marshal(s, o);
        return o.toByteArray();
    }

    static Shop jaxbRead(byte[] b) throws Exception {
        return (Shop) JAXB.createUnmarshaller().unmarshal(new ByteArrayInputStream(b));
    }

    @Test
    void randomModelsAgreeWithJaxbRiInBothDirections() throws Exception {
        Random r = new Random(29);
        for (int i = 0; i < 300; i++) {
            Shop s = random(r);
            String expected = s.toString();
            byte[] fromRi = jaxbWrite(s);
            assertEquals(jaxbRead(fromRi).toString(), B.read(fromRi, Shop.class).toString(), () -> "native read of RI output: "
                    + new String(fromRi, StandardCharsets.UTF_8));
            byte[] fromNative = B.writeBytes(s, Shop.class);
            assertEquals(B.read(fromNative, Shop.class).toString(), jaxbRead(fromNative).toString(), () -> "RI read of native output: "
                    + new String(fromNative, StandardCharsets.UTF_8));
            assertEquals(expected, B.read(fromNative, Shop.class).toString(), "native round trip");
        }
    }

    @Test
    void declaredJakartaSemantics() throws Exception {
        String xml = "<Shop xmlns='urn:j' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance' id='s' unknown='1'>"
                + "<Item sku='a'><Qty>3</Qty><Name>n</Name><Price xsi:nil='true'/><Extra><x/></Extra></Item>"
                + "<Title>T</Title><Other/><rating>2.5</rating></Shop>";
        Shop ours = B.read(xml.getBytes(StandardCharsets.UTF_8), Shop.class);
        Shop ri = jaxbRead(xml.getBytes(StandardCharsets.UTF_8));
        assertEquals(ri.toString(), ours.toString(), "any order, unknown elements/attributes skipped, nil -> null");
        assertNull(ours.items.get(0).price);
        assertEquals(0, new Item().qty);
        // nillable null is written as xsi:nil (as the RI does); a non-nillable null is omitted
        Item it = new Item();
        it.sku = "x";
        it.name = "y";
        Shop s = new Shop();
        s.items.add(it);
        String out = new String(B.writeBytes(s, Shop.class), StandardCharsets.UTF_8);
        assertTrue(out.contains("xsi:nil=\"true\""), out);
        assertTrue(!out.contains("Status"), out);
        // required is enforced on reading (stricter than the RI, documented)
        assertEquals(XmlErrorCode.BIND_REQUIRED, assertThrows(XmlException.class,
                () -> B.read("<Shop xmlns='urn:j'><Item><Name>n</Name></Item></Shop>".getBytes(StandardCharsets.UTF_8), Shop.class)).code());
        // a duplicated single element is an error (the RI keeps the last value; documented divergence)
        assertEquals(XmlErrorCode.BIND_DUPLICATE, assertThrows(XmlException.class,
                () -> B.read("<Shop xmlns='urn:j'><Title>a</Title><Title>b</Title></Shop>".getBytes(StandardCharsets.UTF_8), Shop.class)).code());
        // malformed lexical values fail instead of becoming defaults (the RI reports an event and uses 0)
        assertEquals(XmlErrorCode.INVALID_LEXICAL_VALUE, assertThrows(XmlException.class,
                () -> B.read("<Shop xmlns='urn:j'><Item sku='a'><Name>n</Name><Qty>x</Qty></Item></Shop>".getBytes(StandardCharsets.UTF_8),
                        Shop.class)).code());
        // unknown content is skipped but never bypasses well-formedness
        assertThrows(XmlException.class, () -> B.read("<Shop xmlns='urn:j'><Other><a></b></Other></Shop>".getBytes(StandardCharsets.UTF_8),
                Shop.class));
        // root name defaults: @XmlRootElement(name = "Shop") in the package namespace
        assertEquals("{urn:j}Shop", "{" + B.registry().codec(Shop.class).elementName().namespaceUri() + "}"
                + B.registry().codec(Shop.class).elementName().localName());
    }
}
