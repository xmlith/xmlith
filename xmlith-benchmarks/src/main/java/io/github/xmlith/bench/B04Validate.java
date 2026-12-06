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

/**
 * P4-v1 steady-state validation (docs/performance/methodology.md): byte[] -> validation result, compiled schema
 * reused, per-call state inside the op. The verdict and error sites are checked against the NATIVE row before timing.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B04Validate {
    @Param({"C03-1M", "C03-10M", "ORD-1M", "ORD-10M", "ATTR-1M", "NEST-1M", "C03-10M-INVLAST", "ORD-10M-INVLAST", "C03-10M-INVSPARSE"})
    public String fixture;

    @Param({"NATIVE", "BRIDGE", "PROVIDER_DIRECT", "JDK_STREAM"})
    public String validator;

    private byte[] xml;
    private P4Rows.Row impl;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = P4Fixtures.load(fixture);
        impl = P4Rows.row(validator, fixture);
        P4Rows.Result ref = P4Rows.row("NATIVE", fixture).validate(xml);
        P4Rows.Result got = impl.validate(xml);
        if (ref.valid() != P4Fixtures.valid(fixture) || got.valid() != ref.valid() || !got.lines().equals(ref.lines())) {
            throw new IllegalStateException(validator + " verdict/error sites differ from NATIVE on " + fixture);
        }
    }

    @Benchmark
    public Object validate() throws Exception {
        return impl.validate(xml);
    }
}
