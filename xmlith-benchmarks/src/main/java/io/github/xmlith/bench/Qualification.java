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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import io.github.xmlith.testkit.MiniJson;

/**
 * Fail-closed <em>formal qualification</em> checks shared by {@link P3Report} and {@link ConfirmTool}
 * (docs/performance/methodology.md). A report may be COMPLETE (every row, metric, provenance field and preflight
 * present) and its gate MET, yet still not qualify: every condition below must hold, otherwise the label verdict
 * lists the blockers and is never PASS.
 *
 * <ul>
 * <li>at least {@link #MIN_RUNS} runs, from distinct run directories with distinct result data, in distinct
 *     (rotated) engine orders; duplicated runs and duplicated benchmark rows are completeness problems;</li>
 * <li>every result row's actual JMH settings equal the frozen protocol ({@link #FORKS} forks, {@link #WARMUP_ITERATIONS}
 *     × {@link #WARMUP_TIME} warmup, {@link #MEASUREMENT_ITERATIONS} × {@link #MEASUREMENT_TIME} measurement, mode
 *     {@link #MODE}, {@link #THREADS} thread, batch size 1, JVM arguments {@link #JVM_ARGS}) and the raw data has
 *     that shape; quick/development runs therefore cannot qualify, whatever their provenance says;</li>
 * <li>provenance complete and identical across runs (commit, jar and fixture-manifest SHA-256, JVM, flags,
 *     contenders, backend), clean tree, {@code mode: frozen}; one JVM (version, VM, path) across all rows and runs;</li>
 * <li>host campaign: start, during (at least one sample per JMH invocation) and end snapshots; every snapshot from
 *     the same host and configuration (CPU, OS, architecture, virtualization, power, frequency policy, memory);
 *     start/end screening suitability SUITABLE and no interference during the run (CPU of processes outside the
 *     benchmark's own process tree); and, for a <em>dedicated</em> host, Linux x86-64, not virtualized,
 *     {@code host_class: DEDICATED}, frequency governor {@code performance}, other-process CPU <=
 *     {@link #MAX_OTHER_CPU_DEDICATED} %;</li>
 * <li>uncertainty: the gate's per-run intervals must not contradict each other (they must share a common point);
 *     non-overlapping runs mean the environment, not the engine, decides the result.</li>
 * </ul>
 */
final class Qualification {
    private Qualification() {
    }

    static final int MIN_RUNS = 3;
    static final int FORKS = 3;
    static final int WARMUP_ITERATIONS = 5;
    static final String WARMUP_TIME = "2 s";
    static final int MEASUREMENT_ITERATIONS = 8;
    static final String MEASUREMENT_TIME = "2 s";
    static final String MODE = "avgt";
    static final int THREADS = 1;
    static final List<String> JVM_ARGS = List.of("-Xms2g", "-Xmx2g", "-XX:+UseParallelGC");
    /** Dedicated host: processes outside the benchmark's process tree may use at most this much CPU (% of one core). */
    static final double MAX_OTHER_CPU_DEDICATED = 25;
    /** Any host: interference threshold during a run (also applied by host-info.sh). */
    static final double MAX_OTHER_CPU = 100;

    /** Provenance keys that must be identical across all runs of one label. */
    static final List<String> SAME_ACROSS_RUNS = List.of("git_commit", "jar_sha256", "fixture_manifest_sha256", "java",
            "jvm_flags", "competitors", "backend", "mode");
    /** Host keys that must be identical in every snapshot of one campaign. */
    static final List<String> SAME_HOST = List.of("hostname_hash", "cpu_model", "cpu_logical", "os", "arch", "virtualization",
            "power_source", "frequency_policy", "low_power_mode", "memory_total", "host_class");


    /**
     * Checks the actual settings JMH recorded for every result row in {@code jmhJson} against the frozen protocol and
     * returns the JVM identity ({@code jdkVersion|vmName|jvm}) seen, for cross-run comparison.
     */
    @SuppressWarnings("unchecked")
    static Set<String> settings(Path jmhJson, List<String> blockers) throws IOException {
        Set<String> jvms = new LinkedHashSet<>();
        if (!Files.exists(jmhJson)) {
            blockers.add("missing " + jmhJson.getFileName());
            return jvms;
        }
        List<Object> arr = (List<Object>) MiniJson.parse(Files.readString(jmhJson));
        for (Object o : arr) {
            Map<String, Object> m = (Map<String, Object>) o;
            String id = jmhJson.getFileName() + " " + shortName(m.get("benchmark")) + " " + m.get("params");
            List<String> bad = new ArrayList<>();
            expect(m, "forks", FORKS, bad);
            expect(m, "warmupIterations", WARMUP_ITERATIONS, bad);
            expect(m, "warmupTime", WARMUP_TIME, bad);
            expect(m, "warmupBatchSize", 1, bad);
            expect(m, "measurementIterations", MEASUREMENT_ITERATIONS, bad);
            expect(m, "measurementTime", MEASUREMENT_TIME, bad);
            expect(m, "measurementBatchSize", 1, bad);
            expect(m, "mode", MODE, bad);
            expect(m, "threads", THREADS, bad);
            Object args = m.get("jvmArgs");
            if (!(args instanceof List<?> l) || !l.equals(JVM_ARGS)) {
                bad.add("jvmArgs=" + args + " (frozen " + JVM_ARGS + ")");
            }
            Map<String, Object> pm = (Map<String, Object>) m.get("primaryMetric");
            Object raw = pm == null ? null : pm.get("rawData");
            if (!(raw instanceof List<?> forks) || forks.size() != FORKS
                    || forks.stream().anyMatch(f -> !(f instanceof List<?> it) || it.size() != MEASUREMENT_ITERATIONS)) {
                bad.add("raw data is not " + FORKS + " forks × " + MEASUREMENT_ITERATIONS + " iterations");
            }
            if (!bad.isEmpty()) {
                blockers.add("JMH settings differ from the frozen protocol: " + id + ": " + String.join(", ", bad));
            }
            jvms.add(m.get("jdkVersion") + "|" + m.get("vmName") + "|" + m.get("jvm"));
        }
        if (arr.isEmpty()) {
            blockers.add(jmhJson.getFileName() + " has no result rows");
        }
        return jvms;
    }

    private static void expect(Map<String, Object> m, String key, Object want, List<String> bad) {
        Object v = m.get(key);
        boolean ok = want instanceof Integer i ? v instanceof Number n && n.doubleValue() == i : want.equals(v);
        if (!ok) {
            bad.add(key + "=" + v + " (frozen " + want + ")");
        }
    }

    private static String shortName(Object bench) {
        String b = String.valueOf(bench);
        int i = b.lastIndexOf('.', b.lastIndexOf('.') - 1);
        return b.substring(i + 1);
    }

    /** One JVM for every row of every run. */
    static void sameJvm(Set<String> jvms, List<String> blockers) {
        if (jvms.size() > 1) {
            blockers.add("more than one JVM measured across rows/runs: " + jvms);
        }
    }


    /** A (benchmark, fixture, engine) row may appear once per run; a duplicate could satisfy completeness twice. */
    static void duplicateRows(List<ReportTool.Row> rows, String where, List<String> problems) {
        Map<String, Integer> seen = new HashMap<>();
        for (ReportTool.Row r : rows) {
            String k = r.benchmark() + "/" + r.fixture() + "/" + r.engine();
            if (seen.merge(k, 1, Integer::sum) == 2) {
                problems.add(where + ": duplicate benchmark row " + k);
            }
        }
    }

    /**
     * Runs must come from distinct directories and contain distinct result data; a directory given twice, a symlink
     * to another run or a copied run cannot count as an independent run.
     */
    static void distinctRuns(List<Path> dirs, List<String> problems) throws Exception {
        Map<Path, Path> real = new HashMap<>();
        Map<String, Path> digests = new HashMap<>();
        for (Path d : dirs) {
            if (!Files.isDirectory(d)) {
                problems.add("run directory missing: " + d);
                continue;
            }
            Path r = d.toRealPath();
            Path prev = real.putIfAbsent(r, d);
            if (prev != null) {
                problems.add("duplicate run directory: " + d + " is " + prev);
                continue;
            }
            String dg = resultDigest(d);
            Path same = digests.putIfAbsent(dg, d);
            if (same != null) {
                problems.add("duplicate run data: " + d + " has the same result files as " + same);
            }
        }
    }

    static String resultDigest(Path dir) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> files = s.filter(p -> p.getFileName().toString().matches("jmh.*\\.json")).sorted().toList();
            for (Path p : files) {
                md.update(p.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update(Files.readAllBytes(p));
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /** Requires {@link #MIN_RUNS} runs whose engine orders are pairwise distinct (a real rotation). */
    static void rotated(List<List<String>> orders, List<String> blockers) {
        if (orders.size() < MIN_RUNS) {
            blockers.add("only " + orders.size() + " run(s); qualification requires at least " + MIN_RUNS + " rotated runs");
        }
        Set<List<String>> distinct = new LinkedHashSet<>(orders);
        if (distinct.size() != orders.size()) {
            blockers.add("engine order not rotated: runs repeat an order " + orders);
        }
    }


    /** Each run: clean tree and frozen mode; all runs: identical {@link #SAME_ACROSS_RUNS} provenance. */
    static void provenance(List<Map<String, String>> envs, List<String> blockers) {
        for (int i = 0; i < envs.size(); i++) {
            Map<String, String> e = envs.get(i);
            if (!"frozen".equals(e.get("mode"))) {
                blockers.add("run " + (i + 1) + ": mode is " + e.get("mode") + " (only frozen runs qualify)");
            }
            if (!"0".equals(e.get("git_dirty_files"))) {
                blockers.add("run " + (i + 1) + ": working tree was not clean");
            }
        }
        for (String k : SAME_ACROSS_RUNS) {
            Set<String> v = new LinkedHashSet<>();
            envs.forEach(e -> v.add(e.get(k)));
            if (v.size() > 1) {
                blockers.add("provenance differs between runs: " + k + " " + v);
            }
        }
    }


    record HostResult(List<String> campaign, List<String> dedicated) {
        List<String> all() {
            List<String> l = new ArrayList<>(campaign);
            l.addAll(dedicated);
            return l;
        }
    }

    /** Parses a snapshot file: blocks separated by a line {@code ---}, each a set of {@code key: value} lines. */
    static List<Map<String, String>> snapshots(Path f) throws IOException {
        List<Map<String, String>> out = new ArrayList<>();
        if (!Files.exists(f)) {
            return out;
        }
        Map<String, String> cur = new LinkedHashMap<>();
        for (String line : Files.readAllLines(f)) {
            if (line.equals("---")) {
                if (!cur.isEmpty()) {
                    out.add(cur);
                }
                cur = new LinkedHashMap<>();
                continue;
            }
            int c = line.indexOf(": ");
            if (c > 0) {
                cur.putIfAbsent(line.substring(0, c), line.substring(c + 2));
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur);
        }
        return out;
    }

    /**
     * Host campaign checks over snapshot files captured by {@code tools/host-info.sh --phase start|during|end}.
     * {@code campaign} problems disqualify any confirmation (also on a screening host); {@code dedicated} problems
     * mean the host is not a formal qualification host.
     */
    static HostResult host(List<Path> start, List<Path> during, List<Path> end) throws IOException {
        List<String> campaign = new ArrayList<>();
        List<String> dedicated = new ArrayList<>();
        List<Map<String, String>> all = new ArrayList<>();
        for (var phase : List.of(Map.entry("start", start), Map.entry("during", during), Map.entry("end", end))) {
            if (phase.getValue().isEmpty()) {
                campaign.add("no " + phase.getKey() + " host snapshot");
            }
            for (Path f : phase.getValue()) {
                List<Map<String, String>> s = snapshots(f);
                if (s.isEmpty()) {
                    campaign.add("missing " + phase.getKey() + " host snapshot " + f);
                }
                List<String> perFile = new ArrayList<>();
                List<String> perFileDedicated = new ArrayList<>();
                double maxOther = 0;
                for (Map<String, String> m : s) {
                    String where = f.getFileName() + "@" + m.getOrDefault("date", "?");
                    if (!phase.getKey().equals(m.get("phase"))) {
                        campaign.add(where + ": phase " + m.get("phase") + " (expected " + phase.getKey() + ")");
                    }
                    String suit = phase.getKey().equals("during") ? m.getOrDefault("interference", "?")
                            : m.getOrDefault("screening_suitability", "?");
                    if (!suit.equals(phase.getKey().equals("during") ? "NONE" : "SUITABLE")) {
                        perFile.add(where + ": " + (phase.getKey().equals("during") ? "interference " : "unsuitable ") + suit);
                    }
                    double other = parse(m.get("other_cpu_pct"));
                    if (other > maxOther) {
                        maxOther = other;
                    }
                    if (!(other <= MAX_OTHER_CPU)) {
                        perFile.add(where + ": other processes used " + m.get("other_cpu_pct") + " % CPU");
                    }
                    if ("battery".equals(m.get("power_source")) || String.valueOf(m.get("power_source")).contains("Battery Power")) {
                        perFile.add(where + ": on battery power");
                    }
                    dedicatedChecks(m, where, other, perFileDedicated);
                    all.add(m);
                }
                summarize(campaign, perFile, f, s.size(), maxOther);
                dedicated.addAll(perFileDedicated); // distinct host properties: never collapsed
            }
        }
        for (String k : SAME_HOST) {
            Set<String> v = new LinkedHashSet<>();
            all.forEach(m -> v.add(m.get(k)));
            if (v.size() > 1) {
                campaign.add("host state changed during the campaign: " + k + " " + v);
            }
        }
        return new HostResult(dedupe(campaign), dedupe(dedicated));
    }

    private static void dedicatedChecks(Map<String, String> m, String where, double other, List<String> out) {
        if (!String.valueOf(m.get("host_class")).startsWith("DEDICATED")) {
            out.add("host_class is not DEDICATED: " + m.get("host_class"));
        }
        if (!String.valueOf(m.get("os")).startsWith("Linux")) {
            out.add("not a Linux host: " + m.get("os"));
        }
        if (!"x86_64".equals(m.get("arch"))) {
            out.add("not x86-64: " + m.get("arch"));
        }
        if (!"none".equals(m.get("virtualization"))) {
            out.add("virtualized or unknown virtualization: " + m.get("virtualization"));
        }
        if (!String.valueOf(m.get("frequency_policy")).contains("governor=performance")) {
            out.add("frequency governor is not 'performance': " + m.get("frequency_policy"));
        }
        if (!(other <= MAX_OTHER_CPU_DEDICATED)) {
            out.add(where + ": other processes used " + m.get("other_cpu_pct") + " % CPU (dedicated limit "
                    + (int) MAX_OTHER_CPU_DEDICATED + " %)");
        }
    }

    /** Adds per-file findings; more than three are collapsed to the first one plus counts (readable reports). */
    private static void summarize(List<String> out, List<String> perFile, Path f, int samples, double maxOther) {
        List<String> d = dedupe(perFile);
        if (d.size() <= 3) {
            out.addAll(d);
            return;
        }
        out.add(d.get(0) + " — and " + (d.size() - 1) + " more finding(s) in " + f.getFileName() + " (" + samples
                + " samples; max other-process CPU " + String.format(java.util.Locale.ROOT, "%.1f", maxOther) + " %)");
    }

    private static List<String> dedupe(List<String> l) {
        return new ArrayList<>(new LinkedHashSet<>(l));
    }

    private static double parse(String s) {
        try {
            return s == null ? Double.NaN : Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }


    /**
     * Per-run intervals {lo, hi} of one gate statistic must share a common point; otherwise the runs contradict each
     * other beyond their stated uncertainty. Returns null if consistent, else a description.
     */
    static String contradiction(List<String> names, List<double[]> intervals) {
        double maxLo = Double.NEGATIVE_INFINITY;
        double minHi = Double.POSITIVE_INFINITY;
        int a = -1;
        int b = -1;
        for (int i = 0; i < intervals.size(); i++) {
            double[] iv = intervals.get(i);
            if (iv == null || !(iv[0] <= iv[1])) {
                return "run " + names.get(i) + " has no valid uncertainty interval";
            }
            if (iv[0] > maxLo) {
                maxLo = iv[0];
                a = i;
            }
            if (iv[1] < minHi) {
                minHi = iv[1];
                b = i;
            }
        }
        if (maxLo > minHi) {
            return String.format(java.util.Locale.ROOT, "runs contradict each other beyond their uncertainty: %s lower bound %.3f > %s upper bound %.3f",
                    names.get(a), maxLo, names.get(b), minHi);
        }
        return null;
    }

    /** Historical evidence is immutable: report files are written once and never replaced. */
    static void writeOnce(Path f, String content) throws IOException {
        Files.writeString(f, content, java.nio.file.StandardOpenOption.CREATE_NEW);
    }
}
