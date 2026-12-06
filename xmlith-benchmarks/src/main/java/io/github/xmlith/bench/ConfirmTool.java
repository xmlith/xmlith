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
import java.util.Map;
import java.util.List;

/**
 * Cross-run confirmation: reads K run directories produced by {@code tools/confirm.sh}
 * (rotated engine order), recomputes each run's P1 gate geomean from raw JMH data after the fail-closed checks.
 * A run meets the floor only if its point estimate, its propagated (99.9 %) lower bound and its fork-bootstrap 95 %
 * lower bound all clear it. The label is
 * <ul>
 * <li>INCOMPLETE when any run lacks rows, metrics, provenance or preflight, a run is duplicated, or a row repeats;</li>
 * <li>CONFIRMED (screening) when every run meets the floor and the {@link Qualification} campaign checks hold (>= 3
 *     distinct rotated runs, frozen JMH settings, identical provenance, one JVM, interference-free host snapshots
 *     at start, during and end, mutually consistent run intervals);</li>
 * <li>P1 PASS (qualified) only if, in addition, the host passes the dedicated Linux x86-64 checks and the floor is
 *     the frozen P1 threshold {@link #P1_THRESHOLD} (Any other floor, e.g. the historical default 0.80, is never a P1 qualification)
 * .</li>
 * </ul>
 *
 * <p>Usage: {@code ConfirmTool <floor> <summary.md> <run-dir>...}; exit 1 unless CONFIRMED or PASS.
 */
public final class ConfirmTool {
    /** Frozen P1 gate threshold (docs/performance/methodology.md "P1 gate (frozen)"); the only floor that can qualify. */
    static final double P1_THRESHOLD = 1.05;

    private ConfirmTool() {
    }

    record Result(String verdict, boolean complete, boolean confirmed, boolean qualified, List<String> problems,
                  List<String> blockers, String md) {
    }

    public static void main(String[] args) throws Exception {
        double floor = Double.parseDouble(args[0]);
        Path summary = Path.of(args[1]);
        List<Path> dirs = new ArrayList<>();
        for (int i = 2; i < args.length; i++) {
            dirs.add(Path.of(args[i]));
        }
        if (Files.exists(summary)) {
            System.err.println("refusing to overwrite " + summary + " (historical evidence is immutable)");
            System.exit(2);
        }
        Result r = evaluate(floor, dirs, Path.of("xmlith-benchmarks/target/benchmarks.jar"));
        Qualification.writeOnce(summary, r.md());
        System.out.println(r.md());
        if (!r.confirmed()) {
            System.exit(1);
        }
    }

    static Result evaluate(double floor, List<Path> dirs, Path jar) throws Exception {
        List<String> problems = new ArrayList<>();
        Qualification.distinctRuns(dirs, problems);
        List<String> lines = new ArrayList<>();
        List<Double> g = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<double[]> intervals = new ArrayList<>();
        List<List<String>> orders = new ArrayList<>();
        List<Map<String, String>> envs = new ArrayList<>();
        List<String> blockers = new ArrayList<>();
        java.util.Set<String> jvms = new java.util.LinkedHashSet<>();
        List<Path> starts = new ArrayList<>();
        List<Path> durings = new ArrayList<>();
        List<Path> ends = new ArrayList<>();
        boolean allComplete = true;
        boolean allMet = true;
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) {
                allComplete = false;
                continue;
            }
            List<String> rp = new ArrayList<>();
            List<ReportTool.Row> rows = Files.exists(dir.resolve("jmh.json")) ? ReportTool.parse(dir.resolve("jmh.json")) : List.of();
            Map<String, String> env = Completeness.environment(dir, rp);
            Completeness.provenance(env, jar, rp);
            Completeness.preflight(dir, rp);
            Completeness.rows(rows, rp);
            Completeness.p1Fixtures(rows, Completeness.P1_GATE, rp);
            Qualification.duplicateRows(rows, dir.getFileName().toString(), rp);
            List<String> executed = new ArrayList<>();
            String order = executedOrder(dir, rp, executed);
            double[] iv = interval(rows);
            double geo = geomean(rows);
            boolean met = rp.isEmpty() && geo >= floor && iv[0] >= floor && iv[2] >= floor;
            allComplete &= rp.isEmpty();
            allMet &= met;
            g.add(geo);
            names.add(dir.getFileName().toString());
            intervals.add(Double.isNaN(iv[2]) ? null : new double[] {iv[2], iv[3]});
            orders.add(executed);
            envs.add(env);
            jvms.addAll(Qualification.settings(dir.resolve("jmh.json"), blockers));
            starts.add(dir.resolve("host-start.txt"));
            durings.add(dir.resolve("host-during.txt"));
            ends.add(dir.resolve("host-end.txt"));
            lines.add("| " + dir.getFileName() + " | " + order + " | " + ReportTool.f(geo, 3) + " | " + ReportTool.f(iv[0], 3) + "–"
                    + ReportTool.f(iv[1], 3) + " | " + ReportTool.f(iv[2], 3) + "–" + ReportTool.f(iv[3], 3) + " | "
                    + (!rp.isEmpty() ? "INCOMPLETE: " + rp : met ? "MEETS FLOOR" : geo >= floor ? "NEAR THRESHOLD (REVISE/RERUN)" : "BELOW FLOOR")
                    + " |");
        }
        boolean complete = allComplete && problems.isEmpty() && !g.isEmpty();
        Qualification.rotated(orders, blockers);
        Qualification.provenance(envs, blockers);
        Qualification.sameJvm(jvms, blockers);
        Qualification.HostResult host = Qualification.host(starts, durings, ends);
        blockers.addAll(host.campaign());
        if (complete) {
            String c = Qualification.contradiction(names, intervals);
            if (c != null) {
                blockers.add("P1 uncertainty: " + c);
            }
        }
        List<String> all = new ArrayList<>(blockers);
        all.addAll(host.dedicated());
        boolean frozenFloor = Math.abs(floor - P1_THRESHOLD) < 1e-9;
        if (!frozenFloor) {
            all.add("floor " + ReportTool.f(floor, 2) + " is not the frozen P1 threshold " + ReportTool.f(P1_THRESHOLD, 2)
                    + ": never a P1 qualification");
        }
        boolean confirmed = complete && allMet && blockers.isEmpty();
        boolean qualified = confirmed && all.isEmpty();
        double[] s = g.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        double median = s.length == 0 ? Double.NaN : s.length % 2 == 1 ? s[s.length / 2] : (s[s.length / 2 - 1] + s[s.length / 2]) / 2;
        String verdict = !complete ? "INCOMPLETE (fails closed)"
                : qualified ? "P1 PASS (qualified: " + s.length + " rotated runs on a dedicated host)"
                : confirmed && !frozenFloor && host.dedicated().isEmpty()
                        ? "CONFIRMED at floor " + ReportTool.f(floor, 2) + " (not the frozen P1 threshold "
                                + ReportTool.f(P1_THRESHOLD, 2) + " — not a qualification)"
                : confirmed ? "CONFIRMED (screening host — not a qualification)"
                : allMet ? "NOT CONFIRMED (every run meets the floor, but " + blockers.size() + " campaign blocker(s))"
                : "NOT CONFIRMED";
        StringBuilder sb = new StringBuilder("# P1 confirmation summary\n\n| run | executed engine order (verified = requested) | P1 geomean NATIVE / fastest contender | propagated 99.9 % | fork bootstrap 95 % | status |\n|---|---|---:|---|---|---|\n");
        lines.forEach(l -> sb.append(l).append('\n'));
        if (!problems.isEmpty()) {
            sb.append("\nProblems:\n\n");
            problems.forEach(p -> sb.append("- ").append(p).append('\n'));
        }
        sb.append("\nRuns: ").append(s.length).append("; median ").append(ReportTool.f(median, 3)).append(", min ")
                .append(ReportTool.f(s.length == 0 ? Double.NaN : s[0], 3)).append(", max ")
                .append(ReportTool.f(s.length == 0 ? Double.NaN : s[s.length - 1], 3)).append(". Floor ")
                .append(ReportTool.f(floor, 2)).append(": **").append(verdict)
                .append("** — requires ≥3 complete distinct rotated runs, each with point estimate and both lower bounds ≥ floor.\n");
        sb.append("\n## Formal qualification\n\n");
        if (all.isEmpty()) {
            sb.append("No blockers.\n");
        } else {
            all.forEach(p -> sb.append("- ").append(p).append('\n'));
        }
        return new Result(verdict, complete, confirmed, qualified, problems, all, sb.toString());
    }

    /** {propagated lo, propagated hi, bootstrap lo, bootstrap hi} of the P1 geomean (NaN when unavailable). */
    static double[] interval(List<ReportTool.Row> rows) {
        double lo = 0;
        double hi = 0;
        int n = 0;
        Map<String, double[]> boot = new java.util.LinkedHashMap<>();
        for (String fx : ReportTool.P1_SET) {
            ReportTool.Row nat = null;
            ReportTool.Row best = null;
            for (ReportTool.Row r : rows) {
                if (!r.benchmark().equals(Completeness.P1_GATE) || !fx.equals(r.fixture())) {
                    continue;
                }
                if ("NATIVE".equals(r.engine())) {
                    nat = r;
                } else if (ReportTool.CONTENDERS.contains(r.engine()) && (best == null || r.mibps() > best.mibps())) {
                    best = r;
                }
            }
            if (nat != null && best != null) {
                double ratio = nat.mibps() / best.mibps();
                double rel = Math.hypot(nat.errorRel(), best.errorRel());
                lo += Math.log(Math.max(ratio * (1 - rel), 1e-9));
                hi += Math.log(ratio * (1 + rel));
                n++;
                boot.put(fx, Confirmation.forkRatios(nat, best));
            }
        }
        double[] b = n == 0 ? null : Confirmation.bootstrapGeomean(boot, 10_000, 20261128L);
        return new double[] {n == 0 ? Double.NaN : Math.exp(lo / n), n == 0 ? Double.NaN : Math.exp(hi / n),
            b == null ? Double.NaN : b[0], b == null ? Double.NaN : b[1]};
    }

    /**
     * The engine order JMH actually executed (first appearance in {@code jmh.log} "# Parameters" lines)
     * must equal the order requested with {@code -p engine=...} (recorded in environment.txt); otherwise the run
     * is INCOMPLETE - parameter order is verified, not assumed.
     */
    static String executedOrder(Path dir, List<String> problems) throws Exception {
        return executedOrder(dir, problems, new ArrayList<>());
    }

    static String executedOrder(Path dir, List<String> problems, List<String> executed) throws Exception {
        Path log = dir.resolve("jmh.log");
        if (!Files.exists(log)) {
            problems.add("missing jmh.log");
            return "?";
        }
        for (String l : Files.readAllLines(log)) {
            int i = l.indexOf("# Parameters: (engine = ");
            if (i == 0) {
                String e = l.substring(24, l.indexOf(',', 24) < 0 ? l.indexOf(')', 24) : l.indexOf(',', 24)).trim();
                if (!executed.contains(e)) {
                    executed.add(e);
                }
            }
        }
        List<String> requested = new ArrayList<>();
        Path envFile = dir.resolve("environment.txt");
        for (String l : Files.exists(envFile) ? Files.readAllLines(envFile) : List.<String>of()) {
            int i = l.indexOf("-p engine=");
            if (l.startsWith("command: ") && i >= 0) {
                String v = l.substring(i + 10);
                v = v.contains(" ") ? v.substring(0, v.indexOf(' ')) : v;
                requested.addAll(List.of(v.split(",")));
            }
        }
        if (requested.isEmpty()) {
            problems.add("requested engine order not recorded (no -p engine= in the command)");
        } else if (!requested.equals(executed)) {
            problems.add("executed engine order " + executed + " differs from requested " + requested);
        }
        return executed.toString();
    }

    static double geomean(List<ReportTool.Row> rows) {
        double logSum = 0;
        int n = 0;
        for (String fx : ReportTool.P1_SET) {
            ReportTool.Row nat = null;
            ReportTool.Row best = null;
            for (ReportTool.Row r : rows) {
                if (!r.benchmark().equals(Completeness.P1_GATE) || !fx.equals(r.fixture())) {
                    continue;
                }
                if ("NATIVE".equals(r.engine())) {
                    nat = r;
                } else if (ReportTool.CONTENDERS.contains(r.engine()) && (best == null || r.mibps() > best.mibps())) {
                    best = r;
                }
            }
            if (nat != null && best != null) {
                logSum += Math.log(nat.mibps() / best.mibps());
                n++;
            }
        }
        return n == 0 ? Double.NaN : Math.exp(logSum / n);
    }
}
