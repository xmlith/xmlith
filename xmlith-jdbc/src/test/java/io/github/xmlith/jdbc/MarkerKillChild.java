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
package io.github.xmlith.jdbc;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;

/**
 * Child JVM of {@code MarkerRecoveryTest}: a database-marker recovery run halted like kill -9 at the nth occurrence
 * of a crash point ({@code none}: run to completion; the parent may destroy the process at a random time).
 * Args: url user password table marker input checkpointDir point nth.
 */
public final class MarkerKillChild {
    private MarkerKillChild() {
    }

    static final int BATCH = 2;

    public static void main(String[] a) {
        String point = a[7];
        int nth = Integer.parseInt(a[8]);
        AtomicInteger n = new AtomicInteger();
        Checkpoint.crashHook = p -> {
            if (p.equals(point) && n.incrementAndGet() == nth) {
                Runtime.getRuntime().halt(137);
            }
        };
        ConnectionSource src = () -> {
            Properties p = new Properties();
            p.setProperty("user", a[1]);
            p.setProperty("password", a[2]);
            p.setProperty("ApplicationName", "xmlith-kill-child");
            return DriverManager.getConnection(a[0], p);
        };
        BatchReport r = run(src, a[3], a[4], Path.of(a[5]), Path.of(a[6]));
        System.exit(r.complete() ? 0 : 3);
    }

    static BatchReport run(ConnectionSource src, String table, String marker, Path in, Path ck) {
        try (JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).dialect(JdbcDialect.POSTGRESQL).markerRecoveryBatches(marker))) {
            return Pipeline.runTypedBatches(Support.E, TypedCorpus.plan(), XmlSource.path(in), TypedCorpus.schema(), sink,
                    PipelineOptions.staged(), BatchOptions.of(BATCH, ck), TypedOptions.defaults());
        }
    }
}
