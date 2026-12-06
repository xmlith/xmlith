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
import io.github.xmlith.bench.bind.Binders;
import io.github.xmlith.bench.bind.Model;
import io.github.xmlith.bench.bind.Transactions;

/**
 * B02 BIND_FULL: complete document into the shared Transactions model. Binding context /
 * mapper creation is outside the timed section (reused case); unmarshaller and parser creation
 * are inside. Model digests are verified equal across binders before timing.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B02Bind {
    @Param({"C03-1M", "C03-10M"})
    public String fixture;

    @Param({"JAXB_SAX_JDK", "JAXB_STAX_WOODSTOX", "JACKSON_XML", "HAND_WOODSTOX", "HAND_AALTO", "HAND_JDK"})
    public String binder;

    private byte[] xml;
    private Binders.Binder impl;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        impl = create(binder);
        String reference = Model.digest(Binders.hand(StaxEngine.WOODSTOX).read(xml));
        String mine = Model.digest(impl.read(xml));
        if (!reference.equals(mine)) {
            throw new IllegalStateException(binder + " model digest differs from reference on " + fixture);
        }
    }

    public static Binders.Binder create(String name) throws Exception {
        return switch (name) {
            case "JAXB_SAX_JDK" -> Binders.jaxbSaxJdk();
            case "JAXB_STAX_WOODSTOX" -> Binders.jaxbStaxWoodstox();
            case "JACKSON_XML" -> Binders.jackson();
            case "HAND_WOODSTOX" -> Binders.hand(StaxEngine.WOODSTOX);
            case "HAND_AALTO" -> Binders.hand(StaxEngine.AALTO);
            case "HAND_JDK" -> Binders.hand(StaxEngine.JDK);
            default -> throw new IllegalArgumentException(name);
        };
    }

    @Benchmark
    public Transactions bindFull() throws Exception {
        return impl.read(xml);
    }
}
