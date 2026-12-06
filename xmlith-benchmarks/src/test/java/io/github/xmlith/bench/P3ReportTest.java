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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The P3 report's verdict is automated, fails closed and verifies the executed engine order. */
class P3ReportTest {
    /** µs/op per (benchmark suffix, engine); allocation bytes per op. */
    record Spec(double us3, double us20, double alloc3) {
    }

    static void writeEngine(Path dir, String engine, Spec s, double usNoPush, double usAdapter) throws Exception {
        List<String> entries = new ArrayList<>();
        for (String fx : P3Report.FIXTURES) {
            double scale = fx.equals("C03-100M") ? 10 : 1;
            if (engine.equals("NATIVE")) {
                entries.add(entry("B03ProjectNative.project3of20", fx, engine, s.us3() * scale, s.alloc3() * scale));
                entries.add(entry("B03ProjectNative.project20of20", fx, engine, s.us20() * scale, s.alloc3() * scale));
                entries.add(entry("B03ProjectNative.project3of20NoPushdown", fx, engine, usNoPush * scale, s.alloc3() * scale));
                entries.add(entry("B03ProjectNative.project3of20ViaStaxAdapter", fx, engine, usAdapter * scale, s.alloc3() * scale));
            } else {
                entries.add(entry("B03Project.project3of20", fx, engine, s.us3() * scale, s.alloc3() * scale));
                entries.add(entry("B03Project.project20of20", fx, engine, s.us20() * scale, s.alloc3() * scale));
            }
        }
        Files.writeString(dir.resolve("jmh-" + engine + ".json"), "[" + String.join(",", entries) + "]");
        Files.writeString(dir.resolve("jmh-" + engine + ".log"), "# Parameters: (engine = " + engine + ", fixture = C03-10M)\n");
    }

    static String entry(String bench, String fx, String engine, double us, double alloc) {
        return String.format(Locale.ROOT, """
                {"benchmark": "io.github.xmlith.bench.%s", "params": {"fixture": "%s", "engine": "%s"},
                 "primaryMetric": {"score": %f, "scoreError": %f, "scoreUnit": "us/op",
                   "rawData": [[%f, %f], [%f, %f], [%f, %f]]},
                 "secondaryMetrics": {"gc.alloc.rate.norm": {"score": %f}, "cpu.process.ns/op": {"score": %f},
                   "cpu.process.utilization": {"score": 1.0}, "gc.count": {"score": 1}, "gc.time": {"score": 1}}}""",
                bench, fx, engine, us, us * 0.005, us, us, us * 1.001, us * 0.999, us * 0.998, us * 1.002, alloc, us * 1000);
    }

    static Path setup(Path root, Map<String, Spec> specs, double nativeNoPush, double nativeAdapter, String requested, String executed,
                      boolean preflightPassed) throws Exception {
        Path out = root.resolve("out");
        Path run = out.resolve("run1");
        Files.createDirectories(run);
        String manifestSha = Completeness.sha256(Files.readAllBytes(io.github.xmlith.testkit.Corpus.manifestPath()));
        Files.writeString(out.resolve("environment.txt"), "git_commit: abc\ngit_dirty_files: 0\njar_sha256: x\nfixture_manifest_sha256: "
                + manifestSha + "\njava: 21\njvm_flags: -\ncompetitors: -\nbackend: scalar\ncommand: x\nhost_class: SCREENING\n"
                + "screening_suitability: UNSUITABLE\n");
        Files.writeString(out.resolve("preflight-p3.json"), "{\"preflightVersion\": \"P3-v1\", \"equivalence\": [], \"malformed\": ["
                + "{\"workload\": \"3of20\", \"row\": \"AALTO\", \"cases\": 10, \"validates\": false, \"acceptedMalformed\": [\"memo-overlong-utf8\"]}],"
                + " \"passed\": " + preflightPassed + "}");
        StringBuilder order = new StringBuilder("requested: " + requested + "\n");
        long t = 1000;
        for (String e : executed.split(",")) {
            order.append("started ").append(e).append(": ").append(t++).append('\n');
        }
        Files.writeString(run.resolve("order.txt"), order.toString());
        for (var e : specs.entrySet()) {
            writeEngine(run, e.getKey(), e.getValue(), nativeNoPush, nativeAdapter);
        }
        return out;
    }

    static P3Report.RunResult run(Path out, Map<String, List<String>> nv) throws Exception {
        return P3Report.run(out.resolve("run1"), nv);
    }

    static final Map<String, List<String>> AALTO_NV = Map.of("AALTO", List.of("3of20 [memo-overlong-utf8]"));

    @Test
    void metWhenAllThreeConditionsHold(@TempDir Path root) throws Exception {
        Path out = setup(root, Map.of("JDK", new Spec(300, 350, 4e6), "WOODSTOX", new Spec(200, 230, 3.6e6),
                "AALTO", new Spec(150, 190, 13e6), "NATIVE", new Spec(90, 180, 0.3e6)), 100, 200,
                "JDK,WOODSTOX,AALTO,NATIVE", "JDK,WOODSTOX,AALTO,NATIVE", true);
        P3Report.RunResult r = run(out, AALTO_NV);
        assertTrue(r.complete(), r.md());
        assertTrue(r.met(), r.md());
        assertTrue(r.md().contains("Strict-equivalence geomean"), "strict comparison excludes AALTO");
    }

    @Test
    void throughputAllocationAndTwentyOfTwentyEachFailTheGate(@TempDir Path root) throws Exception {
        // 3-of-20 ratio 150/110 = 1.36 < 1.5
        Path a = setup(root.resolve("a"), Map.of("JDK", new Spec(300, 350, 4e6), "WOODSTOX", new Spec(200, 230, 3.6e6),
                "AALTO", new Spec(150, 190, 13e6), "NATIVE", new Spec(110, 180, 0.3e6)), 100, 200,
                "JDK,WOODSTOX,AALTO,NATIVE", "JDK,WOODSTOX,AALTO,NATIVE", true);
        assertFalse(run(a, AALTO_NV).met());
        // allocation 2.0 MB > 0.5 × lowest (3.6 MB)
        Path b = setup(root.resolve("b"), Map.of("JDK", new Spec(300, 350, 4e6), "WOODSTOX", new Spec(200, 230, 3.6e6),
                "AALTO", new Spec(150, 190, 13e6), "NATIVE", new Spec(90, 180, 2.0e6)), 100, 200,
                "JDK,WOODSTOX,AALTO,NATIVE", "JDK,WOODSTOX,AALTO,NATIVE", true);
        P3Report.RunResult rb = run(b, AALTO_NV);
        assertFalse(rb.met());
        assertTrue(rb.md().contains("Allocation: **NOT MET**"));
        // 20-of-20 below parity (200 vs 190 µs)
        Path c = setup(root.resolve("c"), Map.of("JDK", new Spec(300, 350, 4e6), "WOODSTOX", new Spec(200, 230, 3.6e6),
                "AALTO", new Spec(150, 190, 13e6), "NATIVE", new Spec(90, 200, 0.3e6)), 100, 200,
                "JDK,WOODSTOX,AALTO,NATIVE", "JDK,WOODSTOX,AALTO,NATIVE", true);
        P3Report.RunResult rc = run(c, AALTO_NV);
        assertFalse(rc.met());
        assertTrue(rc.md().contains("REGRESSION"), rc.md());
    }

    @Test
    void wrongExecutionOrderOrMissingRowsAreIncomplete(@TempDir Path root) throws Exception {
        Map<String, Spec> all = Map.of("JDK", new Spec(300, 350, 4e6), "WOODSTOX", new Spec(200, 230, 3.6e6),
                "AALTO", new Spec(150, 190, 13e6), "NATIVE", new Spec(90, 180, 0.3e6));
        Path a = setup(root.resolve("a"), all, 100, 200, "NATIVE,JDK,WOODSTOX,AALTO", "JDK,WOODSTOX,AALTO,NATIVE", true);
        P3Report.RunResult ra = run(a, AALTO_NV);
        assertFalse(ra.complete());
        assertTrue(ra.md().contains("differs from the requested rotation"), ra.md());
        Path b = setup(root.resolve("b"), Map.of("JDK", all.get("JDK"), "WOODSTOX", all.get("WOODSTOX"), "NATIVE", all.get("NATIVE")),
                100, 200, "JDK,WOODSTOX,NATIVE", "JDK,WOODSTOX,NATIVE", true);
        P3Report.RunResult rb = run(b, AALTO_NV);
        assertFalse(rb.complete());
        assertTrue(rb.md().contains("missing jmh-AALTO"), rb.md());
        // a failed preflight is a report-level problem
        Path c = setup(root.resolve("c"), all, 100, 200, "JDK,WOODSTOX,AALTO,NATIVE", "JDK,WOODSTOX,AALTO,NATIVE", false);
        List<String> problems = new ArrayList<>();
        P3Report.preflight(c, problems);
        assertEquals(List.of("P3 preflight did not pass"), problems);
    }
}
