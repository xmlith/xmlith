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
package io.github.xmlith.jaxb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.xml.bind.JAXBContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jaxb.model.Line;
import io.github.xmlith.jaxb.model.Order;
import io.github.xmlith.jaxb.model.Status;

/** The explicit JAXB RI route: equivalence with the RI's own parsing and with the native codecs, security, strictness, ownership. */
class JaxbRiBridgeTest {
    static final JAXBContext CTX;

    static {
        try {
            CTX = JAXBContext.newInstance(Order.class);
        } catch (jakarta.xml.bind.JAXBException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final JaxbRiBridge BRIDGE = JaxbRiBridge.of(CTX);
    static final XmlBinder NATIVE = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(JaxbRiBridgeTest.class.getClassLoader()));
    static final String NS = "urn:xmlith:order";

    static String text(Random r) {
        String alphabet = "abc xyz<>&\"'é€😀\t";
        StringBuilder b = new StringBuilder();
        int n = r.nextInt(12);
        for (int i = 0; i < n; ) {
            int cp = alphabet.codePointAt(alphabet.offsetByCodePoints(0, r.nextInt(alphabet.codePointCount(0, alphabet.length()))));
            b.appendCodePoint(cp);
            i++;
        }
        return b.toString();
    }

    static Order random(Random r) {
        Order o = new Order();
        o.id = r.nextLong();
        o.rush = r.nextInt(3) == 0 ? null : r.nextBoolean();
        o.customer = text(r);
        o.status = r.nextInt(3) == 0 ? null : Status.values()[r.nextInt(2)];
        o.total = r.nextInt(4) == 0 ? null : new BigDecimal(java.math.BigInteger.valueOf(r.nextLong()), r.nextInt(6));
        o.note = r.nextInt(3) == 0 ? null : text(r);
        if (r.nextInt(4) != 0) {
            o.lines = new ArrayList<>();
            for (int i = r.nextInt(4); i > 0; i--) {
                Line l = new Line();
                l.no = r.nextBoolean() ? null : r.nextInt(1000);
                l.sku = text(r);
                l.qty = r.nextInt();
                l.price = r.nextBoolean() ? null : BigDecimal.valueOf(r.nextInt(100000), 2);
                o.lines.add(l);
            }
        }
        return o;
    }

    static byte[] riWrite(Object o) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CTX.createMarshaller().marshal(o, out);
        return out.toByteArray();
    }

    static Order riRead(byte[] b) throws Exception {
        return (Order) CTX.createUnmarshaller().unmarshal(new ByteArrayInputStream(b));
    }

    @Test
    void bridgeEqualsTheRiAndTheNativeCodecs() throws Exception {
        Random r = new Random(81);
        for (int i = 0; i < 300; i++) {
            Order o = random(r);
            byte[] doc = riWrite(o);
            Order viaRi = riRead(doc);
            assertEquals(viaRi, BRIDGE.read(doc, Order.class), "bridge read = RI read #" + i);
            assertEquals(viaRi, BRIDGE.read(new ByteArrayInputStream(doc)), "root-element read #" + i);
            assertEquals(viaRi, NATIVE.read(doc, Order.class), "native codecs = RI read #" + i);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            BRIDGE.write(o, out);
            assertEquals(viaRi, riRead(out.toByteArray()), "bridge write read back by the RI #" + i);
            assertEquals(viaRi, NATIVE.read(out.toByteArray(), Order.class), "bridge write read back natively #" + i);
        }
    }

    @Test
    void inputPassesTheNativeSecureProfile() {
        String xxe = "<?xml version='1.0'?><!DOCTYPE order [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><order xmlns='" + NS
                + "' id='1'><customer>&x;</customer></order>";
        XmlException e = assertThrows(XmlException.class, () -> BRIDGE.read(xxe.getBytes(StandardCharsets.UTF_8), Order.class));
        assertEquals(XmlErrorCategory.SECURITY_POLICY, e.code().category(), e.getMessage());
        StringBuilder deep = new StringBuilder("<order xmlns='" + NS + "' id='1'><customer>");
        deep.append("<a>".repeat(40)).append("</a>".repeat(40)).append("</customer></order>");
        XmlException lim = assertThrows(XmlException.class, () -> BRIDGE.withLimits(XmlLimits.builder().maxDepth(16).build())
                .read(deep.toString().getBytes(StandardCharsets.UTF_8), Order.class));
        assertEquals(XmlErrorCategory.LIMIT_EXCEEDED, lim.code().category(), lim.getMessage());
        XmlException bad = assertThrows(XmlException.class, () -> BRIDGE.read("<order id='1'><unclosed></order>".getBytes(StandardCharsets.UTF_8),
                Order.class));
        assertEquals(XmlErrorCategory.MALFORMED_XML, bad.code().category(), bad.getMessage());
    }

    @Test
    void lenientByDefaultStrictOnRequestAndNoValuesInDiagnostics() {
        String unknown = "<order xmlns='" + NS + "' id='7'><customer>c</customer><secret>s3cr3t</secret></order>";
        Order lenient = BRIDGE.read(unknown.getBytes(StandardCharsets.UTF_8), Order.class);
        assertEquals("c", lenient.customer, "the RI's default semantics skip unknown content");
        XmlException strict = assertThrows(XmlException.class, () -> BRIDGE.strict().read(unknown.getBytes(StandardCharsets.UTF_8), Order.class));
        assertEquals("BIND_INVALID_VALUE", strict.code().name());
        assertTrue(strict.location().line() > 0, "located: " + strict.location());
        String badNumber = "<order xmlns='" + NS + "' id='7'><customer>c</customer><total>12x9s3cr3t</total></order>";
        Order tolerant = BRIDGE.read(badNumber.getBytes(StandardCharsets.UTF_8), Order.class);
        assertNull(tolerant.total, "the RI leaves an unconvertible value unset");
        XmlException conv = assertThrows(XmlException.class, () -> BRIDGE.strict().read(badNumber.getBytes(StandardCharsets.UTF_8), Order.class));
        assertFalse(conv.getMessage().contains("s3cr3t"), "provider message withheld: " + conv.getMessage());
        assertFalse(strict.getMessage().contains("s3cr3t"), strict.getMessage());
    }

    @Test
    void callerStreamsStayOpenAndProviderIsExplicit() throws Exception {
        boolean[] closed = new boolean[1];
        ByteArrayOutputStream sink = new ByteArrayOutputStream() {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        Order o = random(new Random(3));
        BRIDGE.write(o, sink);
        assertFalse(closed[0], "the caller's stream is not closed");
        assertEquals(riRead(riWrite(o)), riRead(sink.toByteArray()));
        assertTrue(BRIDGE.describe().startsWith("JAXB RI ("), BRIDGE.describe());
        assertTrue(BRIDGE.describe().contains("materialized provider"));
    }
}
