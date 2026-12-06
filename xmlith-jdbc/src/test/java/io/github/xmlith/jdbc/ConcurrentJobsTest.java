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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;

/**
 * Concurrency amendment: concurrent JDBC jobs on virtual threads, each owning its sink and connections, with the
 * application bounding database concurrency (a semaphore standing in for a connection pool). Every job's table equals
 * the reference; open connections never exceed the budget; no session survives; a failing job does not affect the others.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.Timeout(value = 10, unit = TimeUnit.MINUTES)
class ConcurrentJobsTest {
    private final Db db = new Db.Postgres();

    @BeforeAll
    void start() {
        db.start();
    }

    @AfterAll
    void stop() {
        db.stop();
    }

    @Test
    void concurrentJobsOnVirtualThreadsWithBoundedConnections(@TempDir Path dir) throws Exception {
        int jobs = 32;
        int runs = 4; // concurrent database runs allowed by the application
        Semaphore dbRuns = new Semaphore(runs);
        AtomicInteger open = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        ConnectionSource base = db.source("xmlith-concurrent-jobs");
        ConnectionSource counted = () -> {
            Connection c = base.open();
            peak.accumulateAndGet(open.incrementAndGet(), Math::max);
            AtomicInteger closed = new AtomicInteger();
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (p, m, a) -> {
                if (m.getName().equals("close") && closed.getAndIncrement() == 0) {
                    open.decrementAndGet();
                }
                try {
                    return m.invoke(c, a);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        };
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path bad = Support.feed(Files.createDirectory(dir.resolve("bad")), TypedCorpus.feed(TypedCorpus.ROWS).replace("</feed>", "<r id='9'>")
                .getBytes(StandardCharsets.UTF_8));
        List<String> tables = new ArrayList<>();
        List<String> markers = new ArrayList<>();
        for (int i = 0; i < jobs; i++) {
            tables.add(db.corpusTable(""));
            markers.add(db.recoveryMarkerTable());
        }
        String reference = null;
        List<Future<BatchReport>> fs = new ArrayList<>();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < jobs; i++) {
                int k = i;
                fs.add(vt.submit(() -> {
                    dbRuns.acquire();
                    try (JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(counted, tables.get(k)).dialect(JdbcDialect.POSTGRESQL)
                            .markerRecoveryBatches(markers.get(k)))) {
                        return Pipeline.runTypedBatches(Support.E, TypedCorpus.plan(), XmlSource.path(k == 7 ? bad : in), TypedCorpus.schema(),
                                sink, PipelineOptions.staged(), BatchOptions.of(2, dir.resolve("ck-" + k)), TypedOptions.defaults());
                    } finally {
                        dbRuns.release();
                    }
                }));
            }
            for (int i = 0; i < jobs; i++) {
                BatchReport r;
                try {
                    r = fs.get(i).get(5, TimeUnit.MINUTES);
                } catch (ExecutionException e) {
                    throw new AssertionError("job " + i + " threw", e.getCause());
                }
                if (i == 7) {
                    assertTrue(!r.complete(), "the malformed job fails");
                    continue;
                }
                assertTrue(r.complete(), "job " + i + ": " + r.failure());
                String got = CompatibilitySuite.readback(db, tables.get(i), TypedCorpus.schema());
                reference = reference == null ? got : reference;
                assertEquals(reference, got, "job " + i);
                assertEquals(4, db.rows(markers.get(i)));
            }
        }
        assertEquals(0, open.get(), "every connection closed");
        assertTrue(peak.get() <= 2 * runs, "peak open connections " + peak.get() + " (budget " + 2 * runs + ")");
        long sessions = db.sessions("xmlith-concurrent-jobs");
        for (int i = 0; i < 100 && sessions > 0; i++) {
            Thread.sleep(50);
            sessions = db.sessions("xmlith-concurrent-jobs");
        }
        assertEquals(0, sessions);
        Path out = Path.of(System.getProperty("user.dir"), "target", "concurrent-jobs-jdk" + Runtime.version().feature() + ".txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, jobs + " JDBC jobs on virtual threads (marker recovery, PostgreSQL), " + runs + " concurrent runs allowed: 31 tables "
                + "equal, 1 malformed job failed alone; peak open connections " + peak.get() + " (<= " + 2 * runs + "), 0 open and 0 server "
                + "sessions after\n");
        System.out.println("EVIDENCE " + Files.readString(out).trim());
    }
}
