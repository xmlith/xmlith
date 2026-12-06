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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.testkit.Corpus;
import io.github.xmlith.testkit.MiniJson;

/** Fail-closed completeness and provenance checks for {@link ReportTool}. */
final class Completeness {
    private Completeness() {
    }

    static final List<String> REQUIRED_ENV = List.of("git_commit", "git_dirty_files", "jar_sha256", "fixture_manifest_sha256",
            "java", "jvm_flags", "competitors", "backend", "command", "host_class");

    static Map<String, String> environment(Path out, List<String> problems) throws Exception {
        Map<String, String> env = new LinkedHashMap<>();
        Path f = out.resolve("environment.txt");
        if (!Files.exists(f)) {
            problems.add("missing provenance file environment.txt");
            return env;
        }
        for (String line : Files.readAllLines(f)) {
            int c = line.indexOf(": ");
            if (c > 0) {
                env.putIfAbsent(line.substring(0, c), line.substring(c + 2));
            }
        }
        for (String k : REQUIRED_ENV) {
            if (!env.containsKey(k) || env.get(k).isBlank()) {
                problems.add("provenance field missing: " + k);
            }
        }
        return env;
    }

    static void provenance(Map<String, String> env, Path jar, List<String> problems) throws Exception {
        String manifestSha = sha256(Files.readAllBytes(Corpus.manifestPath()));
        if (env.containsKey("fixture_manifest_sha256") && !manifestSha.equals(env.get("fixture_manifest_sha256"))) {
            problems.add("fixture manifest changed since the run (" + env.get("fixture_manifest_sha256") + " != " + manifestSha + ")");
        }
        if (jar != null && env.containsKey("jar_sha256")) {
            String sha = sha256(Files.readAllBytes(jar));
            if (!sha.equals(env.get("jar_sha256"))) {
                problems.add("benchmark jar differs from the recorded binary (stale or rebuilt jar)");
            }
        }
        if (env.containsKey("git_dirty_files") && !"0".equals(env.get("git_dirty_files"))) {
            problems.add("working tree was dirty (" + env.get("git_dirty_files") + " files): result cannot qualify");
        }
    }

    /** Returns engine -> modes in which it accepted malformed unread values. */
    @SuppressWarnings("unchecked")
    static Map<String, List<String>> preflight(Path out, List<String> problems) throws Exception {
        Map<String, List<String>> nonValidating = new LinkedHashMap<>();
        Path f = out.resolve("preflight.json");
        if (!Files.exists(f)) {
            problems.add("missing correctness preflight (preflight.json)");
            return nonValidating;
        }
        Map<String, Object> pf = (Map<String, Object>) MiniJson.parse(Files.readString(f));
        if (!Boolean.TRUE.equals(pf.get("passed"))) {
            problems.add("correctness preflight did not pass");
        }
        for (Object o : (List<Object>) pf.get("unreadValueValidation")) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (!Boolean.TRUE.equals(m.get("validatesUnread"))) {
                nonValidating.computeIfAbsent((String) m.get("engine"), k -> new ArrayList<>())
                        .add(m.get("mode") + " " + m.get("acceptedMalformed"));
            }
        }
        return nonValidating;
    }

    static void rows(List<ReportTool.Row> rows, List<String> problems) {
        if (rows.isEmpty()) {
            problems.add("no benchmark rows");
        }
        for (ReportTool.Row r : rows) {
            String id = r.benchmark() + "/" + r.fixture() + "/" + r.engine();
            if (r.forkMibps().isEmpty()) {
                problems.add("no raw measurement data: " + id);
            }
            if (!Double.isFinite(r.secondsPerOp()) || r.secondsPerOp() <= 0) {
                problems.add("invalid score: " + id);
            }
            if (Double.isNaN(r.allocPerOp())) {
                problems.add("missing allocation metric (gc.alloc.rate.norm): " + id);
            }
            if (Double.isNaN(r.cpuNsPerOp())) {
                problems.add("missing CPU metric (cpu.process.ns/op): " + id);
            }
        }
    }

    /** The P1 gate benchmark needs every frozen fixture; informational ones need every engine on each fixture they ran. */
    static final String P1_GATE = "B01RawEvents.rawEvents";

    static void p1Fixtures(List<ReportTool.Row> rows, String benchmark, List<String> problems) {
        List<String> fixtures = benchmark.equals(P1_GATE) ? ReportTool.P1_SET
                : rows.stream().filter(r -> r.benchmark().equals(benchmark)).map(ReportTool.Row::fixture).distinct().toList();
        for (String fx : fixtures) {
            for (String e : concat("NATIVE", ReportTool.CONTENDERS)) {
                boolean present = rows.stream().anyMatch(r -> r.benchmark().equals(benchmark) && fx.equals(r.fixture())
                        && e.equals(r.engine()));
                if (!present) {
                    problems.add(benchmark + ": missing " + e + " on fixture " + fx);
                }
            }
        }
    }

    private static List<String> concat(String a, List<String> b) {
        List<String> l = new ArrayList<>(List.of(a));
        l.addAll(b);
        return l;
    }

    static String header(Map<String, String> env, Map<String, List<String>> nonValidating, List<String> problems) {
        StringBuilder sb = new StringBuilder("# Benchmark report\n\n");
        sb.append("Report status: ").append(problems.isEmpty() ? "COMPLETE" : "**INCOMPLETE — fails closed; no verdict may be taken from it**")
                .append("  \nHost class: ").append(env.getOrDefault("host_class", "unknown"))
                .append("  \nScreening suitability: ").append(env.getOrDefault("screening_suitability", "unknown"))
                .append("  \nCommit: `").append(env.getOrDefault("git_commit", "?")).append("` (dirty files: ")
                .append(env.getOrDefault("git_dirty_files", "?")).append(")  \nJar SHA-256: `")
                .append(env.getOrDefault("jar_sha256", "?")).append("`  \nBackend: ").append(env.getOrDefault("backend", "?"))
                .append("\n\n");
        if (!problems.isEmpty()) {
            sb.append("Problems:\n\n");
            problems.forEach(p -> sb.append("- ").append(p).append('\n'));
            sb.append('\n');
        }
        if (!nonValidating.isEmpty()) {
            sb.append("Preflight: contenders accepting malformed values (comparisons in these modes are against a provider that ")
                    .append("does less validation; they are kept as references, which is conservative for the native engine):\n\n");
            nonValidating.forEach((k, v) -> sb.append("- ").append(k).append(": ").append(v).append('\n'));
            sb.append('\n');
        }
        return sb.toString();
    }

    static String sha256(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
}
