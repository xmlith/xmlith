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

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.AggregationPolicy;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.ScalarResult;

/**
 * Reports process CPU time per iteration relative to wall time (includes JIT and GC threads)
 * and per operation. Use with {@code -prof io.github.xmlith.bench.CpuProfiler}.
 */
public final class CpuProfiler implements InternalProfiler {
    private long cpu0;
    private long wall0;

    private static long processCpuNanos() {
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            return sun.getProcessCpuTime();
        }
        return -1;
    }

    @Override
    public void beforeIteration(BenchmarkParams benchmarkParams, IterationParams iterationParams) {
        cpu0 = processCpuNanos();
        wall0 = System.nanoTime();
    }

    @Override
    public Collection<? extends Result> afterIteration(BenchmarkParams benchmarkParams, IterationParams iterationParams,
                                                       IterationResult result) {
        long cpu = processCpuNanos() - cpu0;
        long wall = System.nanoTime() - wall0;
        long ops = result.getMetadata() != null ? result.getMetadata().getMeasuredOps() : 0;
        List<Result> out = new ArrayList<>();
        if (cpu >= 0 && wall > 0) {
            out.add(new ScalarResult("cpu.process.utilization", (double) cpu / wall, "cores", AggregationPolicy.AVG));
            if (ops > 0) {
                out.add(new ScalarResult("cpu.process.ns/op", (double) cpu / ops, "ns/op", AggregationPolicy.AVG));
            }
        }
        return out;
    }

    @Override
    public String getDescription() {
        return "Process CPU time (all JVM threads) per iteration and per operation";
    }
}
