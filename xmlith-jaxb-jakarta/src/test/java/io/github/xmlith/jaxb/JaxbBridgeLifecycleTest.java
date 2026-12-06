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
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.xml.bind.JAXBContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.jaxb.model.Order;

/** Regressions: complete-document consumption, caller-owned streams, output limits and finishing failures. */
class JaxbBridgeLifecycleTest {
    static final String NS = "urn:xmlith:order";
    static final JaxbRiBridge BRIDGE;

    static {
        try {
            BRIDGE = JaxbRiBridge.of(JAXBContext.newInstance(Order.class));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final class Tracked extends ByteArrayInputStream {
        boolean closed;

        Tracked(String s) {
            super(s.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** Fails after {@code limit} bytes, or on flush, or on close. */
    static final class Failing extends OutputStream {
        final int limit;
        final boolean onFlush;
        int n;
        boolean closed;

        Failing(int limit, boolean onFlush) {
            this.limit = limit;
            this.onFlush = onFlush;
        }

        @Override
        public void write(int b) throws IOException {
            if (++n > limit) {
                throw new IOException("disk full");
            }
        }

        @Override
        public void flush() throws IOException {
            if (onFlush) {
                throw new IOException("flush failed");
            }
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    static Order order() {
        Order o = new Order();
        o.id = 7;
        o.customer = "c";
        o.note = "n".repeat(500);
        return o;
    }

    @Test
    void trailingMiscIsAllowedAndCallerStreamsStayOpen() {
        String ok = "<order xmlns='" + NS + "' id='1'><customer>c</customer></order><!--c--><?pi x?>\n ";
        Tracked a = new Tracked(ok);
        assertEquals(1, BRIDGE.read(a, Order.class).id);
        assertFalse(a.closed, "caller stream stays open (success)");
        Tracked b = new Tracked(ok);
        assertEquals(1, ((Order) BRIDGE.read(b)).id);
        assertFalse(b.closed);
        Tracked c = new Tracked(ok.replace("<?pi x?>", "<extra/>"));
        assertThrows(XmlException.class, () -> BRIDGE.read(c, Order.class));
        assertFalse(c.closed, "caller stream stays open (trailing-content failure)");
        Tracked e = new Tracked("<order xmlns='" + NS + "' id='1'><customer>c</cust");
        assertThrows(XmlException.class, () -> BRIDGE.read(e, Order.class));
        assertFalse(e.closed, "caller stream stays open (truncated input)");
        assertEquals(XmlErrorCategory.MALFORMED_XML, assertThrows(XmlException.class,
                () -> BRIDGE.read(new Tracked(ok.replace("<!--c-->", "text")), Order.class)).category());
    }

    @Test
    void outputLimitIsTheConfiguredOneAndFailuresAreReported() {
        Order o = order();
        ByteArrayOutputStream fits = new ByteArrayOutputStream();
        BRIDGE.withLimits(XmlLimits.secureDefaults().toBuilder().maxOutputBytes(4096).build()).write(o, fits);
        assertEquals(o, BRIDGE.read(fits.toByteArray(), Order.class));
        XmlException over = assertThrows(XmlException.class, () -> BRIDGE.withLimits(XmlLimits.secureDefaults().toBuilder()
                .maxOutputBytes(100).build()).write(o, new ByteArrayOutputStream()));
        assertEquals(XmlErrorCategory.LIMIT_EXCEEDED, over.category());
        Failing midway = new Failing(64, false);
        assertThrows(XmlException.class, () -> BRIDGE.write(o, midway), "write failure at byte 64");
        assertFalse(midway.closed);
        Failing flush = new Failing(Integer.MAX_VALUE, true);
        assertThrows(XmlException.class, () -> BRIDGE.write(o, flush), "flush failure after a successful marshal");
        assertFalse(flush.closed);
    }
}
