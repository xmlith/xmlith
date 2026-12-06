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
import io.github.xmlith.bench.bind.P4Binders;
import io.github.xmlith.testkit.MiniJson;

/**
 * P4-v1 report (docs/performance/methodology.md). Fail-closed: a missing preflight or a missing row/dataset
 * cell makes the run INCOMPLETE. Per valid dataset r_L = NATIVE / fastest JDK row and r_B = BRIDGE / PROVIDER_DIRECT
 * (throughput); lower bounds use the JMH 99.9 % intervals (reference fastest, native slowest). MET iff geomean point
 * estimates and lower bounds reach 1.00 (r_L) and 0.80 (r_B). On a non-qualifying host every verdict is SCREENING.
 *
 * <p>Usage: {@code P4Report <preflight-dir> <summary.md> <run-dir>...}.
 */
public final class P4Report {
    private P4Report() {
    }

    static final double LOCAL = 1.00;
    static final double STRETCH = 1.50;
    static final double BRIDGE = 0.80;

    record Cell(double us, double lo, double hi, double alloc, double cpu) {
    }

    @SuppressWarnings("unchecked")
    static Map<String, Cell> cells(Path jmh) throws Exception {
        Map<String, Cell> m = new LinkedHashMap<>();
        for (Object o : (List<Object>) MiniJson.parse(Files.readString(jmh))) {
            Map<String, Object> r = (Map<String, Object>) o;
            String bench = String.valueOf(r.get("benchmark"));
            bench = bench.substring(bench.lastIndexOf('.', bench.lastIndexOf('.') - 1) + 1);
            Map<String, Object> p = (Map<String, Object>) r.get("params");
            Map<String, Object> pm = (Map<String, Object>) r.get("primaryMetric");
            List<Object> ci = (List<Object>) pm.get("scoreConfidence");
            Map<String, Object> sec = (Map<String, Object>) r.get("secondaryMetrics");
            double alloc = metric(sec, "gc.alloc.rate.norm");
            double cpu = metric(sec, "cpu.process.ns/op");
            String key = bench + "|" + p.get("fixture") + p.getOrDefault("schema", "") + "|" + p.getOrDefault("validator", p.getOrDefault("binder",
                    p.getOrDefault("op", "")));
            m.put(key, new Cell(num(pm.get("score")), num(ci.get(0)), num(ci.get(1)), alloc, cpu));
        }
        return m;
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

    static double mibs(String fixture, double us) {
        return P4Fixtures.load(fixture).length / 1048576.0 / (us / 1e6);
    }

    public static void main(String[] args) throws Exception {
        Path pre = Path.of(args[0]);
        Path summary = Path.of(args[1]);
        if (Files.exists(summary)) {
            System.err.println("refusing to overwrite " + summary + " (historical evidence is immutable)");
            System.exit(2);
        }
        StringBuilder md = new StringBuilder("# P4-v1 report\n\n");
        List<String> problems = new ArrayList<>();
        Path pf = pre.resolve("preflight-p4.json");
        if (!Files.exists(pf) || !Files.readString(pf).contains("\"passed\":true")) {
            problems.add("P4 preflight missing or failed");
        }
        for (int i = 2; i < args.length; i++) {
            Path dir = Path.of(args[i]);
            Path jmh = dir.resolve("jmh.json");
            md.append("## Run `").append(dir.getFileName()).append("`\n\n");
            Path env = dir.resolve("environment.txt");
            if (Files.exists(env)) {
                for (String l : Files.readAllLines(env)) {
                    if (l.startsWith("git_commit") || l.startsWith("screening_suitability") || l.startsWith("host_class") || l.startsWith("java:")) {
                        md.append("- ").append(l).append('\n');
                    }
                }
                md.append('\n');
            }
            if (!Files.exists(jmh)) {
                problems.add(dir + ": no jmh.json");
                continue;
            }
            Map<String, Cell> c = cells(jmh);
            report(c, md, problems, dir.getFileName().toString());
        }
        md.append("## Verdict\n\n");
        if (!problems.isEmpty()) {
            md.append("**INCOMPLETE** (fail-closed):\n");
            problems.forEach(p -> md.append("- ").append(p).append('\n'));
        }
        md.append("\nAll results are SCREENING on the development host; formal P4 qualification: **NOT_RUN** (no dedicated Linux x86-64 host).\n");
        Files.createDirectories(summary.toAbsolutePath().getParent());
        Files.writeString(summary, md.toString());
        System.out.println(md);
        if (!problems.isEmpty()) {
            System.exit(1);
        }
    }

    static void report(Map<String, Cell> c, StringBuilder md, List<String> problems, String run) {
        boolean haveValidate = c.keySet().stream().anyMatch(k -> k.startsWith("B04Validate.validate"));
        if (haveValidate) {
            md.append("### B04Validate (µs/op, MiB/s, allocation B/op, CPU ns/op)\n\n| dataset | row | µs/op ±99.9% | MiB/s | alloc B/op | CPU ns/op |\n|---|---|---:|---:|---:|---:|\n");
            List<String> all = new ArrayList<>(P4Fixtures.VALID);
            all.addAll(P4Fixtures.INVALID);
            double gl = 1;
            double glLo = 1;
            double gb = 1;
            double gbLo = 1;
            int n = 0;
            StringBuilder ratios = new StringBuilder("\n| dataset | r_L = NATIVE / fastest JDK | lower bound | r_B = BRIDGE / PROVIDER_DIRECT | lower bound |\n|---|---:|---:|---:|---:|\n");
            for (String f : all) {
                Map<String, Cell> rows = new LinkedHashMap<>();
                for (String row : P4Rows.ROWS) {
                    Cell x = c.get("B04Validate.validate|" + f + "|" + row);
                    if (x == null) {
                        problems.add(run + ": missing B04Validate " + f + " " + row);
                        continue;
                    }
                    rows.put(row, x);
                    md.append(String.format("| %s | %s | %.1f ± %.1f | %.1f | %.0f | %.0f |%n", f, row, x.us(), (x.hi() - x.lo()) / 2, mibs(f, x.us()),
                            x.alloc(), x.cpu()));
                }
                if (rows.size() < P4Rows.ROWS.size()) {
                    continue;
                }
                Cell nat = rows.get("NATIVE");
                Cell pd = rows.get("PROVIDER_DIRECT");
                Cell js = rows.get("JDK_STREAM");
                Cell ref = pd.us() <= js.us() ? pd : js;
                double rl = ref.us() / nat.us();
                double rlLo = Math.min(pd.lo(), js.lo()) / nat.hi();
                double rb = pd.us() / rows.get("BRIDGE").us();
                double rbLo = pd.lo() / rows.get("BRIDGE").hi();
                ratios.append(String.format("| %s%s | %.3f | %.3f | %.3f | %.3f |%n", f, P4Fixtures.valid(f) ? "" : " (invalid, reported)", rl, rlLo, rb, rbLo));
                if (P4Fixtures.valid(f)) {
                    gl *= rl;
                    glLo *= rlLo;
                    gb *= rb;
                    gbLo *= rbLo;
                    n++;
                }
            }
            md.append(ratios);
            if (n == P4Fixtures.VALID.size()) {
                double L = Math.pow(gl, 1.0 / n);
                double Llo = Math.pow(glLo, 1.0 / n);
                double B = Math.pow(gb, 1.0 / n);
                double Blo = Math.pow(gbLo, 1.0 / n);
                String lv = L >= LOCAL && Llo >= LOCAL ? "MET" : L >= LOCAL ? "NEAR THRESHOLD (REVISE/RERUN)" : "NOT MET";
                String bv = B >= BRIDGE && Blo >= BRIDGE ? "MET" : B >= BRIDGE ? "NEAR THRESHOLD (REVISE/RERUN)" : "NOT MET";
                md.append(String.format("%n**Geomean r_L = %.3f** (lower bound %.3f; threshold ≥ %.2f, stretch ≥ %.2f) → %s (stretch %s)  %n", L, Llo, LOCAL,
                        STRETCH, lv, L >= STRETCH ? "met" : "not met"));
                md.append(String.format("**Geomean r_B = %.3f** (lower bound %.3f; threshold ≥ %.2f) → %s  %n", B, Blo, BRIDGE, bv));
                md.append("P4 (validation part) ").append(lv.equals("MET") && bv.equals("MET") ? "MET" : "NOT MET").append(" — SCREENING\n\n");
            }
        }
        boolean haveBind = c.keySet().stream().anyMatch(k -> k.startsWith("B04ValidateBind.read"));
        if (haveBind) {
            md.append("### B04ValidateBind (reported, not gated)\n\n| dataset | row | µs/op | MiB/s | alloc B/op | FUSED speedup vs row |\n|---|---|---:|---:|---:|---:|\n");
            for (String f : P4Fixtures.BIND) {
                Cell fused = c.get("B04ValidateBind.read|" + f + "|FUSED");
                for (String row : P4Binders.ROWS) {
                    Cell x = c.get("B04ValidateBind.read|" + f + "|" + row);
                    if (x == null) {
                        problems.add(run + ": missing B04ValidateBind " + f + " " + row);
                        continue;
                    }
                    md.append(String.format("| %s | %s | %.1f | %.1f | %.0f | %s |%n", f, row, x.us(), mibs(f, x.us()), x.alloc(),
                            fused == null ? "-" : String.format("%.3f", x.us() / fused.us())));
                }
            }
            md.append('\n');
        }
        boolean haveCompile = c.keySet().stream().anyMatch(k -> k.startsWith("B04SchemaCompile.run"));
        if (haveCompile) {
            md.append("### B04SchemaCompile (ms, single shot, cold JVM; reported)\n\n| schema | op | ms ±99.9% |\n|---|---|---:|\n");
            c.forEach((k, v) -> {
                if (k.startsWith("B04SchemaCompile.run")) {
                    String[] p = k.split("\\|");
                    md.append(String.format("| %s | %s | %.2f ± %.2f |%n", p[1].replace("null", ""), p[2], v.us(), (v.hi() - v.lo()) / 2));
                }
            });
            md.append('\n');
        }
    }
}
