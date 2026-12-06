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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.ValidationOptions;

/**
 * Timed fuzz campaigns (run with {@code -Dxmlith.fuzzSeconds=N -Dtest=PipelineFuzzTest}; skipped otherwise):
 * {@code parallel} - random feeds (invalid records, truncation, trailing content), plans, validation policies and
 * parallel configurations must equal the sequential run; {@code recovery} - random crash point, occurrence and batch
 * size, then resume, must equal the uninterrupted output.
 */
class PipelineFuzzTest {
    static long seconds() {
        return Long.getLong("xmlith.fuzzSeconds", 0);
    }

    static void report(String name, String line, List<String> failures) throws Exception {
        Path d = Path.of("target", "fuzz");
        Files.createDirectories(d);
        Files.writeString(d.resolve("timed-" + name + ".txt"), line + "\n" + String.join("\n", failures) + "\n");
        System.out.println(line);
        assertEquals(List.of(), failures);
    }

    @Test
    void parallel() throws Exception {
        Assumptions.assumeTrue(seconds() > 0);
        long seed = Long.getLong("xmlith.fuzzSeed", 6201);
        SplittableRandom r = new SplittableRandom(seed);
        TransformPlan[] plans = {ParallelTest.ND, ParallelTest.JS, ParallelTest.CSV, ParallelTest.rt().onError(OnError.REJECT_RECORD).toNdjson()};
        ValidationOptions[] vs = {null, ValidationOptions.failFast(), ValidationOptions.collect(1 + r.nextInt(5)), ValidationOptions.quarantine(3)};
        long end = System.nanoTime() + seconds() * 1_000_000_000L;
        long cases = 0;
        long records = 0;
        List<String> failures = new ArrayList<>();
        while (System.nanoTime() < end && failures.size() < 20) {
            int n = 1 + r.nextInt(r.nextBoolean() ? 50 : 1500);
            int[] bad = r.nextInt(3) == 0 ? new int[] {r.nextInt(n)} : new int[0];
            String xml = ParallelTest.feed(n, r.nextLong(), bad);
            switch (r.nextInt(6)) {
                case 0 -> xml = xml.substring(0, r.nextInt(xml.length()));
                case 1 -> xml = xml.replace("</f:feed>", "</f:feed><x/>");
                case 2 -> xml = xml.replaceFirst("id='" + r.nextInt(n) + "'", "id='z'");
                default -> {
                }
            }
            TransformPlan p = plans[r.nextInt(plans.length)];
            PipelineOptions o = r.nextBoolean() ? PipelineOptions.staged() : PipelineOptions.provisional();
            ValidationOptions v = vs[r.nextInt(vs.length)];
            if (v != null) {
                o = o.validate(ParallelTest.SCHEMA, v);
            }
            ParallelOptions po = ParallelOptions.workers(2 + r.nextInt(7)).withBatch(1 + r.nextInt(40), 64 + r.nextInt(20_000)).withCredits(
                    1024 + r.nextInt(200_000));
            ParallelTest.Run seq = ParallelTest.run(p, xml, o);
            ParallelTest.Run par = ParallelTest.run(p, xml, o.parallel(po));
            cases++;
            records += seq.report().recordsSeen();
            if (!seq.key().equals(par.key()) || !java.util.Arrays.equals(seq.out(), par.out())) {
                failures.add("case " + cases + " seed " + seed + " " + po + " " + p.format() + " " + v + ": " + seq.key() + " / " + par.key());
            }
        }
        report("parallel", "target=parallelDifferential seed=" + seed + " cases=" + cases + " records=" + records + " failures="
                + failures.size(), failures);
    }

    @Test
    void recovery() throws Exception {
        Assumptions.assumeTrue(seconds() > 0);
        long seed = Long.getLong("xmlith.fuzzSeed", 6301);
        SplittableRandom r = new SplittableRandom(seed);
        Path dir = Files.createTempDirectory("m6-recovery-fuzz");
        long end = System.nanoTime() + seconds() * 1_000_000_000L;
        long cases = 0;
        long crashed = 0;
        List<String> failures = new ArrayList<>();
        try {
            while (System.nanoTime() < end && failures.size() < 20) {
                Path in = dir.resolve("in.xml");
                Files.writeString(in, ParallelTest.feed(200 + r.nextInt(2000), r.nextLong()));
                byte[] ref = BatchCheckpointTest.reference(in);
                Path out = dir.resolve("o" + cases);
                long batch = 1 + r.nextInt(400);
                String point = BatchCheckpointTest.POINTS[r.nextInt(BatchCheckpointTest.POINTS.length)];
                int nth = 1 + r.nextInt(6);
                AtomicInteger seen = new AtomicInteger();
                Checkpoint.crashHook = x -> {
                    if (x.equals(point) && seen.incrementAndGet() == nth) {
                        throw new IllegalStateException("injected");
                    }
                };
                try {
                    BatchCheckpointTest.batches(in, out, BatchCheckpointTest.opts(), batch);
                } catch (RuntimeException e) {
                    // a crash outside the traversal
                } finally {
                    Checkpoint.crashHook = null;
                }
                if (seen.get() >= nth) {
                    crashed++;
                }
                BatchReport res = BatchCheckpointTest.batches(in, out, BatchCheckpointTest.opts(), batch);
                cases++;
                if (!res.complete() || !java.util.Arrays.equals(ref, BatchCheckpointTest.concat(out))
                        || BatchCheckpointTest.count(out, ".part-*.staging") != 0) {
                    failures.add("case " + cases + " " + point + "#" + nth + " batch " + batch + ": " + res.failure());
                }
                try (var s = Files.walk(out)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(q -> q.toFile().delete());
                }
            }
        } finally {
            try (var s = Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(q -> q.toFile().delete());
            }
        }
        report("recovery", "target=crashRecovery seed=" + seed + " cases=" + cases + " crashed=" + crashed + " failures=" + failures.size(),
                failures);
    }
}
