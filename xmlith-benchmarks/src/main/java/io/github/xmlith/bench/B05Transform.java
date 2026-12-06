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
import io.github.xmlith.bench.bind.P5Pipelines;

/**
 * P5-v1 transformation workloads (docs/performance/methodology.md). {@code cell} = workload/dataset; the
 * output is checked byte-for-byte (T3: canonical event digest) against NATIVE_FUSED before timing.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B05Transform {
    @Param({"T1/C03-1M", "T1/C03-10M", "T2/C03-1M", "T2/C03-10M", "T3/C03-1M", "T3/C03-10M", "T4/ORD-1M", "T4/ORD-10M", "T5/C03-1M",
        "T5/C03-10M"})
    public String cell;

    @Param({"NATIVE_FUSED"})
    public String row;

    private byte[] xml;
    private P5Pipelines.Op op;
    private ByteSink sink;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        String w = cell.substring(0, 2);
        String fixture = cell.substring(3);
        if (!P5Pipelines.rows(w).contains(row)) {
            throw new IllegalArgumentException(row + " is not a row of " + w);
        }
        xml = P2Fixtures.load(fixture);
        op = P5Pipelines.op(row, w);
        sink = new ByteSink(xml.length);
        String ref = P5Check.fingerprint(w, P5Check.output(P5Pipelines.op("NATIVE_FUSED", w), xml));
        String got = P5Check.fingerprint(w, P5Check.output(op, xml));
        if (!ref.equals(got)) {
            throw new IllegalStateException(row + " output differs from NATIVE_FUSED on " + cell);
        }
    }

    @Benchmark
    public int run() throws Exception {
        op.run(xml, sink.reset());
        return sink.size();
    }
}
