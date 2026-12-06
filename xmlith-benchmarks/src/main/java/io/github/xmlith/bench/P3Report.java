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
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import io.github.xmlith.testkit.MiniJson;

/**
 * P3 report and confirmation contract (docs/performance/methodology.md, protocol P3-v1).
 *
 * <p>Usage: {@code P3Report <out-dir> <run-dir>...}. {@code out-dir} holds {@code environment.txt} and
 * {@code preflight-p3.json}; each run directory holds one {@code jmh-<ENGINE>.json}/{@code .log} per engine
 * and {@code order.txt} (requested engine order and start times). Writes {@code report.md} and
 * {@code p3-verdict.txt}. Fails closed (exit 1, verdict INCOMPLETE) on missing rows, metrics, raw fork data,
 * provenance, preflight, or an execution order that differs from the requested rotation.
 *
 * <p>Gate (spec P3, thresholds unchanged): 3-of-20 geometric mean of NATIVE / fastest optimized StAX
 * contender over C03-10M and C03-100M >= 1.50, with the fork-bootstrap lower bound and the propagated lower bound
 * also >= 1.50 (else NEAR THRESHOLD -> REVISE/RERUN); allocation per operation <= 0.50 × both the fastest and the
 * lowest-allocating contender on every fixture; 20-of-20 no material regression: the NATIVE / fastest
 * contender point estimate >= 1.00 on every fixture (below parity within uncertainty -> REVISE/RERUN; below beyond
 * uncertainty -> REGRESSION; both fail the gate pending rerun or maintainer disposition). Confirmation: every rotated run meets the gate
 * and the {@link Qualification} campaign checks hold (>= 3 distinct rotated runs, frozen JMH settings, provenance, host snapshots at start/during/end, consistent run intervals);
 * PASS additionally requires the dedicated
 * Linux x86-64 host checks.
 */
public final class P3Report {
    static final List<String> FIXTURES = P3Preflight.FIXTURES;
    static final List<String> CONTENDERS = P3Preflight.CONTENDERS;
    static final String C3 = "B03Project.project3of20";
    static final String C20 = "B03Project.project20of20";
    static final String N3 = "B03ProjectNative.project3of20";
    static final String N20 = "B03ProjectNative.project20of20";
    static final String NNP = "B03ProjectNative.project3of20NoPushdown";
    static final String NAD = "B03ProjectNative.project3of20ViaStaxAdapter";
    static final double TARGET = 1.50;
    static final double ALLOC = 0.50;

    record RunResult(String name, boolean complete, boolean met, String summary, String md, List<String> order, double[] interval) {
        RunResult(String name, boolean complete, boolean met, String summary, String md) {
            this(name, complete, met, summary, md, List.of(), null);
        }
    }

    /** Label result: verdict, completeness problems and formal-qualification blockers. */
    record Label(String verdict, boolean complete, boolean allMet, List<String> problems, List<String> blockers, String md) {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        List<Path> dirs = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            dirs.add(Path.of(args[i]));
        }
        if (Files.exists(out.resolve("report.md")) || Files.exists(out.resolve("p3-verdict.txt"))) {
            System.err.println("refusing to overwrite the existing report in " + out + " (historical evidence is immutable)");
            System.exit(2);
        }
        Label l = evaluate(out, dirs, Path.of("xmlith-benchmarks/target/benchmarks.jar"));
        Qualification.writeOnce(out.resolve("report.md"), l.md());
        Qualification.writeOnce(out.resolve("p3-verdict.txt"), l.verdict() + "\n");
        System.out.println(l.verdict());
        l.problems().forEach(p -> System.err.println("  - " + p));
        l.blockers().forEach(p -> System.err.println("  * not qualified: " + p));
        if (!l.complete()) {
            System.exit(1);
        }
    }

    static Label evaluate(Path out, List<Path> dirs, Path jar) throws Exception {
        List<String> problems = new ArrayList<>();
        Map<String, String> env = Completeness.environment(out, problems);
        Completeness.provenance(env, jar, problems);
        Map<String, List<String>> nonValidating = preflight(out, problems);
        Qualification.distinctRuns(dirs, problems);
        List<RunResult> runs = new ArrayList<>();
        for (Path d : dirs) {
            if (Files.isDirectory(d)) {
                runs.add(run(d, nonValidating));
            }
        }
        if (runs.isEmpty()) {
            problems.add("no runs");
        }
        boolean complete = problems.isEmpty() && runs.stream().allMatch(RunResult::complete);
        boolean allMet = complete && runs.stream().allMatch(RunResult::met);
        List<String> blockers = new ArrayList<>();
        Qualification.rotated(runs.stream().map(RunResult::order).toList(), blockers);
        Qualification.provenance(List.of(env), blockers);
        java.util.Set<String> jvms = new java.util.LinkedHashSet<>();
        List<Path> during = new ArrayList<>();
        for (Path d : dirs) {
            for (String e : Stream.concat(CONTENDERS.stream(), Stream.of("NATIVE")).toList()) {
                jvms.addAll(Qualification.settings(d.resolve("jmh-" + e + ".json"), blockers));
                during.add(d.resolve("host-during-" + e + ".txt"));
            }
        }
        Qualification.sameJvm(jvms, blockers);
        Qualification.HostResult host = Qualification.host(List.of(out.resolve("host-start.txt")), during,
                List.of(out.resolve("host-end.txt")));
        blockers.addAll(host.campaign());
        if (complete) {
            String c = Qualification.contradiction(runs.stream().map(RunResult::name).toList(),
                    runs.stream().map(RunResult::interval).toList());
            if (c != null) {
                blockers.add("3-of-20 uncertainty: " + c);
            }
        }
        boolean confirmed = allMet && blockers.isEmpty(); // campaign-level confirmation (any host)
        List<String> dedicated = new ArrayList<>(host.dedicated());
        if (!env.getOrDefault("host_class", "").startsWith("DEDICATED")) {
            dedicated.add(0, "provenance host_class is not DEDICATED: " + env.getOrDefault("host_class", "?"));
        }
        blockers.addAll(dedicated);
        String verdict = !complete ? "INCOMPLETE (fails closed)"
                : confirmed && blockers.isEmpty() ? "P3 PASS (qualified: " + runs.size() + " rotated runs on a dedicated host)"
                : confirmed ? "P3 MET — CONFIRMED ON SCREENING HOST (" + runs.size() + " rotated runs) — not a qualification"
                : allMet ? "P3 MET IN " + runs.size() + " RUN(S) — NOT CONFIRMED (" + (blockers.size() - dedicated.size())
                        + " campaign blocker(s))"
                : "P3 NOT MET" + (blockers.isEmpty() ? "" : " — not a qualification run");
        StringBuilder md = new StringBuilder("# P3 selective-extraction report (protocol P3-v1)\n\n");
        md.append("Verdict: **").append(verdict).append("**  \n");
        md.append("Host class: ").append(env.getOrDefault("host_class", "?")).append("  \nScreening suitability: ")
                .append(env.getOrDefault("screening_suitability", "?")).append("  \nCommit: `").append(env.getOrDefault("git_commit", "?"))
                .append("` (dirty files: ").append(env.getOrDefault("git_dirty_files", "?")).append(")  \nJar SHA-256: `")
                .append(env.getOrDefault("jar_sha256", "?")).append("`  \nFixture manifest SHA-256: `")
                .append(env.getOrDefault("fixture_manifest_sha256", "?")).append("` (each fixture verified against it at load)\n\n");
        if (!problems.isEmpty()) {
            md.append("Problems:\n\n");
            problems.forEach(p -> md.append("- ").append(p).append('\n'));
            md.append('\n');
        }
        md.append("## Formal qualification\n\n");
        if (blockers.isEmpty()) {
            md.append("No blockers: ≥ ").append(Qualification.MIN_RUNS).append(" distinct rotated runs, frozen JMH settings, ")
                    .append("consistent provenance, dedicated Linux x86-64 host without interference, consistent uncertainty.\n\n");
        } else {
            md.append("Not a qualification. Blockers:\n\n");
            blockers.forEach(p -> md.append("- ").append(p).append('\n'));
            md.append('\n');
        }
        md.append("Preflight (`preflight-p3.json`): typed results equal across all rows on every fixture; contenders accepting ")
                .append("malformed unprojected or trailing input: ").append(nonValidating.isEmpty() ? "none" : nonValidating.toString())
                .append(". They stay in the gate comparison (conservative for the native engine); the strict-equivalence ")
                .append("comparison below excludes them (informational).\n\n");
        md.append("## Confirmation summary\n\n| run | engine order (requested = executed) | 3-of-20 geomean | bootstrap 95 % | alloc ≤ 0.5 (fastest / lowest) | 20-of-20 | run verdict |\n")
                .append("|---|---|---:|---|---|---|---|\n");
        for (RunResult r : runs) {
            md.append(r.summary()).append('\n');
        }
        md.append('\n');
        for (RunResult r : runs) {
            md.append(r.md());
        }
        return new Label(verdict, complete, allMet, problems, blockers, md.toString());
    }

    @SuppressWarnings("unchecked")
    static Map<String, List<String>> preflight(Path out, List<String> problems) throws Exception {
        Map<String, List<String>> nv = new LinkedHashMap<>();
        Path f = out.resolve("preflight-p3.json");
        if (!Files.exists(f)) {
            problems.add("missing P3 preflight (preflight-p3.json)");
            return nv;
        }
        Map<String, Object> pf = (Map<String, Object>) MiniJson.parse(Files.readString(f));
        if (!Boolean.TRUE.equals(pf.get("passed"))) {
            problems.add("P3 preflight did not pass");
        }
        for (Object o : (List<Object>) pf.get("malformed")) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (!Boolean.TRUE.equals(m.get("validates"))) {
                nv.computeIfAbsent((String) m.get("row"), k -> new ArrayList<>()).add(m.get("workload") + " " + m.get("acceptedMalformed"));
            }
        }
        return nv;
    }

    static RunResult run(Path dir, Map<String, List<String>> nonValidating) throws Exception {
        List<String> problems = new ArrayList<>();
        List<ReportTool.Row> rows = new ArrayList<>();
        List<String> requested = new ArrayList<>();
        List<String> executed = new ArrayList<>();
        Path order = dir.resolve("order.txt");
        if (Files.exists(order)) {
            for (String l : Files.readAllLines(order)) {
                if (l.startsWith("requested: ")) {
                    requested.addAll(List.of(l.substring(11).split(",")));
                }
            }
        } else {
            problems.add("missing order.txt");
        }
        // executed order: start time recorded per engine invocation, cross-checked against the JMH log contents
        List<Map.Entry<Long, String>> starts = new ArrayList<>();
        for (String e : Stream.concat(CONTENDERS.stream(), Stream.of("NATIVE")).toList()) {
            Path j = dir.resolve("jmh-" + e + ".json");
            Path log = dir.resolve("jmh-" + e + ".log");
            if (!Files.exists(j) || !Files.exists(log)) {
                problems.add("missing jmh-" + e + ".json/.log");
                continue;
            }
            for (ReportTool.Row r : ReportTool.parse(j)) {
                if (!e.equals(r.engine())) {
                    problems.add("jmh-" + e + ".json contains engine " + r.engine());
                }
                rows.add(r);
            }
            for (String l : Files.readAllLines(log)) {
                if (l.startsWith("# Parameters: (engine = ") && !l.startsWith("# Parameters: (engine = " + e + ",")) {
                    problems.add("jmh-" + e + ".log ran another engine: " + l);
                }
            }
            for (String l : Files.exists(order) ? Files.readAllLines(order) : List.<String>of()) {
                if (l.startsWith("started " + e + ": ")) {
                    starts.add(Map.entry(Long.parseLong(l.substring(("started " + e + ": ").length()).trim()), e));
                }
            }
        }
        starts.sort(Map.Entry.comparingByKey());
        starts.forEach(s -> executed.add(s.getValue()));
        if (!executed.equals(requested)) {
            problems.add("executed engine order " + executed + " differs from the requested rotation " + requested);
        }
        Completeness.rows(rows, problems);
        Qualification.duplicateRows(rows, dir.getFileName().toString(), problems);
        Map<String, ReportTool.Row> idx = new LinkedHashMap<>();
        for (ReportTool.Row r : rows) {
            idx.put(r.benchmark() + "|" + r.fixture() + "|" + r.engine(), r);
        }
        for (String fx : FIXTURES) {
            for (String c : CONTENDERS) {
                need(idx, C3, fx, c, problems);
                need(idx, C20, fx, c, problems);
            }
            for (String b : List.of(N3, N20, NNP, NAD)) {
                need(idx, b, fx, "NATIVE", problems);
            }
        }
        StringBuilder md = new StringBuilder("## Run `" + dir.getFileName() + "`\n\nEngine order requested " + requested + ", executed "
                + executed + ".\n\n");
        if (!problems.isEmpty()) {
            md.append("Problems (run INCOMPLETE):\n\n");
            problems.forEach(p -> md.append("- ").append(p).append('\n'));
            md.append('\n');
            return new RunResult(dir.getFileName().toString(), false, false, "| " + dir.getFileName() + " | " + executed
                    + " | – | – | – | – | INCOMPLETE |", md.toString(), List.copyOf(requested), null);
        }
        md.append("| workload | fixture | engine | µs/op | MiB/s | ±% (99.9 %) | alloc MB/op | CPU ns/B | GC count | per-fork MiB/s |\n")
                .append("|---|---|---|---:|---:|---:|---:|---:|---:|---|\n");
        for (String b : List.of(C3, N3, NNP, NAD, C20, N20)) {
            for (String fx : FIXTURES) {
                for (String e : b.startsWith("B03ProjectNative") ? List.of("NATIVE") : CONTENDERS) {
                    ReportTool.Row r = idx.get(b + "|" + fx + "|" + e);
                    md.append("| ").append(label(b)).append(" | ").append(fx).append(" | ").append(e).append(" | ")
                            .append(ReportTool.f(r.secondsPerOp() * 1e6, 0)).append(" | ").append(ReportTool.f(r.mibps(), 1)).append(" | ")
                            .append(ReportTool.f(r.errorRel() * 100, 1)).append(" | ").append(ReportTool.f(r.allocPerOp() / 1e6, 2))
                            .append(" | ").append(ReportTool.f(r.cpuNsPerByte(), 3)).append(" | ").append(ReportTool.f(r.gcCount(), 0))
                            .append(" | ").append(forks(r)).append(" |\n");
                }
            }
        }
        md.append("\n### 3-of-20 (gate ≥ ").append(ReportTool.f(TARGET, 2)).append("× fastest optimized StAX)\n\n")
                .append("| fixture | fastest contender | NATIVE / fastest | propagated range | strict-equivalence fastest | NATIVE / strict | no-pushdown / fastest | StAX adapter / fastest |\n")
                .append("|---|---|---:|---|---|---:|---:|---:|\n");
        double log = 0;
        double logLo = 0;
        double logStrict = 0;
        Map<String, double[]> boot = new LinkedHashMap<>();
        boolean allocOk = true;
        StringBuilder alloc = new StringBuilder("\n### Allocation (gate ≤ 0.50× fastest and ≤ 0.50× lowest-allocating contender)\n\n"
                + "| fixture | NATIVE MB/op | fastest (MB/op) | NATIVE / fastest | lowest-allocating (MB/op) | NATIVE / lowest |\n|---|---:|---|---:|---|---:|\n");
        for (String fx : FIXTURES) {
            ReportTool.Row nat = idx.get(N3 + "|" + fx + "|NATIVE");
            ReportTool.Row best = fastest(idx, C3, fx, CONTENDERS);
            List<String> strict = CONTENDERS.stream().filter(c -> !nonValidating.containsKey(c)).toList();
            ReportTool.Row bestStrict = fastest(idx, C3, fx, strict);
            double ratio = nat.mibps() / best.mibps();
            double rel = Math.hypot(nat.errorRel(), best.errorRel());
            log += Math.log(ratio);
            logLo += Math.log(Math.max(ratio * (1 - rel), 1e-9));
            boot.put(fx, Confirmation.forkRatios(nat, best));
            double rs = bestStrict == null ? Double.NaN : nat.mibps() / bestStrict.mibps();
            logStrict += Math.log(rs);
            md.append("| ").append(fx).append(" | ").append(best.engine()).append(" | **").append(ReportTool.f(ratio, 3)).append("** | ")
                    .append(ReportTool.f(ratio * (1 - rel), 3)).append("–").append(ReportTool.f(ratio * (1 + rel), 3)).append(" | ")
                    .append(bestStrict == null ? "n/a" : bestStrict.engine()).append(" | ").append(ReportTool.f(rs, 3)).append(" | ")
                    .append(ReportTool.f(idx.get(NNP + "|" + fx + "|NATIVE").mibps() / best.mibps(), 3)).append(" | ")
                    .append(ReportTool.f(idx.get(NAD + "|" + fx + "|NATIVE").mibps() / best.mibps(), 3)).append(" |\n");
            ReportTool.Row low = null;
            for (String c : CONTENDERS) {
                ReportTool.Row r = idx.get(C3 + "|" + fx + "|" + c);
                if (low == null || r.allocPerOp() < low.allocPerOp()) {
                    low = r;
                }
            }
            double af = nat.allocPerOp() / best.allocPerOp();
            double al = nat.allocPerOp() / low.allocPerOp();
            allocOk &= af <= ALLOC && al <= ALLOC;
            alloc.append("| ").append(fx).append(" | ").append(ReportTool.f(nat.allocPerOp() / 1e6, 2)).append(" | ").append(best.engine())
                    .append(" (").append(ReportTool.f(best.allocPerOp() / 1e6, 2)).append(") | ").append(ReportTool.f(af, 3)).append(" | ")
                    .append(low.engine()).append(" (").append(ReportTool.f(low.allocPerOp() / 1e6, 2)).append(") | ")
                    .append(ReportTool.f(al, 3)).append(" |\n");
        }
        int n = FIXTURES.size();
        double g = Math.exp(log / n);
        double gl = Math.exp(logLo / n);
        double gs = Math.exp(logStrict / n);
        double[] bi = Confirmation.bootstrapGeomean(boot, 10_000, 20261128L);
        boolean throughputMet = g >= TARGET && gl >= TARGET && bi != null && bi[0] >= TARGET;
        String t3 = throughputMet ? "MET" : g >= TARGET ? "NEAR THRESHOLD (REVISE/RERUN)" : "NOT MET";
        md.append("\nGeometric mean NATIVE / fastest over ").append(n).append(" fixtures: **").append(ReportTool.f(g, 3))
                .append("** (propagated lower ").append(ReportTool.f(gl, 3)).append(", fork bootstrap 95 % ")
                .append(bi == null ? "n/a" : ReportTool.f(bi[0], 3) + "–" + ReportTool.f(bi[1], 3)).append(") → **").append(t3)
                .append("**. Strict-equivalence geomean (contenders that reject all malformed cases; informational): ")
                .append(ReportTool.f(gs, 3)).append(".\n");
        md.append(alloc).append("\nAllocation: **").append(allocOk ? "MET" : "NOT MET").append("**.\n");
        md.append("\n### 20-of-20 (no material regression: NATIVE / fastest point estimate ≥ 1.00)\n\n")
                .append("| fixture | fastest contender | NATIVE / fastest | propagated range | disposition |\n|---|---|---:|---|---|\n");
        boolean noRegression = true;
        StringBuilder r20 = new StringBuilder();
        for (String fx : FIXTURES) {
            ReportTool.Row nat = idx.get(N20 + "|" + fx + "|NATIVE");
            ReportTool.Row best = fastest(idx, C20, fx, CONTENDERS);
            double ratio = nat.mibps() / best.mibps();
            double rel = Math.hypot(nat.errorRel(), best.errorRel());
            // conservative: the point estimate must not be below parity; within uncertainty -> rerun; below -> regression
            boolean ok = ratio >= 1.0;
            String disp = ok ? "no regression" : ratio * (1 + rel) >= 1.0 ? "**WITHIN UNCERTAINTY BELOW PARITY** (REVISE/RERUN)"
                    : "**REGRESSION** (maintainer disposition required)";
            noRegression &= ok;
            md.append("| ").append(fx).append(" | ").append(best.engine()).append(" | ").append(ReportTool.f(ratio, 3)).append(" | ")
                    .append(ReportTool.f(ratio * (1 - rel), 3)).append("–").append(ReportTool.f(ratio * (1 + rel), 3)).append(" | ")
                    .append(disp).append(" |\n");
            r20.append(r20.isEmpty() ? "" : " / ").append(ReportTool.f(ratio, 3));
        }
        boolean met = throughputMet && allocOk && noRegression;
        md.append("\nRun verdict: **").append(met ? "MET" : "NOT MET").append("** (3-of-20 ").append(t3).append("; allocation ")
                .append(allocOk ? "MET" : "NOT MET").append("; 20-of-20 ").append(noRegression ? "no regression" : "REGRESSION").append(").\n\n");
        String summary = "| " + dir.getFileName() + " | " + executed + " | " + ReportTool.f(g, 3) + " | "
                + (bi == null ? "n/a" : ReportTool.f(bi[0], 3) + "–" + ReportTool.f(bi[1], 3)) + " | " + (allocOk ? "yes" : "NO") + " | "
                + r20 + (noRegression ? "" : " REGRESSION") + " | " + (met ? "MET" : "NOT MET") + " |";
        return new RunResult(dir.getFileName().toString(), true, met, summary, md.toString(), List.copyOf(requested),
                bi == null ? null : new double[] {bi[0], bi[1]});
    }

    static void need(Map<String, ReportTool.Row> idx, String b, String fx, String e, List<String> problems) {
        if (!idx.containsKey(b + "|" + fx + "|" + e)) {
            problems.add("missing row " + b + " " + fx + " " + e);
        }
    }

    static ReportTool.Row fastest(Map<String, ReportTool.Row> idx, String b, String fx, List<String> engines) {
        ReportTool.Row best = null;
        for (String c : engines) {
            ReportTool.Row r = idx.get(b + "|" + fx + "|" + c);
            if (r != null && (best == null || r.mibps() > best.mibps())) {
                best = r;
            }
        }
        return best;
    }

    static String label(String b) {
        return switch (b) {
            case C3, N3 -> "3-of-20";
            case NNP -> "3-of-20 no pushdown";
            case NAD -> "3-of-20 via StAX adapter";
            default -> "20-of-20";
        };
    }

    static String forks(ReportTool.Row r) {
        StringBuilder sb = new StringBuilder();
        for (double d : r.forkMibps()) {
            sb.append(sb.isEmpty() ? "" : ", ").append(String.format(Locale.ROOT, "%.1f", d));
        }
        return sb.toString();
    }
}
