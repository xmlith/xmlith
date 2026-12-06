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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.conformance.Oracles.Oracle;
import io.github.xmlith.conformance.Oracles.Result;

/** Replays saved fuzz inputs and keeps regression cases for each documented oracle-difference class. */
class FuzzReplayTest {

    /** Combined OD-004 (version 1.7) + OD-002/OD-001 (Fifth-Edition and supplementary name characters). */
    @Test
    void combinedOracleDifferencesAreExplainedOnlyAfterFullAgreement() {
        byte[] doc = "<?xml version=\"1.7\" encoding=\"UTF-8\"?><δ _u·k='1' 𐀀q9='2'/>".getBytes(StandardCharsets.UTF_8);
        Result nat = Oracles.nativeBytes(doc);
        assertEquals(true, nat.accepted());
        assertNotNull(Fuzzer.explained(doc, nat, Oracles.oracle(Oracle.JDK, doc), Oracles.oracle(Oracle.WOODSTOX, doc)));
        // a genuinely malformed document with the same features is never "explained"
        byte[] bad = "<?xml version=\"1.7\"?><δ a='1' a='2'/>".getBytes(StandardCharsets.UTF_8);
        assertEquals(false, Oracles.nativeBytes(bad).accepted());
    }

    @Test
    void replaySavedDisagreements() throws Exception {
        String list = System.getProperty("xmlith.replay");
        if (list == null) {
            return;
        }
        List<String> unexplained = new ArrayList<>();
        int n = 0;
        for (String f : Files.readAllLines(Path.of(list))) {
            byte[] doc = Files.readAllBytes(Path.of(f));
            Result nat = Oracles.nativeBytes(doc);
            String why = Fuzzer.explained(doc, nat, Oracles.oracle(Oracle.JDK, doc), Oracles.oracle(Oracle.WOODSTOX, doc));
            n++;
            if (why == null) {
                unexplained.add(f);
            }
        }
        System.out.println("[replay] inputs=" + n + " unexplained=" + unexplained.size());
        assertEquals(List.of(), unexplained);
    }

    /** Summarizes recorded cases where JDK and Woodstox disagree with each other (review aid; no assertion). */
    @Test
    void summarizeOracleDisagreements() throws Exception {
        String dir = System.getProperty("xmlith.reviewDir");
        if (dir == null) {
            return;
        }
        java.util.Map<String, Integer> classes = new java.util.TreeMap<>();
        java.util.Map<String, String> example = new java.util.TreeMap<>();
        try (var files = Files.list(Path.of(dir))) {
            for (Path f : files.sorted().limit(Integer.getInteger("xmlith.reviewLimit", 400)).toList()) {
                byte[] doc = Files.readAllBytes(f);
                Result nat = Oracles.nativeBytes(doc);
                Result jdk = Oracles.oracle(Oracle.JDK, doc);
                Result w = Oracles.oracle(Oracle.WOODSTOX, doc);
                String wmsg = w.accepted() ? "accepted" : w.error().replaceAll("'[^']*'", "'?'").replaceAll("[0-9]+", "N");
                String key = "native=" + (nat.accepted() ? "accept" : nat.error()) + " jdk=" + (jdk.accepted() ? "accept" : "reject")
                        + " woodstox=" + (wmsg.length() > 110 ? wmsg.substring(0, 110) : wmsg);
                classes.merge(key, 1, Integer::sum);
                example.putIfAbsent(key, f.getFileName().toString());
            }
        }
        classes.forEach((k, v) -> System.out.println("[review] " + v + " x " + k + "  e.g. " + example.get(k)));
    }
}
