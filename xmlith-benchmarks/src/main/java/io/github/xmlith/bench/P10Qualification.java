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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import io.github.xmlith.testkit.MiniJson;

/**
 * P10 qualification evaluator (docs/performance/methodology.md, S).
 * Reads the campaign directories written
 * by {@code tools/p10.sh} and {@code tools/p10s.sh} and fails closed. Three separate axes are reported:
 *
 * <ul>
 * <li><b>protocol</b> - only the current protocol {@link Protocol#P10_V2} produces a verdict; P10-v1 is historical (its
 *     J1/J1B verdict NOT MET, 0.479, is permanent) and P10S-v1/P10S-v2 are supplementary ("never a P10 gate");</li>
 * <li><b>measurement class</b> - FORMAL only when every campaign's host evidence (start, during, end snapshots of
 *     {@code tools/host-info.sh}) shows the dedicated bare-metal Linux x86-64 host without interference
 *     ({@link Qualification#host}); otherwise SCREENING, which never yields a formal verdict. No flag or argument can
 *     make a campaign FORMAL;</li>
 * <li><b>row role</b> - MANDATORY rows (threshold {@link #THRESHOLD}, unchanged) and INFORMATIONAL rows (reported, never
 *     judged). A mandatory comparison must compare equal guarantees ({@link #validated}); the measured runs must carry
 *     the guarantee evidence of their row ({@link #evidence}).</li>
 * </ul>
 *
 * Verdict rule (P10-v2, as P10-v1): ratio = median baseline time / median Xmlith time (= throughput ratio of medians) >=
 * 0.90, with the protocol's iteration count (adapters 10, JDBC 5) and equal output digests. Any missing or inconsistent
 * evidence gives INCOMPLETE; nothing but a complete FORMAL campaign with every mandatory row MET gives PASS.
 *
 * <pre>java -cp benchmarks.jar io.github.xmlith.bench.P10Qualification [--protocol P10-v2]
 *     [--fixtures testdata/manifests/c10-v1.sha256] &lt;out-dir&gt; &lt;campaign-dir&gt;...</pre>
 */
public final class P10Qualification {
    private P10Qualification() {
    }

    /** P10 threshold (At most 10 % regression), identical in P10-v1 and P10-v2. */
    static final double THRESHOLD = 0.90;

    enum Status {
        CURRENT, HISTORICAL, SUPPLEMENTARY
    }

    enum Protocol {
        P10_V1("P10-v1", Status.HISTORICAL,
                "historical protocol (docs/performance/p10-protocol.md): its results and verdicts are permanent "
                        + "(J1/J1B 0.479 NOT MET); it produces no new verdict"),
        P10S_V1("P10S-v1", Status.SUPPLEMENTARY, "supplementary protocol: never a P10 gate"),
        P10S_V2("P10S-v2", Status.SUPPLEMENTARY,
                "supplementary protocol: never a P10 gate"),
        P10_V2("P10-v2", Status.CURRENT, "prospective P10 qualification contract");

        final String id;
        final Status status;
        final String description;

        Protocol(String id, Status status, String description) {
            this.id = id;
            this.status = status;
            this.description = description;
        }

        static Protocol of(String id) {
            for (Protocol p : values()) {
                if (p.id.equals(id)) {
                    return p;
                }
            }
            throw new IllegalArgumentException("unknown P10 protocol " + id + " (known: P10-v1, P10S-v1, P10S-v2, P10-v2)");
        }
    }

    /** The protocol selected when none is named: the only current one. */
    static final Protocol DEFAULT = Protocol.P10_V2;

    /** What a row guarantees (equal output configuration for the adapters; durability and recovery for JDBC). */
    enum Guarantee {
        ARROW_IPC_UNCOMPRESSED, PARQUET_UNCOMPRESSED, PARQUET_GZIP,
        LOCAL_FORCED_CHECKPOINT_PER_TRANSACTION, DESTINATION_MARKER_PER_TRANSACTION,
        NO_RECOVERY_EVIDENCE, NO_RECOVERY_SINGLE_TRANSACTION
    }

    static final Map<String, Guarantee> GUARANTEE = Map.ofEntries(
            Map.entry("A1", Guarantee.ARROW_IPC_UNCOMPRESSED), Map.entry("A1B", Guarantee.ARROW_IPC_UNCOMPRESSED),
            Map.entry("Q1", Guarantee.PARQUET_UNCOMPRESSED), Map.entry("Q1B", Guarantee.PARQUET_UNCOMPRESSED),
            Map.entry("Q2", Guarantee.PARQUET_GZIP), Map.entry("Q2B", Guarantee.PARQUET_GZIP),
            Map.entry("J1", Guarantee.LOCAL_FORCED_CHECKPOINT_PER_TRANSACTION),
            Map.entry("J3B", Guarantee.LOCAL_FORCED_CHECKPOINT_PER_TRANSACTION),
            Map.entry("J4", Guarantee.DESTINATION_MARKER_PER_TRANSACTION),
            Map.entry("J4B", Guarantee.DESTINATION_MARKER_PER_TRANSACTION),
            Map.entry("J1B", Guarantee.NO_RECOVERY_EVIDENCE),
            Map.entry("J2", Guarantee.NO_RECOVERY_SINGLE_TRANSACTION), Map.entry("J2B", Guarantee.NO_RECOVERY_SINGLE_TRANSACTION));

    enum Role {
        MANDATORY, INFORMATIONAL
    }

    record Comparison(String row, String baseline, String campaign, Role role, String note) {
        String id() {
            return row + "/" + baseline + " @" + campaign;
        }
    }

    /** Campaign -> measured iterations per row required by the protocol (fixed in advance). */
    static final Map<String, Integer> ITERATIONS = Map.of("adapters-100K", 10, "adapters-1M", 10, "jdbc-100K", 5);
    /** Campaign -> records per run (C10-100K / C10-1M). */
    static final Map<String, Long> RECORDS = Map.of("adapters-100K", 100_000L, "adapters-1M", 1_000_000L, "jdbc-100K", 100_000L);
    /** Campaign -> fixture name in testdata/manifests/c10-v1.sha256. */
    static final Map<String, String> FIXTURE = Map.of("adapters-100K", "C10-100K", "adapters-1M", "C10-1M", "jdbc-100K", "C10-100K");
    /** Rows per JDBC transaction (P10-v1 / P10S-v2 / P10-v2). */
    static final long TXN_ROWS = 1_000;

    /** The P10-v2 comparisons, validated: every mandatory comparison compares equal guarantees. */
    static final List<Comparison> P10_V2 = validated(List.of(
            new Comparison("A1", "A1B", "adapters-100K", Role.MANDATORY, "Arrow IPC, as P10-v1"),
            new Comparison("Q1", "Q1B", "adapters-100K", Role.MANDATORY, "Parquet uncompressed, as P10-v1"),
            new Comparison("Q2", "Q2B", "adapters-100K", Role.MANDATORY, "Parquet GZIP, as P10-v1"),
            new Comparison("A1", "A1B", "adapters-1M", Role.MANDATORY, "Arrow IPC, as P10-v1"),
            new Comparison("Q1", "Q1B", "adapters-1M", Role.MANDATORY, "Parquet uncompressed, as P10-v1"),
            new Comparison("Q2", "Q2B", "adapters-1M", Role.MANDATORY, "Parquet GZIP, as P10-v1"),
            new Comparison("J4", "J4B", "jdbc-100K", Role.MANDATORY,
                    "database-marker recovery vs direct JDBC with matched timed durable marker writes (no resume path)"),
            new Comparison("J1", "J3B", "jdbc-100K", Role.MANDATORY,
                    "filesystem-checkpoint recovery vs direct JDBC with a matched timed forced checkpoint (counts only, no resume path)"),
            new Comparison("J1", "J1B", "adapters-100K", Role.INFORMATIONAL,
                    "historical P10-v1 row, unequal guarantees; judged only under P10-v1 (NOT MET, permanent)"),
            new Comparison("J1", "J1B", "jdbc-100K", Role.INFORMATIONAL,
                    "historical P10-v1 row, unequal guarantees; judged only under P10-v1 (NOT MET, permanent)"),
            new Comparison("J4", "J1B", "jdbc-100K", Role.INFORMATIONAL, "unequal guarantees"),
            new Comparison("J4", "J1", "jdbc-100K", Role.INFORMATIONAL, "gain of the marker profile"),
            new Comparison("J2", "J2B", "jdbc-100K", Role.INFORMATIONAL, "no recovery on either side")));

    /**
     * Exact guarantee boundary of the mandatory JDBC rows (p10-v2-protocol.md amendment 2), printed with every P10-v2
     * report: "equal guarantees" means matched timed durability operations, not identical end-to-end recovery.
     */
    static final List<String> JDBC_GUARANTEE_BOUNDARY = List.of(
            "Matched (timed, uninterrupted path, per 1,000-row transaction; fsync=on, synchronous_commit=on): J4/J4B commit the"
                    + " data rows and a marker row in one transaction, write a durable local run record at start and at completion"
                    + " and a completion row; J1/J3B write a local checkpoint after every commit (temporary file, force, atomic"
                    + " rename, directory force).",
            "Not matched (recovery functionality): J4B has no start-of-run prefix read, no resume path and no resume-time replay"
                    + " verification; J3B's checkpoint holds only the committed row and transaction counts (no source digest, no"
                    + " checksum, no resume or replay). The harness does not exercise or verify any baseline recovery.",
            "Consequence: each ratio compares Xmlith, with its complete recovery path, against a baseline doing the same timed"
                    + " durable work with less recovery functionality; it is conservative for Xmlith and is not evidence of"
                    + " identical recovery capabilities.");

    /** Rejects a comparison list in which a mandatory comparison does not compare equal guarantees. */
    static List<Comparison> validated(List<Comparison> comparisons) {
        for (Comparison c : comparisons) {
            if (c.role() == Role.MANDATORY) {
                Guarantee a = GUARANTEE.get(c.row());
                Guarantee b = GUARANTEE.get(c.baseline());
                if (a == null || a != b) {
                    throw new IllegalStateException("mandatory comparison " + c.id() + " does not compare equal guarantees: "
                            + a + " vs " + b);
                }
            }
        }
        return List.copyOf(comparisons);
    }

    /** Rows that must be present in each campaign: every row of a mandatory comparison. */
    static Map<String, Set<String>> requiredRows() {
        Map<String, Set<String>> m = new LinkedHashMap<>();
        for (String c : ITERATIONS.keySet().stream().sorted().toList()) {
            m.put(c, new LinkedHashSet<>());
        }
        for (Comparison c : P10_V2) {
            if (c.role() == Role.MANDATORY) {
                m.get(c.campaign()).add(c.row());
                m.get(c.campaign()).add(c.baseline());
            }
        }
        return m;
    }

    record Result(Protocol protocol, String measurementClass, String verdict, List<String> lines, List<String> incomplete,
            List<String> screening) {
        boolean pass() {
            return verdict.startsWith("P10 (P10-v2) PASS");
        }

        String text() {
            StringBuilder b = new StringBuilder();
            b.append("P10 qualification report\n");
            b.append("Protocol: ").append(protocol.id).append(" — ").append(protocol.description).append('\n');
            b.append("Measurement class: ").append(measurementClass).append('\n');
            b.append("Verdict: ").append(verdict).append('\n');
            b.append("Threshold (mandatory rows): ≥ ").append(String.format(Locale.ROOT, "%.2f", THRESHOLD)).append(" (unchanged)\n");
            if (!incomplete.isEmpty()) {
                b.append("\nIncomplete or invalid evidence (fails closed):\n");
                incomplete.forEach(s -> b.append("- ").append(s).append('\n'));
            }
            if (!screening.isEmpty()) {
                b.append("\nWhy this is not a formal qualification:\n");
                screening.forEach(s -> b.append("- ").append(s).append('\n'));
            }
            if (!lines.isEmpty()) {
                b.append("\nComparisons:\n");
                lines.forEach(s -> b.append(s).append('\n'));
            }
            if (protocol == Protocol.P10_V2) {
                b.append("\nGuarantee boundary of the mandatory JDBC rows (p10-v2-protocol.md amendment 2):\n");
                JDBC_GUARANTEE_BOUNDARY.forEach(s -> b.append("- ").append(s).append('\n'));
            }
            return b.toString();
        }
    }


    static Result evaluate(Protocol protocol, List<Path> campaignDirs, Path fixtureManifest) throws IOException {
        if (protocol.status != Status.CURRENT) {
            return new Result(protocol, "NONE", "NO VERDICT — " + protocol.id + ": " + protocol.description, List.of(), List.of(),
                    List.of());
        }
        List<String> incomplete = new ArrayList<>();
        Map<String, Path> byCampaign = new LinkedHashMap<>();
        Map<String, Map<String, String>> prov = new LinkedHashMap<>();
        Map<String, String> fixtures = fixtureManifest(fixtureManifest, incomplete);
        for (Path d : campaignDirs) {
            Map<String, String> p = keyValues(d.resolve("provenance.txt"));
            if (p.isEmpty()) {
                incomplete.add(d + ": missing provenance.txt");
                continue;
            }
            String proto = p.getOrDefault("protocol", "?");
            if (!protocol.id.equals(proto)) {
                incomplete.add(d + ": measured under protocol " + proto + ", not " + protocol.id + " (wrong protocol version)");
                continue;
            }
            String c = p.getOrDefault("campaign", "?");
            if (!ITERATIONS.containsKey(c)) {
                incomplete.add(d + ": unknown campaign " + c);
                continue;
            }
            if (byCampaign.putIfAbsent(c, d) != null) {
                incomplete.add("campaign " + c + " given twice (" + byCampaign.get(c) + ", " + d + ")");
                continue;
            }
            prov.put(c, p);
            provenance(c, p, fixtures, incomplete);
        }
        for (String c : ITERATIONS.keySet().stream().sorted().toList()) {
            if (!byCampaign.containsKey(c)) {
                incomplete.add("missing campaign " + c + " (required by " + protocol.id + ")");
            }
        }
        for (String k : List.of("git_commit", "jar_sha256", "java", "java_runtime", "production_candidate")) {
            Set<String> v = new LinkedHashSet<>();
            prov.values().forEach(p -> v.add(p.get(k)));
            if (v.size() > 1) {
                incomplete.add("campaigns differ in " + k + ": " + v);
            }
        }
        // rows, iterations, digests, guarantee evidence
        Map<String, Map<String, List<Map<String, Object>>>> data = new LinkedHashMap<>();
        Map<String, Set<String>> required = requiredRows();
        for (var e : byCampaign.entrySet()) {
            String c = e.getKey();
            Map<String, List<Map<String, Object>>> rows = new LinkedHashMap<>();
            for (String r : rowsPresent(e.getValue())) {
                rows.put(r, load(e.getValue().resolve(r + ".jsonl"), incomplete));
            }
            for (String r : required.get(c)) {
                List<Map<String, Object>> l = rows.get(r);
                if (l == null || l.isEmpty()) {
                    incomplete.add(c + ": required row " + r + " missing");
                    continue;
                }
                if (l.size() != ITERATIONS.get(c)) {
                    incomplete.add(c + ": row " + r + " has " + l.size() + " measured iterations (protocol: " + ITERATIONS.get(c) + ")");
                }
                for (Map<String, Object> x : l) {
                    if (num(x, "rows") != RECORDS.get(c)) {
                        incomplete.add(c + ": row " + r + " iteration " + x.get("iteration") + " committed/wrote " + x.get("rows")
                                + " records (expected " + RECORDS.get(c) + ")");
                    }
                    if (!(x.get("nanos") instanceof Number n) || n.longValue() <= 0) {
                        incomplete.add(c + ": row " + r + " iteration " + x.get("iteration") + " has no timing");
                    }
                    if (!(x.get("outputSha256") instanceof String)) {
                        incomplete.add(c + ": row " + r + " iteration " + x.get("iteration") + " has no output digest");
                    }
                }
                evidence(c, r, l, incomplete);
            }
            digests(c, rows, incomplete);
            data.put(c, rows);
        }
        // host evidence -> measurement class
        List<String> screening = new ArrayList<>();
        for (var e : byCampaign.entrySet()) {
            Path d = e.getValue();
            Qualification.HostResult host = Qualification.host(List.of(d.resolve("host-start.txt")),
                    List.of(d.resolve("host-during.txt")), List.of(d.resolve("host-end.txt")));
            host.campaign().forEach(s -> screening.add(e.getKey() + ": " + s));
            host.dedicated().forEach(s -> screening.add(e.getKey() + ": " + s));
        }
        for (String k : Qualification.SAME_HOST) { // one host for every campaign
            Set<String> v = new LinkedHashSet<>();
            for (Path d : byCampaign.values()) {
                for (String ph : List.of("start", "during", "end")) {
                    Qualification.snapshots(d.resolve("host-" + ph + ".txt")).forEach(m -> v.add(m.get(k)));
                }
            }
            if (v.size() > 1) {
                screening.add("host differs between campaigns: " + k + " " + v);
            }
        }
        if (byCampaign.isEmpty()) {
            screening.add("no campaign evidence");
        }
        String cls = screening.isEmpty() ? "FORMAL (dedicated bare-metal Linux x86-64 host evidence complete)"
                : "SCREENING (no formal verdict; formal qualification NOT_RUN)";
        // comparisons
        List<String> lines = new ArrayList<>();
        List<String> notMet = new ArrayList<>();
        boolean formal = screening.isEmpty() && incomplete.isEmpty();
        for (Comparison c : P10_V2) {
            Map<String, List<Map<String, Object>>> rows = data.getOrDefault(c.campaign(), Map.of());
            List<Map<String, Object>> a = rows.get(c.row());
            List<Map<String, Object>> b = rows.get(c.baseline());
            if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
                lines.add(String.format(Locale.ROOT, "%-24s %-13s not measured — %s", c.id(), c.role(), c.note()));
                continue;
            }
            double ratio = median(b) / median(a);
            String judged;
            if (c.role() == Role.INFORMATIONAL) {
                judged = "INFORMATIONAL, not judged";
            } else if (!incomplete.isEmpty()) {
                judged = "no verdict (incomplete evidence)";
            } else if (!formal) {
                judged = "point estimate " + (ratio >= THRESHOLD ? "≥" : "<") + " 0.90 — SCREENING, no verdict";
            } else {
                judged = ratio >= THRESHOLD ? "MET" : "NOT MET";
                if (ratio < THRESHOLD) {
                    notMet.add(c.id());
                }
            }
            lines.add(String.format(Locale.ROOT, "%-24s %-13s ratio %.3f (n=%d/%d; Xmlith min/max %.1f/%.1f ms, baseline %.1f/%.1f ms) — %s — %s",
                    c.id(), c.role(), ratio, a.size(), b.size(), min(a) / 1e6, max(a) / 1e6, min(b) / 1e6, max(b) / 1e6, judged, c.note()));
        }
        String verdict;
        if (!incomplete.isEmpty()) {
            verdict = "INCOMPLETE — no verdict (fails closed; " + incomplete.size() + " problem(s))";
        } else if (!formal) {
            verdict = "SCREENING — no formal verdict; formal qualification NOT_RUN";
        } else if (notMet.isEmpty()) {
            verdict = "P10 (P10-v2) PASS — formal qualification, every mandatory row MET";
        } else {
            verdict = "P10 (P10-v2) FAIL — formal qualification, NOT MET: " + String.join(", ", notMet)
                    + " (report to the maintainer for a release decision)";
        }
        return new Result(protocol, incomplete.isEmpty() ? cls : "UNDETERMINED (incomplete evidence)", verdict, lines,
                List.copyOf(incomplete), List.copyOf(screening));
    }

    private static void provenance(String c, Map<String, String> p, Map<String, String> fixtures, List<String> out) {
        if (!"0".equals(p.get("git_dirty_files"))) {
            out.add(c + ": working tree not clean (git_dirty_files " + p.get("git_dirty_files") + ")");
        }
        if (!"yes".equals(p.get("production_equal_candidate"))) {
            out.add(c + ": production code not proven equal to the frozen candidate (" + p.get("production_equal_candidate") + ")");
        }
        if (!String.valueOf(ITERATIONS.get(c)).equals(p.get("iterations"))) {
            out.add(c + ": driver iterations " + p.get("iterations") + " (protocol: " + ITERATIONS.get(c) + ")");
        }
        String name = FIXTURE.get(c);
        if (!name.equals(p.get("fixture"))) {
            out.add(c + ": fixture " + p.get("fixture") + " (protocol: " + name + ")");
        }
        String want = fixtures.get(name);
        String got = p.get("fixture_sha256");
        if (want == null || got == null || !want.equals(got) || !want.equals(p.get("fixture_expected_sha256"))) {
            out.add(c + ": fixture " + name + " SHA-256 " + got + " does not match the manifest (" + want + ")");
        }
    }

    /** Guarantee evidence that the measured runs of {@code row} actually provided their declared guarantee. */
    static void evidence(String c, String row, List<Map<String, Object>> runs, List<String> out) {
        for (Map<String, Object> x : runs) {
            String at = c + ": row " + row + " iteration " + x.get("iteration") + ": ";
            long rows = num(x, "rows");
            long tx = num(x, "transactions");
            Guarantee g = GUARANTEE.get(row);
            if (g == Guarantee.LOCAL_FORCED_CHECKPOINT_PER_TRANSACTION || g == Guarantee.DESTINATION_MARKER_PER_TRANSACTION) {
                if (tx <= 0 || rows != tx * TXN_ROWS) {
                    out.add(at + "transactions " + tx + " do not match " + TXN_ROWS + " rows per transaction (" + rows + " rows)");
                }
            }
            switch (row) {
                case "J1" -> {
                    need(at, x, "checkpointTempWriteForceCount", tx, false, out);
                    need(at, x, "checkpointDirectoryForceCount", tx, false, out);
                    need(at, x, "sinkCommitCount", tx, true, out);
                }
                case "J3B" -> {
                    need(at, x, "durableCheckpointTransactions", tx, true, out);
                    need(at, x, "durableCheckpointRows", rows, true, out);
                }
                case "J4" -> {
                    need(at, x, "runRecordCount", 1, false, out);
                    need(at, x, "completionMarkerCount", 1, true, out);
                    need(at, x, "sinkCommitCount", tx, true, out);
                }
                case "J4B" -> {
                    need(at, x, "markerRowCount", tx, true, out);
                    need(at, x, "completionRowCount", 1, true, out);
                    need(at, x, "runRecordTransactions", tx, true, out);
                }
                default -> {
                }
            }
        }
    }

    private static void need(String at, Map<String, Object> x, String key, long want, boolean exact, List<String> out) {
        if (!(x.get(key) instanceof Number n)) {
            out.add(at + "guarantee evidence " + key + " missing");
        } else if (exact ? n.longValue() != want : n.longValue() < want) {
            out.add(at + "guarantee evidence " + key + " = " + n + " (required " + (exact ? "" : "≥ ") + want + ")");
        }
    }

    /** Adapter campaigns: equal digests within each comparison; JDBC campaign: one digest across every row. */
    private static void digests(String c, Map<String, List<Map<String, Object>>> rows, List<String> out) {
        if (c.startsWith("jdbc")) {
            Set<Object> all = new LinkedHashSet<>();
            rows.values().forEach(l -> l.forEach(x -> all.add(x.get("outputSha256"))));
            all.remove(null);
            if (all.size() > 1) {
                out.add(c + ": output digests of the J rows differ (" + all.size() + " distinct): campaign INVALID");
            }
            return;
        }
        for (Comparison k : P10_V2) {
            if (k.campaign().equals(c) && rows.containsKey(k.row()) && rows.containsKey(k.baseline())) {
                Set<Object> d = new LinkedHashSet<>();
                rows.get(k.row()).forEach(x -> d.add(x.get("outputSha256")));
                rows.get(k.baseline()).forEach(x -> d.add(x.get("outputSha256")));
                d.remove(null);
                if (d.size() > 1) {
                    out.add(k.id() + ": output digests differ (" + d.size() + " distinct): comparison INVALID");
                }
            }
        }
    }


    static Map<String, String> keyValues(Path f) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        if (Files.exists(f)) {
            for (String line : Files.readAllLines(f)) {
                int i = line.indexOf(": ");
                if (i > 0) {
                    m.putIfAbsent(line.substring(0, i), line.substring(i + 2).trim());
                }
            }
        }
        return m;
    }

    private static Map<String, String> fixtureManifest(Path f, List<String> out) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        if (f == null || !Files.exists(f)) {
            out.add("fixture manifest missing: " + f);
            return m;
        }
        for (String line : Files.readAllLines(f)) {
            if (line.length() > 66 && line.charAt(64) == ' ') {
                m.put(line.substring(66).trim(), line.substring(0, 64));
            }
        }
        return m;
    }

    private static List<String> rowsPresent(Path d) throws IOException {
        List<String> l = new ArrayList<>();
        if (Files.isDirectory(d)) {
            try (var s = Files.list(d)) {
                s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".jsonl")).sorted()
                        .forEach(n -> l.add(n.substring(0, n.length() - 6)));
            }
        }
        return l;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> load(Path f, List<String> out) throws IOException {
        List<Map<String, Object>> l = new ArrayList<>();
        for (String line : Files.readAllLines(f)) {
            if (line.isBlank()) {
                continue;
            }
            try {
                l.add((Map<String, Object>) MiniJson.parse(line));
            } catch (RuntimeException e) {
                out.add(f + ": unreadable line (" + e.getMessage() + ")");
            }
        }
        return l;
    }

    private static long num(Map<String, Object> x, String k) {
        return x.get(k) instanceof Number n ? n.longValue() : -1;
    }

    private static double median(List<Map<String, Object>> l) {
        double[] v = l.stream().mapToDouble(x -> num(x, "nanos")).sorted().toArray();
        int n = v.length;
        return n % 2 == 1 ? v[n / 2] : (v[n / 2 - 1] + v[n / 2]) / 2;
    }

    private static double min(List<Map<String, Object>> l) {
        return l.stream().mapToDouble(x -> num(x, "nanos")).min().orElse(Double.NaN);
    }

    private static double max(List<Map<String, Object>> l) {
        return l.stream().mapToDouble(x -> num(x, "nanos")).max().orElse(Double.NaN);
    }

    public static void main(String[] a) throws Exception {
        Protocol protocol = DEFAULT;
        Path fixtures = Path.of("testdata/manifests/c10-v1.sha256");
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < a.length; i++) {
            switch (a[i]) {
                case "--protocol" -> protocol = Protocol.of(a[++i]);
                case "--fixtures" -> fixtures = Path.of(a[++i]);
                default -> rest.add(a[i]);
            }
        }
        if (rest.size() < 1) {
            System.err.println("usage: P10Qualification [--protocol P10-v2] [--fixtures <c10-v1.sha256>] <out-dir> <campaign-dir>...");
            System.exit(2);
        }
        Path out = Path.of(rest.get(0));
        List<Path> dirs = rest.subList(1, rest.size()).stream().map(Path::of).toList();
        Result r = evaluate(protocol, dirs, fixtures);
        Files.createDirectories(out);
        Qualification.writeOnce(out.resolve("p10-qualification.txt"), r.text());
        System.out.print(r.text());
        System.exit(r.pass() ? 0 : r.verdict().startsWith("P10 (P10-v2) FAIL") ? 1 : r.verdict().startsWith("INCOMPLETE") ? 2
                : r.verdict().startsWith("SCREENING") ? 3 : 4);
    }
}
