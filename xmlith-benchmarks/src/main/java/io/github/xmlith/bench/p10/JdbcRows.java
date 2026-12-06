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
package io.github.xmlith.bench.p10;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.jdbc.ConnectionSource;
import io.github.xmlith.jdbc.JdbcOptions;
import io.github.xmlith.jdbc.JdbcTypedSink;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.TypedDigest;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;

/**
 * P10 row J1 (Xmlith typed batches -> xmlith-jdbc, at-least-once BATCH delivery, 1,000 rows per transaction) and its direct
 * baseline J1B (RecordView -> typed PreparedStatement batches, commit every 1,000 rows), against the PostgreSQL given by
 * {@code -Dxmlith.p10.jdbc=<url>} (user/password {@code xmlith.p10.user}/{@code xmlith.p10.password}). Each run uses a
 * fresh table; the equivalence digest reads the table back in id order (not timed).
 */
final class JdbcRows {
    private JdbcRows() {
    }

    static final int TXN = 1000;
    static final String COLS = "id, s, s__presence, s2, i, l, bi, d, dr, dt, f, b, dd, ts, ot, ot__offset, df";
    static final String DDL = " (id bigint NOT NULL, s text, s__presence smallint NOT NULL, s2 text, i integer, l bigint, bi numeric(38,0), "
            + "d numeric(20,4), dr numeric(10,2), dt text, f double precision, b boolean, dd date, ts timestamp, ot timestamptz, ot__offset integer, "
            + "df bigint NOT NULL)";

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(System.getProperty("xmlith.p10.jdbc"), System.getProperty("xmlith.p10.user", "xmlith"),
                System.getProperty("xmlith.p10.password", "xmlith"));
    }

    static String table(Path out) throws Exception {
        String t = "p10_" + Long.toHexString(System.nanoTime());
        Files.createDirectories(out);
        Files.writeString(out.resolve("table"), t);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE " + t + DDL);
        }
        return t;
    }

    static Map<String, Object> xmlith(Path in, Path out) throws Exception {
        return xmlith(in, out, TXN);
    }

    /**
     * Phase times of a batch run from the pipeline's named points (P10S-v1): no product API, the points are the
     * ones the crash-recovery tests use. Single-threaded run, so one previous timestamp suffices.
     */
    static final class Phases implements java.util.function.Consumer<String> {
        final Map<String, long[]> acc = new LinkedHashMap<>();
        String last;
        long lastAt;

        public void accept(String point) {
            long now = System.nanoTime();
            if (last != null) {
                String phase = switch (point) {
                    case "after-source-digest" -> "sourceSpoolAndDigest";
                    case "after-sink-commit" -> "sinkCommit";
                    case "checkpoint-temp-written" -> "checkpointTempWriteForce";
                    case "checkpoint-renamed" -> "checkpointRename";
                    case "after-checkpoint" -> "checkpointDirectoryForce";
                    case "after-run-record" -> "runRecord";
                    case "after-sink-complete" -> "completionMarker";
                    case "after-complete-checkpoint" -> "completeRecord";
                    default -> null;
                };
                if (phase != null) {
                    long[] a = acc.computeIfAbsent(phase, k -> new long[2]);
                    a[0] += now - lastAt;
                    a[1]++;
                }
            }
            last = point;
            lastAt = now;
        }

        void into(Map<String, Object> m) {
            acc.forEach((k, v) -> {
                m.put(k + "Nanos", v[0]);
                m.put(k + "Count", v[1]);
            });
        }
    }

    static Map<String, Object> xmlith(Path in, Path out, int txn) throws Exception {
        String t = table(out);
        ConnectionSource src = JdbcRows::connect;
        Phases ph = new Phases();
        io.github.xmlith.pipeline.internal.Checkpoint.crashHook = ph;
        try (JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, t).atLeastOnceBatches().maxRowsPerExecute(txn))) {
            BatchReport r = Pipeline.runTypedBatches(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), sink, PipelineOptions.staged()
                    .withMaxOutputBytes(Long.MAX_VALUE), BatchOptions.of(txn, out.resolve("ck")), TypedOptions.defaults());
            if (!r.complete()) {
                throw new IllegalStateException(String.valueOf(r.failure()));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", r.committedRecords());
            m.put("transactions", r.batchesCommitted());
            m.put("managedHighWater", r.typed().memoryHighWater());
            ph.into(m);
            return m;
        } finally {
            io.github.xmlith.pipeline.internal.Checkpoint.crashHook = null;
        }
    }

    /** P10S J2: no recovery - STAGED publication, one database transaction for the document (STAGED_DOCUMENT delivery). */
    static Map<String, Object> xmlithStaged(Path in, Path out) throws Exception {
        String t = table(out);
        ConnectionSource src = JdbcRows::connect;
        try (JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, t).maxRowsPerExecute(TXN).maxRowsPerTransaction(Long.MAX_VALUE))) {
            var r = Pipeline.runTyped(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), sink, PipelineOptions.staged()
                    .withMaxOutputBytes(Long.MAX_VALUE), TypedOptions.defaults());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", r.rows());
            m.put("transactions", 1);
            m.put("managedHighWater", r.memoryHighWater());
            return m;
        }
    }

    /** P10S J3B: the direct loop plus an equally durable local checkpoint after every commit (temp, force, rename, force dir). */
    static void durableCheckpoint(Path dir, long rows, long txns) throws java.io.IOException {
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".ck.", ".tmp");
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) {
            ch.write(java.nio.ByteBuffer.wrap(("{\"rows\":" + rows + ",\"transactions\":" + txns + "}\n").getBytes(StandardCharsets.US_ASCII)));
            ch.force(true);
        }
        Files.move(tmp, dir.resolve("checkpoint.json"), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (java.nio.channels.FileChannel d = java.nio.channels.FileChannel.open(dir, java.nio.file.StandardOpenOption.READ)) {
            d.force(true);
        }
    }

    static Map<String, Object> baseline(Path in, Path out) throws Exception {
        return baseline(in, out, TXN, true, false);
    }

    /**
     * Direct prepared-statement loop: {@code executeBatch} every {@code txn} rows; a commit there when {@code commitEach}
     * (else one commit at the end, P10S J2B); with {@code durable}, an equally durable local checkpoint after every commit
     * (P10S J3B).
     */
    static Map<String, Object> baseline(Path in, Path out, int txn, boolean commitEach, boolean durable) throws Exception {
        final int TXN = txn;
        Path ck = out.resolve("ck-direct");
        String t = table(out);
        long[] rows = {0};
        long[] txns = {0};
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement("INSERT INTO " + t + " (" + COLS
                + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            c.setAutoCommit(false);
            try (XmlCursor cur = P10Run.E.open(XmlSource.path(in))) {
                P10Rows.plan().execute(cur, Bindings.none(), null, new RecordSink() {
                    int n;

                    public void open(OutputShape s) {
                    }

                    boolean present(RecordView r, int f) {
                        return r.count(f) > 0 && !r.isNullAt(f, 0);
                    }

                    public void accept(RecordView r) {
                        try {
                            ps.setLong(1, r.getLong(0, 0));
                            if (present(r, 1)) ps.setString(2, r.getString(1, 0)); else ps.setNull(2, Types.VARCHAR);
                            ps.setShort(3, (short) (r.count(1) == 0 ? 0 : r.isNullAt(1, 0) ? 1 : r.utf8Length(1, 0) == 0 ? 2 : 3));
                            if (present(r, 2)) ps.setString(4, r.getString(2, 0)); else ps.setNull(4, Types.VARCHAR);
                            if (present(r, 3)) ps.setInt(5, (int) r.getLong(3, 0)); else ps.setNull(5, Types.INTEGER);
                            if (present(r, 4)) ps.setLong(6, r.getLong(4, 0)); else ps.setNull(6, Types.BIGINT);
                            if (present(r, 5)) ps.setBigDecimal(7, new BigDecimal(r.getBigInteger(5, 0))); else ps.setNull(7, Types.NUMERIC);
                            if (present(r, 6)) ps.setBigDecimal(8, r.getDecimal(6, 0).setScale(4, RoundingMode.UNNECESSARY)); else ps.setNull(8, Types.NUMERIC);
                            if (present(r, 7)) ps.setBigDecimal(9, r.getDecimal(7, 0).setScale(2, RoundingMode.HALF_EVEN)); else ps.setNull(9, Types.NUMERIC);
                            if (present(r, 8)) ps.setString(10, r.getString(8, 0)); else ps.setNull(10, Types.VARCHAR);
                            if (present(r, 9)) ps.setDouble(11, r.getDouble(9, 0)); else ps.setNull(11, Types.DOUBLE);
                            if (present(r, 10)) ps.setBoolean(12, r.getBoolean(10, 0)); else ps.setNull(12, Types.BOOLEAN);
                            if (present(r, 11)) ps.setObject(13, r.getDate(11, 0)); else ps.setNull(13, Types.DATE);
                            if (present(r, 12)) ps.setObject(14, r.getDateTime(12, 0)); else ps.setNull(14, Types.TIMESTAMP);
                            if (present(r, 13)) {
                                OffsetDateTime o = r.getOffsetDateTime(13, 0);
                                ps.setObject(15, o.withOffsetSameInstant(ZoneOffset.UTC));
                                ps.setInt(16, o.getOffset().getTotalSeconds());
                            } else {
                                ps.setNull(15, Types.TIMESTAMP_WITH_TIMEZONE);
                                ps.setNull(16, Types.INTEGER);
                            }
                            ps.setLong(17, r.getLong(14, 0));
                            ps.addBatch();
                            rows[0]++;
                            if (++n == TXN) {
                                flush();
                            }
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    }

                    void flush() throws SQLException {
                        if (n > 0) {
                            ps.executeBatch();
                            if (commitEach) {
                                c.commit();
                                txns[0]++;
                                if (durable) {
                                    try {
                                        durableCheckpoint(ck, rows[0], txns[0]);
                                    } catch (java.io.IOException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }
                            }
                            n = 0;
                        }
                    }

                    public void finish() {
                        try {
                            flush();
                            if (!commitEach) {
                                c.commit();
                                txns[0]++;
                            }
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    }

                    public void abort(XmlException e) {
                    }
                });
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows[0]);
        m.put("transactions", txns[0]);
        return m;
    }


    static String markerTable(Path out, String t) throws Exception {
        String m = t + "_m";
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute(io.github.xmlith.jdbc.JdbcTypedSink.recoveryMarkerTableDdl(io.github.xmlith.jdbc.JdbcDialect.POSTGRESQL, null, m));
        }
        Files.writeString(out.resolve("marker"), m);
        return m;
    }

    static long dirBytes(Path d) throws java.io.IOException {
        if (!Files.exists(d)) {
            return 0;
        }
        try (var w = Files.walk(d)) {
            return w.filter(Files::isRegularFile).mapToLong(f -> f.toFile().length()).sum();
        }
    }

    /** J4: Xmlith typed batches with the database-marker recovery profile (one local run record; markers authoritative). */
    static Map<String, Object> xmlithMarkers(Path in, Path out) throws Exception {
        String t = table(out);
        String marker = markerTable(out, t);
        ConnectionSource src = JdbcRows::connect;
        Phases ph = new Phases();
        io.github.xmlith.pipeline.internal.Checkpoint.crashHook = ph;
        try (JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, t).markerRecoveryBatches(marker).maxRowsPerExecute(TXN))) {
            BatchReport r = Pipeline.runTypedBatches(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), sink, PipelineOptions.staged()
                    .withMaxOutputBytes(Long.MAX_VALUE), BatchOptions.of(TXN, out.resolve("ck")), TypedOptions.defaults());
            if (!r.complete()) {
                throw new IllegalStateException(String.valueOf(r.failure()));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", r.committedRecords());
            m.put("transactions", r.batchesCommitted());
            m.put("managedHighWater", r.typed().memoryHighWater());
            m.put("checkpointDirBytes", dirBytes(out.resolve("ck")));
            ph.into(m);
            return m;
        } finally {
            io.github.xmlith.pipeline.internal.Checkpoint.crashHook = null;
        }
    }

    static String sha256(byte[] b) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
    }

    /**
     * J4B: the direct loop with the matched recovery guarantee of J4 - source SHA-256 in the run identity, a durable local run
     * record written once (temp, force, rename, force directory) and once more at completion, per 1,000-row transaction the
     * rows plus a marker row (key, run identity, index, ordinal range, rows, canonical typed digest of the batch computed
     * with {@code TypedDigest}, status) committed together, and a completion row (digest chain) in its own transaction.
     */
    static Map<String, Object> baselineMarkers(Path in, Path out) throws Exception {
        String t = table(out);
        String marker = markerTable(out, t);
        Path ck = out.resolve("ck-direct");
        java.security.MessageDigest src = java.security.MessageDigest.getInstance("SHA-256");
        try (var is = Files.newInputStream(in)) {
            byte[] buf = new byte[1 << 16];
            for (int r; (r = is.read(buf)) > 0;) {
                src.update(buf, 0, r);
            }
        }
        String identity = sha256(("p10s-v2-direct|" + java.util.HexFormat.of().formatHex(src.digest()) + "|" + TXN + "|" + t)
                .getBytes(StandardCharsets.UTF_8));
        String runId = java.util.UUID.randomUUID().toString();
        durableCheckpoint(ck, 0, 0);
        long[] rows = {0};
        long[] txns = {0};
        long[] markerNanos = {0};
        String[] chain = {""};
        String mcols = " (batch_key, run_id, run_identity, batch_index, first_record, record_count, typed_sha256, row_count, status, committed_at)";
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement("INSERT INTO " + t + " (" + COLS
                + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"); PreparedStatement mk = c.prepareStatement("INSERT INTO " + marker + mcols
                        + " VALUES (?,?,?,?,?,?,?,?,?,?)")) {
            c.setAutoCommit(false);
            try (XmlCursor cur = P10Run.E.open(XmlSource.path(in))) {
                P10Rows.plan().execute(cur, Bindings.none(), null, new RecordSink() {
                    int n;
                    long first;
                    final TypedDigest d = new TypedDigest();

                    public void open(OutputShape s) {
                    }

                    boolean present(RecordView r, int f) {
                        return r.count(f) > 0 && !r.isNullAt(f, 0);
                    }

                    void str(int p, RecordView r, int f) throws SQLException {
                        if (present(r, f)) {
                            String v = r.getString(f, 0);
                            ps.setString(p, v);
                            byte[] b = v.getBytes(StandardCharsets.UTF_8);
                            d.utf8(b, 0, b.length);
                        } else {
                            ps.setNull(p, Types.VARCHAR);
                            d.nul();
                        }
                    }

                    public void accept(RecordView r) {
                        try {
                            d.beginRow();
                            long id = r.getLong(0, 0);
                            ps.setLong(1, id);
                            d.integer(id);
                            str(2, r, 1);
                            short pres = (short) (r.count(1) == 0 ? 0 : r.isNullAt(1, 0) ? 1 : r.utf8Length(1, 0) == 0 ? 2 : 3);
                            ps.setShort(3, pres);
                            d.integer(pres);
                            str(4, r, 2);
                            if (present(r, 3)) { int v = (int) r.getLong(3, 0); ps.setInt(5, v); d.integer(v); } else { ps.setNull(5, Types.INTEGER); d.nul(); }
                            if (present(r, 4)) { long v = r.getLong(4, 0); ps.setLong(6, v); d.integer(v); } else { ps.setNull(6, Types.BIGINT); d.nul(); }
                            if (present(r, 5)) { var v = r.getBigInteger(5, 0); ps.setBigDecimal(7, new BigDecimal(v)); d.unscaled(v); } else { ps.setNull(7, Types.NUMERIC); d.nul(); }
                            if (present(r, 6)) { BigDecimal v = r.getDecimal(6, 0).setScale(4, RoundingMode.UNNECESSARY); ps.setBigDecimal(8, v); d.unscaled(v.unscaledValue()); } else { ps.setNull(8, Types.NUMERIC); d.nul(); }
                            if (present(r, 7)) { BigDecimal v = r.getDecimal(7, 0).setScale(2, RoundingMode.HALF_EVEN); ps.setBigDecimal(9, v); d.unscaled(v.unscaledValue()); } else { ps.setNull(9, Types.NUMERIC); d.nul(); }
                            str(10, r, 8);
                            if (present(r, 9)) { double v = r.getDouble(9, 0); ps.setDouble(11, v); d.float64(v); } else { ps.setNull(11, Types.DOUBLE); d.nul(); }
                            if (present(r, 10)) { boolean v = r.getBoolean(10, 0); ps.setBoolean(12, v); d.bool(v); } else { ps.setNull(12, Types.BOOLEAN); d.nul(); }
                            if (present(r, 11)) { LocalDate v = r.getDate(11, 0); ps.setObject(13, v); d.integer(v.toEpochDay()); } else { ps.setNull(13, Types.DATE); d.nul(); }
                            if (present(r, 12)) { LocalDateTime v = r.getDateTime(12, 0); ps.setObject(14, v); d.integer(v.toEpochSecond(ZoneOffset.UTC) * 1_000_000L + v.getNano() / 1000); } else { ps.setNull(14, Types.TIMESTAMP); d.nul(); }
                            if (present(r, 13)) {
                                OffsetDateTime o = r.getOffsetDateTime(13, 0);
                                ps.setObject(15, o.withOffsetSameInstant(ZoneOffset.UTC));
                                ps.setInt(16, o.getOffset().getTotalSeconds());
                                d.integer(o.toEpochSecond() * 1_000_000L + o.getNano() / 1000);
                                d.integer(o.getOffset().getTotalSeconds());
                            } else {
                                ps.setNull(15, Types.TIMESTAMP_WITH_TIMEZONE);
                                ps.setNull(16, Types.INTEGER);
                                d.nul();
                                d.nul();
                            }
                            long df = r.getLong(14, 0);
                            ps.setLong(17, df);
                            d.integer(df);
                            d.acceptRow();
                            ps.addBatch();
                            rows[0]++;
                            if (++n == TXN) {
                                flush();
                            }
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    }

                    void flush() throws SQLException {
                        if (n == 0) {
                            return;
                        }
                        ps.executeBatch();
                        try {
                            String sha = d.hex();
                            long m0 = System.nanoTime();
                            mk.setString(1, sha256((identity + "|" + txns[0]).getBytes(StandardCharsets.UTF_8)));
                            mk.setString(2, runId);
                            mk.setString(3, identity);
                            mk.setLong(4, txns[0]);
                            mk.setLong(5, first);
                            mk.setLong(6, n);
                            mk.setString(7, sha);
                            mk.setLong(8, n);
                            mk.setString(9, "COMMITTED");
                            mk.setObject(10, OffsetDateTime.now(ZoneOffset.UTC));
                            mk.executeUpdate();
                            markerNanos[0] += System.nanoTime() - m0;
                            c.commit();
                            chain[0] = sha256((chain[0] + sha).getBytes(StandardCharsets.UTF_8));
                        } catch (SQLException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                        d.reset();
                        txns[0]++;
                        first += n;
                        n = 0;
                    }

                    public void finish() {
                        try {
                            flush();
                            mk.setString(1, "complete:" + identity);
                            mk.setString(2, runId);
                            mk.setString(3, identity);
                            mk.setLong(4, txns[0]);
                            mk.setLong(5, 0);
                            mk.setLong(6, rows[0]);
                            mk.setString(7, chain[0]);
                            mk.setLong(8, rows[0]);
                            mk.setString(9, "COMPLETE");
                            mk.setObject(10, OffsetDateTime.now(ZoneOffset.UTC));
                            mk.executeUpdate();
                            c.commit();
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    }

                    public void abort(XmlException e) {
                    }
                });
            }
        }
        durableCheckpoint(ck, rows[0], txns[0]);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows[0]);
        m.put("transactions", txns[0]);
        m.put("markerNanos", markerNanos[0]);
        m.put("checkpointDirBytes", dirBytes(ck));
        return m;
    }

    /**
     * R1 / R4: recovery latency. A run is cancelled after 50 committed transactions (P10-v1 J1 configuration for R1, the
     * marker profile for R4), then resumed; {@code resumeNanos} is the resume's wall time (identity, prefix, replay of the
     * committed batches, the remaining commits, completion) and {@code firstNewCommitNanos} the time to its first new commit.
     */
    static Map<String, Object> recovery(Path in, Path out, boolean markers) throws Exception {
        String t = table(out);
        String marker = markers ? markerTable(out, t) : null;
        ConnectionSource src = JdbcRows::connect;
        java.util.function.Supplier<JdbcTypedSink> sink = () -> new JdbcTypedSink((markers ? JdbcOptions.of(src, t).markerRecoveryBatches(marker)
                : JdbcOptions.of(src, t).atLeastOnceBatches()).maxRowsPerExecute(TXN));
        Path ck = out.resolve("ck");
        io.github.xmlith.transform.RunControl control = new io.github.xmlith.transform.RunControl();
        java.util.concurrent.atomic.AtomicInteger commits = new java.util.concurrent.atomic.AtomicInteger();
        long[] firstCommit = {0};
        try {
            io.github.xmlith.pipeline.internal.Checkpoint.crashHook = p -> {
                if (p.equals("after-sink-commit") && commits.incrementAndGet() == 50) {
                    control.cancel();
                }
            };
            try (JdbcTypedSink s = sink.get()) {
                BatchReport r = Pipeline.runTypedBatches(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), s, PipelineOptions.staged()
                        .withMaxOutputBytes(Long.MAX_VALUE).withControl(control), BatchOptions.of(TXN, ck), TypedOptions.defaults());
                if (r.complete() || r.failure().code() != io.github.xmlith.XmlErrorCode.CANCELLED) {
                    throw new IllegalStateException("the first run was not cancelled: " + r.failure());
                }
            }
            long[] t0 = {0};
            io.github.xmlith.pipeline.internal.Checkpoint.crashHook = p -> {
                if (p.equals("after-sink-commit") && firstCommit[0] == 0) {
                    firstCommit[0] = System.nanoTime() - t0[0];
                }
            };
            t0[0] = System.nanoTime();
            try (JdbcTypedSink s = sink.get()) {
                // R1 (at-least-once, P10-v1 J1): the documented resume past the first unproven batch accepts duplicates; after a
                // clean cancellation none is delivered twice (the table digest proves it)
                BatchOptions bo = markers ? BatchOptions.of(TXN, ck) : BatchOptions.of(TXN, ck).acceptingDuplicates();
                BatchReport r = Pipeline.runTypedBatches(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), s, PipelineOptions.staged()
                        .withMaxOutputBytes(Long.MAX_VALUE), bo, TypedOptions.defaults());
                long resume = System.nanoTime() - t0[0];
                if (!r.complete()) {
                    throw new IllegalStateException(String.valueOf(r.failure()));
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("rows", r.committedRecords());
                m.put("transactions", r.batchesCommitted());
                m.put("verifiedBatches", r.batchesSkipped());
                m.put("resumeNanos", resume);
                m.put("firstNewCommitNanos", firstCommit[0]);
                m.put("checkpointDirBytes", dirBytes(ck));
                return m;
            }
        } finally {
            io.github.xmlith.pipeline.internal.Checkpoint.crashHook = null;
        }
    }

    /** Canonical typed digest of the table (id order) and drop it. */
    static String digest(Path out) throws Exception {
        String t = Files.readString(out.resolve("table"));
        TypedDigest d = new TypedDigest();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SELECT " + COLS + " FROM " + t + " ORDER BY id")) {
                while (rs.next()) {
                    d.beginRow();
                    lng(d, rs, 1);
                    str(d, rs, 2);
                    lng(d, rs, 3);
                    str(d, rs, 4);
                    lng(d, rs, 5);
                    lng(d, rs, 6);
                    dec(d, rs, 7, 0);
                    dec(d, rs, 8, 4);
                    dec(d, rs, 9, 2);
                    str(d, rs, 10);
                    double f = rs.getDouble(11);
                    if (rs.wasNull()) d.nul(); else d.float64(f);
                    boolean b = rs.getBoolean(12);
                    if (rs.wasNull()) d.nul(); else d.bool(b);
                    LocalDate dd = rs.getObject(13, LocalDate.class);
                    if (dd == null) d.nul(); else d.integer(dd.toEpochDay());
                    LocalDateTime ts = rs.getObject(14, LocalDateTime.class);
                    if (ts == null) d.nul(); else d.integer(ts.toEpochSecond(ZoneOffset.UTC) * 1_000_000L + ts.getNano() / 1000);
                    OffsetDateTime ot = rs.getObject(15, OffsetDateTime.class);
                    if (ot == null) d.nul(); else d.integer(ot.toEpochSecond() * 1_000_000L + ot.getNano() / 1000);
                    lng(d, rs, 16);
                    lng(d, rs, 17);
                    d.acceptRow();
                }
            }
            s.execute("DROP TABLE " + t);
        }
        return d.hex() + "/rows=" + d.rows();
    }

    static void lng(TypedDigest d, ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        if (rs.wasNull()) d.nul(); else d.integer(v);
    }

    static void str(TypedDigest d, ResultSet rs, int i) throws SQLException {
        String v = rs.getString(i);
        if (v == null) {
            d.nul();
        } else {
            byte[] b = v.getBytes(StandardCharsets.UTF_8);
            d.utf8(b, 0, b.length);
        }
    }

    static void dec(TypedDigest d, ResultSet rs, int i, int scale) throws SQLException {
        BigDecimal v = rs.getBigDecimal(i);
        if (v == null) d.nul(); else d.unscaled(v.setScale(scale, RoundingMode.UNNECESSARY).unscaledValue());
    }

    static P10Run.Row row(boolean xmlith) {
        return row(xmlith ? (in, out) -> xmlith(in, out) : (in, out) -> baseline(in, out));
    }

    interface Body {
        Map<String, Object> run(Path in, Path out) throws Exception;
    }

    static P10Run.Row row(Body body) {
        return row(body, out -> Map.of());
    }

    /** Untimed guarantee evidence of a row (P10-v2 amendment 1), read after the timed run. */
    interface Evidence {
        Map<String, Object> read(Path out) throws Exception;
    }

    /**
     * J3B / J4B evidence: the final content of the durable local file the row forces after every commit (J3B checkpoint)
     * or at start and completion (J4B run record): {@code {"rows":N,"transactions":T}}.
     */
    static Map<String, Object> checkpointEvidence(Path out, String prefix) throws java.io.IOException {
        Path f = out.resolve("ck-direct").resolve("checkpoint.json");
        Map<String, Object> m = new LinkedHashMap<>();
        if (Files.exists(f)) {
            String s = Files.readString(f, StandardCharsets.US_ASCII).trim();
            java.util.regex.Matcher x = java.util.regex.Pattern.compile("\\{\"rows\":(\\d+),\"transactions\":(\\d+)\\}").matcher(s);
            if (x.matches()) {
                m.put(prefix + "Rows", Long.parseLong(x.group(1)));
                m.put(prefix + "Transactions", Long.parseLong(x.group(2)));
            }
        }
        return m;
    }

    /** J4B evidence: run record (start + completion) and the committed marker rows by status, read after timing. */
    static Map<String, Object> markerEvidence(Path out) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>(checkpointEvidence(out, "runRecord"));
        long committed = 0;
        long complete = 0;
        try (Connection c = connect(); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT status, COUNT(*) FROM " + Files.readString(out.resolve("marker")) + " GROUP BY status")) {
            while (rs.next()) {
                if ("COMMITTED".equals(rs.getString(1))) {
                    committed = rs.getLong(2);
                } else if ("COMPLETE".equals(rs.getString(1))) {
                    complete = rs.getLong(2);
                }
            }
        }
        m.put("markerRowCount", committed);
        m.put("completionRowCount", complete);
        return m;
    }

    static P10Run.Row row(Body body, Evidence evidence) {
        return new P10Run.Row() {
            public Map<String, Object> run(Path in, Path out) throws Exception {
                return body.run(in, out);
            }

            public Map<String, Object> evidence(Path out) throws Exception {
                return evidence.read(out);
            }

            public String digest(Path out) throws Exception {
                return JdbcRows.digest(out);
            }

            /** Warm-up tables are dropped too, so no iteration runs beside the previous ones' data. */
            public void cleanup(Path out) throws Exception {
                for (String k : new String[] {"table", "marker"}) {
                    Path f = out.resolve(k);
                    if (Files.exists(f)) {
                        try (Connection c = connect(); Statement s = c.createStatement()) {
                            s.execute("DROP TABLE IF EXISTS " + Files.readString(f));
                        }
                    }
                }
            }
        };
    }
}
