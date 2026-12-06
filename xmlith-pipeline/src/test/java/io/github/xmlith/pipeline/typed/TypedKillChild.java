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

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;

/** Child JVM of {@code TypedProcessKillTest}: a typed BATCH run halted (like kill -9) at the nth occurrence of a crash point. */
public final class TypedKillChild {
    private TypedKillChild() {
    }

    public static void main(String[] a) {
        Path in = Path.of(a[0]);
        Path out = Path.of(a[1]);
        String point = a[2];
        int nth = Integer.parseInt(a[3]);
        AtomicInteger n = new AtomicInteger();
        Checkpoint.crashHook = p -> {
            if (p.equals(point) && n.incrementAndGet() == nth) {
                Runtime.getRuntime().halt(137);
            }
        };
        BatchReport r = run(in, out);
        System.exit(r.complete() ? 0 : 3);
    }

    static BatchReport run(Path in, Path out) {
        return Pipeline.runTypedBatches(XmlEngine.secure(), TypedCorpus.plan(), XmlSource.path(in), TypedCorpus.schema(),
                ReferenceTypedSink.batches(out), PipelineOptions.staged(), BatchOptions.of(250, BatchOptions.sidecar(out)), TypedOptions.defaults());
    }
}
