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
package io.github.xmlith.pipeline.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.FileBatchSink;

/**
 * Real process kills of typed BATCH runs: a child JVM is halted at every crash point (before/after the
 * sink commit, inside the part publication, around the checkpoint write, during completion); the resumed run must
 * produce output identical to the uninterrupted run, with no lost or duplicated row.
 */
class TypedProcessKillTest {
    static final String[][] CASES = {{"before-sink-commit", "2"}, {"part-staged", "3"}, {"part-published", "2"}, {"after-sink-commit", "4"},
        {"checkpoint-temp-written", "3"}, {"checkpoint-renamed", "2"}, {"after-checkpoint", "5"}, {"before-complete", "1"},
        {"complete-staged", "1"}, {"after-complete", "1"}, {"after-complete-checkpoint", "1"}};

    static String content(Path out) throws Exception {
        StringBuilder b = new StringBuilder();
        try (Stream<Path> s = Files.list(out)) {
            for (Path p : s.filter(p -> p.getFileName().toString().startsWith("part-")).sorted().toList()) {
                b.append(Files.readString(p));
            }
        }
        return b.toString();
    }

    @Test
    void haltAtEveryCrashPointThenRecover(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("c10.xml");
        TypedFeedGenerator.generate(in, 2000);
        Path refOut = dir.resolve("ref");
        BatchReport ref = TypedKillChild.run(in, refOut);
        assertTrue(ref.complete(), String.valueOf(ref.failure()));
        String expected = content(refOut);
        List<String> results = new ArrayList<>();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        for (String[] c : CASES) {
            Path out = dir.resolve("o-" + c[0]);
            Process p = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), TypedKillChild.class.getName(), in.toString(),
                    out.toString(), c[0], c[1]).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            assertTrue(p.waitFor(120, TimeUnit.SECONDS));
            assertEquals(137, p.exitValue(), c[0] + ": halted at the crash point");
            BatchReport r = TypedKillChild.run(in, out);
            assertTrue(r.complete(), c[0] + ": " + r.failure());
            assertEquals(expected, content(out), c[0] + ": recovered output equals the uninterrupted run");
            assertTrue(Files.exists(out.resolve(FileBatchSink.MANIFEST)));
            results.add(c[0] + "#" + c[1] + " -> recovered (" + r.batchesSkipped() + " verified, " + r.batchesCommitted() + " committed, "
                    + r.batchesReconciled() + " reconciled)");
        }
        Path target = Path.of(System.getProperty("user.dir")).resolve("target");
        Files.write(target.resolve("typed-process-kill-results.txt"), results);
        assertEquals(CASES.length, results.size());
    }
}
