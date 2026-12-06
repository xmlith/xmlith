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
import java.lang.management.MemoryMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.query.IndexOptions;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.XmlIndex;
import io.github.xmlith.core.XmlEngine;

/**
 * P6-v1 equivalence preflight (docs/performance/methodology.md): for every dataset and query, every row returns the
 * identical ordered value list (NATIVE_INDEXED = NATIVE_STREAMING = JDK = Saxon = VTD, Where expressible); the
 * native index stays within its budget; retained structure heap after GC is recorded for every row. Writes
 * preflight-p6.json and the native explains; exit 1 on any mismatch. {@code VTD_XML} is checked when the isolated
 * harness is on the classpath, otherwise recorded as NOT_RUN.
 */
public final class P6Preflight {
    private P6Preflight() {
    }

    static long retained(P6Rows.Row r, byte[] xml) throws Exception {
        MemoryMXBean m = ManagementFactory.getMemoryMXBean();
        gc();
        long before = m.getHeapMemoryUsage().getUsed();
        Object s = r.build(xml);
        gc();
        long after = m.getHeapMemoryUsage().getUsed();
        r.close(s);
        if (s == null) {
            return 0;
        }
        return Math.max(0, after - before);
    }

    static void gc() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(50);
        }
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        boolean vtd = P6Rows.vtdAvailable();
        List<String> rows = new ArrayList<>(List.of("NATIVE_INDEXED", "NATIVE_STREAMING", "JDK_DOM_XPATH", "SAXON_HE", "M2_PROJECTION"));
        if (vtd) {
            rows.add("VTD_XML");
        }
        List<String> checks = new ArrayList<>();
        boolean ok = true;
        StringBuilder explains = new StringBuilder();
        for (String[] q : P6Rows.QUERIES) {
            explains.append(Query.compile(q[0], P6Rows.NS).explain()).append('\n');
        }
        Files.writeString(out.resolve("explain-p6.txt"), explains.toString());
        for (String d : P6Rows.DATASETS) {
            byte[] xml = P2Fixtures.load(d);
            for (int q : P6Rows.queries(d)) {
                List<String> ref = P6Check.values(P6Rows.row("NATIVE_INDEXED"), xml, q);
                for (String row : rows) {
                    P6Rows.Row r = P6Rows.row(row);
                    if (!r.supports(q)) {
                        checks.add("{\"dataset\":\"" + d + "\",\"query\":\"Q" + (q + 1) + "\",\"row\":\"" + row
                                + "\",\"status\":\"N/A (not expressible in M2_PROJECTION: // or nested predicate)\"}");
                        System.out.println("P6 " + d + " Q" + (q + 1) + " " + row + " N/A");
                        continue;
                    }
                    List<String> got = P6Check.values(r, xml, q);
                    boolean pass = got.equals(ref);
                    ok &= pass;
                    checks.add("{\"dataset\":\"" + d + "\",\"query\":\"Q" + (q + 1) + "\",\"row\":\"" + row + "\",\"values\":" + got.size()
                            + ",\"pass\":" + pass + "}");
                    System.out.println("P6 " + d + " Q" + (q + 1) + " " + row + " values=" + got.size() + (pass ? " PASS" : " FAIL (ref "
                            + ref.size() + ")"));
                }
            }
            IndexOptions io = IndexOptions.defaults();
            try (XmlIndex ix = XmlIndex.build(XmlEngine.secure(), IndexSource.copyOf(xml), io)) {
                var mem = ix.memory();
                boolean within = mem.total() <= io.maxMemoryBytes();
                ok &= within;
                checks.add("{\"dataset\":\"" + d + "\",\"nativeIndex\":{\"nodes\":" + ix.nodeCount() + ",\"memory\":\"" + mem + "\",\"withinBudget\":"
                        + within + "}}");
                System.out.println("P6 " + d + " index nodes=" + ix.nodeCount() + " " + mem + (within ? " WITHIN" : " OVER") + " budget");
            }
            for (String row : rows) {
                if (row.equals("NATIVE_STREAMING") || row.equals("M2_PROJECTION")) {
                    continue;
                }
                long ret = retained(P6Rows.row(row), xml);
                checks.add("{\"dataset\":\"" + d + "\",\"row\":\"" + row + "\",\"retainedHeapAfterBuild\":" + ret + "}");
                System.out.println("P6 " + d + " " + row + " retainedHeapAfterBuild=" + ret);
            }
        }
        if (!vtd) {
            checks.add("{\"row\":\"VTD_XML\",\"status\":\"NOT_RUN in this process (isolated xmlith-benchmarks-vtd harness)\"}");
        }
        Files.writeString(out.resolve("preflight-p6.json"), "{\"protocol\":\"P6-v1\",\"vtd\":" + vtd + ",\"pass\":" + ok + ",\"checks\":[\n"
                + String.join(",\n", checks) + "\n]}\n");
        System.out.println(ok ? "P6 PREFLIGHT PASS" : "P6 PREFLIGHT FAIL");
        if (!ok) {
            System.exit(1);
        }
    }
}
