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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The report fails closed on missing provenance, preflight, fixtures, contenders, metrics or raw data. */
class ReportCompletenessTest {

    static ReportTool.Row row(String bench, String fx, String engine, List<Double> forks, double alloc, double cpu) {
        return new ReportTool.Row(bench, fx, engine, 1_000_000, 0.01, 0.01, alloc, cpu, 1, 0, 0, forks, "ms/op", 10, 0.1);
    }

    @Test
    void missingProvenanceAndPreflightAreProblems(@TempDir Path dir) throws Exception {
        List<String> problems = new ArrayList<>();
        Map<String, String> env = Completeness.environment(dir, problems);
        Completeness.provenance(env, null, problems);
        Completeness.preflight(dir, problems);
        assertTrue(problems.contains("missing provenance file environment.txt"));
        assertTrue(problems.contains("missing correctness preflight (preflight.json)"));
    }

    @Test
    void incompleteProvenanceFieldsAndDirtyTreeAreProblems(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("environment.txt"), "git_commit: abc\ngit_dirty_files: 3\njar_sha256: x\n");
        List<String> problems = new ArrayList<>();
        Map<String, String> env = Completeness.environment(dir, problems);
        Completeness.provenance(env, null, problems);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("provenance field missing: fixture_manifest_sha256")));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("working tree was dirty")));
    }

    @Test
    void staleJarIsAProblem(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("b.jar");
        Files.writeString(jar, "binary");
        Files.writeString(dir.resolve("environment.txt"), "jar_sha256: 0000\ngit_dirty_files: 0\n");
        List<String> problems = new ArrayList<>();
        Completeness.provenance(Completeness.environment(dir, problems), jar, problems);
        assertTrue(problems.contains("benchmark jar differs from the recorded binary (stale or rebuilt jar)"));
    }

    @Test
    void failedPreflightIsAProblemAndNonValidatingContendersAreListed(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("preflight.json"), """
                {"preflightVersion": 1, "digests": [], "unreadValueValidation": [
                  {"engine": "AALTO", "mode": "structureOnly", "cases": 2, "validatesUnread": false, "acceptedMalformed": ["x"]}],
                 "passed": false}""");
        List<String> problems = new ArrayList<>();
        Map<String, List<String>> nv = Completeness.preflight(dir, problems);
        assertTrue(problems.contains("correctness preflight did not pass"));
        assertEquals(List.of("structureOnly [x]"), nv.get("AALTO"));
    }

    @Test
    void missingMetricsRawDataContendersAndFixturesAreProblems() {
        List<ReportTool.Row> rows = new ArrayList<>();
        for (String fx : ReportTool.P1_SET) {
            for (String e : List.of("NATIVE", "JDK", "WOODSTOX")) { // AALTO missing everywhere
                rows.add(row("B01RawEvents.rawEvents", fx, e, List.of(1.0, 2.0), 1, 1));
            }
        }
        rows.add(row("B01RawEvents.rawEvents", "C01-1K", "NATIVE", List.of(), Double.NaN, Double.NaN));
        List<String> problems = new ArrayList<>();
        Completeness.rows(rows, problems);
        Completeness.p1Fixtures(rows, Completeness.P1_GATE, problems);
        assertTrue(problems.contains("no raw measurement data: B01RawEvents.rawEvents/C01-1K/NATIVE"));
        assertTrue(problems.contains("missing allocation metric (gc.alloc.rate.norm): B01RawEvents.rawEvents/C01-1K/NATIVE"));
        assertTrue(problems.contains("missing CPU metric (cpu.process.ns/op): B01RawEvents.rawEvents/C01-1K/NATIVE"));
        assertEquals(ReportTool.P1_SET.size(), problems.stream().filter(p -> p.contains("missing AALTO")).count());
    }

    @Test
    void p1VerdictIsIncompleteWhenChecksFail() {
        List<ReportTool.Row> rows = new ArrayList<>();
        for (String fx : ReportTool.P1_SET) {
            for (String e : List.of("NATIVE", "JDK", "WOODSTOX", "AALTO")) {
                rows.add(row("B01RawEvents.rawEvents", fx, e, List.of(100.0, 101.0, 99.0), 1, 1));
            }
        }
        assertTrue(ReportTool.p1(rows, "B01RawEvents.rawEvents", false).contains("Screening verdict: INCOMPLETE"));
        String ok = ReportTool.p1(rows, "B01RawEvents.rawEvents", true);
        assertTrue(ok.contains("MEETS 0.80 SCREENING FLOOR"), ok);
        assertTrue(ok.contains("not a statistically derived confidence interval"));
    }

    @Test
    void bootstrapIntervalBracketsTheRatioAndNeedsTwoForks() {
        Map<String, double[]> m = new LinkedHashMap<>();
        m.put("a", new double[] {3, 100, 102, 98, 50, 51, 49});
        double[] ci = Confirmation.bootstrapGeomean(m, 2000, 1);
        assertTrue(ci[0] <= 2.0 && ci[1] >= 2.0 && ci[0] > 1.8 && ci[1] < 2.2, ci[0] + ".." + ci[1]);
        m.put("b", new double[] {1, 100, 50, 51});
        assertNull(Confirmation.bootstrapGeomean(m, 100, 1));
        double[] same = Confirmation.bootstrapGeomean(Map.of("c", new double[] {2, 10, 10, 5, 5}), 100, 1);
        assertArrayEquals(new double[] {2.0, 2.0}, same, 1e-12);
    }

    @Test
    void nativeEngineRejectsEveryMalformedUnreadCaseInEveryMode() {
        for (String mode : Preflight.MODES) {
            Preflight.MALFORMED_UNREAD.forEach((k, v) ->
                    assertTrue(Preflight.rejects("NATIVE", mode, v.getBytes(java.nio.charset.StandardCharsets.UTF_8)), k + " " + mode));
            Preflight.MALFORMED_UNREAD_BYTES.forEach((k, v) -> assertTrue(Preflight.rejects("NATIVE", mode, v), k + " " + mode));
        }
    }
}
