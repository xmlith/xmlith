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
package io.github.xmlith.pipeline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;

/**
 * Real process-kill recovery: a child JVM is halted at representative crash points (and killed with
 * SIGKILL at random moments); the parent resumes from the on-disk checkpoint and staging state; the recovered output
 * equals an uninterrupted run (no lost or duplicated record, no staging leftovers, final manifest present).
 */
class BatchProcessKillTest {
    static final String[][] CASES = {{"after-source-digest", "1"}, {"before-sink-commit", "1"}, {"part-staged", "2"},
        {"part-published", "3"}, {"after-sink-commit", "4"}, {"checkpoint-temp-written", "2"}, {"checkpoint-renamed", "5"},
        {"after-checkpoint", "6"}, {"before-complete", "1"}, {"complete-staged", "1"}, {"after-complete", "1"},
        {"after-complete-checkpoint", "1"}};

    static Process child(Path in, Path out, String point, int nth) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), BatchKillChild.class.getName(), in.toString(),
                out.toString(), point, Integer.toString(nth));
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }

    static void recoverAndCompare(Path in, Path out, byte[] ref, String what) throws Exception {
        BatchReport r = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in), new FileBatchSink(out,
                "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(100, BatchOptions.sidecar(out)));
        assertTrue(r.complete(), what + ": " + r.failure());
        assertArrayEquals(ref, BatchCheckpointTest.concat(out), what + ": recovered output equals the uninterrupted run");
        assertEquals(0, BatchCheckpointTest.count(out, ".part-*.staging"), what);
        assertTrue(Files.exists(out.resolve(FileBatchSink.MANIFEST)), what);
    }

    @Test
    void haltAtCrashPointsThenRecover(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 1500);
        byte[] ref = BatchCheckpointTest.reference(in);
        List<String> results = new ArrayList<>();
        for (String[] c : CASES) {
            Path out = dir.resolve("o-" + c[0]);
            Process p = child(in, out, c[0], Integer.parseInt(c[1]));
            assertTrue(p.waitFor(120, TimeUnit.SECONDS));
            assertEquals(137, p.exitValue(), c[0] + ": the child was halted at the crash point");
            recoverAndCompare(in, out, ref, c[0] + "#" + c[1]);
            results.add(c[0] + "#" + c[1] + " -> recovered");
        }
        assertEquals(CASES.length, results.size());
        Files.write(Path.of(System.getProperty("user.dir")).resolve("target").resolve("process-kill-results.txt"), results);
    }

    @Test
    void sigkillAtRandomMomentsThenRecover(@TempDir Path dir) throws Exception {
        Path in = BatchCheckpointTest.input(dir, 6000);
        byte[] ref = BatchCheckpointTest.reference(in);
        SplittableRandom r = new SplittableRandom(4242);
        for (int k = 0; k < 4; k++) {
            Path out = dir.resolve("kill-" + k);
            Process p = child(in, out, "slow", 1);
            Thread.sleep(300 + r.nextInt(900));
            p.destroyForcibly(); // SIGKILL
            p.waitFor(30, TimeUnit.SECONDS);
            recoverAndCompare(in, out, ref, "SIGKILL #" + k + " (exit " + p.exitValue() + ")");
        }
    }
}
