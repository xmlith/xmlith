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

import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.xml.bind.JAXBContext;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.jaxb.model.Order;

/**
 * Regression tests: the configured output limit reaches the writer; a second root element and malformed trailing input
 * are rejected.
 */
class JaxbBridgeRegressionTest {
    static final String NS = "urn:xmlith:order";

    static JaxbRiBridge bridge() throws Exception {
        return JaxbRiBridge.of(JAXBContext.newInstance(Order.class));
    }

    /** The configured output limit must reach the writer (it was the 128 GiB default). */
    @Test
    void configuredOutputLimitReachesTheWriter() throws Exception {
        Order o = new Order();
        o.id = 1;
        o.customer = "c";
        o.note = "n".repeat(10_000);
        JaxbRiBridge b = bridge().withLimits(XmlLimits.secureDefaults().toBuilder().maxOutputBytes(256).build());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThrows(XmlException.class, () -> b.write(o, out), () -> "wrote " + out.size() + " bytes past maxOutputBytes 256");
    }

    /** A second root element after a successfully bound document must be rejected. */
    @Test
    void secondRootElementIsRejected() throws Exception {
        byte[] x = ("<order xmlns='" + NS + "' id='1'><customer>c</customer></order><!--c--><order xmlns='" + NS + "' id='2'/>")
                .getBytes(StandardCharsets.UTF_8);
        JaxbRiBridge b = bridge();
        assertThrows(XmlException.class, () -> b.read(x, Order.class));
        assertThrows(XmlException.class, () -> b.read(new java.io.ByteArrayInputStream(x)));
    }

    /** Malformed trailing input after the root element must be rejected. */
    @Test
    void malformedTrailingInputIsRejected() throws Exception {
        byte[] x = ("<order xmlns='" + NS + "' id='1'><customer>c</customer></order><!--c-->junk<").getBytes(StandardCharsets.UTF_8);
        JaxbRiBridge b = bridge();
        assertThrows(XmlException.class, () -> b.read(x, Order.class));
        assertThrows(XmlException.class, () -> b.read(new java.io.ByteArrayInputStream(x)));
    }
}
