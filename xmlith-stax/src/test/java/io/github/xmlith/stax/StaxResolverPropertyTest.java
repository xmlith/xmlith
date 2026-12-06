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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLReporter;
import javax.xml.stream.XMLResolver;
import javax.xml.stream.XMLStreamReader;
import org.junit.jupiter.api.Test;

/** The resolver/reporter properties are accepted and stored as documented (stax-matrix.md), and never invoked. */
class StaxResolverPropertyTest {
    @Test
    void resolverAndReporterPropertiesAreStoredNeverInvoked() throws Exception {
        XmlEngineInputFactory f = new XmlEngineInputFactory();
        boolean[] called = new boolean[1];
        XMLResolver res = (publicId, systemId, base, ns) -> {
            called[0] = true;
            return null;
        };
        XMLReporter rep = (msg, type, info, loc) -> called[0] = true;
        f.setProperty(XMLInputFactory.RESOLVER, res);
        f.setProperty(XMLInputFactory.REPORTER, rep);
        assertTrue(f.isPropertySupported(XMLInputFactory.RESOLVER) && f.isPropertySupported(XMLInputFactory.REPORTER));
        assertSame(res, f.getProperty(XMLInputFactory.RESOLVER));
        assertSame(rep, f.getXMLReporter());
        XMLStreamReader r = f.createXMLStreamReader(new StringReader("<r a='1'>t</r>"));
        while (r.hasNext()) {
            r.next();
        }
        assertThrows(javax.xml.stream.XMLStreamException.class, () -> {
            XMLStreamReader d = f.createXMLStreamReader(new StringReader("<!DOCTYPE r SYSTEM 'http://example.invalid/x.dtd'><r/>"));
            while (d.hasNext()) {
                d.next();
            }
        }, "a DOCTYPE is still rejected; nothing is resolved");
        assertTrue(!called[0], "never invoked");
    }
}
