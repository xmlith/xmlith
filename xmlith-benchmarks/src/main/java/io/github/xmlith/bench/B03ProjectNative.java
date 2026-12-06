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
import io.github.xmlith.core.XmlEngine;

/**
 * P3 native projection - same fixtures, results and protocol settings as the frozen
 * {@link B03Project} StAX baselines. Results are verified equal to the Woodstox reference before
 * timing. {@code project3of20} pushes the filter into the compiled plan; {@code project3of20NoPushdown}
 * filters in consumer code like the baseline (reported for transparency).
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B03ProjectNative {
    @Param({"C03-10M", "C03-100M"})
    public String fixture;

    @Param({"NATIVE"})
    public String engine;

    private byte[] xml;
    private XmlEngine nativeEngine;
    private javax.xml.stream.XMLInputFactory adapter;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        nativeEngine = XmlEngine.secure();
        adapter = StaxEngine.configure(new io.github.xmlith.stax.XmlEngineInputFactory());
        Projections.Result ref3 = Projections.threeOfTwenty(StaxEngine.WOODSTOX, StaxEngine.WOODSTOX.newFactory(), xml);
        Projections.Result ref20 = Projections.twentyOfTwenty(StaxEngine.WOODSTOX, StaxEngine.WOODSTOX.newFactory(), xml);
        if (!ref3.equals(NativeProjections.threeOfTwenty(nativeEngine, xml))
                || !ref3.equals(NativeProjections.threeOfTwentyNoPushdown(nativeEngine, xml))
                || !ref20.equals(NativeProjections.twentyOfTwenty(nativeEngine, xml))
                || !ref3.equals(Projections.threeOfTwenty(StaxEngine.JDK, adapter, xml))) {
            throw new IllegalStateException("native projection result differs from the StAX reference on " + fixture);
        }
    }

    @Benchmark
    public Projections.Result project3of20() {
        return NativeProjections.threeOfTwenty(nativeEngine, xml);
    }

    @Benchmark
    public Projections.Result project3of20NoPushdown() {
        return NativeProjections.threeOfTwentyNoPushdown(nativeEngine, xml);
    }

    /** The frozen StAX 3-of-20 consumer code, unchanged, over the opt-in StAX adapter (adapter overhead). */
    @Benchmark
    public Projections.Result project3of20ViaStaxAdapter() throws Exception {
        return Projections.threeOfTwenty(StaxEngine.JDK, adapter, xml);
    }

    @Benchmark
    public Projections.Result project20of20() {
        return NativeProjections.twentyOfTwenty(nativeEngine, xml);
    }
}
