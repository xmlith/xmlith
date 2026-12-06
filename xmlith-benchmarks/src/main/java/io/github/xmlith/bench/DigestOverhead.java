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
import org.openjdk.jmh.annotations.Warmup;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.StaxEvents;

/**
 * Evaluates the cost of the SHA-256 canonical digest consumer versus the lightweight checksum
 * consumer. Decides which consumer is used in timed loops.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@State(Scope.Benchmark)
public class DigestOverhead {
    @Param({"C03-10M", "C06-100M"})
    public String fixture;

    @Param({"WOODSTOX", "AALTO"})
    public String engine;

    private byte[] xml;
    private StaxEngine stax;
    private XMLInputFactory factory;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        stax = StaxEngine.valueOf(engine);
        factory = stax.newFactory();
    }

    @Benchmark
    public long light() throws Exception {
        return LightConsumers.rawEvents(stax.open(factory, xml));
    }

    @Benchmark
    public String sha256Canonical() throws Exception {
        CanonicalDigest d = new CanonicalDigest();
        StaxEvents.pump(stax.open(factory, xml), d);
        return d.hex();
    }
}
