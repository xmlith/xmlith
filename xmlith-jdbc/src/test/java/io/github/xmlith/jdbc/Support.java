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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedDigest;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/** Shared helpers of the JDBC tests: corpus table DDL, runs, an independent readback, crash hooks. */
final class Support {
    static final XmlEngine E = XmlEngine.secure();

    private Support() {
    }

    /** The corpus table (column types that store the corpus mapping losslessly); {@code extra} adds constraints. */
    static String corpusTable(String extra) {
        String t = Pg.name("corpus");
        Pg.exec("CREATE TABLE " + t + " (id bigint NOT NULL, s text, s__presence smallint NOT NULL, s2 text, i integer, l bigint, "
                + "bi numeric(38,0), d numeric(20,4), dr numeric(10,2), dt text, f double precision, b boolean, dd date, ts timestamp, "
                + "ot timestamptz, ot__offset integer, df bigint" + extra + ")");
        return t;
    }

    static String markerTable() {
        String m = Pg.name("marker");
        Pg.exec(JdbcTypedSink.markerTableDdl(m));
        return m;
    }

    static TypedReport staged(byte[] xml, JdbcTypedSink sink, TypedOptions t) {
        return staged(xml, TypedCorpus.schema(), sink, PipelineOptions.staged(), t);
    }

    static TypedReport staged(byte[] xml, BatchSchema s, JdbcTypedSink sink, PipelineOptions o, TypedOptions t) {
        return Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(xml), s, sink, o, t);
    }

    /** STAGED run of the corpus mapping through any (instrumented) typed sink. */
    static TypedReport stagedWith(byte[] xml, PipelineOptions o, TypedOptions t, TypedBatchSink sink) {
        return Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(xml), TypedCorpus.schema(), sink, o, t);
    }

    static Path feed(Path dir, byte[] xml) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, xml);
        return in;
    }

    static BatchReport batches(Path in, Path ck, TypedBatchSink sink, long batchRecords) {
        return batches(in, ck, TypedCorpus.schema(), sink, BatchOptions.of(batchRecords, ck), PipelineOptions.staged());
    }

    static BatchReport batches(Path in, Path ck, BatchSchema s, TypedBatchSink sink, BatchOptions b, PipelineOptions o) {
        return Pipeline.runTypedBatches(E, TypedCorpus.plan(), XmlSource.path(in), s, sink, o, b, TypedOptions.defaults());
    }

    /** Runs {@code body} with {@code hook} as the checkpoint crash hook (always reset). */
    static void deleteRecursively(Path p) {
        if (!Files.exists(p)) {
            return;
        }
        try (var w = Files.walk(p)) {
            for (Path x : w.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(x);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static <T> T hooked(Consumer<String> hook, java.util.function.Supplier<T> body) {
        Checkpoint.crashHook = hook;
        try {
            return body.get();
        } finally {
            Checkpoint.crashHook = null;
        }
    }

    /**
     * Canonical typed lines ({@link TypedDigest}) of the rows of {@code table} ordered by {@code id}, rebuilt from JDBC
     * values independently of the sink's binding code: exact {@code BigDecimal} at the column scale, {@code LocalDate}
     * epoch day, {@code LocalDateTime} and {@code OffsetDateTime} (converted to UTC) as counts of the column unit, raw
     * double bits, {@code getString} UTF-8.
     */
    static String readback(String table, BatchSchema s) {
        return readback(table, s, Map.of());
    }

    static String readback(String table, BatchSchema s, Map<String, String> renames) {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int c = 0; c < s.size(); c++) {
            sql.append(c == 0 ? "" : ", ").append('"').append(renames.getOrDefault(s.column(c).name(), s.column(c).name())).append('"');
        }
        sql.append(" FROM ").append(table).append(" ORDER BY \"").append(renames.getOrDefault("id", "id")).append('"');
        StringBuilder out = new StringBuilder();
        TypedDigest d = new TypedDigest();
        try (Connection c = Pg.admin(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql.toString())) {
            while (rs.next()) {
                d.beginRow();
                for (int i = 0; i < s.size(); i++) {
                    cell(d, rs, i + 1, s.column(i));
                }
                out.append(d.pendingLine()).append('\n');
                d.acceptRow();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return out.toString();
    }

    private static void cell(TypedDigest d, ResultSet rs, int i, BatchColumn col) throws SQLException {
        if (rs.getObject(i) == null) {
            d.nul();
            return;
        }
        switch (col.kind()) {
            case INT32, OFFSET_SECONDS -> d.integer(rs.getInt(i));
            case INT64 -> d.integer(rs.getLong(i));
            case PRESENCE -> d.integer(rs.getShort(i));
            case BOOLEAN -> d.bool(rs.getBoolean(i));
            case FLOAT64 -> d.float64(rs.getDouble(i));
            case DECIMAL -> {
                BigDecimal v = rs.getBigDecimal(i);
                d.unscaled(v.setScale(col.scale(), RoundingMode.UNNECESSARY).unscaledValue());
            }
            case STRING -> {
                byte[] b = rs.getString(i).getBytes(StandardCharsets.UTF_8);
                d.utf8(b, 0, b.length);
            }
            case DATE -> d.integer(rs.getObject(i, LocalDate.class).toEpochDay());
            case TIMESTAMP_LOCAL -> d.integer(count(rs.getObject(i, LocalDateTime.class).toInstant(ZoneOffset.UTC), col.unit()));
            case TIMESTAMP_INSTANT -> d.integer(count(rs.getObject(i, OffsetDateTime.class).toInstant(), col.unit()));
        }
    }

    /** Exact count of {@code u} since the epoch (BigInteger-free: multiplyExact/addExact). */
    static long count(Instant t, TimestampUnit u) {
        return Math.addExact(Math.multiplyExact(t.getEpochSecond(), u.perSecond()), t.getNano() / u.nanosPerUnit());
    }

    /** SHA-256 hex of canonical lines. */
    static String sha(String lines) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(lines.getBytes(
                    StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Expected canonical lines of corpus rows {@code from..to} (inclusive, 0-based). */
    static String expected(int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int r = from; r <= to; r++) {
            b.append(TypedCorpus.ROWS.get(r).expected()).append('\n');
        }
        return b.toString();
    }

    static List<String> markerShas(String marker) {
        List<String> l = new ArrayList<>();
        try (Connection c = Pg.admin(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT typed_sha256 FROM " + marker
                + " WHERE batch_key NOT LIKE 'complete:%' ORDER BY batch_index")) {
            while (rs.next()) {
                l.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return l;
    }

    /** A delegating sink running {@code afterAccept} after each accepted chunk (test instrumentation). */
    static TypedBatchSink afterAccept(JdbcTypedSink sink, Consumer<Integer> afterAccept) {
        return new TypedBatchSink() {
            int chunks;

            public java.util.Set<Capability> capabilities() {
                return sink.capabilities();
            }

            public String identity() {
                return sink.identity();
            }

            public void open(BatchSchema s, BatchSink.Run r) {
                sink.open(s, r);
            }

            public void beginBatch(BatchSink.BatchId id) {
                sink.beginBatch(id);
            }

            public void accept(TypedBatch chunk) {
                sink.accept(chunk);
                afterAccept.accept(++chunks);
            }

            public void prepare(BatchSink.BatchId id) {
                sink.prepare(id);
            }

            public void commit(BatchSink.BatchId id, long bytes, String sha) {
                sink.commit(id, bytes, sha);
            }

            public void discard(BatchSink.BatchId id) {
                sink.discard(id);
            }

            public BatchSink.Committed committed(BatchSink.BatchId id, String sha) {
                return sink.committed(id, sha);
            }

            public void complete(long b, long r, String c) {
                sink.complete(b, r, c);
            }

            public BatchSink.Committed completed(long b, long r, String c) {
                return sink.completed(b, r, c);
            }

            public void abort(XmlException e) {
                sink.abort(e);
            }

            public void close() {
                sink.close();
            }
        };
    }

    /** Terminates every backend of {@code applicationName} (pg_terminate_backend). */
    static long terminate(String applicationName) {
        try (Connection c = Pg.admin(); var ps = c.prepareStatement("SELECT count(pg_terminate_backend(pid)) FROM pg_stat_activity "
                + "WHERE application_name = ? AND pid <> pg_backend_pid()")) {
            ps.setString(1, applicationName);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Waits until all sessions of {@code applicationName} are gone (terminated sessions disappear asynchronously). */
    static long sessionsAfterWait(String applicationName) throws InterruptedException {
        long n = Pg.sessions(applicationName);
        for (int i = 0; i < 100 && n > 0; i++) {
            Thread.sleep(50);
            n = Pg.sessions(applicationName);
        }
        return n;
    }

    /**
     * Container-backed tests need Docker: without it they are skipped (Linux functional verification runs inside a
     * container without a Docker daemon), unless {@code -Dxmlith.docker=required} (the consolidated closure on the host),
     * which makes them fail instead.
     */
    static void requireDocker() {
        boolean available;
        try {
            available = org.testcontainers.DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException e) {
            available = false;
        }
        if (!available) {
            if ("required".equals(System.getProperty("xmlith.docker"))) {
                throw new IllegalStateException("Docker is required for the database integration tests (-Dxmlith.docker=required)");
            }
            org.junit.jupiter.api.Assumptions.abort("Docker unavailable: database container tests skipped (-Dxmlith.docker=required to fail)");
        }
    }
}
