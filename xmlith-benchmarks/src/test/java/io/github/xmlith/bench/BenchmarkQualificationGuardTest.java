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

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.testkit.Corpus;

/**
 * The report tools never qualify or confirm from insufficient runs (a single quick run, duplicated runs, quick runs).
 * The tools run in a child JVM because their {@code main} methods call {@code System.exit}.
 */
class BenchmarkQualificationGuardTest {
    static final String SETTINGS_QUICK = "\"mode\": \"avgt\", \"threads\": 1, \"forks\": 2, \"jvmArgs\": [], \"warmupIterations\": 2,"
            + " \"warmupTime\": \"1 s\", \"measurementIterations\": 3, \"measurementTime\": \"1 s\",";

    static String entry(String bench, String fx, String engine, double us, double alloc) {
        return String.format(Locale.ROOT, """
                {"benchmark": "io.github.xmlith.bench.%s", %s "params": {"fixture": "%s", "engine": "%s"},
                 "primaryMetric": {"score": %f, "scoreError": %f, "scoreUnit": "us/op",
                   "rawData": [[%f, %f, %f], [%f, %f, %f]]},
                 "secondaryMetrics": {"gc.alloc.rate.norm": {"score": %f}, "cpu.process.ns/op": {"score": %f},
                   "cpu.process.utilization": {"score": 1.0}, "gc.count": {"score": 1}, "gc.time": {"score": 1}}}""",
                bench, SETTINGS_QUICK, fx, engine, us, us * 0.002, us, us * 1.001, us * 0.999, us * 1.0005, us * 0.9995, us, alloc, us * 1000);
    }

    static String env(Path jar, String command) throws Exception {
        return "git_commit: abc\ngit_dirty_files: 0\njar_sha256: " + Completeness.sha256(Files.readAllBytes(jar))
                + "\nfixture_manifest_sha256: " + Completeness.sha256(Files.readAllBytes(Corpus.manifestPath()))
                + "\njava: 21\njvm_flags: -\ncompetitors: -\nbackend: scalar\nmode: quick\ncommand: " + command
                + "\nhost_class: DEDICATED\nscreening_suitability: SUITABLE\n";
    }

    static int java(Path cwd, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dxmlith.repoRoot=" + Corpus.repoRoot(), "-cp", System.getProperty("java.class.path")));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(cwd.toFile()).redirectErrorStream(true)
                .redirectOutput(cwd.resolve("child.log").toFile()).start();
        return p.waitFor();
    }

    static Path jar(Path root) throws Exception {
        Path jar = root.resolve("xmlith-benchmarks/target/benchmarks.jar");
        Files.createDirectories(jar.getParent());
        Files.writeString(jar, "jar");
        return jar;
    }

    /** One quick-mode run (2 forks × 3 × 1 s) on a host merely declared DEDICATED was reported "P3 PASS (confirmed ...)". */
    @Test
    void singleQuickRunMustNotQualifyP3(@TempDir Path root) throws Exception {
        Path jar = jar(root);
        Path out = root.resolve("out");
        Path run = out.resolve("run1");
        Files.createDirectories(run);
        Files.writeString(out.resolve("environment.txt"), env(jar, "x"));
        Files.writeString(out.resolve("preflight-p3.json"), "{\"equivalence\": [], \"malformed\": [], \"passed\": true}");
        Files.writeString(run.resolve("order.txt"), "requested: JDK,WOODSTOX,AALTO,NATIVE\nstarted JDK: 1\nstarted WOODSTOX: 2\n"
                + "started AALTO: 3\nstarted NATIVE: 4\n");
        double[][] spec = {{300, 350, 4e6}, {200, 230, 3.6e6}, {150, 190, 13e6}, {90, 180, 0.3e6}};
        String[] engines = {"JDK", "WOODSTOX", "AALTO", "NATIVE"};
        for (int k = 0; k < engines.length; k++) {
            String e = engines[k];
            List<String> l = new ArrayList<>();
            for (String fx : List.of("C03-10M", "C03-100M")) {
                double sc = fx.equals("C03-100M") ? 10 : 1;
                if (e.equals("NATIVE")) {
                    for (String b : List.of("project3of20", "project3of20NoPushdown", "project3of20ViaStaxAdapter")) {
                        l.add(entry("B03ProjectNative." + b, fx, e, spec[k][0] * sc, spec[k][2] * sc));
                    }
                    l.add(entry("B03ProjectNative.project20of20", fx, e, spec[k][1] * sc, spec[k][2] * sc));
                } else {
                    l.add(entry("B03Project.project3of20", fx, e, spec[k][0] * sc, spec[k][2] * sc));
                    l.add(entry("B03Project.project20of20", fx, e, spec[k][1] * sc, spec[k][2] * sc));
                }
            }
            Files.writeString(run.resolve("jmh-" + e + ".json"), "[" + String.join(",", l) + "]");
            Files.writeString(run.resolve("jmh-" + e + ".log"), "# Parameters: (engine = " + e + ", fixture = C03-10M)\n");
        }
        java(root, "io.github.xmlith.bench.P3Report", out.toString(), run.toString());
        String verdict = Files.readString(out.resolve("p3-verdict.txt"));
        assertFalse(verdict.startsWith("P3 PASS"), "a single quick run must not qualify: " + verdict);
    }

    static Path p1Run(Path root, String name, String order) throws Exception {
        Path jar = root.resolve("xmlith-benchmarks/target/benchmarks.jar");
        Path d = root.resolve(name);
        Files.createDirectories(d);
        Files.writeString(d.resolve("environment.txt"), env(jar, "java -jar b.jar B01RawEvents.rawEvents -p engine=" + order));
        Files.writeString(d.resolve("preflight.json"), "{\"passed\": true, \"unreadValueValidation\": []}");
        List<String> l = new ArrayList<>();
        StringBuilder log = new StringBuilder();
        for (String e : order.split(",")) {
            for (String fx : ReportTool.P1_SET) {
                double us = switch (e) {
                    case "JDK" -> 300;
                    case "WOODSTOX" -> 200;
                    case "AALTO" -> 150;
                    default -> 120;
                } * (1 + name.length() * 1e-6);
                l.add(entry("B01RawEvents.rawEvents", fx, e, us, 1e5));
                log.append("# Parameters: (engine = ").append(e).append(", fixture = ").append(fx).append(")\n");
            }
        }
        Files.writeString(d.resolve("jmh.json"), "[" + String.join(",", l) + "]");
        Files.writeString(d.resolve("jmh.log"), log.toString());
        return d;
    }

    /** The same run directory given three times was CONFIRMED. */
    @Test
    void duplicatedRunMustNotConfirmP1(@TempDir Path root) throws Exception {
        jar(root);
        Path d = p1Run(root, "r1", "JDK,WOODSTOX,AALTO,NATIVE");
        Path summary = root.resolve("summary.md");
        java(root, "io.github.xmlith.bench.ConfirmTool", "1.05", summary.toString(), d.toString(), d.toString(), d.toString());
        String s = Files.readString(summary);
        assertFalse(s.contains("**CONFIRMED"), "one run counted three times must not confirm:\n" + s);
    }

    /** Three rotated quick (1-fork, 1 s) runs were CONFIRMED although their settings are not the frozen protocol. */
    @Test
    void quickRunsMustNotConfirmP1(@TempDir Path root) throws Exception {
        jar(root);
        Path a = p1Run(root, "r1", "JDK,WOODSTOX,AALTO,NATIVE");
        Path b = p1Run(root, "r22", "NATIVE,JDK,WOODSTOX,AALTO");
        Path c = p1Run(root, "r333", "AALTO,NATIVE,JDK,WOODSTOX");
        Path summary = root.resolve("summary.md");
        java(root, "io.github.xmlith.bench.ConfirmTool", "1.05", summary.toString(), a.toString(), b.toString(), c.toString());
        String s = Files.readString(summary);
        assertFalse(s.contains("**CONFIRMED"), "quick runs must not confirm:\n" + s);
        assertFalse(new File(root.toFile(), "unused").exists());
    }
}
