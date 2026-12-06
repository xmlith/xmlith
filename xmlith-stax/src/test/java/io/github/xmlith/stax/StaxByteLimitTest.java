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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlLimits;

/**
 * Raw byte limits for explicit-encoding byte sources.
 */
class StaxByteLimitTest {
    static XmlEngineInputFactory factory(long maxInputBytes) {
        XmlEngineInputFactory f = new XmlEngineInputFactory();
        f.setProperty(XmlEngineInputFactory.LIMITS, XmlLimits.builder().maxInputBytes(maxInputBytes).build());
        return f;
    }

    static void drain(XMLStreamReader r) throws XMLStreamException {
        while (r.hasNext()) {
            r.next();
        }
        r.close();
    }

    /** A 1214-byte UTF-16BE document was accepted under maxInputBytes = 1024 (the limit was applied to characters). */
    @Test
    void explicitEncodingEnforcesTheRawByteLimit() {
        String doc = "<?xml version=\"1.0\" encoding=\"UTF-16BE\"?><r>" + "x".repeat(1214 / 2 - 50) + "</r>";
        byte[] raw = doc.getBytes(StandardCharsets.UTF_16BE);
        assertTrue(raw.length > 1024 && raw.length / 2 < 1024, "bytes over the limit, characters under it: " + raw.length);
        XMLStreamException e = assertThrows(XMLStreamException.class,
                () -> drain(factory(1024).createXMLStreamReader(new ByteArrayInputStream(raw), "UTF-16BE")));
        assertTrue(String.valueOf(e.getMessage()).contains("INPUT_SIZE_LIMIT"), e.getMessage());
    }
}
