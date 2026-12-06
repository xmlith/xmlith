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
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import io.github.xmlith.simd.TextScan;

/**
 * Kernel evaluation: text-candidate scanning over whole fixtures (every candidate found from
 * the previous one), SWAR (core kernel mirror) vs Vector API. An upper bound for any end-to-end
 * gain: the parser also does grammar work at every candidate.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "--add-modules=jdk.incubator.vector"})
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 6, time = 1)
@State(Scope.Benchmark)
public class SimdScanMicro {
    @Param({"C02-1M", "C03-10M", "C04-100M"})
    public String fixture;

    private byte[] xml;

    @Setup
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        if (swar() != vector()) {
            throw new IllegalStateException("SWAR and Vector scans differ");
        }
    }

    @Benchmark
    public long swar() {
        long sum = 0;
        int n = xml.length;
        for (int p = 0; p < n; ) {
            int q = TextScan.swar(xml, p, n);
            sum += q;
            p = q + 1;
        }
        return sum;
    }

    @Benchmark
    public long vector() {
        long sum = 0;
        int n = xml.length;
        for (int p = 0; p < n; ) {
            int q = TextScan.vector(xml, p, n);
            sum += q;
            p = q + 1;
        }
        return sum;
    }
}
