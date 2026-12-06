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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ColumnKind;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedDigest;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * The parameterized JDBC compatibility suite: the same tests against every database ({@link #db()}), one
 * database at a time. Readback is compared with {@code TypedCorpus.expected()} after the database's documented, asserted
 * profile differences ({@link #expected()}). Evidence lines are printed as {@code EVIDENCE <db> ...}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.Timeout(value = 5, unit = TimeUnit.MINUTES) // a lock-wait hang fails instead of blocking the build
abstract class CompatibilitySuite {
    static final int ID = 0;
    static final int S = 1;
    static final int S2 = 3;
    static final int F = 10;

    abstract Db db();

    @BeforeAll
    void startDatabase() {
        db().start();
        System.out.println("EVIDENCE " + db() + " server " + db().version() + "; image " + db().image() + "; arch "
                + System.getProperty("os.arch") + "; java " + System.getProperty("java.version"));
    }

    @AfterAll
    void stopDatabase() {
        db().stop();
    }

    void evidence(String line) {
        System.out.println("EVIDENCE " + db() + " " + line);
    }


    JdbcDialect dialect() {
        return db().dialect();
    }

    /** Base options with exactly the explicit decisions this database needs for the corpus mapping. */
    JdbcOptions options(ConnectionSource src, String table) {
        JdbcOptions o = JdbcOptions.of(src, table).dialect(dialect());
        if (!dialect().signedZero()) {
            o = o.allowNegativeZeroAsZero();
        }
        if (dialect().emptyStringIsNull()) {
            o = o.allowEmptyStringAsNull();
        }
        if (!dialect().instantType()) {
            o = o.utcInstantsAsLocalTimestamps();
        }
        return o;
    }

    /** The corpus mapping plus rejectNonFinite("f") where the database cannot store NaN/±Infinity. */
    BatchSchema schema() {
        TypedMapping m = TypedCorpus.mapping(TypedCorpus.plan());
        return (dialect().nonFiniteDoubles() ? m : m.rejectNonFinite("f")).build();
    }

    TypedOptions typed() {
        return TypedOptions.defaults();
    }

    /** Corpus rows whose {@code f} is non-finite (NaN, -INF, INF). */
    static final List<Integer> NON_FINITE_ROWS = List.of(3, 4, 5);

    /**
     * The corpus feed for this database: unchanged where doubles can be non-finite; otherwise the {@code <f>} element of
     * rows 3, 4, 5 is removed (MISSING), so that every other boundary of those rows still reaches the database. The
     * rejection of the non-finite values themselves is tested on the original feed ({@link #nonFiniteDoublesAreRejected}).
     */
    byte[] corpus() {
        return TypedCorpus.feed(corpusRows()).getBytes(StandardCharsets.UTF_8);
    }

    List<TypedCorpus.Row> corpusRows() {
        List<TypedCorpus.Row> rows = new ArrayList<>();
        for (TypedCorpus.Row r : TypedCorpus.ROWS) {
            rows.add(dialect().nonFiniteDoubles() ? r : NON_FINITE_ROWS.contains(r.id()) ? new TypedCorpus.Row(r.id(), r.xml().replaceAll("<f>[^<]*</f>", ""), null) : r);
        }
        return rows;
    }

    /**
     * Expected readback lines: the hand-written {@code TypedCorpus.expected()} lines with the documented substitutions of
     * this database - {@code f} of rows 3–5 is N where those values were removed from the feed ({@link #corpus()}); −0.0
     * reads back +0.0 without signed zero; Oracle stores the empty {@code s2} of row 3 (no presence column, explicitly
     * accepted) as NULL.
     */
    String expected() {
        StringBuilder b = new StringBuilder();
        for (TypedCorpus.Row r : TypedCorpus.ROWS) {
            String[] cells = r.expected().split(";", -1);
            if (!dialect().nonFiniteDoubles() && NON_FINITE_ROWS.contains(r.id())) {
                cells[F] = "N";
            }
            if (!dialect().signedZero() && cells[F].equals("V8000000000000000")) {
                cells[F] = "V0000000000000000";
            }
            if (dialect().emptyStringIsNull() && cells[S2].equals("V")) {
                cells[S2] = "N";
            }
            b.append(String.join(";", cells)).append('\n');
        }
        return b.toString();
    }

    /** The asserted differences from {@code TypedCorpus.expected()} (evidence). */
    List<String> differences() {
        List<String> d = new ArrayList<>();
        if (!dialect().nonFiniteDoubles()) {
            d.add("f of rows 3,4,5 (NaN, -Infinity, +Infinity) removed from the feed (cells N); the values themselves fail conversion "
                    + "before output under rejectNonFinite(f)");
        }
        if (!dialect().signedZero()) {
            d.add("row 1 f -0.0 reads back +0.0 (allowNegativeZeroAsZero)");
        }
        if (dialect().emptyStringIsNull()) {
            d.add("row 3 s2 '' stored as NULL (allowEmptyStringAsNull; s keeps '' through s__presence = 2)");
        }
        if (!dialect().instantType()) {
            d.add("ot stored as the UTC wall-clock DATETIME (utcInstantsAsLocalTimestamps), offset in ot__offset");
        }
        return d;
    }

    TypedReport staged(byte[] xml, JdbcTypedSink sink, TypedOptions t) {
        return Pipeline.runTyped(Support.E, TypedCorpus.plan(), XmlSource.bytes(xml), schema(), sink, PipelineOptions.staged(), t);
    }

    BatchReport batches(Path in, Path ck, JdbcTypedSink sink, long records) {
        return batches(in, ck, sink, BatchOptions.of(records, ck), PipelineOptions.staged());
    }

    BatchReport batches(Path in, Path ck, io.github.xmlith.pipeline.typed.TypedBatchSink sink, BatchOptions b, PipelineOptions o) {
        return Pipeline.runTypedBatches(Support.E, TypedCorpus.plan(), XmlSource.path(in), schema(), sink, o, b, typed());
    }

    /** Canonical lines of {@code table} ordered by id, rebuilt from JDBC values independently of the sink. */
    String readback(String table) {
        return readback(db(), table, schema());
    }

    static String readback(Db db, String table, BatchSchema s) {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int c = 0; c < s.size(); c++) {
            sql.append(c == 0 ? "" : ", ").append(db.q(s.column(c).name()));
        }
        sql.append(" FROM ").append(db.q(table)).append(" ORDER BY ").append(db.q(s.column(0).name()));
        StringBuilder out = new StringBuilder();
        TypedDigest d = new TypedDigest();
        JdbcDialect dialect = db.dialect();
        try (Connection c = db.admin(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql.toString())) {
            while (rs.next()) {
                d.beginRow();
                for (int i = 0; i < s.size(); i++) {
                    BatchColumn col = s.column(i);
                    int p = i + 1;
                    if (rs.getObject(p) == null) {
                        int pc = s.indexOf(col.name() + "__presence");
                        if (col.kind() == ColumnKind.STRING && dialect.emptyStringIsNull() && pc >= 0 && rs.getInt(pc + 1) == 2) {
                            d.utf8(new byte[0], 0, 0); // PRESENT_EMPTY: the presence column restores the empty string
                        } else {
                            d.nul();
                        }
                        continue;
                    }
                    switch (col.kind()) {
                        case INT32, OFFSET_SECONDS -> d.integer(rs.getInt(p));
                        case INT64 -> d.integer(rs.getLong(p));
                        case PRESENCE -> d.integer(rs.getShort(p));
                        case BOOLEAN -> d.bool(rs.getBoolean(p));
                        case FLOAT64 -> d.float64(rs.getDouble(p));
                        case DECIMAL -> d.unscaled(rs.getBigDecimal(p).setScale(col.scale(), RoundingMode.UNNECESSARY).unscaledValue());
                        case STRING -> {
                            byte[] b = rs.getString(p).getBytes(StandardCharsets.UTF_8);
                            d.utf8(b, 0, b.length);
                        }
                        case DATE -> d.integer(rs.getObject(p, LocalDate.class).toEpochDay());
                        case TIMESTAMP_LOCAL -> d.integer(Support.count(rs.getObject(p, LocalDateTime.class).toInstant(ZoneOffset.UTC), col.unit()));
                        case TIMESTAMP_INSTANT -> d.integer(Support.count(dialect.instantType() ? rs.getObject(p, OffsetDateTime.class).toInstant()
                                : rs.getObject(p, LocalDateTime.class).toInstant(ZoneOffset.UTC), col.unit()));
                    }
                }
                out.append(d.pendingLine()).append('\n');
                d.acceptRow();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return out.toString();
    }

    void noLeaks(Tracking src, String app) throws InterruptedException {
        assertTrue(src.allClosed(), db() + ": " + src);
        long n = db().sessions(app);
        for (int i = 0; i < 100 && n > 0; i++) {
            Thread.sleep(50);
            n = db().sessions(app);
        }
        assertEquals(0, n, db() + ": sessions left for " + app);
    }

    long rows(String table) {
        return db().rows(table);
    }

    long markers(String marker) {
        return db().rows(marker);
    }

    Path feed(Path dir) throws Exception {
        return Support.feed(dir, corpus());
    }


    @Test
    void dialectIsDetectedAndVerified() throws Exception {
        String table = db().corpusTable("");
        Tracking src = new Tracking(db().source("xmlith-c-dialect"));
        JdbcTypedSink detect = new JdbcTypedSink(options(src, table).dialect(dialect()));
        assertDoesNotThrow(() -> detect.verify(schema()));
        JdbcOptions undetected = JdbcOptions.of(src, table);
        undetected = !dialect().signedZero() ? undetected.allowNegativeZeroAsZero() : undetected;
        undetected = dialect().emptyStringIsNull() ? undetected.allowEmptyStringAsNull() : undetected;
        undetected = !dialect().instantType() ? undetected.utcInstantsAsLocalTimestamps() : undetected;
        JdbcTypedSink auto = new JdbcTypedSink(undetected);
        TypedReport r = staged(corpus(), auto, typed());
        assertTrue(r.committed(), db() + ": " + r.transform().failure());
        assertEquals(dialect(), auto.dialect(), "detected from the driver metadata");
        JdbcDialect other = dialect() == JdbcDialect.POSTGRESQL ? JdbcDialect.H2 : JdbcDialect.POSTGRESQL;
        XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, table).dialect(other)
                .allowNegativeZeroAsZero().allowEmptyStringAsNull().utcInstantsAsLocalTimestamps()).verify(schema()));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        assertTrue(x.getMessage().contains("but the database is " + dialect()), x.getMessage());
        noLeaks(src, "xmlith-c-dialect");
    }


    @Test
    void corpusStagedReadsBackWithDocumentedDifferences() throws Exception {
        for (int[] v : new int[][] {{8192, 1000}, {1, 1}, {4, 3}}) {
            String table = db().corpusTable("");
            Tracking src = new Tracking(db().source("xmlith-c-staged"));
            JdbcTypedSink sink = new JdbcTypedSink(options(src, table).maxRowsPerExecute(v[1]));
            TypedReport r = staged(corpus(), sink, typed().withChunk(v[0], 1L << 20));
            assertTrue(r.committed(), db() + ": " + r.transform().failure());
            assertEquals(expected(), readback(table), db() + " chunk " + v[0] + " execute " + v[1]);
            assertEquals(6, sink.rowsWritten());
            assertEquals(6 - 6, r.rejected(), "documented rejected rows");
            assertEquals(1, src.commits.get());
            noLeaks(src, "xmlith-c-staged");
        }
        evidence("corpus STAGED readback = TypedCorpus.expected() with documented differences " + differences());
    }

    @Test
    void corpusIdempotentBatches(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-idem"));
        BatchReport r = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertTrue(r.complete(), db() + ": " + r.failure());
        assertEquals(3, r.batchesCommitted());
        assertEquals(expected(), readback(table));
        assertEquals(4, markers(marker), "three batch markers and a completion marker");
        BatchReport again = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertTrue(again.complete(), db() + ": " + again.failure());
        assertEquals(0, again.batchesCommitted());
        assertEquals(6, rows(table));
        noLeaks(src, "xmlith-c-idem");
        evidence("corpus idempotent batches: 3 committed, markers 4, rerun committed 0, rows " + rows(table));
    }

    @Test
    void corpusAtLeastOnceBatches(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-alo"));
        BatchReport r = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).atLeastOnceBatches()), 4);
        assertTrue(r.complete(), db() + ": " + r.failure());
        assertEquals(2, src.commits.get(), "one transaction per group");
        assertEquals(expected(), readback(table));
        noLeaks(src, "xmlith-c-alo");
    }

    /** Null, empty, whitespace-only and presence: MISSING/NIL are NULL told apart by presence; '' is a value (or NULL + presence 2). */
    @Test
    void nullEmptyAndPresence() throws Exception {
        String table = db().corpusTable("");
        assertTrue(staged(corpus(), new JdbcTypedSink(options(db().source("xmlith-c-empty"), table)), typed()).committed());
        String sql = "SELECT " + db().q("s") + ", " + db().q("s__presence") + ", " + db().q("s2") + " FROM " + db().q(table) + " WHERE "
                + db().q("id") + " = ";
        List<String> r2 = row(sql + 2);
        assertEquals(java.util.Arrays.asList(null, "0", null), r2, "MISSING: NULL, presence 0");
            assertEquals(java.util.Arrays.asList(null, "1", dialect().emptyStringIsNull() ? null : ""), row(sql + 3), "NIL: NULL, presence 1; s2 ''");
            assertEquals(java.util.Arrays.asList(dialect().emptyStringIsNull() ? null : "", "2", null), row(sql + 5), "PRESENT_EMPTY: presence 2");
            assertEquals("   ", row(sql + 4).get(0), "whitespace-only kept");
        // finite rows only (every database): empty and whitespace-only strings, zero and false
        String t2 = db().corpusTable("");
        byte[] xml = TypedCorpus.feed(List.of(new TypedCorpus.Row(7, "<s></s><s2/><i>0</i><f>0</f><b>false</b>", null), new TypedCorpus.Row(8,
                "<s> </s><s2>  </s2>", null))).getBytes(StandardCharsets.UTF_8);
        assertTrue(staged(xml, new JdbcTypedSink(options(db().source("xmlith-c-empty"), t2)), typed()).committed());
        String sql2 = "SELECT " + db().q("s") + ", " + db().q("s__presence") + ", " + db().q("s2") + ", " + db().q("i") + ", " + db().q("b")
                + " FROM " + db().q(t2) + " WHERE " + db().q("id") + " = ";
        String empty = dialect().emptyStringIsNull() ? null : "";
        List<String> r7 = row(sql2 + 7);
        assertEquals(java.util.Arrays.asList(empty, "2", empty, "0"), r7.subList(0, 4), "PRESENT_EMPTY s (presence 2), '' s2, zero");
        assertFalse(Boolean.parseBoolean(r7.get(4)) || "1".equals(r7.get(4)), "false stays false: " + r7.get(4));
        assertEquals(java.util.Arrays.asList(" ", "3", "  "), row(sql2 + 8).subList(0, 3), "whitespace-only strings are values");
        evidence("empty string: " + (dialect().emptyStringIsNull() ? "stored as NULL; presence 2 keeps PRESENT_EMPTY" : "kept as ''")
                + "; whitespace-only kept; MISSING/NIL NULL with presence 0/1");
    }

    List<String> row(String sql) throws SQLException {
        try (Connection c = db().admin(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next(), sql);
            List<String> l = new ArrayList<>();
            for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                l.add(rs.getString(i));
            }
            return l;
        }
    }


    @Test
    void lossyColumnTypesAndUndecidedMappingsAreRejectedAtOpen() throws Exception {
        Tracking src = new Tracking(db().source("xmlith-c-reject"));
        List<String> seen = new ArrayList<>();
        for (String[] v : db().rejectedTypes()) {
            String table = db().corpusTable(Map.of(v[0], v[1]), "");
            JdbcTypedSink sink = new JdbcTypedSink(options(src, table));
            XmlException x = assertThrows(XmlException.class, () -> sink.verify(schema()), v[0] + " " + v[1]);
            assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, x.code(), v[0] + " " + v[1] + ": " + x.getMessage());
            TypedReport r = staged(corpus(), new JdbcTypedSink(options(src, table)), typed());
            assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, r.transform().failure().code(), v[0] + " " + v[1]);
            assertEquals(0, rows(table));
            seen.add(v[0] + " " + v[1]);
        }
        // undecided mappings: each explicit decision withheld is a rejection before any connection
        String table = db().corpusTable("");
        List<String> undecided = new ArrayList<>();
        if (!dialect().nonFiniteDoubles()) {
            XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(src, table)).verify(TypedCorpus.schema()));
            assertTrue(x.getMessage().contains("rejectNonFinite"), x.getMessage());
            undecided.add("FLOAT64 without rejectNonFinite");
        }
        if (!dialect().signedZero()) {
            JdbcOptions o = JdbcOptions.of(src, table).dialect(dialect()).allowEmptyStringAsNull().utcInstantsAsLocalTimestamps();
            XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(o).verify(schema()));
            assertTrue(x.getMessage().contains("allowNegativeZeroAsZero"), x.getMessage());
            undecided.add("FLOAT64 without allowNegativeZeroAsZero");
        }
        if (dialect().emptyStringIsNull()) {
            JdbcOptions o = JdbcOptions.of(src, table).dialect(dialect()).allowNegativeZeroAsZero();
            XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(o).verify(schema()));
            assertTrue(x.getMessage().contains("allowEmptyStringAsNull"), x.getMessage());
            undecided.add("STRING without presence or allowEmptyStringAsNull");
        }
        if (!dialect().instantType()) {
            JdbcOptions o = JdbcOptions.of(src, table).dialect(dialect()).allowNegativeZeroAsZero();
            XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(o).verify(schema()));
            assertTrue(x.getMessage().contains("utcInstantsAsLocalTimestamps"), x.getMessage());
            undecided.add("TIMESTAMP_INSTANT without utcInstantsAsLocalTimestamps");
        }
        BatchSchema nanos = TypedCorpus.mapping(TypedCorpus.plan()).rejectNonFinite("f").timestamps("ts",
                io.github.xmlith.pipeline.typed.TimestampUnit.NANOS).build();
        if (dialect().maxFractionDigits() < 9) {
            XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(src, table)).verify(nanos));
            assertTrue(x.getMessage().contains("allowTimestampTruncation"), x.getMessage());
            undecided.add("NANOS timestamps without allowTimestampTruncation");
        }
        assertEquals(0, src.opened.get() - src.closed.get());
        noLeaks(src, "xmlith-c-reject");
        evidence("rejected at open (TRANSFORM_UNSUPPORTED, zero rows): " + seen + "; undecided mappings rejected: " + undecided);
    }

    /** Every alternative column type the dialect's rules accept round-trips the corpus exactly (one table per variant set). */
    @Test
    void acceptedColumnVariantsRoundTrip() throws Exception {
        Tracking src = new Tracking(db().source("xmlith-c-accept"));
        List<String> seen = new ArrayList<>();
        for (Map<String, String> v : db().acceptedTypes()) {
            String table = db().corpusTable(v, "");
            assertDoesNotThrow(() -> new JdbcTypedSink(options(src, table)).verify(schema()), v.toString());
            TypedReport r = staged(corpus(), new JdbcTypedSink(options(src, table)), typed());
            assertTrue(r.committed(), db() + " " + v + ": " + r.transform().failure());
            assertEquals(expected(), readback(table), db() + " " + v);
            seen.add(v.toString());
        }
        noLeaks(src, "xmlith-c-accept");
        evidence("accepted column variants round-trip exactly: " + seen);
    }

    /**
     * Where doubles cannot be non-finite: NaN/±Infinity fail conversion before any output (FAIL: TRANSFORM_CONVERSION,
     * zero rows; REJECT_RECORD: the three records are excluded and counted, the others delivered).
     */
    @Test
    void nonFiniteDoublesAreRejected() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(dialect().nonFiniteDoubles(), "this database stores NaN/±Infinity (corpus test)");
        String table = db().corpusTable("");
        Tracking src = new Tracking(db().source("xmlith-c-nonfinite"));
        TypedReport fail = staged(TypedCorpus.feedBytes(), new JdbcTypedSink(options(src, table)), TypedOptions.defaults());
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, fail.transform().failure().code());
        assertEquals(0, rows(table));
        TypedReport reject = staged(TypedCorpus.feedBytes(), new JdbcTypedSink(options(src, table)), TypedOptions.defaults().rejectingRecords());
        assertTrue(reject.committed(), String.valueOf(reject.transform().failure()));
        assertEquals(3, reject.rejected());
        assertEquals("1,2,6", ids(table));
        noLeaks(src, "xmlith-c-nonfinite");
        evidence("non-finite doubles: FAIL -> TRANSFORM_CONVERSION, 0 rows; REJECT_RECORD -> 3 rejected, rows " + ids(table));
    }

    String ids(String table) throws SQLException {
        List<String> l = new ArrayList<>();
        try (Connection c = db().admin(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT " + db().q("id") + " FROM "
                + db().q(table) + " ORDER BY " + db().q("id"))) {
            while (rs.next()) {
                l.add(rs.getString(1));
            }
        }
        return String.join(",", l);
    }


    @Test
    void stagedMidDocumentFailureRollsBack() throws Exception {
        String table = db().corpusTable("");
        Tracking src = new Tracking(db().source("xmlith-c-rollback"));
        List<TypedCorpus.Row> rows = corpusRows();
        rows.add(new TypedCorpus.Row(9, "<i>2147483648</i>", null));
        TypedReport r = staged(TypedCorpus.feed(rows).getBytes(StandardCharsets.UTF_8), new JdbcTypedSink(options(src, table)
                .maxRowsPerExecute(1)), typed().withChunk(1, 1L << 20));
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, r.transform().failure().code());
        assertTrue(src.executeBatches.get() >= 5, "rows reached the server before the failure: " + src);
        assertEquals(0, rows(table));
        noLeaks(src, "xmlith-c-rollback");
        evidence("STAGED mid-document failure: executeBatch " + src.executeBatches + ", rows 0");
    }

    /** CHECK (id <> 7) fails group 1 (ids 6, 7) after id 6 was executed: nothing of the group remains, group 0 stays. */
    /** Conversion rejections, a zero-row group, marker row counts and the completion marker; resume. */
    @Test
    void conversionRejectionsAndZeroRowGroup(@TempDir Path dir) throws Exception {
        String table = db().table(db().name("rej"), "x", "DECIMAL(2,0)");
        String marker = db().markerTable();
        Path in = Support.feed(dir, TypedCorpus.Rejection.bytes());
        Tracking src = new Tracking(db().source("xmlith-c-rej"));
        java.util.function.Supplier<BatchReport> run = () -> io.github.xmlith.pipeline.Pipeline.runTypedBatches(Support.E,
                TypedCorpus.Rejection.plan(), io.github.xmlith.XmlSource.path(in), TypedCorpus.Rejection.schema(),
                new JdbcTypedSink(options(src, table).idempotentBatches(marker)), io.github.xmlith.pipeline.PipelineOptions.staged(),
                io.github.xmlith.pipeline.BatchOptions.of(TypedCorpus.Rejection.BATCH_RECORDS, dir.resolve("ck")),
                io.github.xmlith.pipeline.typed.TypedOptions.defaults().rejectingRecords());
        BatchReport r = run.get();
        TypedCorpus.Rejection.check(r);
        assertEquals(TypedCorpus.Rejection.ROWS, rows(table));
        assertEquals(8, db().count("SELECT SUM(" + db().q("x") + ") FROM " + db().q(table)), "values 1, 2, 5");
        assertEquals(TypedCorpus.Rejection.BATCHES + 1, markers(marker), "three batch markers (one with zero rows) and a completion marker");
        for (int i = 0; i < TypedCorpus.Rejection.BATCHES; i++) {
            assertEquals(TypedCorpus.Rejection.ROWS_PER_BATCH[i], db().count("SELECT " + db().q("row_count") + " FROM " + db().q(marker)
                    + " WHERE " + db().q("batch_index") + " = " + i), "marker row_count of batch " + i);
        }
        assertEquals(TypedCorpus.Rejection.ROWS, db().count("SELECT " + db().q("row_count") + " FROM " + db().q(marker) + " WHERE "
                + db().q("batch_index") + " = " + TypedCorpus.Rejection.BATCHES), "completion marker row_count = committed rows");
        BatchReport again = run.get();
        TypedCorpus.Rejection.check(again);
        assertEquals(0, again.batchesCommitted());
        assertEquals(TypedCorpus.Rejection.BATCHES, again.batchesSkipped(), "every batch reconciled by digest and marker row_count");
        assertEquals(TypedCorpus.Rejection.ROWS, rows(table));
        noLeaks(src, "xmlith-c-rej");
        evidence("rejection case: rows 3, markers row_count 2/0/1, completion 3, resume skipped 3");
    }

    /** An update count contradicting the insertion contract (0 rows) fails the group, which is rolled back. */
    @Test
    void contradictingUpdateCountRollsBackTheGroup(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-count"));
        src.rewriteCounts = (n, counts) -> {
            if (n == 2) {
                counts[0] = 0; // the database says the first insert of group 1 inserted nothing
            }
            return counts;
        };
        BatchReport r = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertFalse(r.complete());
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_FAILED, r.failure().code(), r.failure().getMessage());
        assertTrue(r.failure().getMessage().contains("affected no row"), r.failure().getMessage());
        assertEquals(0, r.lastCommittedBatch());
        assertEquals(2, r.committedRecords());
        assertEquals(2, rows(table), "group 1 rolled back: its rows did reach the server and are gone");
        assertEquals(1, markers(marker), "no marker for the failed group");
        src.rewriteCounts = null;
        BatchReport again = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertTrue(again.complete(), String.valueOf(again.failure()));
        assertEquals(expected(), readback(table));
        noLeaks(src, "xmlith-c-count");
        evidence("update count 0 -> OUTPUT_COMMIT_FAILED, group rolled back, resume complete");
    }

    @Test
    void constraintViolationRollsBackTheGroup(@TempDir Path dir) throws Exception {
        String table = db().corpusTable(", CONSTRAINT " + db().q(db().name("ck")) + " CHECK (" + db().q("id") + " <> 7)");
        byte[] xml = TypedCorpus.feed(List.of(TypedCorpus.ROWS.get(0), TypedCorpus.ROWS.get(1), TypedCorpus.ROWS.get(5), new TypedCorpus.Row(7,
                TypedCorpus.ROWS.get(0).xml(), null))).getBytes(StandardCharsets.UTF_8); // finite rows only: two per group everywhere
        String marker = db().markerTable();
        Tracking src = new Tracking(db().source("xmlith-c-check"));
        BatchReport r = batches(Support.feed(dir, xml), dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)
                .maxRowsPerExecute(1)), 2);
        assertFalse(r.complete());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r.failure().code());
        assertTrue(r.failure().getMessage().contains("SQLState"), r.failure().getMessage());
        assertEquals(0, r.lastCommittedBatch());
        assertEquals(2, rows(table), "group 0 stays; nothing of group 1");
        assertEquals(0, db().count("SELECT COUNT(*) FROM " + db().q(table) + " WHERE " + db().q("id") + " = 6"), "id 6 was executed, then "
                + "rolled back with its group");
        assertTrue(src.executeBatches.get() >= 3, "ids 1, 2 and 6 were executed one by one: " + src);
        assertEquals(1, markers(marker));
        noLeaks(src, "xmlith-c-check");
        evidence("constraint violation: " + r.failure().getMessage().replaceAll(".*\\((SQLState[^)]*)\\).*", "$1") + "; rows " + rows(table));
    }

    @Test
    void lostCommitAcknowledgementReconciles(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-ack"));
        src.loseAckOnCommit = 3; // the last batch (ids 5, 6): id 6 reaches every database
        BatchReport first = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, first.failure().code());
        assertEquals(6, rows(table), "batch 2 committed although unacknowledged");
        Tracking src2 = new Tracking(db().source("xmlith-c-ack"));
        JdbcTypedSink sink2 = new JdbcTypedSink(options(src2, table).idempotentBatches(marker));
        BatchReport resumed = batches(in, dir.resolve("ck"), sink2, 2);
        assertTrue(resumed.complete(), db() + ": " + resumed.failure());
        assertEquals(1, resumed.batchesReconciled());
        assertEquals(1, sink2.duplicateGroups());
        assertEquals(6, rows(table), "no duplicate rows");
        assertEquals(expected(), readback(table));
        noLeaks(src, "xmlith-c-ack");
        noLeaks(src2, "xmlith-c-ack");
        evidence("lost commit acknowledgement of batch 2 (idempotent): resume reconciled 1, rows " + rows(table) + ", markers " + markers(marker));

        // at-least-once: refused unless duplicates are accepted, then batch 2 is delivered twice
        String alo = db().corpusTable("");
        Tracking src3 = new Tracking(db().source("xmlith-c-ack"));
        src3.loseAckOnCommit = 3;
        Path ck = dir.resolve("ck-alo");
        batches(in, ck, new JdbcTypedSink(options(src3, alo).atLeastOnceBatches()), 2);
        BatchReport refused = batches(in, ck, new JdbcTypedSink(options(src3, alo).atLeastOnceBatches()), 2);
        assertEquals(XmlErrorCode.CHECKPOINT_UNCERTAIN, refused.failure().code());
        BatchReport dup = batches(in, ck, new JdbcTypedSink(options(src3, alo).atLeastOnceBatches()), BatchOptions.of(2, ck)
                .acceptingDuplicates(), PipelineOptions.staged());
        assertTrue(dup.complete(), db() + ": " + dup.failure());
        assertEquals(8, rows(alo), "at-least-once duplicates batch 2");
        noLeaks(src3, "xmlith-c-ack");
        evidence("lost commit acknowledgement of batch 2 (at-least-once): resume refused CHECKPOINT_UNCERTAIN; accepting duplicates rows " + 6 + " -> "
                + rows(alo));
    }

    /** The same document under a fresh checkpoint (same run identity, same batch keys) writes nothing again. */
    @Test
    void duplicateReplayWritesNothing(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-replay"));
        assertTrue(batches(in, dir.resolve("ck1"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2).complete());
        JdbcTypedSink again = new JdbcTypedSink(options(src, table).idempotentBatches(marker));
        BatchReport r = batches(in, dir.resolve("ck2"), again, 2);
        assertTrue(r.complete(), db() + ": " + r.failure());
        assertEquals(3, again.duplicateGroups());
        assertEquals(0, again.rowsWritten());
        assertEquals(6, rows(table));
        assertEquals(4, markers(marker));
        noLeaks(src, "xmlith-c-replay");
    }

    /** Two runs submit the same keys concurrently: run B waits on A's uncommitted marker, then writes nothing. */
    @Test
    void concurrentDuplicateSubmission(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        JdbcTypedSink a = new JdbcTypedSink(options(db().source("xmlith-c-dup-a"), table).idempotentBatches(marker));
        JdbcTypedSink b = new JdbcTypedSink(options(db().source("xmlith-c-dup-b"), table).idempotentBatches(marker));
        CountDownLatch aHolds = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean();
        AtomicBoolean lockWait = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Thread[] ta = new Thread[1];
        try {
            BatchReport[] r = Support.hooked(p -> {
                if (Thread.currentThread() == ta[0] && p.equals("before-sink-commit") && first.compareAndSet(false, true)) {
                    aHolds.countDown();
                    for (int i = 0; i < 600 && !lockWait.get(); i++) {
                        if (db().lockWaiting("xmlith-c-dup-b")) {
                            lockWait.set(true);
                        } else {
                            JdbcTransactionTest.sleep(50);
                        }
                    }
                }
            }, () -> {
                try {
                    Future<BatchReport> fa = pool.submit(() -> {
                        ta[0] = Thread.currentThread();
                        return batches(in, dir.resolve("ck-a"), a, 2);
                    });
                    assertTrue(aHolds.await(120, TimeUnit.SECONDS));
                    Future<BatchReport> fb = pool.submit(() -> batches(in, dir.resolve("ck-b"), b, 2));
                    return new BatchReport[] {fa.get(180, TimeUnit.SECONDS), fb.get(180, TimeUnit.SECONDS)};
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertTrue(r[0].complete(), db() + " A: " + r[0].failure());
            assertTrue(r[1].complete(), db() + " B: " + r[1].failure());
        } finally {
            pool.shutdownNow();
        }
        assertTrue(lockWait.get(), db() + ": run B waited on run A's marker lock");
        assertEquals(3, a.groupsCommitted() + b.groupsCommitted());
        assertEquals(3, a.duplicateGroups() + b.duplicateGroups());
        assertEquals(6, rows(table));
        assertEquals(4, markers(marker));
        evidence("concurrent duplicate submission: lock wait observed " + lockWait.get() + "; A committed " + a.groupsCommitted() + " dup "
                + a.duplicateGroups() + "; B committed " + b.groupsCommitted() + " dup " + b.duplicateGroups() + "; rows " + rows(table)
                + ", markers " + markers(marker));
    }

    @Test
    void cancellationKeepsThePrefixAndResumes(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking(db().source("xmlith-c-cancel"));
        RunControl control = new RunControl();
        BatchReport first = Support.hooked(p -> {
            if (p.equals("after-checkpoint")) {
                control.cancel();
            }
        }, () -> batches(in, ck, new JdbcTypedSink(options(src, table).idempotentBatches(marker)), BatchOptions.of(2, ck), PipelineOptions
                .staged().withControl(control)));
        assertEquals(XmlErrorCode.CANCELLED, first.failure().code());
        assertEquals(2, rows(table));
        BatchReport resumed = batches(in, ck, new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertTrue(resumed.complete(), db() + ": " + resumed.failure());
        assertEquals(expected(), readback(table));
        noLeaks(src, "xmlith-c-cancel");
    }

    @Test
    void disconnectionRollsBackAndResumes(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking(db().source("xmlith-c-kill"));
        AtomicInteger commits = new AtomicInteger();
        AtomicInteger killed = new AtomicInteger();
        BatchReport first = Support.hooked(p -> {
            if (p.equals("before-sink-commit") && commits.incrementAndGet() == 2) {
                killed.set((int) db().kill("xmlith-c-kill"));
            }
        }, () -> batches(in, ck, new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2));
        assertTrue(killed.get() >= 1, db() + ": the sink's session was killed");
        assertFalse(first.complete());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, first.failure().code(), db() + ": " + first.failure());
        assertEquals(2, rows(table), "batch 1 rolled back with the session");
        BatchReport resumed = batches(in, ck, new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertTrue(resumed.complete(), db() + ": " + resumed.failure());
        assertEquals(expected(), readback(table));
        assertEquals(4, markers(marker));
        noLeaks(src, "xmlith-c-kill");
        evidence("session killed before batch 1 commit: " + first.failure().getMessage().replaceAll(".*\\((SQLState[^)]*)\\).*", "$1")
                + "; resume rows " + rows(table));
    }

    /** A key committed with other content is CHECKPOINT_MISMATCH on a resume and on a fresh run; nothing is written. */
    @Test
    void conflictingContentForACommittedKey(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().markerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-conflict"));
        assertTrue(batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2).complete());
        db().exec("UPDATE " + db().q(marker) + " SET " + db().q("typed_sha256") + " = '" + "0".repeat(64) + "' WHERE " + db().q("batch_index")
                + " = 1 AND " + db().q("batch_key") + " NOT LIKE 'complete:%'");
        BatchReport resumed = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, resumed.failure().code(), String.valueOf(resumed.failure()));
        BatchReport fresh = batches(in, dir.resolve("ck-fresh"), new JdbcTypedSink(options(src, table).idempotentBatches(marker)), 2);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, fresh.failure().code(), String.valueOf(fresh.failure()));
        assertTrue(fresh.failure().getMessage().contains("different content"), fresh.failure().getMessage());
        assertEquals(6, rows(table));
        assertEquals(4, markers(marker));
        noLeaks(src, "xmlith-c-conflict");
        evidence("conflicting digest for a committed key: resume and fresh run CHECKPOINT_MISMATCH; rows 6, markers 4 unchanged");
    }


    JdbcTypedSink recoverySink(ConnectionSource src, String table, String marker) {
        return new JdbcTypedSink(options(src, table).markerRecoveryBatches(marker));
    }

    /** Runs batches of 2 and cancels after {@code committed} groups: a committed prefix to resume or to corrupt. */
    BatchReport partial(Path in, Path ck, ConnectionSource src, String table, String marker, int committed) {
        RunControl control = new RunControl();
        AtomicInteger n = new AtomicInteger();
        return Support.hooked(p -> {
            if (p.equals("after-sink-commit") && n.incrementAndGet() == committed) {
                control.cancel();
            }
        }, () -> batches(in, ck, recoverySink(src, table, marker), BatchOptions.of(2, ck), PipelineOptions.staged().withControl(control)));
    }

    @Test
    void markerRecoveryCorpusWithOneLocalRecordPerRun(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().recoveryMarkerTable();
        Path in = feed(dir);
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking(db().source("xmlith-c-mrec"));
        AtomicInteger perBatch = new AtomicInteger();
        AtomicInteger runRecord = new AtomicInteger();
        BatchReport r = Support.hooked(p -> {
            if (p.equals("after-checkpoint")) {
                perBatch.incrementAndGet();
            } else if (p.equals("after-run-record")) {
                runRecord.incrementAndGet();
            }
        }, () -> batches(in, ck, recoverySink(src, table, marker), 2));
        assertTrue(r.complete(), db() + ": " + r.failure());
        assertEquals(3, r.batchesCommitted());
        assertEquals(0, perBatch.get(), "no checkpoint per batch");
        assertEquals(1, runRecord.get(), "one run record");
        assertEquals(4, src.commits.get(), "one transaction per group (rows + marker) and one for the completion marker");
        assertEquals(expected(), readback(table));
        assertEquals(4, markers(marker), "three batch markers and a completion marker");
        assertEquals(3, db().count("SELECT COUNT(*) FROM " + db().q(marker) + " WHERE " + db().q("status") + " = 'COMMITTED'"));
        assertEquals(6, db().count("SELECT SUM(" + db().q("first_record") + ") FROM " + db().q(marker) + " WHERE " + db().q("status")
                + " = 'COMMITTED'"), "ordinal ranges 0+2, 2+2, 4+2");
        assertEquals(6, db().count("SELECT SUM(" + db().q("record_count") + ") FROM " + db().q(marker) + " WHERE " + db().q("status")
                + " = 'COMMITTED'"));
        var rec = io.github.xmlith.pipeline.internal.Checkpoint.read(ck);
        assertEquals("destination-markers", rec.get("recovery"));
        assertEquals(-1, rec.getLong("lastBatch"), "the run record never counts batches");
        assertEquals("COMPLETE", rec.get("status"));
        BatchReport again = batches(in, ck, recoverySink(src, table, marker), 2);
        assertTrue(again.complete(), db() + ": " + again.failure());
        assertEquals(0, again.batchesCommitted());
        assertEquals(3, again.batchesSkipped(), "replayed and verified against the destination prefix");
        JdbcTypedSink lost = recoverySink(src, table, marker);
        BatchReport noRecord = batches(in, dir.resolve("ck-lost"), lost, 2);
        assertTrue(noRecord.complete(), db() + ": " + noRecord.failure());
        assertTrue(noRecord.resumed(), "a lost run record resumes from the destination");
        assertEquals(0, lost.rowsWritten());
        assertEquals(6, rows(table));
        assertEquals(4, markers(marker));
        noLeaks(src, "xmlith-c-mrec");
        evidence("marker recovery corpus: 3 committed, 0 per-batch checkpoints, 1 run record, 4 commits, markers 4; rerun verified 3; lost "
                + "run record: resumed from the destination, rows written 0");
    }

    @Test
    void markerRecoveryLostAcknowledgements(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().recoveryMarkerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-mack"));
        src.loseAckOnCommit = 3; // batch 2 (ids 5, 6) commits, its acknowledgement is lost
        BatchReport first = batches(in, dir.resolve("ck"), recoverySink(src, table, marker), 2);
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, first.failure().code());
        assertEquals(6, rows(table));
        Tracking src2 = new Tracking(db().source("xmlith-c-mack"));
        JdbcTypedSink sink2 = recoverySink(src2, table, marker);
        BatchReport resumed = batches(in, dir.resolve("ck"), sink2, 2);
        assertTrue(resumed.complete(), db() + ": " + resumed.failure());
        assertEquals(0, resumed.batchesCommitted(), "batch 2 is in the destination prefix");
        assertEquals(3, resumed.batchesSkipped());
        assertEquals(0, sink2.rowsWritten());
        assertEquals(expected(), readback(table));
        assertEquals(4, markers(marker));
        // the completion marker's acknowledgement is lost: the resume finds it and writes nothing
        String t2 = db().corpusTable("");
        String m2 = db().recoveryMarkerTable();
        Tracking src3 = new Tracking(db().source("xmlith-c-mack"));
        src3.loseAckOnCommit = 4;
        BatchReport c1 = batches(in, dir.resolve("ck2"), recoverySink(src3, t2, m2), 2);
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, c1.failure().code());
        assertEquals(4, markers(m2), "the completion marker committed");
        BatchReport c2 = batches(in, dir.resolve("ck2"), recoverySink(new Tracking(db().source("xmlith-c-mack")), t2, m2), 2);
        assertTrue(c2.complete(), db() + ": " + c2.failure());
        assertEquals(0, c2.batchesCommitted());
        assertEquals(6, rows(t2));
        assertEquals(4, markers(m2));
        noLeaks(src, "xmlith-c-mack");
        noLeaks(src2, "xmlith-c-mack");
        evidence("marker recovery lost acknowledgements: batch 2 and completion committed unacknowledged; resumes wrote nothing, rows 6");
    }

    @Test
    void markerRecoveryConcurrentSubmission(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().recoveryMarkerTable();
        Path in = feed(dir);
        JdbcTypedSink a = recoverySink(db().source("xmlith-c-mdup-a"), table, marker);
        JdbcTypedSink b = recoverySink(db().source("xmlith-c-mdup-b"), table, marker);
        CountDownLatch aHolds = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean();
        AtomicBoolean lockWait = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Thread[] ta = new Thread[1];
        try {
            BatchReport[] r = Support.hooked(p -> {
                if (Thread.currentThread() == ta[0] && p.equals("before-sink-commit") && first.compareAndSet(false, true)) {
                    aHolds.countDown();
                    for (int i = 0; i < 600 && !lockWait.get(); i++) {
                        if (db().lockWaiting("xmlith-c-mdup-b")) {
                            lockWait.set(true);
                        } else {
                            JdbcTransactionTest.sleep(50);
                        }
                    }
                }
            }, () -> {
                try {
                    Future<BatchReport> fa = pool.submit(() -> {
                        ta[0] = Thread.currentThread();
                        return batches(in, dir.resolve("ck-a"), a, 2);
                    });
                    assertTrue(aHolds.await(120, TimeUnit.SECONDS));
                    Future<BatchReport> fb = pool.submit(() -> batches(in, dir.resolve("ck-b"), b, 2));
                    return new BatchReport[] {fa.get(180, TimeUnit.SECONDS), fb.get(180, TimeUnit.SECONDS)};
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertTrue(r[0].complete(), db() + " A: " + r[0].failure());
            assertTrue(r[1].complete(), db() + " B: " + r[1].failure());
        } finally {
            pool.shutdownNow();
        }
        assertTrue(lockWait.get(), db() + ": run B waited on run A's marker lock");
        assertEquals(3, a.groupsCommitted() + b.groupsCommitted());
        assertEquals(6, rows(table));
        assertEquals(4, markers(marker));
        assertEquals(expected(), readback(table));
        evidence("marker recovery concurrent submission: lock wait " + lockWait.get() + "; A committed " + a.groupsCommitted() + " dup "
                + a.duplicateGroups() + "; B committed " + b.groupsCommitted() + " dup " + b.duplicateGroups() + "; rows " + rows(table));
    }

    @Test
    void markerRecoveryCancellationAndDisconnectionResume(@TempDir Path dir) throws Exception {
        String table = db().corpusTable("");
        String marker = db().recoveryMarkerTable();
        Path in = feed(dir);
        Tracking src = new Tracking(db().source("xmlith-c-mcancel"));
        BatchReport first = partial(in, dir.resolve("ck"), src, table, marker, 1);
        assertEquals(XmlErrorCode.CANCELLED, first.failure().code());
        assertEquals(2, rows(table));
        assertEquals(1, markers(marker));
        BatchReport resumed = batches(in, dir.resolve("ck"), recoverySink(src, table, marker), 2);
        assertTrue(resumed.complete(), db() + ": " + resumed.failure());
        assertEquals(2, resumed.batchesCommitted());
        assertEquals(1, resumed.batchesSkipped());
        assertEquals(expected(), readback(table));
        noLeaks(src, "xmlith-c-mcancel");

        String t2 = db().corpusTable("");
        String m2 = db().recoveryMarkerTable();
        Tracking src2 = new Tracking(db().source("xmlith-c-mkill"));
        AtomicInteger commits = new AtomicInteger();
        AtomicInteger killed = new AtomicInteger();
        BatchReport k = Support.hooked(p -> {
            if (p.equals("before-sink-commit") && commits.incrementAndGet() == 2) {
                killed.set((int) db().kill("xmlith-c-mkill"));
            }
        }, () -> batches(in, dir.resolve("ck2"), recoverySink(src2, t2, m2), 2));
        assertTrue(killed.get() >= 1, db() + ": the sink's session was killed");
        assertEquals(XmlErrorCode.SINK_IO_ERROR, k.failure().code(), db() + ": " + k.failure());
        assertEquals(2, rows(t2), "batch 1 and its claimed marker rolled back with the session");
        assertEquals(1, markers(m2));
        BatchReport kr = batches(in, dir.resolve("ck2"), recoverySink(src2, t2, m2), 2);
        assertTrue(kr.complete(), db() + ": " + kr.failure());
        assertEquals(expected(), readback(t2));
        assertEquals(4, markers(m2));
        noLeaks(src2, "xmlith-c-mkill");
        evidence("marker recovery: cancelled after batch 0 -> resume committed 2, verified 1; session killed before batch 1 commit -> rows 2, "
                + "resume complete");
    }

    /** A gap, a corrupted status, digest, ordinal range or row count, and markers beyond the document: refused, nothing written. */
    @Test
    void markerRecoveryRefusesAnInconsistentPrefix(@TempDir Path dir) throws Exception {
        String q = "UPDATE %s SET %s WHERE " + db().q("batch_index") + " = %d AND " + db().q("status") + " = 'COMMITTED'";
        String[][] cases = {
            {"gap", "DELETE FROM %s WHERE " + db().q("batch_index") + " = 0 AND " + db().q("status") + " = 'COMMITTED'"},
            {"status", String.format(q, "%s", db().q("status") + " = 'PENDING'", 1)},
            {"digest", String.format(q, "%s", db().q("typed_sha256") + " = '" + "0".repeat(64) + "'", 0)},
            {"ordinal", String.format(q, "%s", db().q("first_record") + " = 5", 1)},
            {"rows", String.format(q, "%s", db().q("row_count") + " = 1", 0)},
            {"beyond", null},
        };
        Path in = feed(dir);
        for (String[] c : cases) {
            String table = db().corpusTable("");
            String marker = db().recoveryMarkerTable();
            Path ck = dir.resolve("ck-" + c[0]);
            Tracking src = new Tracking(db().source("xmlith-c-mbad"));
            assertEquals(XmlErrorCode.CANCELLED, partial(in, ck, src, table, marker, 2).failure().code());
            if (c[1] != null) {
                db().exec(String.format(c[1], db().q(marker)));
            } else {
                String id = db().string("SELECT " + db().q("run_identity") + " FROM " + db().q(marker) + " WHERE " + db().q("batch_index") + " = 0");
                for (int i = 2; i < 4; i++) {
                    db().exec("INSERT INTO " + db().q(marker) + " (" + db().q("batch_key") + ", " + db().q("run_id") + ", " + db().q("run_identity")
                            + ", " + db().q("batch_index") + ", " + db().q("first_record") + ", " + db().q("record_count") + ", " + db().q("typed_sha256")
                            + ", " + db().q("row_count") + ", " + db().q("status") + ", " + db().q("committed_at") + ") VALUES ('fake-" + i + "', 'x', '"
                            + id + "', " + i + ", " + 2 * i + ", 2, '" + "a".repeat(64) + "', 2, 'COMMITTED', CURRENT_TIMESTAMP)");
                }
            }
            long rowsBefore = rows(table);
            long markersBefore = markers(marker);
            BatchReport r = batches(in, ck, recoverySink(src, table, marker), 2);
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, r.failure() == null ? null : r.failure().code(), db() + " " + c[0] + ": " + r.failure());
            assertEquals(0, r.batchesCommitted(), c[0]);
            assertEquals(rowsBefore, rows(table), c[0] + ": nothing written");
            assertEquals(markersBefore, markers(marker), c[0]);
            noLeaks(src, "xmlith-c-mbad");
        }
        evidence("marker recovery refuses gap, corrupted status/digest/ordinal/rows and markers beyond the document: CHECKPOINT_MISMATCH, "
                + "nothing written");
    }

    @Test
    void markerRecoveryRejectedRecordsAndZeroRowGroup(@TempDir Path dir) throws Exception {
        String table = db().table(db().name("mrej"), "x", "DECIMAL(2,0)");
        String marker = db().recoveryMarkerTable();
        Path in = Support.feed(dir, TypedCorpus.Rejection.bytes());
        Tracking src = new Tracking(db().source("xmlith-c-mrej"));
        java.util.function.Supplier<BatchReport> run = () -> io.github.xmlith.pipeline.Pipeline.runTypedBatches(Support.E,
                TypedCorpus.Rejection.plan(), io.github.xmlith.XmlSource.path(in), TypedCorpus.Rejection.schema(),
                recoverySink(src, table, marker), io.github.xmlith.pipeline.PipelineOptions.staged(),
                io.github.xmlith.pipeline.BatchOptions.of(TypedCorpus.Rejection.BATCH_RECORDS, dir.resolve("ck")),
                io.github.xmlith.pipeline.typed.TypedOptions.defaults().rejectingRecords());
        BatchReport r = run.get();
        TypedCorpus.Rejection.check(r);
        assertEquals(TypedCorpus.Rejection.ROWS, rows(table));
        assertEquals(TypedCorpus.Rejection.BATCHES + 1, markers(marker));
        for (int i = 0; i < TypedCorpus.Rejection.BATCHES; i++) {
            assertEquals(TypedCorpus.Rejection.ROWS_PER_BATCH[i], db().count("SELECT " + db().q("row_count") + " FROM " + db().q(marker)
                    + " WHERE " + db().q("batch_index") + " = " + i + " AND " + db().q("status") + " = 'COMMITTED'"), "row_count of batch " + i);
            assertEquals(Math.min(TypedCorpus.Rejection.BATCH_RECORDS, TypedCorpus.Rejection.RECORDS - i * TypedCorpus.Rejection.BATCH_RECORDS),
                    db().count("SELECT " + db().q("record_count") + " FROM " + db().q(marker) + " WHERE " + db().q("batch_index") + " = " + i
                    + " AND " + db().q("status") + " = 'COMMITTED'"), "record_count of batch " + i);
        }
        BatchReport again = run.get();
        TypedCorpus.Rejection.check(again);
        assertEquals(0, again.batchesCommitted());
        assertEquals(TypedCorpus.Rejection.BATCHES, again.batchesSkipped());
        assertEquals(TypedCorpus.Rejection.ROWS, rows(table));
        noLeaks(src, "xmlith-c-mrej");
        evidence("marker recovery rejection case: rows " + rows(table) + ", zero-row group marker kept, resume verified "
                + again.batchesSkipped());
    }

    /** Thrown by the crash hook: an abrupt stop at a crash point (the sink is then closed, as a dying process would be). */
    static final class Crash extends Error {
        Crash() {
            super("crash", null, false, false);
        }
    }

    byte[] rowsFeed(int n) {
        List<TypedCorpus.Row> base = corpusRows();
        List<TypedCorpus.Row> rows = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            TypedCorpus.Row c = base.get(k % base.size());
            rows.add(new TypedCorpus.Row(k + 1, c.xml(), c.expected()));
        }
        return TypedCorpus.feed(rows).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Randomized recovery (seeded): random document sizes and batch sizes; each attempt crashes at a random crash point and
     * occurrence until a final attempt completes; the local run record is sometimes lost between attempts. The final table
     * must equal a clean STAGED load of the same document (no lost, no duplicated row), with one marker per batch plus the
     * completion marker.
     */
    @Test
    void markerRecoveryRandomCrashes(@TempDir Path dir) throws Exception {
        String[] points = {"after-run-record", "before-sink-commit", "after-sink-commit", "before-sink-complete", "after-sink-complete",
            "after-complete-checkpoint"};
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(Long.getLong("xmlith.jdbc.crashSeed", 75L));
        int iterations = Integer.getInteger("xmlith.jdbc.crashIterations", 20);
        int crashes = 0;
        for (int it = 0; it < iterations; it++) {
            int n = 1 + rnd.nextInt(30);
            int batch = 1 + rnd.nextInt(7);
            Path in = Support.feed(Files.createDirectory(dir.resolve("it" + it)), rowsFeed(n));
            String ref = db().corpusTable("");
            assertTrue(staged(Files.readAllBytes(in), new JdbcTypedSink(options(db().source("xmlith-c-mfuzz"), ref)), typed()).committed());
            String table = db().corpusTable("");
            String marker = db().recoveryMarkerTable();
            Path ck = dir.resolve("ck" + it);
            Tracking src = new Tracking(db().source("xmlith-c-mfuzz"));
            BatchReport last = null;
            for (int attempt = 0; attempt < 6; attempt++) {
                String point = attempt < 4 && rnd.nextInt(4) != 0 ? points[rnd.nextInt(points.length)] : null;
                boolean repeated = "before-sink-commit".equals(point) || "after-sink-commit".equals(point); // once per batch
                int nth = repeated ? 1 + rnd.nextInt(Math.max(1, (n + batch - 1) / batch)) : 1;
                AtomicInteger seen = new AtomicInteger();
                if (rnd.nextInt(5) == 0) {
                    Support.deleteRecursively(ck); // the local run record is lost: the destination prefix decides
                }
                try {
                    last = Support.hooked(p -> {
                        if (p.equals(point) && seen.incrementAndGet() == nth) {
                            throw new Crash();
                        }
                    }, () -> {
                        try (JdbcTypedSink sink = recoverySink(src, table, marker)) {
                            return batches(in, ck, sink, BatchOptions.of(batch, ck), PipelineOptions.staged());
                        }
                    });
                    if (last.complete()) {
                        break;
                    }
                } catch (Crash c) {
                    crashes++;
                }
            }
            assertTrue(last != null && last.complete(), db() + " iteration " + it + ": " + (last == null ? "never completed" : last.failure()));
            assertEquals(readback(ref), readback(table), db() + " iteration " + it + " (n " + n + ", batch " + batch + ")");
            assertEquals((n + batch - 1) / batch + 1, markers(marker), db() + " iteration " + it);
            noLeaks(src, "xmlith-c-mfuzz");
        }
        evidence("marker recovery random crashes: " + iterations + " documents, " + crashes + " crashes at random points, every table equal "
                + "to a clean load");
    }

    /**
     * Two runs of different identities share one marker table while run A holds an uncommitted claimed marker: run B's
     * prefix scan, batches and completion must not wait for A (they touch only B's own marker rows).
     */
    @Test
    void markerRecoverySharedMarkerTableWithAnInFlightRun(@TempDir Path dir) throws Exception {
        String marker = db().recoveryMarkerTable();
        String ta = db().corpusTable("");
        String tb = db().corpusTable("");
        Path inA = Support.feed(Files.createDirectory(dir.resolve("a")), rowsFeed(6));
        Path inB = Support.feed(Files.createDirectory(dir.resolve("b")), rowsFeed(5));
        CountDownLatch aHolds = new CountDownLatch(1);
        CountDownLatch bDone = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Thread[] ta0 = new Thread[1];
        long[] bMillis = {-1};
        try {
            BatchReport[] r = Support.hooked(p -> {
                if (Thread.currentThread() == ta0[0] && p.equals("before-sink-commit") && first.compareAndSet(false, true)) {
                    aHolds.countDown();
                    try {
                        bDone.await(60, TimeUnit.SECONDS); // A keeps its claim open while B runs
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }, () -> {
                try {
                    Future<BatchReport> fa = pool.submit(() -> {
                        ta0[0] = Thread.currentThread();
                        return batches(inA, dir.resolve("ck-a"), recoverySink(db().source("xmlith-c-mshare-a"), ta, marker), 2);
                    });
                    assertTrue(aHolds.await(120, TimeUnit.SECONDS));
                    long t0 = System.nanoTime();
                    BatchReport rb = pool.submit(() -> batches(inB, dir.resolve("ck-b"), recoverySink(db().source("xmlith-c-mshare-b"), tb,
                            marker), 2)).get(180, TimeUnit.SECONDS);
                    bMillis[0] = (System.nanoTime() - t0) / 1_000_000;
                    bDone.countDown();
                    return new BatchReport[] {fa.get(180, TimeUnit.SECONDS), rb};
                } catch (Exception e) {
                    bDone.countDown();
                    throw new IllegalStateException(e);
                }
            });
            assertTrue(r[0].complete(), db() + " A: " + r[0].failure());
            assertTrue(r[1].complete(), db() + " B: " + r[1].failure());
        } finally {
            pool.shutdownNow();
        }
        assertTrue(bMillis[0] < 30_000, db() + ": run B waited " + bMillis[0] + " ms behind run A's in-flight marker");
        assertEquals(6, rows(ta));
        assertEquals(5, rows(tb));
        assertEquals(4 + 4, markers(marker), "3 + 1 markers per run");
        evidence("shared marker table, run A holding an uncommitted claim: run B completed in " + bMillis[0] + " ms; A then completed");
    }

    /**
     * Temporal edges under an odd JVM zone: a local time in the Europe/Berlin DST gap and overlap, dates and timestamps at
     * years 1 and 9999, instants whose UTC normalisation leaves years 1–9999 (1 BC, AD 10000). Written with the JVM default
     * Europe/Berlin, read back with America/St_Johns. Each row runs alone: it is either stored exactly (readback equals the
     * native reference sink) or refused with zero rows - never stored altered.
     */
    @Test
    void temporalEdgesUnderAnOddJvmZone(@TempDir Path dir) throws Exception {
        String[][] rows = {
            {"dst-gap", "<ts>2021-03-28T02:30:00</ts><ot>2021-03-28T02:30:00+01:00</ot>"},
            {"dst-overlap", "<ts>2021-10-31T02:30:00.000001</ts><ot>2021-10-31T02:30:00+02:00</ot>"},
            {"year-1", "<dd>0001-01-01</dd><ts>0001-01-01T00:00:00</ts><ot>0001-01-01T14:00:00+14:00</ot>"},
            {"year-9999", "<dd>9999-12-31</dd><ts>9999-12-31T23:59:59.999999</ts><ot>9999-12-31T09:59:59.999999-14:00</ot>"},
            {"instant-1-BC", "<ot>0001-01-01T00:00:00+14:00</ot>"},
            {"instant-AD-10000", "<ot>9999-12-31T23:59:59.999999-14:00</ot>"}};
        java.util.TimeZone before = java.util.TimeZone.getDefault();
        List<String> stored = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        Tracking src = new Tracking(db().source("xmlith-c-temporal"));
        try {
            for (String[] row : rows) {
                byte[] xml = TypedCorpus.feed(List.of(new TypedCorpus.Row(1, row[1], null))).getBytes(StandardCharsets.UTF_8);
                Path ref = dir.resolve(row[0]);
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Berlin"));
                assertTrue(Pipeline.runTyped(Support.E, TypedCorpus.plan(), XmlSource.bytes(xml), schema(), ReferenceTypedSink.file(ref),
                        PipelineOptions.staged(), typed()).committed(), row[0]);
                String table = db().corpusTable("");
                TypedReport r = staged(xml, new JdbcTypedSink(options(src, table)), typed());
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/St_Johns"));
                if (r.committed()) {
                    assertEquals(Files.readString(ref), readback(table), db() + " " + row[0] + ": stored exactly or not at all");
                    stored.add(row[0]);
                } else {
                    assertEquals(XmlErrorCode.SINK_IO_ERROR, r.transform().failure().code(), db() + " " + row[0] + ": " + r.transform().failure());
                    assertEquals(0, rows(table), db() + " " + row[0]);
                    refused.add(row[0] + " (" + r.transform().failure().getMessage().replaceAll(".*\\((SQLState[^)]*)\\).*", "$1")
                            .replaceAll(".*: (.*) — refused instead of being stored altered.*", "sink: $1") + ")");
                }
            }
        } finally {
            java.util.TimeZone.setDefault(before);
        }
        noLeaks(src, "xmlith-c-temporal");
        evidence("temporal edges (JVM zone Europe/Berlin write, America/St_Johns read): stored exactly " + stored + "; refused with zero "
                + "rows " + refused);
    }

    /** MySQL/MariaDB only: a non-transactional engine or a non-strict session is refused at open, before any row. */
    void requireInnoDbAndStrictMode() throws Exception {
        Tracking src = new Tracking(db().source("xmlith-c-innodb"));
        String myisam = db().corpusTable("");
        db().exec("ALTER TABLE " + db().q(myisam) + " ENGINE=MyISAM");
        XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(src, myisam)).verify(schema()));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        assertTrue(x.getMessage().contains("InnoDB"), x.getMessage());
        TypedReport r = staged(corpus(), new JdbcTypedSink(options(src, myisam)), typed());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r.transform().failure().code());
        assertEquals(0, rows(myisam));
        String table = db().corpusTable("");
        String marker = db().markerTable();
        db().exec("ALTER TABLE " + db().q(marker) + " ENGINE=MyISAM");
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(src, table).idempotentBatches(marker)).verify(schema()));
        assertTrue(x.getMessage().contains("marker table") && x.getMessage().contains("InnoDB"), x.getMessage());
        ConnectionSource lax = () -> {
            Connection c = src.open();
            try (Statement s = c.createStatement()) {
                s.execute("SET SESSION sql_mode = ''");
            }
            return c;
        };
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(lax, table)).verify(schema()));
        assertTrue(x.getMessage().contains("sql_mode"), x.getMessage());
        TypedReport r2 = staged(corpus(), new JdbcTypedSink(options(lax, table)), typed());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r2.transform().failure().code());
        assertEquals(0, rows(table));
        noLeaks(src, "xmlith-c-innodb");
        evidence("MyISAM data table, MyISAM marker table and sql_mode='' session refused at open (SINK_IO_ERROR), zero rows");
    }


    @Test
    void hostileNamesAndValuesAreInert() throws Exception {
        String suffix = db().name("");
        String table = "Order Lines € " + suffix;
        String column = "s; DROP TABLE victim" + suffix + "; --";
        String victim = "victim" + suffix;
        db().table(victim, "x", db().corpusTypes().get(0));
        db().table(table, "id", db().corpusTypes().get(0), column, db().corpusTypes().get(1));
        String value = "'); DROP TABLE " + victim + "; -- \" ` \\ $$ ;";
        String xml = "<feed><r id='1'><s>" + value + "</s></r></feed>";
        TransformPlan p = Transform.records("/feed/r", TypedCorpus.NS).required("id", "@id", FieldType.LONG).field("s", "s", FieldType.STRING)
                .toSink();
        Tracking src = new Tracking(db().source("xmlith-c-inject"));
        TypedReport r = Pipeline.runTyped(Support.E, p, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), TypedMapping.of(p).build(),
                new JdbcTypedSink(options(src, table).column("s", column)), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), db() + ": " + r.transform().failure());
        assertEquals(value, db().string("SELECT " + db().q(column) + " FROM " + db().q(table)));
        assertEquals(0, db().rows(victim), "the victim table still exists");
        assertThrows(IllegalArgumentException.class, () -> JdbcOptions.of(src, "x" + dialect().quote() + "; DROP TABLE " + victim));
        noLeaks(src, "xmlith-c-inject");
    }


    @Test
    void screening(@TempDir Path dir) throws Exception {
        int n = 10_000;
        StringBuilder x = new StringBuilder("<feed>");
        for (int i = 1; i <= n; i++) {
            x.append("<r id='").append(i).append("'><s>text ").append(i).append(" é😀</s><s2>v").append(i % 7).append("</s2><i>").append(i)
                    .append("</i><l>").append(i * 1000L).append("</l><bi>").append(i).append("</bi><d>").append(i).append(".1234</d><dr>1.5</dr>")
                    .append("<dt>0.10</dt><f>").append(i).append(".5</f><b>").append(i % 2 == 0).append("</b><dd>2024-02-29</dd>")
                    .append("<ts>2024-01-01T00:00:00.123456</ts><ot>2024-01-01T00:00:00Z</ot></r>");
        }
        byte[] xml = x.append("</feed>").toString().getBytes(StandardCharsets.UTF_8);
        Path ref = dir.resolve("ref.typed");
        TypedReport nat = Pipeline.runTyped(Support.E, TypedCorpus.plan(), XmlSource.bytes(xml), schema(), ReferenceTypedSink.file(ref),
                PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(nat.committed(), String.valueOf(nat.transform().failure()));
        String table = db().corpusTable("");
        Tracking src = new Tracking(db().source("xmlith-c-screen"));
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long a0 = mx.getCurrentThreadAllocatedBytes();
        long t0 = System.nanoTime();
        TypedReport r = staged(xml, new JdbcTypedSink(options(src, table)), typed());
        long staged = System.nanoTime() - t0;
        long alloc = mx.getCurrentThreadAllocatedBytes() - a0;
        assertTrue(r.committed(), db() + ": " + r.transform().failure());
        assertEquals(Files.readString(ref), readback(table), "output equivalence with the native reference sink");
        String t2 = db().corpusTable("");
        String marker = db().markerTable();
        Path in = Support.feed(dir, xml);
        long t1 = System.nanoTime();
        BatchReport b = Pipeline.runTypedBatches(Support.E, TypedCorpus.plan(), XmlSource.path(in), schema(), new JdbcTypedSink(options(src,
                t2).idempotentBatches(marker)), PipelineOptions.staged(), BatchOptions.of(1000, dir.resolve("ck")), typed());
        long batched = System.nanoTime() - t1;
        assertTrue(b.complete(), db() + ": " + b.failure());
        assertEquals(Files.readString(ref), readback(t2));
        noLeaks(src, "xmlith-c-screen");
        evidence(String.format("screening %d rows: STAGED %.0f rows/s (%.0f ms, allocated %.1f MiB, BatchMemory high-water %d B); "
                + "idempotent batches of 1000: %.0f rows/s, %.1f ms per batch; commit latency mean %.2f ms over %d commits; output equals "
                + "the native reference sink", n, n / (staged / 1e9), staged / 1e6, alloc / 1048576.0, r.memoryHighWater(), n / (batched / 1e9),
                batched / 1e6 / 10, src.commitNanos.get() / 1e6 / Math.max(1, src.commits.get()), src.commits.get()));
    }
}
