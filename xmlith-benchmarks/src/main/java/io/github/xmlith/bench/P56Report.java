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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import io.github.xmlith.bench.bind.P5Pipelines;
import io.github.xmlith.testkit.MiniJson;

/**
 * Fail-closed P5-v1 / P6-v1 report (docs/performance/methodology.md, p6-protocol.md). Usage:
 * {@code P56Report p5|p6 <summary.md> <result-dir>...}. Ratios are throughput ratios (reference time / native time);
 * lower bounds use the JMH 99.9 % intervals (reference fastest bound, native slowest bound), as P4.
 * A missing gated cell makes the verdict INCOMPLETE. On a non-qualifying host every verdict is SCREENING.
 */
public final class P56Report {
    private P56Report() {
    }

    record Cell(double us, double lo, double hi, double alloc, double cpu, String mode) {
    }

    @SuppressWarnings("unchecked")
    static void load(Path dir, Map<String, Cell> m) throws Exception {
        Path j = dir.resolve("jmh.json");
        if (!Files.exists(j)) {
            return;
        }
        String mode = Files.readString(dir.resolve("environment.txt")).contains("mode: quick") ? "quick" : "frozen";
        for (Object o : (List<Object>) MiniJson.parse(Files.readString(j))) {
            Map<String, Object> r = (Map<String, Object>) o;
            String bench = String.valueOf(r.get("benchmark"));
            bench = bench.substring(bench.lastIndexOf('.', bench.lastIndexOf('.') - 1) + 1);
            Map<String, Object> p = new TreeMap<>((Map<String, Object>) r.get("params"));
            Map<String, Object> pm = (Map<String, Object>) r.get("primaryMetric");
            List<Object> ci = (List<Object>) pm.get("scoreConfidence");
            Map<String, Object> sec = (Map<String, Object>) r.get("secondaryMetrics");
            StringBuilder key = new StringBuilder(bench);
            for (Map.Entry<String, Object> e : p.entrySet()) {
                key.append('|').append(e.getKey()).append('=').append(e.getValue());
            }
            m.put(key.toString(), new Cell(num(pm.get("score")), num(ci.get(0)), num(ci.get(1)), metric(sec, "gc.alloc.rate.norm"),
                    metric(sec, "cpu.process.ns/op"), mode));
        }
    }

    @SuppressWarnings("unchecked")
    private static double metric(Map<String, Object> sec, String name) {
        if (sec == null || !sec.containsKey(name)) {
            return Double.NaN;
        }
        return num(((Map<String, Object>) sec.get(name)).get("score"));
    }

    private static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(o));
    }

    static String verdict(double g, double lo, double threshold) {
        return g >= threshold && lo >= threshold ? "MET" : g >= threshold ? "NEAR THRESHOLD (REVISE/RERUN)" : "NOT MET";
    }

    public static void main(String[] args) throws Exception {
        String kind = args[0];
        Path out = Path.of(args[1]);
        Map<String, Cell> c = new LinkedHashMap<>();
        StringBuilder prov = new StringBuilder();
        for (int i = 2; i < args.length; i++) {
            Path d = Path.of(args[i]);
            load(d, c);
            Path env = d.resolve("environment.txt");
            if (Files.exists(env)) {
                for (String l : Files.readAllLines(env)) {
                    if (l.startsWith("git_commit") || l.startsWith("jar_sha256") || l.startsWith("screening_suitability") || l.startsWith("mode:")) {
                        prov.append("- `").append(d.getFileName()).append("` ").append(l).append('\n');
                    }
                }
            }
        }
        StringBuilder md = new StringBuilder();
        List<String> problems = new ArrayList<>();
        if (kind.equals("p5")) {
            p5(c, md, problems);
        } else {
            p6(c, md, problems);
        }
        md.append("\n## Provenance\n").append(prov);
        md.append("\nAll results are SCREENING on the development host; formal qualification: **NOT_RUN** (no dedicated "
                + "Linux x86-64 host).\n");
        if (!problems.isEmpty()) {
            md.append("\n## Problems (fail-closed)\n");
            for (String p : problems) {
                md.append("- ").append(p).append('\n');
            }
        }
        Files.writeString(out, md.toString());
        System.out.print(md);
    }


    static void p5(Map<String, Cell> c, StringBuilder md, List<String> problems) {
        md.append("# P5-v1 transformation report (SCREENING)\n\n| cell | row | µs/op | ± | MiB/s | B/op | CPU ns/op |\n|---|---|---:|---:|---:|---:|---:|\n");
        StringBuilder ratios = new StringBuilder("\n| cell | gating reference | r_T = reference / NATIVE_FUSED | lower bound | "
                + "NATIVE_UNFUSED / NATIVE_FUSED | MANUAL_STAX / NATIVE_FUSED |\n|---|---|---:|---:|---:|---:|\n");
        double g = 1;
        double gLo = 1;
        int n = 0;
        for (String cell : P5Pipelines.CELLS) {
            String w = cell.substring(0, 2);
            String f = cell.substring(3);
            double mb = P2Fixtures.load(f).length / 1048576.0;
            Map<String, Cell> rows = new LinkedHashMap<>();
            for (String row : P5Pipelines.rows(w)) {
                Cell x = c.get("B05Transform.run|cell=" + cell + "|row=" + row);
                if (x == null) {
                    problems.add("missing B05Transform " + cell + " " + row);
                    continue;
                }
                rows.put(row, x);
                md.append(String.format("| %s | %s | %.1f | %.1f | %.1f | %.0f | %.0f |%n", cell, row, x.us(), (x.hi() - x.lo()) / 2,
                        mb / (x.us() / 1e6), x.alloc(), x.cpu()));
            }
            List<String> gating = w.equals("T3") ? P5Pipelines.GATING_REWRITE : P5Pipelines.GATING_BIND;
            Cell nat = rows.get("NATIVE_FUSED");
            String best = null;
            double minLo = Double.MAX_VALUE;
            for (String gr : gating) {
                Cell x = rows.get(gr);
                if (x == null) {
                    best = null;
                    break;
                }
                if (best == null || x.us() < rows.get(best).us()) {
                    best = gr;
                }
                minLo = Math.min(minLo, x.lo());
            }
            if (nat == null || best == null) {
                ratios.append("| ").append(cell).append(" | INCOMPLETE | | | | |\n");
                continue;
            }
            double r = rows.get(best).us() / nat.us();
            double rLo = Math.max(0, minLo) / nat.hi(); // a negative interval bound (few samples) bounds nothing: 0
            Cell un = rows.get("NATIVE_UNFUSED");
            Cell man = rows.get("MANUAL_STAX_SINGLE_PASS");
            ratios.append(String.format("| %s | %s | %.3f | %.3f | %s | %s |%n", cell, best, r, rLo, un == null ? "N/A" : String.format("%.3f",
                    un.us() / nat.us()), man == null ? "N/A" : String.format("%.3f", man.us() / nat.us())));
            g *= r;
            gLo *= rLo;
            n++;
        }
        md.append(ratios);
        if (n == P5Pipelines.CELLS.size() && problems.isEmpty()) {
            double G = Math.pow(g, 1.0 / n);
            double GLo = Math.pow(gLo, 1.0 / n);
            md.append(String.format("%n**Geomean r_T = %.3f** (lower bound %.3f; threshold ≥ 1.50, stretch ≥ 2.00) → **P5 %s** (stretch %s) — "
                    + "SCREENING%n", G, GLo, verdict(G, GLo, 1.50), G >= 2.0 ? "MET" : "NOT MET"));
        } else {
            md.append("\n**P5 INCOMPLETE** (fail-closed: missing cells)\n");
        }
    }


    static void p6(Map<String, Cell> c, StringBuilder md, List<String> problems) {
        md.append("# P6-v1 indexed-query report (SCREENING)\n\n## B06QueryRepeat (gated)\n\n| dataset | n | row | µs/op | ± | B/op | CPU ns/op |\n"
                + "|---|---:|---|---:|---:|---:|---:|\n");
        StringBuilder ratios = new StringBuilder("\n| dataset | n | fastest competitor | r_Q = competitor / NATIVE_INDEXED | lower bound |\n"
                + "|---|---:|---|---:|---:|\n");
        double g = 1;
        double gLo = 1;
        int cells = 0;
        double g1 = 1;
        int c1 = 0;
        for (String d : P6Rows.DATASETS) {
            for (String nn : new String[] {"1", "10", "100"}) {
                Map<String, Cell> rows = new LinkedHashMap<>();
                for (String row : P6Rows.GATED) {
                    Cell x = c.get("B06QueryRepeat.run|dataset=" + d + "|n=" + nn + "|row=" + row);
                    if (x == null) {
                        problems.add("missing B06QueryRepeat " + d + " n=" + nn + " " + row);
                        continue;
                    }
                    rows.put(row, x);
                    md.append(String.format("| %s | %s | %s | %.1f | %.1f | %.0f | %.0f |%n", d, nn, row, x.us(), (x.hi() - x.lo()) / 2, x.alloc(),
                            x.cpu()));
                }
                Cell nat = rows.get("NATIVE_INDEXED");
                String best = null;
                double minLo = Double.MAX_VALUE;
                boolean complete = nat != null;
                for (String k : P6Rows.COMPETITORS) {
                    Cell x = rows.get(k);
                    if (x == null) {
                        complete = false;
                        continue;
                    }
                    if (best == null || x.us() < rows.get(best).us()) {
                        best = k;
                    }
                    minLo = Math.min(minLo, x.lo());
                }
                if (!complete) {
                    ratios.append("| ").append(d).append(" | ").append(nn).append(" | INCOMPLETE | | |\n");
                    continue;
                }
                double r = rows.get(best).us() / nat.us();
                double rLo = Math.max(0, minLo) / nat.hi(); // a negative interval bound (few samples) bounds nothing: 0
                ratios.append(String.format("| %s | %s | %s | %.3f | %.3f |%n", d, nn, best, r, rLo));
                if (nn.equals("1")) {
                    g1 *= r;
                    c1++;
                } else {
                    g *= r;
                    gLo *= rLo;
                    cells++;
                }
            }
        }
        md.append(ratios);
        if (cells == 8 && problems.isEmpty()) {
            double G = Math.pow(g, 1.0 / cells);
            double GLo = Math.pow(gLo, 1.0 / cells);
            md.append(String.format("%n**Geomean r_Q (n ∈ {10, 100}, 8 cells) = %.3f** (lower bound %.3f; threshold ≥ 1.00, stretch ≥ 1.50) → "
                    + "**P6 %s** (stretch %s) — SCREENING  %n", G, GLo, verdict(G, GLo, 1.00), G >= 1.5 ? "MET" : "NOT MET"));
            md.append(String.format("Reported: n = 1 geomean (build + first queries) = %.3f over %d cells%n", Math.pow(g1, 1.0 / Math.max(1, c1)), c1));
        } else {
            md.append("\n**P6 INCOMPLETE** (fail-closed: missing cells or competitor rows)\n");
        }
        md.append("\n## Reported workloads (not gated)\n\n| benchmark | params | µs/op | ± | B/op | mode |\n|---|---|---:|---:|---:|---|\n");
        for (Map.Entry<String, Cell> e : c.entrySet()) {
            if (e.getKey().startsWith("B06QueryRepeat")) {
                continue;
            }
            Cell x = e.getValue();
            int k = e.getKey().indexOf('|');
            md.append(String.format("| %s | %s | %.1f | %.1f | %.0f | %s |%n", e.getKey().substring(0, k), e.getKey().substring(k + 1).replace("|", ", "), x.us(),
                    (x.hi() - x.lo()) / 2, x.alloc(), x.mode()));
        }
    }
}
