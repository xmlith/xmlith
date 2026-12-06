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
package io.github.xmlith.bench.p10;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.transform.TransformPlan;

/**
 * P10-v1 measurement driver (docs/performance/methodology.md): one JVM runs one row on one fixture for warm-up plus
 * measured iterations and prints one JSON line per measured iteration (rows, nanos, allocated bytes of the run thread,
 * GC count/time, managed high-water, output bytes, canonical digest). {@code tools/p10.sh} rotates rows across JVMs and
 * summarizes medians and ratios. Rows are registered in {@link P10Rows}.
 * Usage: {@code P10Run <row> <fixture.xml> <outDir> <warmup> <iterations>}.
 */
public final class P10Run {
    /** One measured row: runs once over {@code input}, writing under {@code out}, and returns its metrics. */
    public interface Row {
        Map<String, Object> run(Path input, Path out) throws Exception;

        /** Canonical typed digest of the output under {@code out} (equivalence preflight, not timed), or null. */
        default String digest(Path out) throws Exception {
            return null;
        }

        /** Releases what the iteration left outside {@code out} (a database table), not timed. */
        default void cleanup(Path out) throws Exception {
        }

        /**
         * Guarantee evidence read back from what the iteration left under {@code out} (durable checkpoint file, marker
         * rows), after timing stops; merged into the measured iteration's line. Not timed (P10-v2 amendment 1).
         */
        default Map<String, Object> evidence(Path out) throws Exception {
            return Map.of();
        }
    }

    public static void main(String[] a) throws Exception {
        Row row = P10Rows.get(a[0]);
        Path in = Path.of(a[1]);
        Path outDir = Path.of(a[2]);
        int warm = Integer.parseInt(a[3]);
        int iters = Integer.parseInt(a[4]);
        Files.createDirectories(outDir);
        com.sun.management.ThreadMXBean tm = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int i = 0; i < warm + iters; i++) {
            Path out = outDir.resolve(a[0] + "-" + i);
            clean(out);
            long gcN = gcCount();
            long gcT = gcTime();
            long alloc = tm.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            Map<String, Object> m = row.run(in, out);
            long ns = System.nanoTime() - t0;
            long allocated = tm.getCurrentThreadAllocatedBytes() - alloc;
            if (i == warm) {
                String d = row.digest(out);
                if (d != null) {
                    m = new LinkedHashMap<>(m);
                    m.put("outputSha256", d);
                }
            }
            if (i >= warm) {
                Map<String, Object> ev = row.evidence(out); // after timing (t0..ns above), never timed
                if (!ev.isEmpty()) {
                    m = new LinkedHashMap<>(m);
                    m.putAll(ev);
                }
                Map<String, Object> j = new LinkedHashMap<>();
                j.put("row", a[0]);
                j.put("iteration", i - warm);
                j.put("nanos", ns);
                j.put("inputBytes", Files.size(in));
                j.put("allocatedBytes", allocated);
                j.put("gcCount", gcCount() - gcN);
                j.put("gcMillis", gcTime() - gcT);
                j.putAll(m);
                System.out.println(json(j));
            }
            row.cleanup(out);
            clean(out);
        }
    }

    static void clean(Path p) throws java.io.IOException {
        if (Files.exists(p)) {
            try (var s = Files.walk(p)) {
                for (Path x : s.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(x);
                }
            }
        }
    }

    static long gcCount() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(GarbageCollectorMXBean::getCollectionCount).sum();
    }

    static long gcTime() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(GarbageCollectorMXBean::getCollectionTime).sum();
    }

    static String json(Map<String, Object> m) {
        StringBuilder b = new StringBuilder("{");
        m.forEach((k, v) -> b.append(b.length() > 1 ? "," : "").append('"').append(k).append("\":")
                .append(v instanceof Number || v instanceof Boolean ? v.toString() : '"' + String.valueOf(v).replace("\"", "'") + '"'));
        return b.append('}').toString();
    }


    /** Secure defaults except maxInputBytes: C10-1M (≈ 344 MB) exceeds the 256 MiB default (precedent: ExtractionRun). */
    static final XmlEngine E = XmlEngine.builder().limits(io.github.xmlith.XmlLimits.secureDefaults().toBuilder().maxInputBytes(Long.MAX_VALUE / 4)
            .build()).build();

    /** Phase 1: parse + extraction + conversion into RecordViews, no-op sink (PROVISIONAL). */
    static Map<String, Object> phase1(Path in, TransformPlan plan) {
        long[] rows = {0};
        TransformReport r = Pipeline.run(E, plan, XmlSource.path(in), OutputTarget.sink(new io.github.xmlith.transform.RecordSink() {
            public void open(io.github.xmlith.transform.OutputShape s) {
            }

            public void accept(io.github.xmlith.transform.RecordView v) {
                rows[0]++;
            }

            public void finish() {
            }

            public void abort(io.github.xmlith.XmlException e) {
            }
        }), PipelineOptions.provisional());
        if (!r.committed()) {
            throw new IllegalStateException(String.valueOf(r.failure()));
        }
        return Map.of("rows", rows[0]);
    }

    /** Phase 2: phase 1 plus typed-batch formation and the canonical digest (discarding sink). */
    static Map<String, Object> phase2(Path in, TransformPlan plan, BatchSchema schema) {
        TypedReport r = Pipeline.runTyped(E, plan, XmlSource.path(in), schema, new DiscardTypedSink(), PipelineOptions.staged()
                .withMaxOutputBytes(Long.MAX_VALUE), TypedOptions.defaults());
        if (!r.committed()) {
            throw new IllegalStateException(String.valueOf(r.transform().failure()));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", r.rows());
        m.put("managedHighWater", r.memoryHighWater());
        m.put("logicalBytes", r.logicalBytes());
        m.put("sha256", r.sha256());
        return m;
    }
}
