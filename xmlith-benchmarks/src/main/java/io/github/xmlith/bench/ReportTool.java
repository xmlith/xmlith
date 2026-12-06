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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import io.github.xmlith.testkit.MiniJson;

/**
 * Converts JMH JSON results into the frozen report format (docs/performance/methodology.md):
 * MiB/s, ns per input byte, allocated bytes per input byte, process CPU per byte, GC activity,
 * per-fork variability, ratios against every contender and geometric means over the frozen P1
 * set.
 *
 * <p>Usage: {@code ReportTool <jmh.json> <out-dir> [reference-engine-set-label]}. Writes
 * {@code report.md} and {@code report.json} (Schema, one entry per row).
 */
public final class ReportTool {

    /** Frozen P1 aggregate set (common UTF-8 C02-C06 at all named sizes). */
    public static final List<String> P1_SET = List.of("C02-100K", "C02-1M", "C03-10M", "C03-100M", "C04-100M",
            "C05-100M", "C06-100M");

    record Row(String benchmark, String fixture, String engine, long bytes, double secondsPerOp, double errorRel,
               double allocPerOp, double cpuNsPerOp, double cpuUtil, double gcCount, double gcTimeMs,
               List<Double> forkMibps, String unit, double score, double scoreError) {
        double mibps() {
            return bytes / 1048576.0 / secondsPerOp;
        }

        double nsPerByte() {
            return secondsPerOp * 1e9 / bytes;
        }

        double allocPerByte() {
            return Double.isNaN(allocPerOp) ? Double.NaN : allocPerOp / bytes;
        }

        double cpuNsPerByte() {
            return Double.isNaN(cpuNsPerOp) ? Double.NaN : cpuNsPerOp / bytes;
        }

        double forkCov() {
            if (forkMibps.size() < 2) {
                return Double.NaN;
            }
            double m = forkMibps.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double v = forkMibps.stream().mapToDouble(x -> (x - m) * (x - m)).sum() / (forkMibps.size() - 1);
            return Math.sqrt(v) / m;
        }
    }

    /** Contenders every P1 fixture must have (protocol v1). */
    public static final List<String> CONTENDERS = List.of("JDK", "WOODSTOX", "AALTO");

    /** P1 floor: 0.80 (protocol v1 default) or 1.05 ({@code --p1-floor 1.05}). */
    static double p1Floor = 0.80;

    /**
     * Usage: {@code ReportTool <jmh.json> <out-dir> [--jar <benchmarks.jar>] [--allow-incomplete]}.
     *
     * <p>Fails closed: exit status 1 and an INCOMPLETE verdict when provenance
     * ({@code environment.txt}), the correctness preflight ({@code preflight.json}), required
     * fixtures, contenders, metrics or raw fork data are missing or inconsistent. With
     * {@code --allow-incomplete} the report is still written (verdict INCOMPLETE) and the exit status is 0.
     */
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: ReportTool <jmh.json> <out-dir> [--jar <jar>] [--allow-incomplete]");
            System.exit(2);
        }
        Path out = Path.of(args[1]);
        Path jar = null;
        boolean allowIncomplete = false;
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--jar" -> jar = Path.of(args[++i]);
                case "--allow-incomplete" -> allowIncomplete = true;
                case "--p1-floor" -> p1Floor = Double.parseDouble(args[++i]);
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        List<Row> rows = parse(Path.of(args[0]));
        Files.createDirectories(out);
        List<String> problems = new ArrayList<>();
        Map<String, String> env = Completeness.environment(out, problems);
        Completeness.provenance(env, jar, problems);
        Map<String, List<String>> nonValidating = Completeness.preflight(out, problems);
        Completeness.rows(rows, problems);
        String md = markdown(rows, args[0]);
        for (String b : List.of("B01RawEvents.rawEvents", "B01RawEvents.structureOnly", "B01Strings.rawEventsStrings")) {
            if (rows.stream().anyMatch(r -> r.benchmark().equals(b) && "NATIVE".equals(r.engine()))) {
                Completeness.p1Fixtures(rows, b, problems);
                md = md + p1(rows, b, problems.isEmpty());
            }
        }
        md = Completeness.header(env, nonValidating, problems) + md;
        Qualification.writeOnce(out.resolve("report.md"), md); // historical evidence is immutable
        Qualification.writeOnce(out.resolve("report.json"), json(rows));
        System.out.println("wrote " + out.resolve("report.md") + " and report.json (" + rows.size() + " rows)");
        if (!problems.isEmpty()) {
            System.err.println("REPORT INCOMPLETE (fails closed):");
            problems.forEach(p -> System.err.println("  - " + p));
            if (!allowIncomplete) {
                System.exit(1);
            }
        }
    }

    /** Fixture size for throughput: P4-v1 datasets (generated) or the P1/P2 manifest. */
    static long fixtureBytes(String fixture) {
        if (P4Fixtures.VALID.contains(fixture) || P4Fixtures.INVALID.contains(fixture)) {
            return P4Fixtures.load(fixture).length;
        }
        return P2Fixtures.bytes(fixture);
    }

    static String fixtureSha256(String fixture) {
        if (P4Fixtures.SHA256.containsKey(fixture)) {
            return P4Fixtures.SHA256.get(fixture);
        }
        return P2Fixtures.isOrd(fixture) ? P2Fixtures.ORD_SHA256.get(fixture) : Fixtures.entry(fixture).sha256();
    }

    @SuppressWarnings("unchecked")
    static List<Row> parse(Path jmhJson) throws Exception {
        List<Object> arr = (List<Object>) MiniJson.parse(Files.readString(jmhJson));
        List<Row> rows = new ArrayList<>();
        for (Object o : arr) {
            Map<String, Object> m = (Map<String, Object>) o;
            String bench = (String) m.get("benchmark");
            bench = bench.substring(bench.lastIndexOf('.', bench.lastIndexOf('.') - 1) + 1);
            Map<String, Object> params = (Map<String, Object>) m.getOrDefault("params", Map.of());
            String[] fe = fixtureAndEngine(params);
            String fixture = fe[0];
            String engine = fe[1];
            long bytes = fixture == null ? 1 : fixtureBytes(fixture);
            Map<String, Object> pm = (Map<String, Object>) m.get("primaryMetric");
            double score = num(pm.get("score"));
            double err = num(pm.get("scoreError"));
            String unit = (String) pm.get("scoreUnit");
            double toSeconds = switch (unit) {
                case "ns/op" -> 1e-9;
                case "us/op" -> 1e-6;
                case "ms/op" -> 1e-3;
                case "s/op" -> 1;
                default -> throw new IllegalArgumentException("unsupported unit " + unit);
            };
            List<Double> forks = new ArrayList<>();
            for (Object fork : (List<Object>) pm.get("rawData")) {
                double sum = 0;
                int n = 0;
                for (Object it : (List<Object>) fork) {
                    sum += num(it);
                    n++;
                }
                forks.add(bytes / 1048576.0 / (sum / n * toSeconds));
            }
            Map<String, Object> sec = (Map<String, Object>) m.getOrDefault("secondaryMetrics", Map.of());
            rows.add(new Row(bench, fixture, engine, bytes, score * toSeconds, err / score,
                    secondary(sec, "gc.alloc.rate.norm"), secondary(sec, "cpu.process.ns/op"),
                    secondary(sec, "cpu.process.utilization"), secondary(sec, "gc.count"), secondary(sec, "gc.time"),
                    forks, unit, score, err));
        }
        return rows;
    }

    /**
     * The dataset and the row label of a result: {@code fixture}, {@code dataset} or the dataset part of a P5
     * {@code cell}; the row label is {@code engine} or {@code binder}, otherwise every other parameter in key order
     * (e.g. {@code T1 NATIVE_FUSED}, {@code 10 SAXON_HE}), so results of one dataset never collide.
     */
    static String[] fixtureAndEngine(Map<String, Object> params) {
        String cell = (String) params.get("cell");
        String fixture = (String) params.get("fixture");
        if (fixture == null) {
            fixture = (String) params.get("dataset");
        }
        if (fixture == null && cell != null && cell.indexOf('/') > 0) {
            fixture = cell.substring(cell.indexOf('/') + 1);
        }
        Object e = params.containsKey("engine") ? params.get("engine") : params.get("binder");
        if (e != null) {
            return new String[] {fixture, String.valueOf(e)};
        }
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Object> en : new java.util.TreeMap<>(params).entrySet()) {
            String k = en.getKey();
            if (k.equals("fixture") || k.equals("dataset")) {
                continue;
            }
            String v = String.valueOf(en.getValue());
            if (k.equals("cell") && v.indexOf('/') > 0) {
                v = v.substring(0, v.indexOf('/'));
            }
            b.append(b.length() > 0 ? " " : "").append(v);
        }
        return new String[] {fixture, b.length() == 0 ? "default" : b.toString()};
    }

    @SuppressWarnings("unchecked")
    private static double secondary(Map<String, Object> sec, String key) {
        Object o = sec.get(key);
        if (o == null) {
            return Double.NaN;
        }
        return num(((Map<String, Object>) o).get("score"));
    }

    private static double num(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        if (o instanceof String s) {
            return s.equals("NaN") ? Double.NaN : Double.parseDouble(s);
        }
        return Double.NaN;
    }

    static String f(double v, int digits) {
        if (Double.isNaN(v)) {
            return "n/a";
        }
        return String.format(Locale.ROOT, "%." + digits + "f", v);
    }

    static String markdown(List<Row> rows, String source) {
        StringBuilder sb = new StringBuilder();
        sb.append("Source: `").append(source).append("`  \n")
                .append("Units: MiB/s = input bytes / 2^20 / s; ns/B = ns per input byte; alloc B/B = allocated bytes per input byte; ")
                .append("CPU ns/B = process CPU (all JVM threads) per input byte; fork CoV = coefficient of variation of per-fork mean MiB/s; ")
                .append("±% = JMH 99.9% CI half-width relative to score.\n\n");
        Map<String, List<Row>> byBench = new LinkedHashMap<>();
        for (Row r : rows) {
            byBench.computeIfAbsent(r.benchmark(), k -> new ArrayList<>()).add(r);
        }
        for (var be : byBench.entrySet()) {
            List<Row> list = be.getValue();
            sb.append("## ").append(be.getKey()).append("\n\n");
            sb.append("| fixture | engine | MiB/s | ±% | ns/B | alloc B/B | CPU ns/B | CPU util | GC count | GC ms | fork CoV |\n")
                    .append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
            for (Row r : list) {
                sb.append("| ").append(r.fixture()).append(" | ").append(r.engine()).append(" | ").append(f(r.mibps(), 1))
                        .append(" | ").append(f(r.errorRel() * 100, 1)).append(" | ").append(f(r.nsPerByte(), 3))
                        .append(" | ").append(f(r.allocPerByte(), 3)).append(" | ").append(f(r.cpuNsPerByte(), 3))
                        .append(" | ").append(f(r.cpuUtil(), 2)).append(" | ").append(f(r.gcCount(), 0))
                        .append(" | ").append(f(r.gcTimeMs(), 0)).append(" | ").append(f(r.forkCov() * 100, 1)).append("% |\n");
            }
            sb.append('\n');
            // ratio matrix per fixture: each engine vs every other engine
            Set<String> engines = new LinkedHashSet<>();
            Map<String, Map<String, Row>> byFixture = new TreeMap<>();
            for (Row r : list) {
                engines.add(r.engine());
                byFixture.computeIfAbsent(r.fixture(), k -> new LinkedHashMap<>()).put(r.engine(), r);
            }
            if (engines.size() > 1) {
                sb.append("Throughput ratio (row engine / column engine), and fastest engine per fixture:\n\n");
                sb.append("| fixture | fastest |");
                for (String a : engines) {
                    for (String b : engines) {
                        if (!a.equals(b)) {
                            sb.append(' ').append(a).append('/').append(b).append(" |");
                        }
                    }
                }
                sb.append('\n').append("|---|---|");
                sb.append("---:|".repeat(engines.size() * (engines.size() - 1))).append('\n');
                for (var fe : byFixture.entrySet()) {
                    Map<String, Row> m = fe.getValue();
                    String fastest = m.values().stream().max((x, y) -> Double.compare(x.mibps(), y.mibps())).map(Row::engine).orElse("");
                    sb.append("| ").append(fe.getKey()).append(" | ").append(fastest).append(" |");
                    for (String a : engines) {
                        for (String b : engines) {
                            if (!a.equals(b)) {
                                Row ra = m.get(a);
                                Row rb = m.get(b);
                                sb.append(' ').append(ra == null || rb == null ? "n/a" : f(ra.mibps() / rb.mibps(), 3)).append(" |");
                            }
                        }
                    }
                    sb.append('\n');
                }
                sb.append('\n');
                // geometric mean over the frozen P1 set
                sb.append("Geometric mean MiB/s over frozen P1 set ").append(P1_SET).append(":\n\n| engine | geomean MiB/s | fixtures present |\n|---|---:|---:|\n");
                Map<String, Double> geo = new LinkedHashMap<>();
                for (String e : engines) {
                    double logSum = 0;
                    int n = 0;
                    for (String fx : P1_SET) {
                        Row r = byFixture.getOrDefault(fx, Map.of()).get(e);
                        if (r != null) {
                            logSum += Math.log(r.mibps());
                            n++;
                        }
                    }
                    if (n > 0) {
                        double g = Math.exp(logSum / n);
                        geo.put(e, g);
                        sb.append("| ").append(e).append(" | ").append(f(g, 1)).append(" | ").append(n).append('/').append(P1_SET.size()).append(" |\n");
                    }
                }
                sb.append('\n');
                if (geo.size() > 1) {
                    sb.append("Geomean of per-fixture ratios (row / column) over the P1 set:\n\n| row \\ column |");
                    for (String b : geo.keySet()) {
                        sb.append(' ').append(b).append(" |");
                    }
                    sb.append("\n|---|").append("---:|".repeat(geo.size())).append('\n');
                    for (String a : geo.keySet()) {
                        sb.append("| ").append(a).append(" |");
                        for (String b : geo.keySet()) {
                            double logSum = 0;
                            int n = 0;
                            for (String fx : P1_SET) {
                                Row ra = byFixture.getOrDefault(fx, Map.of()).get(a);
                                Row rb = byFixture.getOrDefault(fx, Map.of()).get(b);
                                if (ra != null && rb != null) {
                                    logSum += Math.log(ra.mibps() / rb.mibps());
                                    n++;
                                }
                            }
                            sb.append(' ').append(n == 0 ? "n/a" : f(Math.exp(logSum / n), 3)).append(" |");
                        }
                        sb.append('\n');
                    }
                    sb.append('\n');
                }
            }
        }
        return sb.toString();
    }

    /**
     * Frozen P1 evaluation (docs/performance/methodology.md): for each fixture, NATIVE / fastest of JDK, WOODSTOX,
     * AALTO in the same run; geometric mean over {@link #P1_SET}; ratio interval from the JMH 99.9 % half-widths
     * combined in quadrature (approximation; reported, never used to round a verdict up).
     */
    static String p1(List<Row> rows, String benchmark) {
        return p1(rows, benchmark, true);
    }

    static String p1(List<Row> rows, String benchmark, boolean complete0) {
        Map<String, Map<String, Row>> byFixture = new TreeMap<>();
        for (Row r : rows) {
            if (r.benchmark().equals(benchmark)) {
                byFixture.computeIfAbsent(r.fixture(), k -> new LinkedHashMap<>()).put(r.engine(), r);
            }
        }
        StringBuilder sb = new StringBuilder("## P1 RAW_EVENTS evaluation (" + benchmark + ")\n\n");
        sb.append("| fixture | in P1 set | fastest contender | contender MiB/s | NATIVE MiB/s | ratio | approx. propagated range | < 0.80 |\n")
                .append("|---|---|---|---:|---:|---:|---|---|\n");
        double logSum = 0;
        int n = 0;
        double logLo = 0;
        double logHi = 0;
        boolean complete = complete0;
        Map<String, double[]> boot = new LinkedHashMap<>();
        for (var e : byFixture.entrySet()) {
            Row nat = e.getValue().get("NATIVE");
            Row best = null;
            for (String c : List.of("JDK", "WOODSTOX", "AALTO")) {
                Row r = e.getValue().get(c);
                if (r != null && (best == null || r.mibps() > best.mibps())) {
                    best = r;
                }
            }
            if (nat == null || best == null) {
                if (P1_SET.contains(e.getKey())) {
                    complete = false;
                }
                continue;
            }
            double ratio = nat.mibps() / best.mibps();
            if (P1_SET.contains(e.getKey())) {
                boot.put(e.getKey(), Confirmation.forkRatios(nat, best));
            }
            double rel = Math.sqrt(nat.errorRel() * nat.errorRel() + best.errorRel() * best.errorRel());
            double lo = ratio * (1 - rel);
            double hi = ratio * (1 + rel);
            boolean inSet = P1_SET.contains(e.getKey());
            if (inSet) {
                logSum += Math.log(ratio);
                logLo += Math.log(Math.max(lo, 1e-9));
                logHi += Math.log(hi);
                n++;
            }
            sb.append("| ").append(e.getKey()).append(" | ").append(inSet ? "yes" : "no (reported)").append(" | ").append(best.engine())
                    .append(" | ").append(f(best.mibps(), 1)).append(" | ").append(f(nat.mibps(), 1)).append(" | ").append(f(ratio, 3))
                    .append(" | ").append(f(lo, 3)).append("–").append(f(hi, 3)).append(" | ").append(ratio < 0.8 ? "**REVIEW**" : "")
                    .append(" |\n");
        }
        if (n > 0) {
            double g = Math.exp(logSum / n);
            double gl = Math.exp(logLo / n);
            double gh = Math.exp(logHi / n);
            double[] bi = Confirmation.bootstrapGeomean(boot, 10_000, 20261127L);
            double floor = p1Floor;
            String fl = f(floor, 2);
            // conservative: MEETS only if the point estimate and both lower bounds clear the floor
            String verdict = !benchmark.equals(Completeness.P1_GATE) ? "informational (not a gate)"
                    : !complete || n < P1_SET.size() ? "INCOMPLETE"
                    : g >= floor && gl >= floor && bi != null && bi[0] >= floor ? "MEETS " + fl + " SCREENING FLOOR"
                    : g >= floor ? "NEAR THRESHOLD " + fl + " (REVISE/RERUN)" : "BELOW " + fl + " FLOOR (REVISE)";
            sb.append("\nGeometric mean NATIVE / fastest contender over ").append(n).append('/').append(P1_SET.size())
                    .append(" P1 fixtures: **").append(f(g, 3)).append("**. Screening verdict: ").append(verdict)
                    .append(". Formal qualification requires the dedicated Linux x64 host (NOT_RUN).\n\n")
                    .append("Uncertainty (docs/performance/confirmation.md):\n\n")
                    .append("- approximate propagated range ").append(f(gl, 3)).append("–").append(f(gh, 3))
                    .append(": JMH 99.9 % half-widths combined in quadrature per fixture. This is an *approximation*, ")
                    .append("not a statistically derived confidence interval; it is never used to round a verdict up.\n")
                    .append("- fork-level bootstrap 95 % percentile interval ")
                    .append(bi == null ? "n/a (fewer than 2 forks per engine)" : f(bi[0], 3) + "–" + f(bi[1], 3))
                    .append(": resamples per-fork mean throughput (10,000 resamples, fixed seed). It reflects ")
                    .append("between-fork variance within this run only, not between-run or host drift; confirmation ")
                    .append("of a gate requires rotated repeat runs (`tools/confirm.sh`).\n\n");
        }
        return sb.toString();
    }

    static String json(List<Row> rows) {
        String env = "{\"jdk\": " + MiniJson.quote(System.getProperty("java.vm.vendor") + " " + System.getProperty("java.runtime.version"))
                + ", \"os\": " + MiniJson.quote(System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"))
                + ", \"cpu\": " + MiniJson.quote(cpuModel()) + ", \"qualification\": \"SCREENING (shared developer machine; not formal qualification)\"}";
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            sb.append("  {\"benchmarkId\": ").append(MiniJson.quote(r.benchmark()))
                    .append(", \"fixtureId\": ").append(MiniJson.quote(r.fixture()))
                    .append(", \"fixtureSha256\": ").append(MiniJson.quote(fixtureSha256(r.fixture())))
                    .append(", \"engine\": ").append(MiniJson.quote(r.engine()))
                    .append(", \"semantics\": \"SECURE_XML10/full-parse/semantic-contract-v1\"")
                    .append(", \"environment\": ").append(env)
                    .append(", \"result\": {\"mibPerSecond\": ").append(jnum(r.mibps()))
                    .append(", \"nsPerByte\": ").append(jnum(r.nsPerByte()))
                    .append(", \"allocatedBytesPerInputByte\": ").append(jnum(r.allocPerByte()))
                    .append(", \"processCpuNsPerByte\": ").append(jnum(r.cpuNsPerByte()))
                    .append(", \"gcCount\": ").append(jnum(r.gcCount()))
                    .append(", \"gcTimeMs\": ").append(jnum(r.gcTimeMs()))
                    .append(", \"forkCoV\": ").append(jnum(r.forkCov()))
                    .append(", \"score\": ").append(jnum(r.score()))
                    .append(", \"scoreError\": ").append(jnum(r.scoreError()))
                    .append(", \"scoreUnit\": ").append(MiniJson.quote(r.unit()))
                    .append(", \"peakRssBytes\": null}")
                    .append(", \"status\": \"SCREENING\"}")
                    .append(i + 1 < rows.size() ? ",\n" : "\n");
        }
        return sb.append("]\n").toString();
    }

    private static String jnum(double d) {
        return Double.isNaN(d) || Double.isInfinite(d) ? "null" : String.format(Locale.ROOT, "%.6g", d);
    }

    static String cpuModel() {
        try {
            Process p = new ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string").start();
            String s = new String(p.getInputStream().readAllBytes()).trim();
            return s.isEmpty() ? System.getProperty("os.arch") : s;
        } catch (Exception e) {
            return System.getProperty("os.arch");
        }
    }
}
