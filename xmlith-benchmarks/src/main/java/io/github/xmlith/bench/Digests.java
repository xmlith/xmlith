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
package io.github.xmlith.bench;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.StaxEvents;

/** Canonical SHA-256 digest computation per engine (correctness, outside timing). */
public final class Digests {
    private Digests() {
    }

    public static String stax(StaxEngine engine, byte[] xml) throws Exception {
        XMLInputFactory f = engine.newFactory();
        XMLStreamReader r = engine.open(f, xml);
        CanonicalDigest d = new CanonicalDigest();
        StaxEvents.pump(r, d);
        r.close();
        return d.hex();
    }

    public static void verifyNative(io.github.xmlith.core.XmlEngine engine, String fixtureId, byte[] xml) {
        String expected = Fixtures.entry(fixtureId).canonicalDigest();
        String actual;
        try (io.github.xmlith.XmlCursor c = engine.open(io.github.xmlith.XmlSource.bytes(xml))) {
            actual = io.github.xmlith.testkit.NativeEvents.digest(c);
        }
        if (!expected.equals(actual)) {
            throw new IllegalStateException("NATIVE digest mismatch on " + fixtureId);
        }
    }

    public static void verifyStax(StaxEngine engine, String fixtureId, byte[] xml) throws Exception {
        String expected = Fixtures.entry(fixtureId).canonicalDigest();
        String actual = stax(engine, xml);
        if (!expected.equals(actual)) {
            throw new IllegalStateException(engine + " digest mismatch on " + fixtureId + ": " + actual + " != " + expected);
        }
    }
}
