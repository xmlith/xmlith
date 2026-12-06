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

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.internal.Checkpoint;

/**
 * Child JVM of {@code BatchProcessKillTest}: runs a BATCH job and halts the process (no cleanup, no finally blocks, like
 * {@code kill -9}) at the {@code nth} occurrence of crash point {@code point} ("none" runs to the end, "slow" sleeps 2 ms
 * per batch so that the parent can kill it at a random moment).
 */
public final class BatchKillChild {
    private BatchKillChild() {
    }

    public static void main(String[] a) {
        Path in = Path.of(a[0]);
        Path out = Path.of(a[1]);
        String point = a[2];
        int nth = Integer.parseInt(a[3]);
        AtomicInteger n = new AtomicInteger();
        Checkpoint.crashHook = p -> {
            if (point.equals("slow") && p.equals("after-checkpoint")) {
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (p.equals(point) && n.incrementAndGet() == nth) {
                Runtime.getRuntime().halt(137);
            }
        };
        BatchReport r = Pipeline.runBatches(BatchCheckpointTest.E, BatchCheckpointTest.plan(), XmlSource.path(in), new FileBatchSink(out,
                "ndjson"), BatchCheckpointTest.opts(), BatchOptions.of(100, BatchOptions.sidecar(out)));
        System.exit(r.complete() ? 0 : 3);
    }
}
