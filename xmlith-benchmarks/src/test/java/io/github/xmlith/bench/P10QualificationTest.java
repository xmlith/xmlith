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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.bench.P10Qualification.Comparison;
import io.github.xmlith.bench.P10Qualification.Protocol;
import io.github.xmlith.bench.P10Qualification.Result;
import io.github.xmlith.bench.P10Qualification.Role;

/**
 * Tooling tests for the P10 qualification evaluator: protocol
 * selection, required rows, fail-closed evidence, screening vs formal, equivalent guarantees, unchanged thresholds.
 */
class P10QualificationTest {
    @TempDir
    Path root;

    static final String FX100K = "a".repeat(64);
    static final String FX1M = "b".repeat(64);
    static final String COMMIT = "c".repeat(40);

    /** One complete P10-v2 evidence set; every field can be perturbed by a test. */
    static final class Opts {
        double adapterRatio = 0.95;
        double j4Ratio = 0.97;
        double j1Ratio = 0.93;
        int adapterIterations = 10;
        int jdbcIterations = 5;
        String protocol = "P10-v2";
        /** campaign -> provenance text -> provenance text. */
        BiFunction<String, String, String> provenance = (c, p) -> p;
        /** campaign/phase -> snapshot text -> snapshot text. */
        BiFunction<String, String, String> host = (c, h) -> h;
        /** "campaign/row" -> field overrides merged into every record (value null removes the field). */
        Map<String, Map<String, Object>> overrides = new LinkedHashMap<>();
        Set<String> skipRows = new HashSet<>();
        Set<String> skipFiles = new HashSet<>();
        Set<String> skipCampaigns = new HashSet<>();

        Opts override(String campaignRow, String key, Object value) {
            overrides.computeIfAbsent(campaignRow, k -> new LinkedHashMap<>()).put(key, value);
            return this;
        }
    }

    Path manifest() throws Exception {
        Path m = root.resolve("c10-v1.sha256");
        if (!Files.exists(m)) {
            Files.writeString(m, FX100K + "  C10-100K\n" + FX1M + "  C10-1M\n");
        }
        return m;
    }

    static String dedicatedHost(String phase) {
        return QualificationTest.dedicatedHost(phase);
    }

    List<Path> write(String name, Opts o) throws Exception {
        Path base = root.resolve(name);
        List<Path> dirs = new ArrayList<>();
        for (String c : List.of("adapters-100K", "adapters-1M", "jdbc-100K")) {
            if (o.skipCampaigns.contains(c)) {
                continue;
            }
            Path d = base.resolve(c);
            Files.createDirectories(d);
            boolean jdbc = c.startsWith("jdbc");
            int iters = jdbc ? o.jdbcIterations : o.adapterIterations;
            long rows = c.endsWith("1M") ? 1_000_000 : 100_000;
            String prov = "protocol: " + o.protocol + "\ncampaign: " + c + "\ndriver: tools/" + (jdbc ? "p10s.sh" : "p10.sh")
                    + "\nlabel: t\niterations: " + (jdbc ? 5 : 10) + "\ngit_commit: " + COMMIT + "\ngit_dirty_files: 0\n"
                    + "production_equal_candidate: yes\nproduction_candidate: cc0457b3f1dc5931d7e79e37c8464db776dd8c41\n"
                    + "jar_sha256: " + "d".repeat(64) + "\nfixture: " + (c.endsWith("1M") ? "C10-1M" : "C10-100K")
                    + "\nfixture_sha256: " + (c.endsWith("1M") ? FX1M : FX100K) + "\nfixture_expected_sha256: "
                    + (c.endsWith("1M") ? FX1M : FX100K) + "\njava: openjdk version \"21.0.5\"\njava_runtime: OpenJDK Runtime Environment\n";
            if (!o.skipFiles.contains(c + "/provenance.txt")) {
                Files.writeString(d.resolve("provenance.txt"), o.provenance.apply(c, prov));
            }
            for (String phase : List.of("start", "during", "end")) {
                if (!o.skipFiles.contains(c + "/host-" + phase + ".txt")) {
                    String h = phase.equals("during") ? dedicatedHost("during") + "---\n" + dedicatedHost("during") : dedicatedHost(phase);
                    Files.writeString(d.resolve("host-" + phase + ".txt"), o.host.apply(c + "/" + phase, h));
                }
            }
            Map<String, Double> rowNanos = new LinkedHashMap<>();
            if (jdbc) {
                double base1 = 1_000_000_000;
                rowNanos.put("J4B", base1);
                rowNanos.put("J4", base1 / o.j4Ratio);
                rowNanos.put("J3B", base1);
                rowNanos.put("J1", base1 / o.j1Ratio);
                rowNanos.put("J1B", base1 * 0.45);
                rowNanos.put("J2", base1 * 0.8);
                rowNanos.put("J2B", base1);
            } else {
                for (String r : List.of("A1", "Q1", "Q2")) {
                    rowNanos.put(r + "B", 1_000_000_000.0);
                    rowNanos.put(r, 1_000_000_000.0 / o.adapterRatio);
                }
                if (c.equals("adapters-100K")) {
                    rowNanos.put("J1B", 1_000_000_000.0);
                    rowNanos.put("J1", 1_000_000_000.0 / 0.479); // historical P10-v1 row: informational
                }
            }
            for (var e : rowNanos.entrySet()) {
                String r = e.getKey();
                if (o.skipRows.contains(c + "/" + r)) {
                    continue;
                }
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < iters; i++) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("row", r);
                    m.put("iteration", i);
                    m.put("nanos", Math.round(e.getValue() * (1 + 0.001 * (i - iters / 2))));
                    m.put("rows", rows);
                    m.put("outputSha256", jdbc ? "e".repeat(64) : (r.substring(0, 2) + "f".repeat(62)));
                    if (jdbc || r.startsWith("J")) {
                        m.put("transactions", r.startsWith("J2") ? 1L : rows / 1000);
                    }
                    switch (r) {
                        case "J1" -> {
                            m.put("checkpointTempWriteForceCount", rows / 1000 + 2);
                            m.put("checkpointDirectoryForceCount", rows / 1000);
                            m.put("sinkCommitCount", rows / 1000);
                        }
                        case "J3B" -> {
                            m.put("durableCheckpointTransactions", rows / 1000);
                            m.put("durableCheckpointRows", rows);
                        }
                        case "J4" -> {
                            m.put("runRecordCount", 1L);
                            m.put("completionMarkerCount", 1L);
                            m.put("sinkCommitCount", rows / 1000);
                        }
                        case "J4B" -> {
                            m.put("markerRowCount", rows / 1000);
                            m.put("completionRowCount", 1L);
                            m.put("runRecordTransactions", rows / 1000);
                        }
                        default -> {
                        }
                    }
                    for (var ov : o.overrides.getOrDefault(c + "/" + r, Map.of()).entrySet()) {
                        if (ov.getValue() == null) {
                            m.remove(ov.getKey());
                        } else {
                            m.put(ov.getKey(), ov.getValue());
                        }
                    }
                    b.append(json(m)).append('\n');
                }
                Files.writeString(d.resolve(r + ".jsonl"), b);
            }
            dirs.add(d);
        }
        return dirs;
    }

    static String json(Map<String, Object> m) {
        StringBuilder b = new StringBuilder("{");
        for (var e : m.entrySet()) {
            if (b.length() > 1) {
                b.append(',');
            }
            b.append('"').append(e.getKey()).append("\":");
            b.append(e.getValue() instanceof String s ? "\"" + s + "\"" : String.valueOf(e.getValue()));
        }
        return b.append('}').toString();
    }

    Result eval(String name, Opts o) throws Exception {
        return P10Qualification.evaluate(Protocol.P10_V2, write(name, o), manifest());
    }

    static boolean anyContains(List<String> l, String s) {
        return l.stream().anyMatch(x -> x.contains(s));
    }


    @Test
    void completeFormalEvidencePasses() throws Exception {
        Result r = eval("ok", new Opts());
        assertTrue(r.pass(), r.text());
        assertTrue(r.measurementClass().startsWith("FORMAL"), r.text());
        assertTrue(r.incomplete().isEmpty() && r.screening().isEmpty(), r.text());
        // the historical P10-v1 row (0.479) is reported, labelled informational, and does not decide the verdict
        assertTrue(r.lines().stream().anyMatch(l -> l.startsWith("J1/J1B @adapters-100K") && l.contains("INFORMATIONAL, not judged")
                && l.contains("ratio 0.479")), r.text());
    }

    @Test
    void reportStatesTheJdbcGuaranteeBoundary() throws Exception {
        // owner 2026-12-06: matched timed durability operations are not identical end-to-end recovery capabilities
        String t = eval("boundary", new Opts()).text();
        assertTrue(t.contains("Guarantee boundary of the mandatory JDBC rows"), t);
        assertTrue(t.contains("J4B has no start-of-run prefix read, no resume path"), t);
        assertTrue(t.contains("not evidence of identical recovery capabilities"), t);
        assertFalse(t.contains("equally recoverable") || t.contains("equally durable direct"), t);
        // historical protocols keep their reports unchanged
        assertFalse(P10Qualification.evaluate(Protocol.P10_V1, write("b1", new Opts()), manifest()).text()
                .contains("Guarantee boundary"));
    }


    @Test
    void currentProtocolIsSelectedAndHistoricalOnesGiveNoVerdict() throws Exception {
        assertEquals(Protocol.P10_V2, P10Qualification.DEFAULT);
        assertEquals(P10Qualification.Status.CURRENT, Protocol.of("P10-v2").status);
        assertEquals(1, java.util.Arrays.stream(Protocol.values()).filter(p -> p.status == P10Qualification.Status.CURRENT).count());
        assertThrows(IllegalArgumentException.class, () -> Protocol.of("P10-v3"));
        List<Path> dirs = write("sel", new Opts());
        Result v1 = P10Qualification.evaluate(Protocol.P10_V1, dirs, manifest());
        assertFalse(v1.pass());
        assertTrue(v1.verdict().startsWith("NO VERDICT") && v1.verdict().contains("historical") && v1.verdict().contains("0.479 NOT MET"),
                v1.verdict());
        Result s2 = P10Qualification.evaluate(Protocol.P10S_V2, dirs, manifest());
        assertFalse(s2.pass());
        assertTrue(s2.verdict().contains("never a P10 gate"), s2.verdict());
        // the P10-v2 report never carries the supplementary label
        assertFalse(eval("label", new Opts()).text().contains("never a P10 gate"));
    }

    @Test
    void campaignsMeasuredUnderAnotherProtocolVersionAreRejected() throws Exception {
        Opts o = new Opts();
        o.protocol = "P10S-v2";
        Result r = eval("wrongproto", o);
        assertFalse(r.pass());
        assertTrue(r.verdict().startsWith("INCOMPLETE"), r.verdict());
        assertTrue(anyContains(r.incomplete(), "wrong protocol version"), r.text());
        Opts one = new Opts();
        one.provenance = (c, p) -> c.equals("adapters-1M") ? p.replace("protocol: P10-v2", "protocol: P10-v1") : p;
        assertTrue(anyContains(eval("mixed", one).incomplete(), "measured under protocol P10-v1"));
    }


    @Test
    void requiredRowsAreTheMandatoryRowsOfEachCampaign() throws Exception {
        Map<String, Set<String>> req = P10Qualification.requiredRows();
        assertEquals(Set.of("A1", "A1B", "Q1", "Q1B", "Q2", "Q2B"), req.get("adapters-100K"));
        assertEquals(Set.of("A1", "A1B", "Q1", "Q1B", "Q2", "Q2B"), req.get("adapters-1M"));
        assertEquals(Set.of("J4", "J4B", "J1", "J3B"), req.get("jdbc-100K"));
        for (String row : List.of("jdbc-100K/J3B", "jdbc-100K/J4B", "adapters-1M/Q2B", "adapters-100K/A1")) {
            Opts o = new Opts();
            o.skipRows.add(row);
            Result r = eval("miss-" + row.replace('/', '-'), o);
            assertFalse(r.pass(), row);
            assertTrue(anyContains(r.incomplete(), "required row " + row.substring(row.indexOf('/') + 1) + " missing"), r.text());
        }
        Opts noCampaign = new Opts();
        noCampaign.skipCampaigns.add("adapters-1M");
        Result r = eval("nocampaign", noCampaign);
        assertFalse(r.pass());
        assertTrue(anyContains(r.incomplete(), "missing campaign adapters-1M"), r.text());
        // informational rows are optional
        Opts noInfo = new Opts();
        noInfo.skipRows.addAll(List.of("jdbc-100K/J1B", "jdbc-100K/J2", "jdbc-100K/J2B", "adapters-100K/J1", "adapters-100K/J1B"));
        assertTrue(eval("noinfo", noInfo).pass());
    }


    @Test
    void missingOrIncompleteEvidenceCannotPass() throws Exception {
        Map<String, Opts> cases = new LinkedHashMap<>();
        cases.put("fewer iterations", with(o -> o.jdbcIterations = 4));
        cases.put("extra iterations", with(o -> o.adapterIterations = 11));
        cases.put("no output digest", new Opts().override("jdbc-100K/J4", "outputSha256", null));
        cases.put("digest mismatch J", new Opts().override("jdbc-100K/J3B", "outputSha256", "0".repeat(64)));
        cases.put("digest mismatch A", new Opts().override("adapters-1M/A1B", "outputSha256", "0".repeat(64)));
        cases.put("wrong record count", new Opts().override("adapters-100K/Q1", "rows", 99_999L));
        cases.put("no timing", new Opts().override("adapters-100K/Q2B", "nanos", null));
        cases.put("dirty tree", with(o -> o.provenance = (c, p) -> p.replace("git_dirty_files: 0", "git_dirty_files: 3")));
        cases.put("production differs", with(o -> o.provenance = (c, p) -> p.replace("production_equal_candidate: yes",
                "production_equal_candidate: no (2 candidate-tree files differ)")));
        cases.put("fixture differs", with(o -> o.provenance = (c, p) -> c.equals("jdbc-100K")
                ? p.replace("fixture_sha256: " + FX100K, "fixture_sha256: " + "9".repeat(64)) : p));
        cases.put("jar differs across campaigns", with(o -> o.provenance = (c, p) -> c.equals("adapters-1M")
                ? p.replace("jar_sha256: " + "d".repeat(64), "jar_sha256: " + "8".repeat(64)) : p));
        cases.put("commit differs across campaigns", with(o -> o.provenance = (c, p) -> c.equals("jdbc-100K")
                ? p.replace("git_commit: " + COMMIT, "git_commit: " + "7".repeat(40)) : p));
        cases.put("driver iterations differ", with(o -> o.provenance = (c, p) -> p.replace("iterations: 5", "iterations: 3")));
        cases.put("no provenance", with(o -> o.skipFiles.add("adapters-100K/provenance.txt")));
        for (var e : cases.entrySet()) {
            Result r = eval("inc-" + e.getKey().replace(' ', '-'), e.getValue());
            assertFalse(r.pass(), e.getKey() + "\n" + r.text());
            assertTrue(r.verdict().startsWith("INCOMPLETE"), e.getKey() + ": " + r.verdict());
            assertFalse(r.incomplete().isEmpty(), e.getKey());
        }
        // missing host evidence: not formal either
        for (String f : List.of("jdbc-100K/host-during.txt", "adapters-1M/host-start.txt", "adapters-100K/host-end.txt")) {
            Opts o = new Opts();
            o.skipFiles.add(f);
            Result r = eval("host-" + f.replace('/', '-'), o);
            assertFalse(r.pass(), f);
            assertTrue(r.verdict().startsWith("SCREENING"), f + ": " + r.verdict());
        }
        // no campaign at all
        Result none = P10Qualification.evaluate(Protocol.P10_V2, List.of(), manifest());
        assertFalse(none.pass());
        assertTrue(none.verdict().startsWith("INCOMPLETE"));
        // no fixture manifest
        assertFalse(P10Qualification.evaluate(Protocol.P10_V2, write("nomanifest", new Opts()), root.resolve("absent")).pass());
    }

    static Opts with(java.util.function.Consumer<Opts> c) {
        Opts o = new Opts();
        c.accept(o);
        return o;
    }


    @Test
    void screeningMeasurementsCannotProduceAFormalVerdict() throws Exception {
        Map<String, BiFunction<String, String, String>> hosts = new LinkedHashMap<>();
        hosts.put("mac with operator declaration", (c, h) -> h.replace("os: Linux 6.8.0 x86_64", "os: Darwin 25.5.0 arm64")
                .replace("arch: x86_64", "arch: arm64").replace("virtualization: none", "virtualization: n/a")
                .replace("host_class: DEDICATED", "host_class: SCREENING (os=Darwin arch=arm64)") + "qualification_host_declared: 1\n");
        hosts.put("forged DEDICATED label on a Mac", (c, h) -> h.replace("os: Linux 6.8.0 x86_64", "os: Darwin 25.5.0 arm64")
                .replace("arch: x86_64", "arch: arm64"));
        hosts.put("virtual machine", (c, h) -> h.replace("virtualization: none", "virtualization: kvm"));
        hosts.put("powersave governor", (c, h) -> h.replace("governor=performance", "governor=powersave"));
        hosts.put("interference in one campaign", (c, h) -> c.equals("jdbc-100K/during")
                ? h.replace("interference: NONE", "interference: OTHER_LOAD").replace("other_cpu_pct: 1.5", "other_cpu_pct: 180") : h);
        hosts.put("host changed between campaigns", (c, h) -> c.startsWith("adapters-1M") ? h.replace("cpu_model: Xeon", "cpu_model: EPYC") : h);
        for (var e : hosts.entrySet()) {
            Opts o = new Opts();
            o.adapterRatio = 1.5;
            o.j4Ratio = 1.5;
            o.j1Ratio = 1.5;
            o.host = e.getValue();
            Result r = eval("scr-" + e.getKey().replace(' ', '-'), o);
            assertFalse(r.pass(), e.getKey() + "\n" + r.text());
            if (!e.getKey().startsWith("host changed")) {
                assertTrue(r.verdict().startsWith("SCREENING"), e.getKey() + ": " + r.verdict());
                assertTrue(r.measurementClass().startsWith("SCREENING"), e.getKey());
                assertTrue(r.lines().stream().filter(l -> l.contains("MANDATORY")).allMatch(l -> l.contains("SCREENING, no verdict")),
                        e.getKey() + "\n" + r.text());
            }
            assertFalse(r.lines().stream().anyMatch(l -> l.contains(" — MET — ")), e.getKey());
        }
    }


    @Test
    void mandatoryComparisonsMustCompareEqualGuarantees() throws Exception {
        for (Comparison c : P10Qualification.P10_V2) {
            if (c.role() == Role.MANDATORY) {
                assertEquals(P10Qualification.GUARANTEE.get(c.row()), P10Qualification.GUARANTEE.get(c.baseline()), c.id());
            }
        }
        // the historical unequal-guarantee pair can only be informational
        assertTrue(P10Qualification.P10_V2.stream().filter(c -> c.row().equals("J1") && c.baseline().equals("J1B"))
                .allMatch(c -> c.role() == Role.INFORMATIONAL));
        assertThrows(IllegalStateException.class, () -> P10Qualification.validated(
                List.of(new Comparison("J1", "J1B", "jdbc-100K", Role.MANDATORY, "x"))));
        assertThrows(IllegalStateException.class, () -> P10Qualification.validated(
                List.of(new Comparison("J4", "J3B", "jdbc-100K", Role.MANDATORY, "x"))));
        assertThrows(IllegalStateException.class, () -> P10Qualification.validated(
                List.of(new Comparison("Q2", "Q1B", "adapters-100K", Role.MANDATORY, "x"))));
        assertThrows(IllegalStateException.class, () -> P10Qualification.validated(
                List.of(new Comparison("J9", "J9B", "jdbc-100K", Role.MANDATORY, "unknown rows"))));
        // the measured runs must carry the evidence of their guarantee
        Map<String, Opts> cases = new LinkedHashMap<>();
        cases.put("J3B without durable checkpoint evidence", new Opts().override("jdbc-100K/J3B", "durableCheckpointTransactions", null));
        cases.put("J3B checkpoint behind", new Opts().override("jdbc-100K/J3B", "durableCheckpointTransactions", 99L));
        cases.put("J4B marker rows missing", new Opts().override("jdbc-100K/J4B", "markerRowCount", 99L));
        cases.put("J4B no completion row", new Opts().override("jdbc-100K/J4B", "completionRowCount", 0L));
        cases.put("J4B run record incomplete", new Opts().override("jdbc-100K/J4B", "runRecordTransactions", 0L));
        cases.put("J1 directory forces missing", new Opts().override("jdbc-100K/J1", "checkpointDirectoryForceCount", 50L));
        cases.put("J4 no completion marker", new Opts().override("jdbc-100K/J4", "completionMarkerCount", null));
        cases.put("J4 transaction size differs", new Opts().override("jdbc-100K/J4", "transactions", 10L));
        for (var e : cases.entrySet()) {
            Result r = eval("gua-" + e.getKey().replace(' ', '-'), e.getValue());
            assertFalse(r.pass(), e.getKey());
            assertTrue(r.verdict().startsWith("INCOMPLETE"), e.getKey() + ": " + r.verdict());
            assertTrue(anyContains(r.incomplete(), "guarantee evidence") || anyContains(r.incomplete(), "rows per transaction"),
                    e.getKey() + "\n" + r.text());
        }
    }


    @Test
    void thresholdsAreUnchanged() throws Exception {
        assertEquals(0.90, P10Qualification.THRESHOLD);
        assertEquals(1.50, P3Report.TARGET);
        // boundary: exactly 0.90 is MET, just below is NOT MET (formal run)
        Opts at = new Opts();
        at.j1Ratio = 0.90;
        at.j4Ratio = 0.90;
        at.adapterRatio = 0.90;
        Result atR = eval("at", at);
        assertTrue(atR.pass(), atR.text());
        Opts below = new Opts();
        below.j1Ratio = 0.899;
        Result b = eval("below", below);
        assertFalse(b.pass());
        assertTrue(b.verdict().startsWith("P10 (P10-v2) FAIL") && b.verdict().contains("J1/J3B @jdbc-100K"), b.verdict());
        Opts aBelow = new Opts();
        aBelow.adapterRatio = 0.89;
        Result ab = eval("abelow", aBelow);
        assertTrue(ab.verdict().contains("A1/A1B @adapters-1M") && ab.verdict().contains("Q2/Q2B @adapters-100K"), ab.verdict());
        assertTrue(ab.text().contains("≥ 0.90 (unchanged)"));
        assertEquals("0.90", String.format(Locale.ROOT, "%.2f", P10Qualification.THRESHOLD));
    }


    @Test
    void hostEvidenceIsFormalOnlyOnTheDedicatedHost() throws Exception {
        Path d = root.resolve("he");
        Files.createDirectories(d);
        Files.writeString(d.resolve("s.txt"), dedicatedHost("start"));
        Files.writeString(d.resolve("d.txt"), dedicatedHost("during"));
        Files.writeString(d.resolve("e.txt"), dedicatedHost("end"));
        assertTrue(HostEvidence.classify(d.resolve("s.txt"), d.resolve("d.txt"), d.resolve("e.txt")).formal());
        Files.writeString(d.resolve("m.txt"), dedicatedHost("during").replace("arch: x86_64", "arch: arm64"));
        HostEvidence.Classification mac = HostEvidence.classify(d.resolve("s.txt"), d.resolve("m.txt"), d.resolve("e.txt"));
        assertFalse(mac.formal());
        assertTrue(mac.text().startsWith("SCREENING"), mac.text());
        assertFalse(HostEvidence.classify(d.resolve("s.txt"), d.resolve("absent.txt"), d.resolve("e.txt")).formal());
    }
}
