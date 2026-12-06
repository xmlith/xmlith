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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * P6-v1 query workloads (docs/performance/methodology.md). {@code B06QueryRepeat.run} (gated): acquire,
 * parse, build, compile the dataset's four queries, then n executions (query k = Q[k mod 4]), all inside the op.
 * The nested classes are the reported workloads.
 */
public final class B06Query {
    private B06Query() {
    }

    static void checked(String row, String dataset) throws Exception {
        P6Check.require(row, dataset);
    }

    static long amortized(P6Rows.Row r, byte[] xml, int[] qs, int n) throws Exception {
        P6Rows.Sum sum = new P6Rows.Sum();
        Object s = r.build(xml);
        try {
            Object[] c = new Object[qs.length];
            for (int k = 0; k < qs.length; k++) {
                c[k] = r.compile(qs[k]);
            }
            for (int k = 0; k < n; k++) {
                r.query(s, xml, c[k % qs.length], sum);
            }
        } finally {
            r.close(s);
        }
        return sum.h;
    }

    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    @Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
    @Warmup(iterations = 5, time = 2)
    @Measurement(iterations = 8, time = 2)
    @State(Scope.Benchmark)
    public static class B06QueryRepeat {
        @Param({"C03-1M", "C03-10M", "ORD-1M", "ORD-10M"})
        public String dataset;

        @Param({"1", "10", "100"})
        public int n;

        @Param({"NATIVE_INDEXED", "JDK_DOM_XPATH", "SAXON_HE"})
        public String row;

        byte[] xml;
        int[] qs;
        P6Rows.Row r;

        @Setup(Level.Trial)
        public void setup() throws Exception {
            checked(row, dataset);
            xml = P2Fixtures.load(dataset);
            qs = P6Rows.queries(dataset);
            r = P6Rows.row(row);
        }

        @Benchmark
        public long run() throws Exception {
            return amortized(r, xml, qs, n);
        }
    }

    /** Reported: structure prebuilt and queries compiled in setup for every row; the op runs the four queries once. */
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    @Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
    @Warmup(iterations = 5, time = 2)
    @Measurement(iterations = 8, time = 2)
    @State(Scope.Benchmark)
    public static class B06QueryOnly {
        @Param({"C03-1M", "C03-10M", "ORD-1M", "ORD-10M"})
        public String dataset;

        @Param({"NATIVE_INDEXED", "JDK_DOM_XPATH", "SAXON_HE"})
        public String row;

        byte[] xml;
        P6Rows.Row r;
        Object s;
        Object[] c;

        @Setup(Level.Trial)
        public void setup() throws Exception {
            checked(row, dataset);
            xml = P2Fixtures.load(dataset);
            r = P6Rows.row(row);
            s = r.build(xml);
            int[] qs = P6Rows.queries(dataset);
            java.util.List<Object> cs = new java.util.ArrayList<>();
            for (int q : qs) {
                if (r.supports(q)) {
                    cs.add(r.compile(q));
                }
            }
            c = cs.toArray();
        }

        @TearDown(Level.Trial)
        public void tearDown() {
            r.close(s);
        }

        @Benchmark
        public long run() throws Exception {
            P6Rows.Sum sum = new P6Rows.Sum();
            for (Object q : c) {
                r.query(s, xml, q, sum);
            }
            return sum.h;
        }
    }

    /** Reported: structure build only (acquire, parse, build). */
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    @Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
    @Warmup(iterations = 5, time = 2)
    @Measurement(iterations = 8, time = 2)
    @State(Scope.Benchmark)
    public static class B06Build {
        @Param({"C03-1M", "C03-10M", "ORD-1M", "ORD-10M"})
        public String dataset;

        @Param({"NATIVE_INDEXED", "JDK_DOM_XPATH", "SAXON_HE"})
        public String row;

        byte[] xml;
        P6Rows.Row r;

        @Setup(Level.Trial)
        public void setup() throws Exception {
            checked(row, dataset);
            xml = P2Fixtures.load(dataset);
            r = P6Rows.row(row);
        }

        @Benchmark
        public Object run() throws Exception {
            Object s = r.build(xml);
            r.close(s);
            return s;
        }
    }

    /** Reported: first-result latency (acquire, parse, build, compile Q[0], first value). */
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    @Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
    @Warmup(iterations = 5, time = 2)
    @Measurement(iterations = 8, time = 2)
    @State(Scope.Benchmark)
    public static class B06FirstResult {
        @Param({"C03-1M", "C03-10M", "ORD-1M", "ORD-10M"})
        public String dataset;

        @Param({"NATIVE_INDEXED", "JDK_DOM_XPATH", "SAXON_HE", "NATIVE_STREAMING"})
        public String row;

        byte[] xml;
        P6Rows.Row r;
        int q0;

        @Setup(Level.Trial)
        public void setup() throws Exception {
            checked(row, dataset);
            xml = P2Fixtures.load(dataset);
            r = P6Rows.row(row);
            q0 = P6Rows.queries(dataset)[0];
        }

        static final class First extends RuntimeException {
            First() {
                super(null, null, false, false);
            }
        }

        @Benchmark
        public long run() throws Exception {
            P6Rows.Sum sum = new P6Rows.Sum();
            Object s = r.build(xml);
            try {
                r.query(s, xml, r.compile(q0), new P6Rows.Out() {
                    @Override
                    public void chars(CharSequence v) {
                        sum.chars(v);
                        throw new First();
                    }

                    @Override
                    public void utf8(byte[] a, int o, int l) {
                        sum.utf8(a, o, l);
                        throw new First();
                    }
                });
            } catch (First f) {
                // first value reached
            } finally {
                r.close(s);
            }
            return sum.h;
        }
    }

    /** Reported: native streaming and the projection, one pass per query (never gated). */
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    @Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
    @Warmup(iterations = 5, time = 2)
    @Measurement(iterations = 8, time = 2)
    @State(Scope.Benchmark)
    public static class B06Streaming {
        @Param({"C03-1M", "C03-10M", "ORD-1M", "ORD-10M"})
        public String dataset;

        @Param({"NATIVE_STREAMING", "M2_PROJECTION"})
        public String row;

        /** Query id 1..8 (only the dataset's queries, Only Q2, Q6, Q8). */
        @Param({"0"})
        public int q;

        byte[] xml;
        P6Rows.Row r;
        Object c;

        @Setup(Level.Trial)
        public void setup() throws Exception {
            checked(row, dataset);
            xml = P2Fixtures.load(dataset);
            r = P6Rows.row(row);
            c = r.compile(q - 1);
        }

        @Benchmark
        public long run() throws Exception {
            P6Rows.Sum sum = new P6Rows.Sum();
            r.query(null, xml, c, sum);
            return sum.h;
        }
    }
}
