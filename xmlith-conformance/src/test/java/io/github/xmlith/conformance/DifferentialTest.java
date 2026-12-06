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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import io.github.xmlith.conformance.Oracles.Oracle;
import io.github.xmlith.conformance.Oracles.Result;
import io.github.xmlith.testkit.Corpus;
import io.github.xmlith.testkit.FixtureGenerator;

/**
 * Differential and randomized evidence:
 * <ul>
 *   <li>10,000 seeded random valid documents: native (in-memory and random chunking) == model digest == JDK == Woodstox == Aalto</li>
 *   <li>every-byte two-way split of representative documents</li>
 *   <li>frozen corpus fixtures: native digest == manifest digest; invalid fixtures rejected</li>
 * </ul>
 */
class DifferentialTest {
    static final int RANDOM_CASES = Integer.getInteger("xmlith.randomCases", 10_000);
    static final long BASE_SEED = Long.getLong("xmlith.randomSeed", 20261127L);
    static final int[][] CHUNK_PATTERNS = {{1}, {7}, {64}, {4096}, {65536}, {1, 7, 64}, {3, 1, 2}, {13, 4096}};

    @Test
    void randomizedValidDocumentsAgreeWithModelAndAllOracles() throws Exception {
        List<String> problems = new ArrayList<>();
        Map<String, Integer> stats = new TreeMap<>();
        long bytes = 0;
        for (int i = 0; i < RANDOM_CASES; i++) {
            long seed = BASE_SEED + i;
            RandomDocs.Doc d = RandomDocs.generate(seed);
            bytes += d.bytes().length;
            Result n = Oracles.nativeBytes(d.bytes());
            check(problems, seed, "native", d.digest(), n);
            int[] chunks = CHUNK_PATTERNS[new SplittableRandom(seed).nextInt(CHUNK_PATTERNS.length)];
            check(problems, seed, "native-chunked", d.digest(), Oracles.nativeChunked(d.bytes(), chunks));
            boolean supplementaryName = containsSupplementaryNameChar(d.bytes());
            if (supplementaryName) {
                stats.merge("docs with supplementary-plane name chars", 1, Integer::sum);
            }
            int window = 8 + new SplittableRandom(~seed).nextInt(200);
            check(problems, seed, "native-window-" + window, d.digest(), Oracles.nativeWindow(d.bytes(), window, chunks));
            for (Oracle o : Oracle.values()) {
                Result r = Oracles.oracle(o, d.bytes());
                if (!r.accepted() || !r.digest().equals(d.digest())) {
                    // OD-001: JDK and Aalto reject XML 1.0 5th-edition
                    // NameStartChar/NameChar range #x10000-#xEFFFF. Only that exact situation is exempt.
                    if (supplementaryName && !r.accepted() && o != Oracle.WOODSTOX) {
                        stats.merge(o + " rejects supplementary name (OD-001)", 1, Integer::sum);
                        continue;
                    }
                    stats.merge(o + (r.accepted() ? " digest-differs" : " rejects"), 1, Integer::sum);
                    check(problems, seed, o.name(), d.digest(), r);
                }
            }
            if (problems.size() > 20) {
                break;
            }
        }
        String summary = "random valid cases=" + RANDOM_CASES + " seeds=" + BASE_SEED + ".." + (BASE_SEED + RANDOM_CASES - 1)
                + " bytes=" + bytes + " oracleDeviations=" + stats;
        writeEvidence("random-valid.txt", summary + "\n" + String.join("\n", problems));
        System.out.println(summary);
        assertEquals(List.of(), problems);
    }

    /** True if the bytes contain U+10000 (F0 90 80 80), which RandomDocs uses only in names. */
    static boolean containsSupplementaryNameChar(byte[] b) {
        for (int i = 0; i + 3 < b.length; i++) {
            if (b[i] == (byte) 0xF0 && b[i + 1] == (byte) 0x90 && b[i + 2] == (byte) 0x80 && b[i + 3] == (byte) 0x80) {
                return true;
            }
        }
        return false;
    }

    private static void check(List<String> problems, long seed, String who, String expected, Result r) {
        if (!r.accepted()) {
            problems.add("seed " + seed + " " + who + " rejected: " + r.error());
        } else if (!r.digest().equals(expected)) {
            problems.add("seed " + seed + " " + who + " digest differs from model");
        }
    }

    /** Representative documents covering every token type and boundary-sensitive sequence. */
    static final List<String> REPRESENTATIVE = List.of(
            "﻿<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n<!--c--><?pi d?>\n<r xmlns='u' xmlns:p=\"v\" p:a='1&amp;2&#x9;&#10;é' b=\"x\r\ny\">"
                    + "t&lt;&#x1F600;é\r\n日本<![CDATA[c]]x]]><!-- é - x --><?t a?b?><p:e/><e2 >𝄞</e2 ></r>\r\n<!--z-->",
            "<a>]]&gt;]] >&#93;]>&#13;\r\r\n\n</a>",
            "<?xml version='1.0'?><a b='&quot;&apos;' c=\"'\" d='\"'><b:c xmlns:b='urn:x?a=1&amp;b=2'><b:d b:e='f'/></b:c></a>");

    @Test
    void everyByteTwoWaySplit() {
        int splits = 0;
        for (String s : REPRESENTATIVE) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            Result ref = Oracles.nativeBytes(b);
            assertTrue(ref.accepted(), ref.error());
            assertEquals(ref.digest(), Oracles.oracle(Oracle.WOODSTOX, b).digest());
            for (int k = 1; k < b.length; k++) {
                assertEquals(ref, Oracles.nativeChunked(b, k, b.length), "split at " + k);
                assertEquals(ref, Oracles.nativeChunked(b, k, 1, b.length), "split at " + k + "+1");
                splits += 2;
            }
            assertEquals(ref, Oracles.nativeChunked(b, 1));
        }
        writeEvidence("every-byte-split.txt", "representative docs=" + REPRESENTATIVE.size() + " split cases=" + splits);
    }

    @Test
    void everyByteSplitOfInvalidDocumentsGivesTheSameError() {
        String[] bad = {"<a>x]]>y</a>", "<a>&#xD800;</a>", "<a b='1' b='2'/>", "<a>é￾</a>", "<a></a >x", "<a><!-- -- --></a>"};
        for (String s : bad) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            Result ref = Oracles.nativeBytes(b);
            assertTrue(!ref.accepted(), s);
            for (int k = 1; k < b.length; k++) {
                assertEquals(ref, Oracles.nativeChunked(b, k, b.length), s + " split at " + k);
            }
        }
    }

    @Test
    void frozenCorpusFixtures() throws Exception {
        Map<String, Corpus.Entry> manifest = Corpus.readManifest(Corpus.manifestPath());
        for (Corpus.Def def : Corpus.VALID) {
            if (def.targetBytes() > 20L * 1024 * 1024) {
                continue; // 100 MiB fixtures are verified by the benchmark setup (Digests) and the macro harness
            }
            byte[] b = FixtureGenerator.generateBytes(def.shape(), def.seed(), def.targetBytes());
            assertEquals(manifest.get(def.id()).sha256(), io.github.xmlith.testkit.CorpusTool.sha256(b), def.id());
            assertEquals(manifest.get(def.id()).canonicalDigest(), Oracles.nativeBytes(b).digest(), def.id());
            assertEquals(manifest.get(def.id()).canonicalDigest(), Oracles.nativeChunked(b, 4093, 65536).digest(), def.id());
        }
        for (Corpus.InvalidDef def : Corpus.INVALID) {
            Result r = Oracles.nativeBytes(Corpus.invalidBytes(def));
            assertTrue(!r.accepted(), def.id());
        }
    }

    static void writeEvidence(String name, String text) {
        try {
            Path out = Corpus.repoRoot().resolve("xmlith-conformance/target/conformance");
            Files.createDirectories(out);
            Files.writeString(out.resolve(name), text + "\n");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
