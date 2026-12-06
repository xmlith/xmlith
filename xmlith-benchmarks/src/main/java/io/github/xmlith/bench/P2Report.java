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
import io.github.xmlith.bench.bind.P2Binders;
import io.github.xmlith.testkit.MiniJson;

/**
 * P2-v1 report and verdict (docs/performance/methodology.md), fail-closed like {@link P3Report}.
 *
 * <p>Per run and workload (B05BindRead.read / B05BindWrite.write × C03-1M, C03-10M, ORD-1M, ORD-10M): r_RI = NATIVE /
 * faster JAXB row, r_F = NATIVE / fastest contender, a = NATIVE / lower-allocating JAXB row. A run MEETS P2 iff
 * geomean r_RI >= 1.50 and geomean r_F >= 1.00 (point estimate, propagated lower bound and fork-bootstrap lower bound)
 * and a <= 0.70 on every workload. Label verdicts as {@link ConfirmTool} (screening confirmation vs qualification).
 *
 * <p>Usage: {@code P2Report <preflight-dir> <summary.md> <run-dir>...}; exit 1 if INCOMPLETE.
 */
public final class P2Report {
    private P2Report() {
    }

    static final List<String> BENCHES = List.of("B05BindRead.read", "B05BindWrite.write");
    static final double RI = 1.50;
    static final double FASTEST = 1.00;
    static final double ALLOC = 0.70;

    record RunResult(String name, boolean complete, boolean met, double geoRi, double[] riInterval, double geoF, double[] fInterval,
                     boolean allocOk, List<String> order, String md, List<String> problems) {
    }

    record Label(String verdict, boolean complete, boolean confirmed, boolean qualified, List<String> problems, List<String> blockers,
                 String md) {
    }

    public static void main(String[] args) throws Exception {
        Path pre = Path.of(args[0]);
        Path summary = Path.of(args[1]);
        List<Path> dirs = new ArrayList<>();
        for (int i = 2; i < args.length; i++) {
            dirs.add(Path.of(args[i]));
        }
        if (Files.exists(summary)) {
            System.err.println("refusing to overwrite " + summary + " (historical evidence is immutable)");
            System.exit(2);
        }
        Label l = evaluate(pre, dirs, Path.of("xmlith-benchmarks/target/benchmarks.jar"));
        Qualification.writeOnce(summary, l.md());
        System.out.println(l.md());
        if (!l.complete()) {
            System.exit(1);
        }
    }

    @SuppressWarnings("unchecked")
    static boolean preflight(Path dir, List<String> problems) throws Exception {
        Path f = dir.resolve("preflight-p2.json");
        if (!Files.exists(f)) {
            problems.add("missing P2 preflight (preflight-p2.json)");
            return false;
        }
        Map<String, Object> pf = (Map<String, Object>) MiniJson.parse(Files.readString(f));
        if (!Boolean.TRUE.equals(pf.get("passed"))) {
            problems.add("P2 preflight did not pass");
            return false;
        }
        int n = ((List<Object>) pf.get("checks")).size();
        if (n != P2Fixtures.ALL.size() * P2Binders.ROWS.size() * 2) {
            problems.add("P2 preflight is incomplete (" + n + " checks)");
            return false;
        }
        return true;
    }

    static Label evaluate(Path pre, List<Path> dirs, Path jar) throws Exception {
        List<String> problems = new ArrayList<>();
        preflight(pre, problems);
        Qualification.distinctRuns(dirs, problems);
        List<RunResult> runs = new ArrayList<>();
        List<Map<String, String>> envs = new ArrayList<>();
        List<String> blockers = new ArrayList<>();
        java.util.Set<String> jvms = new java.util.LinkedHashSet<>();
        List<Path> starts = new ArrayList<>();
        List<Path> durings = new ArrayList<>();
        List<Path> ends = new ArrayList<>();
        for (Path d : dirs) {
            if (!Files.isDirectory(d)) {
                continue;
            }
            List<String> rp = new ArrayList<>();
            Map<String, String> env = Completeness.environment(d, rp);
            Completeness.provenance(env, jar, rp);
            envs.add(env);
            jvms.addAll(Qualification.settings(d.resolve("jmh.json"), blockers));
            starts.add(d.resolve("host-start.txt"));
            durings.add(d.resolve("host-during.txt"));
            ends.add(d.resolve("host-end.txt"));
            runs.add(run(d, rp));
        }
        boolean complete = problems.isEmpty() && !runs.isEmpty() && runs.stream().allMatch(RunResult::complete);
        boolean allMet = complete && runs.stream().allMatch(RunResult::met);
        Qualification.rotated(runs.stream().map(RunResult::order).toList(), blockers);
        Qualification.provenance(envs, blockers);
        Qualification.sameJvm(jvms, blockers);
        Qualification.HostResult host = Qualification.host(starts, durings, ends);
        blockers.addAll(host.campaign());
        if (complete) {
            List<String> names = runs.stream().map(RunResult::name).toList();
            String c1 = Qualification.contradiction(names, runs.stream().map(RunResult::riInterval).toList());
            String c2 = Qualification.contradiction(names, runs.stream().map(RunResult::fInterval).toList());
            if (c1 != null) {
                blockers.add("P2 vs JAXB RI uncertainty: " + c1);
            }
            if (c2 != null) {
                blockers.add("P2 vs fastest contender uncertainty: " + c2);
            }
        }
        List<String> all = new ArrayList<>(blockers);
        all.addAll(host.dedicated());
        boolean confirmed = allMet && blockers.isEmpty();
        boolean qualified = confirmed && all.isEmpty();
        String verdict = !complete ? "INCOMPLETE (fails closed)"
                : qualified ? "P2 PASS (qualified: " + runs.size() + " rotated runs on a dedicated host)"
                : confirmed ? "P2 MET — CONFIRMED ON SCREENING HOST (" + runs.size() + " rotated runs) — not a qualification"
                : allMet ? "P2 MET IN " + runs.size() + " RUN(S) — NOT CONFIRMED (" + blockers.size() + " campaign blocker(s))"
                : "P2 NOT MET";
        StringBuilder md = new StringBuilder("# P2 full-binding report (protocol P2-v1)\n\nVerdict: **").append(verdict).append("**\n\n");
        if (!problems.isEmpty()) {
            md.append("Problems:\n\n");
            problems.forEach(p -> md.append("- ").append(p).append('\n'));
            md.append('\n');
        }
        md.append("## Summary\n\n| run | binder order | geomean vs JAXB RI (gate ≥ 1.50) | bootstrap 95 % | geomean vs fastest (gate ≥ 1.00) | bootstrap 95 % | alloc ≤ 0.70 | run |\n")
                .append("|---|---|---:|---|---:|---|---|---|\n");
        for (RunResult r : runs) {
            md.append("| ").append(r.name()).append(" | ").append(r.order()).append(" | ").append(ReportTool.f(r.geoRi(), 3)).append(" | ")
                    .append(iv(r.riInterval())).append(" | ").append(ReportTool.f(r.geoF(), 3)).append(" | ").append(iv(r.fInterval())).append(" | ")
                    .append(r.allocOk() ? "yes" : "NO").append(" | ").append(r.complete() ? r.met() ? "MET" : "NOT MET" : "INCOMPLETE").append(" |\n");
        }
        md.append("\n## Formal qualification\n\n");
        if (all.isEmpty()) {
            md.append("No blockers.\n\n");
        } else {
            all.forEach(p -> md.append("- ").append(p).append('\n'));
            md.append('\n');
        }
        for (RunResult r : runs) {
            md.append(r.md());
        }
        return new Label(verdict, complete, confirmed, qualified, problems, all, md.toString());
    }

    static String iv(double[] i) {
        return i == null ? "n/a" : ReportTool.f(i[0], 3) + "–" + ReportTool.f(i[1], 3);
    }

    static RunResult run(Path dir, List<String> problems) throws Exception {
        List<ReportTool.Row> rows = Files.exists(dir.resolve("jmh.json")) ? ReportTool.parse(dir.resolve("jmh.json")) : List.of();
        Completeness.rows(rows, problems);
        Qualification.duplicateRows(rows, dir.getFileName().toString(), problems);
        List<String> order = executedOrder(dir, problems);
        Map<String, ReportTool.Row> idx = new LinkedHashMap<>();
        for (ReportTool.Row r : rows) {
            idx.put(r.benchmark() + "|" + r.fixture() + "|" + r.engine(), r);
        }
        for (String b : BENCHES) {
            for (String fx : P2Fixtures.ALL) {
                for (String e : P2Binders.ROWS) {
                    if (!idx.containsKey(b + "|" + fx + "|" + e)) {
                        problems.add("missing row " + b + " " + fx + " " + e);
                    }
                }
            }
        }
        StringBuilder md = new StringBuilder("## Run `" + dir.getFileName() + "`\n\n");
        if (!problems.isEmpty()) {
            md.append("Problems (run INCOMPLETE):\n\n");
            problems.forEach(p -> md.append("- ").append(p).append('\n'));
            return new RunResult(dir.getFileName().toString(), false, false, Double.NaN, null, Double.NaN, null, false, order, md.append('\n').toString(),
                    problems);
        }
        md.append("| workload | fixture | NATIVE MiB/s | JAXB RI ref | NATIVE / RI | fastest contender | NATIVE / fastest | NATIVE alloc MB/op | RI alloc ref MB/op | alloc ratio |\n")
                .append("|---|---|---:|---|---:|---|---:|---:|---:|---:|\n");
        double lRi = 0;
        double lRiLo = 0;
        double lF = 0;
        double lFLo = 0;
        Map<String, double[]> bootRi = new LinkedHashMap<>();
        Map<String, double[]> bootF = new LinkedHashMap<>();
        boolean allocOk = true;
        int n = 0;
        for (String b : BENCHES) {
            for (String fx : P2Fixtures.ALL) {
                ReportTool.Row nat = idx.get(b + "|" + fx + "|NATIVE");
                ReportTool.Row ri = best(idx, b, fx, P2Binders.JAXB_ROWS);
                ReportTool.Row fast = best(idx, b, fx, P2Binders.CONTENDERS);
                ReportTool.Row riAlloc = null;
                for (String j : P2Binders.JAXB_ROWS) {
                    ReportTool.Row r = idx.get(b + "|" + fx + "|" + j);
                    if (riAlloc == null || r.allocPerOp() < riAlloc.allocPerOp()) {
                        riAlloc = r;
                    }
                }
                double rr = nat.mibps() / ri.mibps();
                double rf = nat.mibps() / fast.mibps();
                double er = Math.hypot(nat.errorRel(), ri.errorRel());
                double ef = Math.hypot(nat.errorRel(), fast.errorRel());
                double a = nat.allocPerOp() / riAlloc.allocPerOp();
                allocOk &= a <= ALLOC;
                lRi += Math.log(rr);
                lRiLo += Math.log(Math.max(rr * (1 - er), 1e-9));
                lF += Math.log(rf);
                lFLo += Math.log(Math.max(rf * (1 - ef), 1e-9));
                bootRi.put(b + fx, Confirmation.forkRatios(nat, ri));
                bootF.put(b + fx, Confirmation.forkRatios(nat, fast));
                n++;
                md.append("| ").append(b.startsWith("B05BindRead") ? "read" : "write").append(" | ").append(fx).append(" | ")
                        .append(ReportTool.f(nat.mibps(), 1)).append(" | ").append(ri.engine()).append(" ").append(ReportTool.f(ri.mibps(), 1))
                        .append(" | **").append(ReportTool.f(rr, 3)).append("** | ").append(fast.engine()).append(" ").append(ReportTool.f(fast.mibps(), 1))
                        .append(" | **").append(ReportTool.f(rf, 3)).append("** | ").append(ReportTool.f(nat.allocPerOp() / 1e6, 2)).append(" | ")
                        .append(ReportTool.f(riAlloc.allocPerOp() / 1e6, 2)).append(" | ").append(ReportTool.f(a, 3)).append(" |\n");
            }
        }
        double gRi = Math.exp(lRi / n);
        double gRiLo = Math.exp(lRiLo / n);
        double gF = Math.exp(lF / n);
        double gFLo = Math.exp(lFLo / n);
        double[] bRi = Confirmation.bootstrapGeomean(bootRi, 10_000, 20261128L);
        double[] bF = Confirmation.bootstrapGeomean(bootF, 10_000, 20261128L);
        boolean riMet = gRi >= RI && gRiLo >= RI && bRi != null && bRi[0] >= RI;
        boolean fMet = gF >= FASTEST && gFLo >= FASTEST && bF != null && bF[0] >= FASTEST;
        boolean met = riMet && fMet && allocOk;
        md.append("\nGeomean NATIVE / JAXB RI: **").append(ReportTool.f(gRi, 3)).append("** (propagated lower ").append(ReportTool.f(gRiLo, 3))
                .append(", bootstrap ").append(iv(bRi)).append(") → ").append(riMet ? "MET" : gRi >= RI ? "NEAR THRESHOLD" : "NOT MET")
                .append(".  \nGeomean NATIVE / fastest contender: **").append(ReportTool.f(gF, 3)).append("** (propagated lower ")
                .append(ReportTool.f(gFLo, 3)).append(", bootstrap ").append(iv(bF)).append(") → ")
                .append(fMet ? "MET" : gF >= FASTEST ? "NEAR THRESHOLD" : "NOT MET").append(".  \nAllocation ≤ 0.70 × JAXB RI on every workload: **")
                .append(allocOk ? "MET" : "NOT MET").append("**. Run: **").append(met ? "MET" : "NOT MET").append("**.\n\n");
        return new RunResult(dir.getFileName().toString(), true, met, gRi, bRi, gF, bF, allocOk, order, md.toString(), problems);
    }

    static ReportTool.Row best(Map<String, ReportTool.Row> idx, String b, String fx, List<String> engines) {
        ReportTool.Row best = null;
        for (String e : engines) {
            ReportTool.Row r = idx.get(b + "|" + fx + "|" + e);
            if (r != null && (best == null || r.mibps() > best.mibps())) {
                best = r;
            }
        }
        return best;
    }

    /** Executed binder order (first appearance in jmh.log) must equal the requested -p binder= rotation. */
    static List<String> executedOrder(Path dir, List<String> problems) throws Exception {
        List<String> executed = new ArrayList<>();
        Path log = dir.resolve("jmh.log");
        if (!Files.exists(log)) {
            problems.add("missing jmh.log");
            return executed;
        }
        for (String l : Files.readAllLines(log)) {
            if (l.startsWith("# Parameters: (binder = ")) {
                String e = l.substring(24, l.indexOf(',', 24) < 0 ? l.indexOf(')', 24) : l.indexOf(',', 24)).trim();
                if (!executed.contains(e)) {
                    executed.add(e);
                }
            }
        }
        List<String> requested = new ArrayList<>();
        Path env = dir.resolve("environment.txt");
        for (String l : Files.exists(env) ? Files.readAllLines(env) : List.<String>of()) {
            int i = l.indexOf("-p binder=");
            if (l.startsWith("command: ") && i >= 0) {
                String v = l.substring(i + 10);
                v = v.contains(" ") ? v.substring(0, v.indexOf(' ')) : v;
                requested.addAll(List.of(v.split(",")));
            }
        }
        if (requested.isEmpty()) {
            problems.add("requested binder order not recorded (no -p binder= in the command)");
        } else if (!requested.equals(executed)) {
            problems.add("executed binder order " + executed + " differs from requested " + requested);
        }
        return executed;
    }
}
