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
package io.github.xmlith.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.Corpus;
import io.github.xmlith.testkit.NativeEvents;

/**
 * Executes every classified W3C case and asserts the frozen expectations of docs/reference/feature-matrix.md.
 * Writes docs-ready results to target/conformance/. Skipped (reported as NOT_RUN) only when the suite has
 * not been fetched.
 */
class W3cConformanceTest {
    static final XmlEngine ENGINE = XmlEngine.secure();

    record Outcome(W3cSuite.Case c, boolean accepted, XmlErrorCode code, String verdict, String detail) {
    }

    static Outcome run(W3cSuite.Case c) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(c.file());
        } catch (Exception e) {
            return new Outcome(c, false, null, "ERROR", "cannot read: " + e);
        }
        XmlErrorCode code = null;
        String digest = null;
        try (XmlCursor cur = ENGINE.open(XmlSource.bytes(bytes))) {
            CanonicalDigest d = new CanonicalDigest(CanonicalDigest.Mode.NO_COMMENTS_PIS, 0);
            NativeEvents.pump(cur, d);
            digest = d.hex();
        } catch (XmlException e) {
            code = e.code();
        } catch (RuntimeException e) {
            return new Outcome(c, false, null, "FAIL", "unexpected exception " + e);
        }
        boolean accepted = code == null;
        String type = c.type();
        boolean wellFormedExpected = type.equals("valid") || type.equals("invalid");
        String verdict;
        String detail = "";
        switch (c.category()) {
            case APPLICABLE -> {
                if (wellFormedExpected && !accepted) {
                    verdict = "FAIL";
                    detail = "rejected well-formed document: " + code;
                } else if (!wellFormedExpected && accepted) {
                    verdict = "FAIL";
                    detail = "accepted not-well-formed document";
                } else {
                    verdict = "PASS";
                    if (accepted && c.outputFile() != null && Files.exists(c.outputFile())) {
                        String outDigest = canonicalOutputDigest(c.outputFile());
                        if (outDigest == null) {
                            detail = "canonical output not parseable under profile (not compared)";
                        } else if (!outDigest.equals(digest)) {
                            verdict = "FAIL";
                            detail = "event digest differs from canonical OUTPUT";
                        } else {
                            detail = "matches canonical OUTPUT";
                        }
                    }
                }
            }
            case PROHIBITED_DOCTYPE -> {
                if (accepted) {
                    verdict = "FAIL";
                    detail = "DOCTYPE document accepted";
                } else if (wellFormedExpected && code != XmlErrorCode.DOCTYPE_PROHIBITED) {
                    verdict = "FAIL";
                    detail = "expected DOCTYPE_PROHIBITED, got " + code;
                } else {
                    verdict = "PASS";
                }
            }
            case OUT_OF_PROFILE_ENCODING -> {
                verdict = accepted ? "FAIL" : "PASS";
                detail = accepted ? "non-UTF-8 document accepted" : String.valueOf(code);
            }
            case OUT_OF_PROFILE_XML11 -> {
                boolean declares11 = declaresVersion11(bytes);
                if (declares11) {
                    verdict = code == XmlErrorCode.UNSUPPORTED_XML_VERSION ? "PASS" : "FAIL";
                    detail = "declares 1.1 -> " + code;
                } else {
                    verdict = "RECORDED";
                    detail = accepted ? "accepted" : String.valueOf(code);
                }
            }
            default -> {
                verdict = "RECORDED";
                detail = accepted ? "accepted" : String.valueOf(code);
            }
        }
        return new Outcome(c, accepted, code, verdict, detail);
    }

    static boolean declaresVersion11(byte[] b) {
        String head = new String(b, 0, Math.min(b.length, 100), java.nio.charset.StandardCharsets.ISO_8859_1);
        return head.startsWith("<?xml") && (head.contains("version=\"1.1\"") || head.contains("version='1.1'"));
    }

    static String canonicalOutputDigest(Path out) {
        try (XmlCursor cur = ENGINE.open(XmlSource.path(out))) {
            CanonicalDigest d = new CanonicalDigest(CanonicalDigest.Mode.NO_COMMENTS_PIS, 0);
            NativeEvents.pump(cur, d);
            return d.hex();
        } catch (XmlException e) {
            return null;
        }
    }

    @Test
    void w3cSuite() throws Exception {
        Path repo = Corpus.repoRoot();
        Path root = W3cSuite.root(repo);
        assumeTrue(Files.isDirectory(root), "W3C suite not fetched (tools/fetch-w3c-suite.sh): conformance NOT_RUN");
        List<W3cSuite.Case> cases = W3cSuite.load(root);
        List<Outcome> outcomes = new ArrayList<>();
        for (W3cSuite.Case c : cases) {
            outcomes.add(run(c));
        }
        Map<W3cSuite.Category, Map<String, Integer>> table = new EnumMap<>(W3cSuite.Category.class);
        List<Outcome> failures = new ArrayList<>();
        int compared = 0;
        for (Outcome o : outcomes) {
            table.computeIfAbsent(o.c().category(), k -> new TreeMap<>()).merge(o.verdict(), 1, Integer::sum);
            if (o.verdict().equals("FAIL") || o.verdict().equals("ERROR")) {
                failures.add(o);
            }
            if (o.detail().equals("matches canonical OUTPUT")) {
                compared++;
            }
        }
        StringBuilder md = new StringBuilder("# W3C conformance results (SECURE_XML10, native engine)\n\n");
        md.append("Suite: xmlts20130923, cases: ").append(cases.size()).append(". Classification: w3c-classification.csv.\n\n");
        md.append("| category | PASS | FAIL | RECORDED (not asserted) | total |\n|---|---:|---:|---:|---:|\n");
        for (var e : table.entrySet()) {
            Map<String, Integer> v = e.getValue();
            int total = v.values().stream().mapToInt(Integer::intValue).sum();
            md.append("| ").append(e.getKey()).append(" | ").append(v.getOrDefault("PASS", 0)).append(" | ")
                    .append(v.getOrDefault("FAIL", 0) + v.getOrDefault("ERROR", 0)).append(" | ")
                    .append(v.getOrDefault("RECORDED", 0)).append(" | ").append(total).append(" |\n");
        }
        md.append("\nAPPLICABLE valid cases additionally matched against their canonical OUTPUT file: ").append(compared).append("\n");
        md.append("\n## Failures\n\n");
        if (failures.isEmpty()) {
            md.append("None.\n");
        }
        for (Outcome o : failures) {
            md.append("- ").append(o.c().id()).append(" (").append(o.c().type()).append(", ").append(o.c().category()).append("): ")
                    .append(o.detail()).append('\n');
        }
        md.append("\n## Recorded outcomes of non-asserted categories\n\n| category | accepted | rejected |\n|---|---:|---:|\n");
        Map<W3cSuite.Category, int[]> rec = new EnumMap<>(W3cSuite.Category.class);
        for (Outcome o : outcomes) {
            if (o.verdict().equals("RECORDED")) {
                rec.computeIfAbsent(o.c().category(), k -> new int[2])[o.accepted() ? 0 : 1]++;
            }
        }
        rec.forEach((k, v) -> md.append("| ").append(k).append(" | ").append(v[0]).append(" | ").append(v[1]).append(" |\n"));
        StringBuilder csv = new StringBuilder("id,type,category,verdict,accepted,code,detail\n");
        for (Outcome o : outcomes) {
            csv.append(o.c().id()).append(',').append(o.c().type()).append(',').append(o.c().category()).append(',')
                    .append(o.verdict()).append(',').append(o.accepted()).append(',').append(o.code() == null ? "" : o.code())
                    .append(',').append(ClassifyTool.csv(o.detail())).append('\n');
        }
        Path out = repo.resolve("xmlith-conformance/target/conformance");
        Files.createDirectories(out);
        Files.writeString(out.resolve("w3c-results.md"), md.toString());
        Files.writeString(out.resolve("w3c-results.csv"), csv.toString());
        System.out.println(md);
        assertEquals(List.of(), failures.stream().map(o -> o.c().id() + ": " + o.detail()).toList());
    }
}
