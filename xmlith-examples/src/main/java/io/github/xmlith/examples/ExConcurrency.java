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
package io.github.xmlith.examples;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.h2.jdbcx.JdbcDataSource;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.examples.model.Book;
import io.github.xmlith.jdbc.JdbcDialect;
import io.github.xmlith.jdbc.JdbcOptions;
import io.github.xmlith.jdbc.JdbcTypedSink;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Concurrency examples (Concurrency amendment, `docs/operations/thread-safety.md`). Xmlith manages its internal execution;
 * the application manages its own concurrency. Shared: the immutable {@link XmlEngine}, compiled plans, binders and
 * schemas. Per task: cursors, sessions, writers, sinks, run controls and JDBC sinks (each owns its connection).
 */
public final class ExConcurrency {
    private ExConcurrency() {
    }

    /** Shared, immutable, thread-safe: create once per application. */
    static final XmlEngine ENGINE = XmlEngine.secure();
    static final XmlBinder BINDER = XmlBinder.of(ENGINE, CodecRegistry.load(ExConcurrency.class.getClassLoader()));
    static final TransformPlan ORDERS = Transform.records("/orders/o", Namespaces.none()).required("id", "@id", FieldType.LONG)
            .field("amount", "amount", FieldType.DECIMAL).toNdjson();

    static byte[] orders(int n, int seed) {
        StringBuilder b = new StringBuilder("<orders>");
        for (int i = 0; i < n; i++) {
            b.append("<o id='").append(seed * 100_000L + i).append("'><amount>").append(i % 1000).append(".25</amount></o>");
        }
        return b.append("</orders>").toString().getBytes(StandardCharsets.UTF_8);
    }

    /** A: ordinary synchronous parsing and binding on the calling thread (no worker threads are created). */
    public static String a() {
        Book book = BINDER.read(XmlSource.bytes("<book id='1'><title>T</title><price>1.25</price></book>".getBytes(StandardCharsets.UTF_8)),
                Book.class);
        return "A book=" + book;
    }

    /**
     * B: Xmlith-managed parallel processing of one large document with an explicit worker count. Xmlith creates exactly
     * {@code workers} platform threads for this run, bounds queues and memory, keeps document order and joins every worker
     * before returning (also on failure or cancellation).
     */
    public static String b() {
        byte[] large = orders(50_000, 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TransformReport r = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(large), OutputTarget.stream(out), PipelineOptions.provisional()
                .parallel(ParallelOptions.workers(4)));
        if (!r.committed()) {
            throw r.failure();
        }
        return "B parallel(4) records=" + r.emitted() + " bytes=" + out.size();
    }

    /**
     * C: consumer-managed virtual threads calling the ordinary synchronous API. Each task owns its input, output and
     * run state; task failures propagate through {@link Future#get}.
     */
    public static String c() throws Exception {
        List<Future<Long>> fs = new ArrayList<>();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 32; i++) {
                byte[] doc = orders(500, i);
                fs.add(vt.submit(() -> {
                    TransformReport r = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(doc), OutputTarget.stream(new ByteArrayOutputStream()),
                            PipelineOptions.staged());
                    if (!r.committed()) {
                        throw r.failure();
                    }
                    return r.emitted();
                }));
            }
            long total = 0;
            for (Future<Long> f : fs) {
                total += f.get(); // ExecutionException carries a task's failure
            }
            return "C virtual threads=32 records=" + total;
        }
    }

    /**
     * D: many independent documents with bounded application-level concurrency: at most {@code permits} documents in
     * flight (bounding parser workspaces and output buffers), each processed sequentially; cancellation reaches every
     * running document through its own {@link RunControl}.
     */
    public static String d() throws Exception {
        Semaphore inFlight = new Semaphore(8);
        List<RunControl> controls = new ArrayList<>();
        List<Future<Long>> fs = new ArrayList<>();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 128; i++) {
                byte[] doc = orders(200, i);
                RunControl control = new RunControl();
                controls.add(control);
                fs.add(vt.submit(() -> {
                    inFlight.acquire();
                    try {
                        TransformReport r = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(doc), OutputTarget.stream(new ByteArrayOutputStream()),
                                PipelineOptions.staged().withControl(control));
                        if (!r.committed()) {
                            throw r.failure();
                        }
                        return r.emitted();
                    } finally {
                        inFlight.release();
                    }
                }));
            }
            long total = 0;
            try {
                for (Future<Long> f : fs) {
                    total += f.get(5, TimeUnit.MINUTES);
                }
            } catch (Exception e) {
                controls.forEach(RunControl::cancel); // one failure: stop the others cooperatively
                throw e;
            }
            return "D documents=128 in-flight<=8 records=" + total;
        }
    }

    /**
     * E: configuration for concurrent database loads. Each JDBC run owns one connection (plus a short-lived one for
     * marker reads), so the number of concurrent runs is bounded by the connection budget; per-run memory is bounded by
     * {@link TypedOptions#maxMemoryBytes()} and the transaction size by {@code batchRecords}. Total memory and CPU are the
     * sums over concurrent runs: Xmlith limits are per execution, not process-wide.
     */
    public static String e(java.nio.file.Path dir) throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:xmlith-exconcurrency;DB_CLOSE_DELAY=-1");
        int jobs = 6;
        int connectionBudget = 4;
        Semaphore dbRuns = new Semaphore(connectionBudget / 2); // each run: 1 connection + 1 transient for marker reads
        TransformPlan sink = Transform.records("/orders/o", Namespaces.none()).required("id", "@id", FieldType.LONG)
                .field("amount", "amount", FieldType.DECIMAL).toSink();
        BatchSchema schema = TypedMapping.of(sink).decimal("amount", 10, 2).build();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE \"orders\" (\"id\" BIGINT NOT NULL, \"amount\" DECIMAL(10,2))");
            s.execute(JdbcTypedSink.recoveryMarkerTableDdl(JdbcDialect.H2, null, "orders_markers"));
        }
        List<Future<BatchReport>> fs = new ArrayList<>();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < jobs; i++) {
                java.nio.file.Path in = dir.resolve("orders-" + i + ".xml");
                java.nio.file.Files.write(in, orders(3000, i));
                java.nio.file.Path ck = dir.resolve("ck-" + i);
                fs.add(vt.submit(() -> {
                    dbRuns.acquire();
                    try (JdbcTypedSink jdbc = new JdbcTypedSink(JdbcOptions.of(ds, "orders").dialect(JdbcDialect.H2)
                            .markerRecoveryBatches("orders_markers"))) {
                        return Pipeline.runTypedBatches(ENGINE, sink, XmlSource.path(in), schema, jdbc, PipelineOptions.staged(),
                                BatchOptions.of(1000, ck), TypedOptions.defaults().withMaxMemoryBytes(16L << 20));
                    } finally {
                        dbRuns.release();
                    }
                }));
            }
            long rows = 0;
            for (Future<BatchReport> f : fs) {
                BatchReport r = f.get();
                if (!r.complete()) {
                    throw r.failure();
                }
                rows += r.committedRecords();
            }
            long db;
            try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM \"orders\"")) {
                rs.next();
                db = rs.getLong(1);
            }
            return "E jobs=" + jobs + " concurrent-db-runs<=" + connectionBudget / 2 + " rows=" + rows + "/" + db;
        }
    }

    public static void main(String[] args) throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("xmlith-concurrency");
        System.out.println(a());
        System.out.println(b());
        System.out.println(c());
        System.out.println(d());
        System.out.println(e(dir));
    }
}
