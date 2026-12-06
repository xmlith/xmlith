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

/** B03 PROJECT: 3-of-20 and 20-of-20 typed extraction with filter Amount > 10000.00. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B03Project {
    @Param({"C03-10M", "C03-100M"})
    public String fixture;

    @Param({"JDK", "WOODSTOX", "AALTO"})
    public String engine;

    private byte[] xml;
    private StaxEngine stax;
    private XMLInputFactory factory;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        stax = StaxEngine.valueOf(engine);
        factory = stax.newFactory();
        Projections.Result ref3 = Projections.threeOfTwenty(StaxEngine.WOODSTOX, StaxEngine.WOODSTOX.newFactory(), xml);
        Projections.Result ref20 = Projections.twentyOfTwenty(StaxEngine.WOODSTOX, StaxEngine.WOODSTOX.newFactory(), xml);
        if (!ref3.equals(Projections.threeOfTwenty(stax, factory, xml))
                || !ref20.equals(Projections.twentyOfTwenty(stax, factory, xml))) {
            throw new IllegalStateException(engine + " projection result differs from reference on " + fixture);
        }
    }

    @Benchmark
    public Projections.Result project3of20() throws Exception {
        return Projections.threeOfTwenty(stax, factory, xml);
    }

    @Benchmark
    public Projections.Result project20of20() throws Exception {
        return Projections.twentyOfTwenty(stax, factory, xml);
    }
}
