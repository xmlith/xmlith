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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.XmlSession;

/**
 * Small-document setup (informational, not a frozen gate). Same B01 RAW_EVENTS
 * consumers. NATIVE = fresh state per document ({@code engine.open}, the P1 path); NATIVE_SESSION =
 * explicit reusable session. StAX contenders reuse their factory (and with it their shared symbol
 * tables), exactly as in B01. Fresh and reused native results are always reported separately.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B04SmallDocs {
    @Param({"C01-1K", "C01-10K"})
    public String fixture;

    @Param({"JDK", "WOODSTOX", "AALTO", "NATIVE", "NATIVE_SESSION"})
    public String engine;

    private byte[] xml;
    private StaxEngine stax;
    private XMLInputFactory factory;
    private XmlEngine nativeEngine;
    private XmlSession session;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        if (engine.startsWith("NATIVE")) {
            nativeEngine = XmlEngine.secure();
            Digests.verifyNative(nativeEngine, fixture, xml);
            if (engine.equals("NATIVE_SESSION")) {
                session = nativeEngine.newSession();
                // the session path must produce the same semantic digest
                String d = io.github.xmlith.testkit.NativeEvents.digest(session.open(XmlSource.bytes(xml)));
                if (!d.equals(Fixtures.entry(fixture).canonicalDigest())) {
                    throw new IllegalStateException("session digest mismatch for " + fixture);
                }
            }
            return;
        }
        stax = StaxEngine.valueOf(engine);
        factory = stax.newFactory();
        Digests.verifyStax(stax, fixture, xml);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Benchmark
    public long rawEvents() throws Exception {
        if (session != null) {
            return NativeConsumers.rawEvents(session.open(XmlSource.bytes(xml)));
        }
        if (nativeEngine != null) {
            return NativeConsumers.rawEvents(nativeEngine.open(XmlSource.bytes(xml)));
        }
        return LightConsumers.rawEvents(stax.open(factory, xml));
    }
}
