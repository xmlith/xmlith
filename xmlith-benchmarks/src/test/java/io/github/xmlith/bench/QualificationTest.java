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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.testkit.Corpus;

/**
 * Formal qualification fails closed. Each test builds a synthetic campaign that would PASS and then
 * breaks exactly one condition: missing or duplicated runs, duplicated rows, quick mode, wrong JMH settings,
 * unsuitable hardware, a power-state change, missing host snapshots or data, contradictory uncertainty.
 */
class QualificationTest {
    static final List<String> ENGINES = List.of("JDK", "WOODSTOX", "AALTO", "NATIVE");
    static final List<List<String>> ROTATION = List.of(List.of("JDK", "WOODSTOX", "AALTO", "NATIVE"),
            List.of("NATIVE", "JDK", "WOODSTOX", "AALTO"), List.of("AALTO", "NATIVE", "JDK", "WOODSTOX"));

    /** Mutable knobs of one synthetic campaign. */
    static final class Campaign {
        int forks = 3;
        int iterations = 8;
        String warmupTime = "2 s";
        String jvmArgs = "[\"-Xms2g\", \"-Xmx2g\", \"-XX:+UseParallelGC\"]";
        String mode = "frozen";
        String dirty = "0";
        /** Per-run multiplier of NATIVE time (1 = nominal). */
        double[] nativeTime = {1, 1, 1};
        UnaryOperator<String> host = h -> h;
        /** Optional host-snapshot override for the during phase of run index 1. */
        UnaryOperator<String> duringRun2 = h -> h;
        boolean writeDuring = true;
    }

    static String dedicatedHost(String phase) {
        return "phase: " + phase + "\ndate: 2026-11-28T00:00:00Z\nos: Linux 6.8.0 x86_64\narch: x86_64\nhostname_hash: abc\n"
                + "cpu_model: Xeon\ncpu_logical: 16\nmemory_total: 68719476736\npower_source: mains (no battery present)\n"
                + "low_power_mode: n/a\nfrequency_policy: governor=performance boost=0\nvirtualization: none\n"
                + "other_cpu_pct: 1.5\nexcluded_cpu_pct: 100.0\nscreening_suitability: SUITABLE\ninterference: NONE\n"
                + "host_class: DEDICATED\n";
    }

    static String json(String bench, String fx, String engine, double us, double alloc, Campaign c) {
        StringBuilder raw = new StringBuilder("[");
        for (int f = 0; f < c.forks; f++) {
            raw.append(f == 0 ? "[" : ", [");
            for (int i = 0; i < c.iterations; i++) {
                raw.append(i == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%f", us * (1 + 0.001 * ((f + i) % 3 - 1))));
            }
            raw.append(']');
        }
        raw.append(']');
        return String.format(Locale.ROOT, """
                {"jmhVersion": "1.37", "benchmark": "io.github.xmlith.bench.%s", "mode": "avgt", "threads": 1, "forks": %d,
                 "jvm": "/usr/lib/jvm/21/bin/java", "jvmArgs": %s, "jdkVersion": "21.0.10", "vmName": "OpenJDK 64-Bit Server VM",
                 "warmupIterations": 5, "warmupTime": "%s", "warmupBatchSize": 1, "measurementIterations": %d,
                 "measurementTime": "2 s", "measurementBatchSize": 1, "params": {"fixture": "%s", "engine": "%s"},
                 "primaryMetric": {"score": %f, "scoreError": %f, "scoreUnit": "us/op", "rawData": %s},
                 "secondaryMetrics": {"gc.alloc.rate.norm": {"score": %f}, "cpu.process.ns/op": {"score": %f},
                   "cpu.process.utilization": {"score": 1.0}, "gc.count": {"score": 1}, "gc.time": {"score": 1}}}""",
                bench, c.forks, c.jvmArgs, c.warmupTime, c.iterations, fx, engine, us, us * 0.004, raw, alloc, us * 1000);
    }

    static Path jar(Path root) throws Exception {
        Files.createDirectories(root);
        Path j = root.resolve("benchmarks.jar");
        if (!Files.exists(j)) {
            Files.writeString(j, "jar");
        }
        return j;
    }

    static String env(Path jar, Campaign c, String extra) throws Exception {
        return "git_commit: abc\ngit_dirty_files: " + c.dirty + "\njar_sha256: " + Completeness.sha256(Files.readAllBytes(jar))
                + "\nfixture_manifest_sha256: " + Completeness.sha256(Files.readAllBytes(Corpus.manifestPath()))
                + "\njava: 21\njvm_flags: -\ncompetitors: -\nbackend: scalar\nmode: " + c.mode + "\nhost_class: DEDICATED\n"
                + "screening_suitability: SUITABLE\n" + extra;
    }


    static Path p3(Path root, Campaign c, int runs) throws Exception {
        Path out = root.resolve("p3");
        Files.createDirectories(out);
        Path jar = jar(root);
        Files.writeString(out.resolve("environment.txt"), env(jar, c, "command: x\n"));
        Files.writeString(out.resolve("preflight-p3.json"), "{\"equivalence\": [], \"malformed\": [], \"passed\": true}");
        Files.writeString(out.resolve("host-start.txt"), c.host.apply(dedicatedHost("start")));
        Files.writeString(out.resolve("host-end.txt"), c.host.apply(dedicatedHost("end")));
        Map<String, double[]> spec = Map.of("JDK", new double[] {300, 350, 4e6}, "WOODSTOX", new double[] {200, 230, 3.6e6},
                "AALTO", new double[] {150, 190, 13e6}, "NATIVE", new double[] {90, 180, 0.3e6});
        for (int r = 0; r < runs; r++) {
            Path d = out.resolve("run" + (r + 1));
            Files.createDirectories(d);
            List<String> order = ROTATION.get(r % ROTATION.size());
            StringBuilder o = new StringBuilder("requested: " + String.join(",", order) + "\n");
            for (int k = 0; k < order.size(); k++) {
                o.append("started ").append(order.get(k)).append(": ").append(1000 + k).append('\n');
            }
            Files.writeString(d.resolve("order.txt"), o.toString());
            for (String e : ENGINES) {
                double[] s = spec.get(e);
                double t = (e.equals("NATIVE") ? c.nativeTime[r] : 1) * (1 + 1e-5 * r); // independent runs differ
                List<String> entries = new ArrayList<>();
                for (String fx : P3Report.FIXTURES) {
                    double scale = fx.equals("C03-100M") ? 10 : 1;
                    if (e.equals("NATIVE")) {
                        for (String b : List.of(P3Report.N3, P3Report.NNP, P3Report.NAD)) {
                            entries.add(json(b, fx, e, s[0] * t * scale, s[2] * scale, c));
                        }
                        entries.add(json(P3Report.N20, fx, e, s[1] * scale, s[2] * scale, c));
                    } else {
                        entries.add(json(P3Report.C3, fx, e, s[0] * scale, s[2] * scale, c));
                        entries.add(json(P3Report.C20, fx, e, s[1] * scale, s[2] * scale, c));
                    }
                }
                Files.writeString(d.resolve("jmh-" + e + ".json"), "[" + String.join(",", entries) + "]");
                Files.writeString(d.resolve("jmh-" + e + ".log"), "# Parameters: (engine = " + e + ", fixture = C03-10M)\n");
                if (c.writeDuring) {
                    UnaryOperator<String> h = r == 1 ? c.duringRun2 : UnaryOperator.identity();
                    Files.writeString(d.resolve("host-during-" + e + ".txt"), h.apply(c.host.apply(dedicatedHost("during"))) + "---\n"
                            + h.apply(c.host.apply(dedicatedHost("during"))));
                }
            }
        }
        return out;
    }

    static List<Path> runs(Path out, int n) {
        List<Path> l = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            l.add(out.resolve("run" + i));
        }
        return l;
    }

    static P3Report.Label p3Label(Path root, Campaign c) throws Exception {
        Path out = p3(root, c, 3);
        return P3Report.evaluate(out, runs(out, 3), jar(root));
    }

    static boolean anyContains(List<String> l, String s) {
        return l.stream().anyMatch(x -> x.contains(s));
    }

    @Test
    void p3CompleteDedicatedCampaignPasses(@TempDir Path root) throws Exception {
        P3Report.Label l = p3Label(root, new Campaign());
        assertTrue(l.complete(), l.md());
        assertEquals(List.of(), l.blockers());
        assertTrue(l.verdict().startsWith("P3 PASS"), l.verdict());
    }

    @Test
    void p3FewerThanThreeRunsCannotPass(@TempDir Path root) throws Exception {
        Path out = p3(root, new Campaign(), 2);
        P3Report.Label l = P3Report.evaluate(out, runs(out, 2), jar(root));
        assertTrue(l.complete());
        assertTrue(anyContains(l.blockers(), "at least 3 rotated runs"), l.blockers().toString());
        assertTrue(l.verdict().contains("NOT CONFIRMED"), l.verdict());
    }

    @Test
    void p3DuplicatedRunDirectoryOrCopiedRunIsIncomplete(@TempDir Path root) throws Exception {
        Path out = p3(root, new Campaign(), 3);
        List<Path> dup = List.of(out.resolve("run1"), out.resolve("run2"), out.resolve("run1"));
        P3Report.Label l = P3Report.evaluate(out, dup, jar(root));
        assertFalse(l.complete());
        assertTrue(anyContains(l.problems(), "duplicate run directory"), l.problems().toString());
        assertTrue(l.verdict().startsWith("INCOMPLETE"));
        // a copy of run1 under a new name: same result data
        Path copy = out.resolve("run4");
        Files.createDirectories(copy);
        try (var s = Files.list(out.resolve("run1"))) {
            for (Path p : s.toList()) {
                Files.copy(p, copy.resolve(p.getFileName()));
            }
        }
        P3Report.Label l2 = P3Report.evaluate(out, List.of(out.resolve("run1"), out.resolve("run2"), copy), jar(root));
        assertFalse(l2.complete());
        assertTrue(anyContains(l2.problems(), "duplicate run data"), l2.problems().toString());
    }

    @Test
    void p3DuplicatedBenchmarkRowIsIncomplete(@TempDir Path root) throws Exception {
        Campaign c = new Campaign();
        Path out = p3(root, c, 3);
        Path f = out.resolve("run2/jmh-AALTO.json");
        String s = Files.readString(f);
        Files.writeString(f, s.substring(0, s.length() - 1) + "," + json(P3Report.C3, "C03-10M", "AALTO", 150, 13e6, c) + "]");
        P3Report.Label l = P3Report.evaluate(out, runs(out, 3), jar(root));
        assertFalse(l.complete(), l.md());
        assertTrue(l.md().contains("duplicate benchmark row B03Project.project3of20/C03-10M/AALTO"), l.md());
    }

    @Test
    void p3QuickModeAndWrongSettingsCannotQualify(@TempDir Path root) throws Exception {
        Campaign quick = new Campaign();
        quick.forks = 1;
        quick.iterations = 3;
        quick.warmupTime = "1 s";
        quick.mode = "quick";
        P3Report.Label l = p3Label(root.resolve("q"), quick);
        assertTrue(l.complete(), l.md());
        assertFalse(l.verdict().startsWith("P3 PASS"), l.verdict());
        assertTrue(anyContains(l.blockers(), "forks=1"), l.blockers().toString());
        assertTrue(anyContains(l.blockers(), "mode is quick"), l.blockers().toString());
        Campaign jvm = new Campaign();
        jvm.jvmArgs = "[\"-Xms1g\", \"-Xmx1g\"]";
        P3Report.Label lj = p3Label(root.resolve("j"), jvm);
        assertTrue(anyContains(lj.blockers(), "jvmArgs"), lj.blockers().toString());
        assertFalse(lj.verdict().startsWith("P3 PASS"));
    }

    @Test
    void p3MacOrVirtualMachineIsAtBestAScreeningConfirmation(@TempDir Path root) throws Exception {
        Campaign mac = new Campaign();
        mac.host = h -> h.replace("os: Linux 6.8.0 x86_64", "os: Darwin 25.5.0 arm64").replace("arch: x86_64", "arch: arm64")
                .replace("frequency_policy: governor=performance boost=0", "frequency_policy: n/a")
                .replace("host_class: DEDICATED", "host_class: SCREENING (os=Darwin)");
        P3Report.Label l = p3Label(root.resolve("m"), mac);
        assertTrue(l.verdict().contains("CONFIRMED ON SCREENING HOST"), l.verdict());
        assertTrue(anyContains(l.blockers(), "not a Linux host") && anyContains(l.blockers(), "not x86-64"), l.blockers().toString());
        Campaign vm = new Campaign();
        vm.host = h -> h.replace("virtualization: none", "virtualization: kvm");
        P3Report.Label lv = p3Label(root.resolve("v"), vm);
        assertTrue(anyContains(lv.blockers(), "virtualized"), lv.blockers().toString());
        assertFalse(lv.verdict().startsWith("P3 PASS"));
        Campaign gov = new Campaign();
        gov.host = h -> h.replace("governor=performance", "governor=powersave");
        assertTrue(anyContains(p3Label(root.resolve("g"), gov).blockers(), "governor"));
    }

    @Test
    void p3InterferenceDuringTheRunOrPowerChangeIsNotConfirmed(@TempDir Path root) throws Exception {
        Campaign busy = new Campaign();
        busy.duringRun2 = h -> h.replace("other_cpu_pct: 1.5", "other_cpu_pct: 180.0")
                .replace("interference: NONE", "interference: other processes 180.0% CPU; ");
        P3Report.Label l = p3Label(root.resolve("b"), busy);
        assertTrue(l.verdict().contains("NOT CONFIRMED"), l.verdict());
        assertTrue(anyContains(l.blockers(), "interference"), l.blockers().toString());
        // moderately busy: acceptable for screening, not for a dedicated host
        Campaign some = new Campaign();
        some.duringRun2 = h -> h.replace("other_cpu_pct: 1.5", "other_cpu_pct: 40.0");
        P3Report.Label ls = p3Label(root.resolve("s"), some);
        assertTrue(anyContains(ls.blockers(), "dedicated limit"), ls.blockers().toString());
        assertTrue(ls.verdict().contains("CONFIRMED ON SCREENING HOST"), ls.verdict());
        Campaign power = new Campaign();
        power.duringRun2 = h -> h.replace("power_source: mains (no battery present)", "power_source: battery");
        P3Report.Label lp = p3Label(root.resolve("p"), power);
        assertTrue(anyContains(lp.blockers(), "on battery") && anyContains(lp.blockers(), "host state changed"), lp.blockers().toString());
        assertTrue(lp.verdict().contains("NOT CONFIRMED"));
    }

    @Test
    void p3MissingHostSnapshotsOrDirtyTreeCannotQualify(@TempDir Path root) throws Exception {
        Campaign c = new Campaign();
        c.writeDuring = false;
        P3Report.Label l = p3Label(root.resolve("d"), c);
        assertTrue(anyContains(l.blockers(), "missing during host snapshot"), l.blockers().toString());
        assertFalse(l.verdict().startsWith("P3 PASS"));
        Path out = p3(root.resolve("e"), new Campaign(), 3);
        Files.delete(out.resolve("host-end.txt"));
        P3Report.Label le = P3Report.evaluate(out, runs(out, 3), jar(root.resolve("e")));
        assertTrue(anyContains(le.blockers(), "missing end host snapshot"), le.blockers().toString());
        Campaign dirty = new Campaign();
        dirty.dirty = "2";
        P3Report.Label ld = p3Label(root.resolve("t"), dirty);
        assertFalse(ld.complete(), "a dirty tree is a provenance problem");
    }

    @Test
    void p3MissingEngineDataIsIncomplete(@TempDir Path root) throws Exception {
        Path out = p3(root, new Campaign(), 3);
        Files.delete(out.resolve("run3/jmh-WOODSTOX.json"));
        P3Report.Label l = P3Report.evaluate(out, runs(out, 3), jar(root));
        assertFalse(l.complete());
        assertTrue(l.verdict().startsWith("INCOMPLETE"));
    }

    @Test
    void p3ContradictoryRunsAreNotConfirmed(@TempDir Path root) throws Exception {
        Campaign c = new Campaign();
        c.nativeTime = new double[] {0.80, 1.0, 0.80}; // all MET (ratios >= 1.5), but run2 is far outside run1/run3
        P3Report.Label l = p3Label(root, c);
        assertTrue(l.complete(), l.md());
        assertTrue(l.allMet(), l.md());
        assertTrue(anyContains(l.blockers(), "contradict each other"), l.blockers().toString());
        assertFalse(l.verdict().startsWith("P3 PASS"), l.verdict());
    }


    static List<Path> p1(Path root, Campaign c, int runs, double nativeSpeed) throws Exception {
        Path jar = jar(root);
        List<Path> dirs = new ArrayList<>();
        Map<String, Double> us = new LinkedHashMap<>(Map.of("JDK", 300.0, "WOODSTOX", 200.0, "AALTO", 150.0, "NATIVE", 150.0 / nativeSpeed));
        for (int r = 0; r < runs; r++) {
            Path d = root.resolve("p1-r" + (r + 1));
            Files.createDirectories(d);
            List<String> order = ROTATION.get(r % ROTATION.size());
            Files.writeString(d.resolve("environment.txt"), env(jar, c, "command: java -jar b.jar B01RawEvents.rawEvents -p engine="
                    + String.join(",", order) + " -prof gc\n"));
            Files.writeString(d.resolve("preflight.json"), "{\"passed\": true, \"unreadValueValidation\": []}");
            List<String> entries = new ArrayList<>();
            StringBuilder log = new StringBuilder();
            for (String e : order) {
                for (String fx : ReportTool.P1_SET) {
                    double t = us.get(e) * (e.equals("NATIVE") ? c.nativeTime[r] : 1) * (1 + 1e-5 * r);
                    entries.add(json("B01RawEvents.rawEvents", fx, e, t, 1e5, c));
                    log.append("# Parameters: (engine = ").append(e).append(", fixture = ").append(fx).append(")\n");
                }
            }
            Files.writeString(d.resolve("jmh.json"), "[" + String.join(",", entries) + "]");
            Files.writeString(d.resolve("jmh.log"), log.toString());
            Files.writeString(d.resolve("host-start.txt"), c.host.apply(dedicatedHost("start")));
            Files.writeString(d.resolve("host-end.txt"), c.host.apply(dedicatedHost("end")));
            if (c.writeDuring) {
                UnaryOperator<String> h = r == 1 ? c.duringRun2 : UnaryOperator.identity();
                Files.writeString(d.resolve("host-during.txt"), h.apply(c.host.apply(dedicatedHost("during"))));
            }
            dirs.add(d);
        }
        return dirs;
    }

    @Test
    void p1CompleteDedicatedCampaignPassesAndEachConditionBlocksIt(@TempDir Path root) throws Exception {
        ConfirmTool.Result ok = ConfirmTool.evaluate(1.05, p1(root.resolve("ok"), new Campaign(), 3, 1.20), jar(root.resolve("ok")));
        assertTrue(ok.qualified(), ok.md());
        assertTrue(ok.verdict().startsWith("P1 PASS"), ok.verdict());

        ConfirmTool.Result two = ConfirmTool.evaluate(1.05, p1(root.resolve("two"), new Campaign(), 2, 1.20), jar(root.resolve("two")));
        assertFalse(two.confirmed(), two.md());
        assertTrue(anyContains(two.blockers(), "at least 3"), two.blockers().toString());

        List<Path> d = p1(root.resolve("dup"), new Campaign(), 3, 1.20);
        ConfirmTool.Result dup = ConfirmTool.evaluate(1.05, List.of(d.get(0), d.get(1), d.get(1)), jar(root.resolve("dup")));
        assertFalse(dup.complete());
        assertTrue(dup.verdict().startsWith("INCOMPLETE"));

        Campaign quick = new Campaign();
        quick.forks = 1;
        quick.iterations = 3;
        quick.mode = "quick";
        ConfirmTool.Result q = ConfirmTool.evaluate(1.05, p1(root.resolve("q"), quick, 3, 1.20), jar(root.resolve("q")));
        assertFalse(q.confirmed(), q.md());
        assertTrue(anyContains(q.blockers(), "frozen protocol"), q.blockers().toString());

        Campaign mac = new Campaign();
        mac.host = h -> h.replace("arch: x86_64", "arch: arm64").replace("host_class: DEDICATED", "host_class: SCREENING");
        ConfirmTool.Result m = ConfirmTool.evaluate(1.05, p1(root.resolve("m"), mac, 3, 1.20), jar(root.resolve("m")));
        assertTrue(m.confirmed() && !m.qualified(), m.md());
        assertTrue(m.verdict().startsWith("CONFIRMED (screening"), m.verdict());

        Campaign power = new Campaign();
        power.duringRun2 = h -> h.replace("power_source: mains (no battery present)", "power_source: AC");
        ConfirmTool.Result p = ConfirmTool.evaluate(1.05, p1(root.resolve("p"), power, 3, 1.20), jar(root.resolve("p")));
        assertFalse(p.confirmed());
        assertTrue(anyContains(p.blockers(), "host state changed during the campaign: power_source"), p.blockers().toString());
    }

    @Test
    void p1QualifiesOnlyAtTheFrozenThreshold(@TempDir Path root) throws Exception {
        // The runbook omitted the floor, so confirm.sh applied the historical default 0.80
        ConfirmTool.Result m1 = ConfirmTool.evaluate(0.80, p1(root.resolve("m1"), new Campaign(), 3, 1.20), jar(root.resolve("m1")));
        assertTrue(m1.confirmed(), m1.md());
        assertFalse(m1.qualified(), m1.md());
        assertFalse(m1.verdict().startsWith("P1 PASS"), m1.verdict());
        assertTrue(m1.verdict().contains("not the frozen P1 threshold 1.05"), m1.verdict());
        assertTrue(anyContains(m1.blockers(), "not the frozen P1 threshold 1.05"), m1.blockers().toString());
        // a stricter floor is not the protocol either
        ConfirmTool.Result hi = ConfirmTool.evaluate(1.10, p1(root.resolve("hi"), new Campaign(), 3, 1.20), jar(root.resolve("hi")));
        assertFalse(hi.qualified(), hi.md());
        // screening host with a wrong floor keeps the historical screening verdict text
        Campaign mac = new Campaign();
        mac.host = h -> h.replace("arch: x86_64", "arch: arm64").replace("host_class: DEDICATED", "host_class: SCREENING");
        ConfirmTool.Result m = ConfirmTool.evaluate(0.80, p1(root.resolve("m"), mac, 3, 1.20), jar(root.resolve("m")));
        assertEquals("CONFIRMED (screening host — not a qualification)", m.verdict());
    }

    @Test
    void p1CampaignContainingDigestOverheadRowsIsNotConfirmed(@TempDir Path root) throws Exception {
        // The runbook's P1 regex also selected DigestOverhead (forks 2, measurement 6, engines WOODSTOX/AALTO only)
        List<Path> dirs = p1(root.resolve("d"), new Campaign(), 3, 1.20);
        Campaign digest = new Campaign();
        digest.forks = 2;
        digest.iterations = 6;
        for (Path d : dirs) {
            String j = Files.readString(d.resolve("jmh.json"));
            List<String> extra = new ArrayList<>();
            for (String e : List.of("WOODSTOX", "AALTO")) {
                for (String fx : List.of("C03-10M", "C06-100M")) {
                    extra.add(json("DigestOverhead.canonicalSha256", fx, e, 400.0, 1e5, digest));
                }
            }
            Files.writeString(d.resolve("jmh.json"), j.substring(0, j.length() - 1) + "," + String.join(",", extra) + "]");
        }
        ConfirmTool.Result r = ConfirmTool.evaluate(1.05, dirs, jar(root.resolve("d")));
        assertFalse(r.confirmed(), r.md());
        assertFalse(r.qualified(), r.md());
        assertTrue(anyContains(r.blockers(), "DigestOverhead"), r.blockers().toString());
    }

    @Test
    void p1NearThresholdAndContradictoryRunsAreNotConfirmed(@TempDir Path root) throws Exception {
        // point estimate 1.06 >= 1.05 but the propagated lower bound is below: NEAR THRESHOLD
        Campaign wide = new Campaign();
        ConfirmTool.Result near = ConfirmTool.evaluate(1.059, p1(root.resolve("n"), wide, 3, 1.06), jar(root.resolve("n")));
        assertFalse(near.confirmed(), near.md());
        assertTrue(near.md().contains("NEAR THRESHOLD"), near.md());
        // every run >= floor with tight intervals, but run2 is 20 % faster than runs 1 and 3: contradictory
        Campaign c = new Campaign();
        c.nativeTime = new double[] {1.0, 0.8, 1.0};
        ConfirmTool.Result r = ConfirmTool.evaluate(1.05, p1(root.resolve("c"), c, 3, 1.20), jar(root.resolve("c")));
        assertFalse(r.confirmed(), r.md());
        assertTrue(anyContains(r.blockers(), "contradict each other"), r.blockers().toString());
    }

    @Test
    void contradictionDetectsDisjointIntervalsOnly() {
        assertNull(Qualification.contradiction(List.of("a", "b"), List.of(new double[] {1.0, 1.2}, new double[] {1.1, 1.3})));
        assertTrue(Qualification.contradiction(List.of("a", "b"), List.of(new double[] {1.0, 1.1}, new double[] {1.2, 1.3}))
                .contains("a upper bound"));
        assertTrue(Qualification.contradiction(List.of("a"), java.util.Arrays.asList((double[]) null)).contains("no valid"));
    }

    @Test
    void frozenSettingsTableMatchesTheBenchmarkAnnotations() {
        for (Class<?> c : List.of(B01RawEvents.class, B03Project.class, B03ProjectNative.class)) {
            org.openjdk.jmh.annotations.Fork f = c.getAnnotation(org.openjdk.jmh.annotations.Fork.class);
            org.openjdk.jmh.annotations.Warmup w = c.getAnnotation(org.openjdk.jmh.annotations.Warmup.class);
            org.openjdk.jmh.annotations.Measurement m = c.getAnnotation(org.openjdk.jmh.annotations.Measurement.class);
            assertEquals(Qualification.FORKS, f.value(), c.getName());
            assertEquals(Qualification.JVM_ARGS, List.of(f.jvmArgsAppend()), c.getName());
            assertEquals(Qualification.WARMUP_ITERATIONS, w.iterations());
            assertEquals(Qualification.WARMUP_TIME, w.time() + " s");
            assertEquals(Qualification.MEASUREMENT_ITERATIONS, m.iterations());
            assertEquals(Qualification.MEASUREMENT_TIME, m.time() + " s");
        }
    }

    @Test
    void reportFilesAreWrittenOnce(@TempDir Path root) throws Exception {
        Path f = root.resolve("report.md");
        Qualification.writeOnce(f, "historical");
        org.junit.jupiter.api.Assertions.assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> Qualification.writeOnce(f, "new"));
        assertEquals("historical", Files.readString(f));
    }
}
