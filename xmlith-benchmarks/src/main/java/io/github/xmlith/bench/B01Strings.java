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

import java.util.concurrent.TimeUnit;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * B01-STRING (informational, not part of P1): every value is materialized as a
 * {@link String} by every engine. Removes any representation advantage (UTF-8 bytes vs chars)
 * from the comparison.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B01Strings {
    @Param({"C03-100M", "C06-100M"})
    public String fixture;

    @Param({"JDK", "WOODSTOX", "AALTO", "NATIVE"})
    public String engine;

    private byte[] xml;
    private StaxEngine stax;
    private XMLInputFactory factory;
    private io.github.xmlith.core.XmlEngine nativeEngine;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        if (engine.equals("NATIVE")) {
            nativeEngine = io.github.xmlith.core.XmlEngine.secure();
            Digests.verifyNative(nativeEngine, fixture, xml);
            return;
        }
        stax = StaxEngine.valueOf(engine);
        factory = stax.newFactory();
        Digests.verifyStax(stax, fixture, xml);
    }

    @Benchmark
    public long rawEventsStrings() throws Exception {
        if (nativeEngine != null) {
            return NativeConsumers.rawEventsStrings(nativeEngine.open(io.github.xmlith.XmlSource.bytes(xml)));
        }
        return staxStrings(stax.open(factory, xml));
    }

    /** STRING consumer over StAX (shared with the correctness preflight; same work as the timed benchmark). */
    public static long staxStrings(XMLStreamReader r) throws Exception {
        long h = 1;
        while (r.hasNext()) {
            int ev = r.next();
            switch (ev) {
                case XMLStreamConstants.START_ELEMENT -> {
                    h = h * 31 + r.getLocalName().hashCode() + 7L * String.valueOf(r.getNamespaceURI()).hashCode();
                    for (int i = 0, n = r.getAttributeCount(); i < n; i++) {
                        h = h * 31 + r.getAttributeLocalName(i).hashCode() + r.getAttributeValue(i).hashCode();
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> h = h * 31 + r.getLocalName().hashCode();
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE,
                        XMLStreamConstants.COMMENT -> h = h * 31 + r.getText().hashCode();
                case XMLStreamConstants.PROCESSING_INSTRUCTION -> h = h * 31 + r.getPITarget().hashCode()
                        + String.valueOf(r.getPIData()).hashCode();
                default -> h = h * 31 + ev;
            }
        }
        r.close();
        return h;
    }
}
