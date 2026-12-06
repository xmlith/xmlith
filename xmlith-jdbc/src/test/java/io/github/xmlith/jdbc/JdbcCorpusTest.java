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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/**
 * The shared semantic corpus through PostgreSQL: STAGED and both BATCH profiles; the rows read back with
 * JDBC and re-encoded canonically equal {@code TypedCorpus.expected()} exactly (no PostgreSQL profile difference).
 */
class JdbcCorpusTest {

    /** The certified pins: PostgreSQL 17.6 (image pinned by digest), pgjdbc 42.7.15, UTF8 server encoding. */
    @Test
    void serverAndDriverArePinned() throws Exception {
        try (Connection c = Pg.admin()) {
            assertEquals("17.6", c.getMetaData().getDatabaseProductVersion());
            assertEquals("42.7.15", c.getMetaData().getDriverVersion());
        }
        assertEquals("UTF8", Pg.string("SHOW server_encoding"));
        System.out.println("EVIDENCE server " + Pg.string("SELECT version()") + "; image " + Pg.IMAGE + "; driver pgjdbc "
                + "42.7.15; server_encoding UTF8; java " + System.getProperty("java.version"));
    }

    @Test
    void stagedCorpusReadsBackExactly() {
        for (TypedOptions t : List.of(TypedOptions.defaults(), TypedOptions.defaults().withChunk(1, 1L << 20), TypedOptions.defaults()
                .withChunk(4, 300))) {
            for (int perExecute : new int[] {1_000, 1, 3}) {
                String table = Support.corpusTable("");
                Tracking src = new Tracking("xmlith-corpus-staged");
                JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).maxRowsPerExecute(perExecute));
                TypedReport r = Support.staged(TypedCorpus.feedBytes(), sink, t);
                assertTrue(r.committed(), String.valueOf(r.transform().failure()));
                assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()), "chunk " + t.maxChunkRows() + ", execute "
                        + perExecute);
                assertEquals(6, sink.rowsWritten());
                assertEquals(1, sink.groupsCommitted());
                assertEquals(1, src.commits.get(), "one transaction for the whole document");
                assertEquals((6 + perExecute - 1) / perExecute, src.executeBatches.get(), "executeBatch every " + perExecute + " rows");
                assertTrue(src.allClosed(), src.toString());
            }
        }
    }

    @Test
    void idempotentBatchesReadBackExactlyWithMarkers(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Tracking src = new Tracking("xmlith-corpus-idem");
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker));
        BatchReport r = Support.batches(in, dir.resolve("ck"), sink, 2);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(BatchSink.Guarantee.IDEMPOTENT, r.guarantee());
        assertEquals(3, r.batchesCommitted());
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
        // each marker holds the canonical digest of exactly its group's rows (computed here from the expected lines)
        assertEquals(List.of(Support.sha(Support.expected(0, 1)), Support.sha(Support.expected(2, 3)), Support.sha(Support.expected(4, 5))),
                Support.markerShas(marker));
        assertEquals(4, Pg.count("SELECT count(*) FROM " + marker), "three batch markers and one completion marker");
        assertEquals(List.of(2L, 2L, 2L), rowCounts(marker));
        assertTrue(src.allClosed(), src.toString());
        System.out.println("EVIDENCE corpus idempotent batches=3 rows=" + Pg.count("SELECT count(*) FROM " + table) + " markers="
                + Pg.count("SELECT count(*) FROM " + marker) + " " + src);
        // a rerun of the completed checkpoint replays and verifies; nothing is written again
        BatchReport again = Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)),
                2);
        assertTrue(again.complete(), String.valueOf(again.failure()));
        assertEquals(0, again.batchesCommitted());
        assertEquals(3, again.batchesSkipped());
        assertEquals(6, Pg.count("SELECT count(*) FROM " + table));
        assertEquals(4, Pg.count("SELECT count(*) FROM " + marker));
    }

    /**
     * Instants whose UTC normalisation leaves years 0001–9999 (1 BC and AD 10000): the JDBC readback equals the native
     * reference sink's canonical lines for the same feed.
     */
    @Test
    void instantsOutsideFourDigitYearsAfterUtcNormalisation(@TempDir Path dir) throws Exception {
        byte[] xml = TypedCorpus.feed(List.of(new TypedCorpus.Row(1, "<ot>0001-01-01T00:00:00+14:00</ot><ts>0001-01-01T00:00:00</ts>"
                + "<dd>0001-01-01</dd>", null), new TypedCorpus.Row(2, "<ot>9999-12-31T23:59:59.999999-14:00</ot>"
                + "<ts>9999-12-31T23:59:59.999999</ts><dd>9999-12-31</dd>", null))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path ref = dir.resolve("reference.typed");
        TypedReport native_ = io.github.xmlith.pipeline.Pipeline.runTyped(Support.E, TypedCorpus.plan(), io.github.xmlith.XmlSource.bytes(xml),
                TypedCorpus.schema(), io.github.xmlith.pipeline.typed.ReferenceTypedSink.file(ref), io.github.xmlith.pipeline.PipelineOptions.staged(),
                TypedOptions.defaults());
        assertTrue(native_.committed(), String.valueOf(native_.transform().failure()));
        String table = Support.corpusTable("");
        TypedReport r = Support.staged(xml, new JdbcTypedSink(JdbcOptions.of(Pg.source("xmlith-corpus-years"), table)), TypedOptions
                .defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(java.nio.file.Files.readString(ref), Support.readback(table, TypedCorpus.schema()));
        System.out.println("EVIDENCE instants beyond 4-digit years after UTC normalisation: " + Pg.string("SELECT string_agg((ot AT TIME ZONE "
                + "'UTC')::text, '|' ORDER BY id) FROM " + table) + " (UTC) read back exactly");
    }

    /** An empty document completes with a completion marker of zero batches and nothing else. */
    @Test
    void emptyDocumentRecordsCompletionOnly(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, "<feed/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        BatchReport r = Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(Pg.source("xmlith-corpus-empty"), table)
                .idempotentBatches(marker)), 2);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(0, Pg.count("SELECT count(*) FROM " + table));
        assertEquals("0|0|empty", Pg.string("SELECT concat_ws('|', batch_index, row_count, typed_sha256) FROM " + marker
                + " WHERE batch_key LIKE 'complete:%'"));
        assertEquals(1, Pg.count("SELECT count(*) FROM " + marker));
    }

    static List<Long> rowCounts(String marker) {
        List<Long> l = new java.util.ArrayList<>();
        try (Connection c = Pg.admin(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT row_count FROM " + marker
                + " WHERE batch_key NOT LIKE 'complete:%' ORDER BY batch_index")) {
            while (rs.next()) {
                l.add(rs.getLong(1));
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return l;
    }

    @Test
    void atLeastOnceBatchesReadBackExactly(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Tracking src = new Tracking("xmlith-corpus-alo");
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches());
        BatchReport r = Support.batches(in, dir.resolve("ck"), sink, 4);
        assertTrue(r.complete(), String.valueOf(r.failure()));
        assertEquals(BatchSink.Guarantee.AT_LEAST_ONCE, r.guarantee());
        assertEquals(2, r.batchesCommitted());
        assertEquals(2, src.commits.get(), "one transaction per group");
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
        assertTrue(src.allClosed(), src.toString());
        // no completion record: completed() answers UNKNOWN (not the SPI default NO), so a rerun of the COMPLETE checkpoint
        // replays and verifies by digest chain instead of being refused as a lost manifest; nothing is written again
        BatchReport again = Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), 4);
        assertTrue(again.complete(), String.valueOf(again.failure()));
        assertEquals(0, again.batchesCommitted());
        assertEquals(6, Pg.count("SELECT count(*) FROM " + table));
    }

    /** A {@code javax.sql.DataSource} (pgjdbc's {@code PGSimpleDataSource}) as the connection factory. */
    @Test
    void dataSourceConnectionFactory() throws Exception {
        var c = Pg.container();
        org.postgresql.ds.PGSimpleDataSource ds = new org.postgresql.ds.PGSimpleDataSource();
        ds.setUrl(c.getJdbcUrl());
        ds.setUser(c.getUsername());
        ds.setPassword(c.getPassword());
        ds.setApplicationName("xmlith-corpus-ds");
        String table = Support.corpusTable("");
        TypedReport r = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(ds, table)), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
        assertEquals(0, Support.sessionsAfterWait("xmlith-corpus-ds"));
    }

    /**
     * No time zone is involved anywhere: an odd JVM default (UTC+14), an odd session zone for writing (UTC−03:30) and
     * other zones for reading (UTC+14, UTC+05:45) give identical values.
     */
    @Test
    void timeZonesNeverAffectValues() {
        TimeZone before = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
            String table = Support.corpusTable("");
            ConnectionSource base = Pg.source("xmlith-corpus-tz");
            ConnectionSource stJohns = () -> {
                Connection c = base.open();
                try (Statement s = c.createStatement()) {
                    s.execute("SET TIME ZONE 'America/St_Johns'");
                }
                return c;
            };
            TypedReport r = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(stJohns, table)), TypedOptions.defaults());
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            // pgjdbc sends the JVM default zone as the session TimeZone: the readback session runs at UTC+14
            assertEquals("Pacific/Kiritimati", Pg.string("SHOW timezone"));
            assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kathmandu"));
            assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()), "read at UTC+05:45");
        } finally {
            TimeZone.setDefault(before);
        }
    }

    /**
     * PostgreSQL {@code double precision} behaviour (documented in docs/integrations/jdbc.md): NaN, ±Infinity and −0.0 are
     * stored and returned with their exact bits; in SQL, NaN equals NaN and sorts above every other value, and −0 equals
     * 0 (but prints as {@code -0}).
     */
    @Test
    void floatSpecialsAndEmptyStrings() {
        String table = Support.corpusTable("");
        TypedReport r = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(Pg.source("xmlith-corpus-f"), table)),
                TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals("-0|null|NaN|-Infinity|Infinity|1.7976931348623157e+308", Pg.string("SELECT string_agg(coalesce(f::text, 'null'), '|' "
                + "ORDER BY id) FROM " + table));
        assertEquals("t|t|t|t|t", Pg.string("SELECT concat_ws('|', 'NaN'::float8 = 'NaN'::float8, 'NaN'::float8 > 'Infinity'::float8, "
                + "'-0'::float8 = '0'::float8, ('-0'::float8)::text = '-0', 'Infinity'::float8 > 1.7976931348623157e308::float8)"));
        assertEquals(1, Pg.count("SELECT count(*) FROM " + table + " WHERE f = 0"), "-0 = 0 in SQL comparisons");
        // empty string is a value (not NULL) on PostgreSQL; MISSING and NIL are both NULL, told apart by the presence column
        assertEquals("5|t|f|2", Pg.string("SELECT concat_ws('|', id, s = '', s IS NULL, s__presence) FROM " + table + " WHERE id = 5"));
        assertEquals("3|f|t|1", Pg.string("SELECT concat_ws('|', id, s2 IS NULL, s IS NULL, s__presence) FROM " + table + " WHERE id = 3"));
        assertEquals("2|t|0", Pg.string("SELECT concat_ws('|', id, s IS NULL, s__presence) FROM " + table + " WHERE id = 2"));
        assertEquals("", Pg.string("SELECT s2 FROM " + table + " WHERE id = 3"), "the valid empty string stays empty");
        assertEquals("   ", Pg.string("SELECT s FROM " + table + " WHERE id = 4"), "whitespace-only stays as written");
        assertFalse(Pg.string("SELECT s FROM " + table + " WHERE id = 1").isEmpty());
        System.out.println("EVIDENCE float8 " + Pg.string("SELECT string_agg(coalesce(f::text, 'null'), '|' ORDER BY id) FROM " + table)
                + "; NaN=NaN, NaN>Infinity, -0=0 true; ''<>NULL");
    }
}
