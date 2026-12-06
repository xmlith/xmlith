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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.EnumSet;
import java.util.List;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedBatchSink.Capability;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * The PostgreSQL profile and configuration: identifier validation and quoting, lossless type checks at open,
 * explicit schema provisioning (never created or altered), encoding and product checks, capabilities and identity.
 */
class JdbcProfileTest {


    @Test
    void identifiersAreValidatedBeforeAnySql() {
        ConnectionSource none = () -> {
            throw new AssertionError("no connection may be opened");
        };
        // rejected for every dialect, before any SQL exists
        List<String> bad = List.of("", "x\"; DROP TABLE t; --", "a\"b", "a`b", "x`; DROP TABLE t; -- ", "a\u0000b", "tab\tx", "line\nx",
                " lead", "trail ", "x".repeat(1025), "bad\uD800", "\uDC00x");
        for (String b : bad) {
            assertThrows(IllegalArgumentException.class, () -> JdbcOptions.of(none, b), "table " + b);
            assertThrows(IllegalArgumentException.class, () -> JdbcOptions.of(none, "t").schema(b), "schema " + b);
            assertThrows(IllegalArgumentException.class, () -> JdbcOptions.of(none, "t").column("s", b), "column " + b);
            assertThrows(IllegalArgumentException.class, () -> JdbcOptions.of(none, "t").idempotentBatches(b), "marker " + b);
            for (JdbcDialect d : JdbcDialect.values()) {
                assertThrows(IllegalArgumentException.class, () -> JdbcTypedSink.markerTableDdl(d, null, b), d + " ddl " + b);
            }
        }
        for (String ok : List.of("orders", "Order Lines €", "s; DROP TABLE victim; --", "x".repeat(63), "é".repeat(31) + "x", "日本語")) {
            assertDoesNotThrow(() -> JdbcOptions.of(none, ok).schema(ok).column("s", ok).idempotentBatches(ok, ok), ok);
            for (JdbcDialect d : JdbcDialect.values()) {
                assertDoesNotThrow(() -> JdbcTypedSink.markerTableDdl(d, ok, ok), d + " " + ok);
            }
        }
        // dialect limits: PostgreSQL 63 UTF-8 bytes (it would silently truncate), Oracle 128 bytes, MySQL/MariaDB 64 characters
        assertThrows(IllegalArgumentException.class, () -> JdbcTypedSink.markerTableDdl(JdbcDialect.POSTGRESQL, null, "x".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> JdbcTypedSink.markerTableDdl(JdbcDialect.POSTGRESQL, null, "é".repeat(32)));
        assertDoesNotThrow(() -> JdbcTypedSink.markerTableDdl(JdbcDialect.ORACLE, null, "é".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> JdbcTypedSink.markerTableDdl(JdbcDialect.ORACLE, null, "é".repeat(65)));
        assertDoesNotThrow(() -> JdbcTypedSink.markerTableDdl(JdbcDialect.MYSQL, null, "é".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> JdbcTypedSink.markerTableDdl(JdbcDialect.MARIADB, null, "x".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> JdbcTypedSink.markerTableDdl(JdbcDialect.MYSQL, null, "ends with space "));
        assertEquals("CREATE TABLE \"sch\".\"xmlith markers\" (\n"
                + "  \"batch_key\"    text NOT NULL PRIMARY KEY,\n"
                + "  \"run_id\"       text NOT NULL,\n"
                + "  \"run_identity\" text NOT NULL,\n"
                + "  \"batch_index\"  bigint NOT NULL,\n"
                + "  \"typed_sha256\" text NOT NULL,\n"
                + "  \"row_count\"    bigint NOT NULL,\n"
                + "  \"committed_at\" timestamptz NOT NULL\n"
                + ")", JdbcTypedSink.markerTableDdl("sch", "xmlith markers"));
        assertTrue(JdbcTypedSink.markerTableDdl(JdbcDialect.MYSQL, null, "m").startsWith("CREATE TABLE `m` (\n  `batch_key`"));
        assertTrue(JdbcTypedSink.markerTableDdl(JdbcDialect.MYSQL, null, "m").endsWith(") ENGINE=InnoDB"));
    }

    static TransformPlan stringPlan() {
        return Transform.records("/feed/r", TypedCorpus.NS).required("id", "@id", FieldType.LONG).field("s", "s", FieldType.STRING).toSink();
    }

    /** Hostile names become quoted identifiers and hostile values are bound parameters: both are stored verbatim. */
    @Test
    void injectionAttemptsAreInertNamesAndValues() throws Exception {
        String suffix = Pg.name("");
        String table = "Order Lines € " + suffix;
        String column = "s; DROP TABLE victim" + suffix + "; --";
        String victim = "victim" + suffix;
        Pg.exec("CREATE TABLE " + victim + " (x int)");
        Pg.exec("CREATE TABLE \"" + table + "\" (id bigint, \"" + column + "\" text)");
        String value = "'); DROP TABLE " + victim + "; -- \" \\ $$ ;";
        String xml = "<feed><r id='1'><s>" + value.replace("&", "&amp;").replace("<", "&lt;") + "</s></r></feed>";
        Tracking src = new Tracking("xmlith-profile-inject");
        TransformPlan p = stringPlan();
        TypedReport r = Pipeline.runTyped(Support.E, p, XmlSource.bytes(xml.getBytes(StandardCharsets.UTF_8)), TypedMapping.of(p).build(),
                new JdbcTypedSink(JdbcOptions.of(src, table).column("s", column)), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(value, Pg.string("SELECT \"" + column + "\" FROM \"" + table + "\""));
        assertEquals(0, Pg.count("SELECT count(*) FROM " + victim), "the victim table still exists");
        assertTrue(src.allClosed());
    }


    record Variant(String column, String type, boolean accepted) {
    }

    @Test
    void columnTypesMustStoreTheMappingLosslessly() throws Exception {
        List<Variant> variants = List.of(
                new Variant("d", "numeric(10,2)", false), new Variant("d", "numeric(20,3)", false), new Variant("d", "numeric(19,4)", false),
                new Variant("d", "numeric", true), new Variant("d", "numeric(22,6)", true), new Variant("bi", "numeric(37,0)", false),
                new Variant("f", "real", false), new Variant("f", "numeric", false),
                new Variant("ts", "timestamptz", false), new Variant("ts", "timestamp(3)", false), new Variant("ts", "timestamp(6)", true),
                new Variant("ot", "timestamp", false), new Variant("dd", "timestamp", false),
                new Variant("s2", "varchar(50)", false), new Variant("s2", "char(10)", false), new Variant("s2", "varchar", true),
                new Variant("s2", "bytea", false), new Variant("l", "integer", false), new Variant("i", "smallint", false),
                new Variant("i", "bigint", true), new Variant("b", "smallint", false), new Variant("s__presence", "boolean", false),
                new Variant("s__presence", "integer", true), new Variant("ot__offset", "smallint", false));
        for (Variant v : variants) {
            String table = Support.corpusTable("");
            Pg.exec("ALTER TABLE " + table + " ALTER COLUMN " + v.column + " TYPE " + v.type + " USING NULL");
            Tracking src = new Tracking("xmlith-profile-types");
            JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table));
            String what = v.column + " " + v.type;
            if (v.accepted) {
                assertDoesNotThrow(() -> sink.verify(TypedCorpus.schema()), what);
                TypedReport r = Support.staged(TypedCorpus.feedBytes(), sink, TypedOptions.defaults());
                assertTrue(r.committed(), what + ": " + r.transform().failure());
                assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()), what);
            } else {
                XmlException x = assertThrows(XmlException.class, () -> sink.verify(TypedCorpus.schema()), what);
                assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, x.code(), what + ": " + x.getMessage());
                TypedReport r = Support.staged(TypedCorpus.feedBytes(), sink, TypedOptions.defaults());
                assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, r.transform().failure().code(), what);
                assertEquals(0, Pg.count("SELECT count(*) FROM " + table), what);
            }
            assertTrue(src.allClosed(), what + ": " + src);
        }
    }

    static TransformPlan timestampPlan() {
        return Transform.records("/feed/r", TypedCorpus.NS).required("id", "@id", FieldType.LONG).field("ts", "ts", FieldType.DATE_TIME)
                .toSink();
    }

    /**
     * NANOS timestamps are rejected (PostgreSQL keeps microseconds) unless truncation is explicitly allowed; then the sink floors
     * to microseconds itself (PostgreSQL would round .1234565 up). MILLIS into timestamp(3) is exact.
     */
    @Test
    void nanosecondTimestampsNeedAnExplicitDecision() {
        TransformPlan p = timestampPlan();
        BatchSchema nanos = TypedMapping.of(p).timestamps(TimestampUnit.NANOS).build();
        String table = Pg.name("ts");
        Pg.exec("CREATE TABLE " + table + " (id bigint, ts timestamp)");
        byte[] xml = ("<feed><r id='1'><ts>2024-01-01T00:00:00.123456789</ts></r><r id='2'><ts>1969-12-31T23:59:59.9999995</ts></r>"
                + "<r id='3'><ts>2024-01-01T00:00:00.1234565</ts></r></feed>").getBytes(StandardCharsets.UTF_8);
        Tracking src = new Tracking("xmlith-profile-nanos");
        TypedReport refused = Pipeline.runTyped(Support.E, p, XmlSource.bytes(xml), nanos, new JdbcTypedSink(JdbcOptions.of(src, table)
                .dialect(JdbcDialect.POSTGRESQL)), PipelineOptions.staged(), TypedOptions.defaults());
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, refused.transform().failure().code());
        assertTrue(refused.transform().failure().getMessage().contains("allowTimestampTruncation"));
        assertEquals(0, src.opened.get(), "with an explicit dialect a mapping-only rejection opens no connection");
        TypedReport detected = Pipeline.runTyped(Support.E, p, XmlSource.bytes(xml), nanos, new JdbcTypedSink(JdbcOptions.of(src, table)),
                PipelineOptions.staged(), TypedOptions.defaults());
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, detected.transform().failure().code(), "detected dialect: rejected after connecting");
        assertEquals(0, Pg.count("SELECT count(*) FROM " + table));
        TypedReport floored = Pipeline.runTyped(Support.E, p, XmlSource.bytes(xml), nanos, new JdbcTypedSink(JdbcOptions.of(src, table)
                .allowTimestampTruncation()), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(floored.committed(), String.valueOf(floored.transform().failure()));
        assertEquals("2024-01-01 00:00:00.123456|1969-12-31 23:59:59.999999|2024-01-01 00:00:00.123456", Pg.string(
                "SELECT string_agg(ts::text, '|' ORDER BY id) FROM " + table));
        String ms = Pg.name("ms");
        Pg.exec("CREATE TABLE " + ms + " (id bigint, ts timestamp(3))");
        BatchSchema millis = TypedMapping.of(p).timestamps(TimestampUnit.MILLIS).allowTemporalTruncation().build();
        TypedReport m = Pipeline.runTyped(Support.E, p, XmlSource.bytes(xml), millis, new JdbcTypedSink(JdbcOptions.of(src, ms)),
                PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(m.committed(), String.valueOf(m.transform().failure()));
        assertEquals("2024-01-01 00:00:00.123|1969-12-31 23:59:59.999|2024-01-01 00:00:00.123", Pg.string(
                "SELECT string_agg(ts::text, '|' ORDER BY id) FROM " + ms));
        assertTrue(src.allClosed(), src.toString());
    }


    @Test
    void missingOrWrongObjectsAreReportedNeverCreated() {
        Tracking src = new Tracking("xmlith-profile-missing");
        BatchSchema s = TypedCorpus.schema();
        String absent = Pg.name("absent");
        XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, absent)).verify(s));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        assertTrue(x.getMessage().contains("does not exist"), x.getMessage());
        assertEquals("null", String.valueOf(Pg.string("SELECT to_regclass('" + absent + "')")), "never created");

        String table = Support.corpusTable("");
        Pg.exec("ALTER TABLE " + table + " DROP COLUMN df");
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, table)).verify(s));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        assertTrue(x.getMessage().contains("no column \"df\""), x.getMessage());

        String ok = Support.corpusTable("");
        String noMarker = Pg.name("nomarker");
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, ok).idempotentBatches(noMarker)).verify(s));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        assertTrue(x.getMessage().contains("markerTableDdl"), x.getMessage());
        assertEquals("null", String.valueOf(Pg.string("SELECT to_regclass('" + noMarker + "')")), "the marker table is never created");

        String noPk = Pg.name("nopk");
        Pg.exec(JdbcTypedSink.markerTableDdl(noPk).replace("PRIMARY KEY", "NOT NULL"));
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, ok).idempotentBatches(noPk)).verify(s));
        assertTrue(x.getMessage().contains("primary key must be exactly (batch_key)"), x.getMessage());

        String narrow = Pg.name("narrow");
        Pg.exec(JdbcTypedSink.markerTableDdl(narrow).replace("\"batch_index\"  bigint", "\"batch_index\"  integer"));
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, ok).idempotentBatches(narrow)).verify(s));
        assertTrue(x.getMessage().contains("\"batch_index\""), x.getMessage());

        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, ok).idempotentBatches(ok)).verify(s));
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, x.code());

        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, ok).column("nope", "x")).verify(s));
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, x.code());
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, ok).column("s2", "s")).verify(s));
        assertTrue(x.getMessage().contains("two typed columns"), x.getMessage());

        String view = Pg.name("view");
        Pg.exec("CREATE VIEW " + view + " AS SELECT * FROM " + ok);
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, view)).verify(s));
        assertTrue(x.getMessage().contains("not an ordinary or partitioned table"), x.getMessage());

        // a schema-qualified table in another schema
        String schema = Pg.name("sch");
        Pg.exec("CREATE SCHEMA " + schema);
        Pg.exec("CREATE TABLE " + schema + ".t (LIKE " + ok + ")");
        assertDoesNotThrow(() -> new JdbcTypedSink(JdbcOptions.of(src, "t").schema(schema)).verify(s));
        assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, "t")).verify(s), "not on the search path");
        assertTrue(src.allClosed(), src.toString());
    }

    @Test
    void nonUtf8DatabasesAreRefused() {
        String db = Pg.name("latin");
        Pg.exec("CREATE DATABASE " + db + " TEMPLATE template0 ENCODING 'LATIN1' LC_COLLATE 'C' LC_CTYPE 'C'");
        var c = Pg.container();
        String url = c.getJdbcUrl().replaceFirst("/" + c.getDatabaseName() + "(\\?|$)", "/" + db + "$1");
        ConnectionSource latin = () -> {
            Properties p = new Properties();
            p.setProperty("user", c.getUsername());
            p.setProperty("password", c.getPassword());
            return DriverManager.getConnection(url, p);
        };
        XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(latin, "t")).verify(TypedCorpus.schema()));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        assertTrue(x.getMessage().contains("UTF8"), x.getMessage());
    }

    /** A statement timeout cancels a stuck insert: the run fails (query canceled) and nothing is written. */
    @Test
    void statementTimeoutCancelsAndRollsBack() throws Exception {
        String table = Support.corpusTable("");
        Pg.exec("CREATE FUNCTION " + table + "_slow() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM pg_sleep(5); RETURN NEW; END $$");
        Pg.exec("CREATE TRIGGER slow BEFORE INSERT ON " + table + " FOR EACH ROW EXECUTE FUNCTION " + table + "_slow()");
        Tracking src = new Tracking("xmlith-profile-timeout");
        TypedReport r = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, table).statementTimeoutSeconds(1)),
                TypedOptions.defaults());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r.transform().failure().code());
        assertTrue(r.transform().failure().getMessage().contains("57014"), r.transform().failure().getMessage());
        assertEquals(0, Pg.count("SELECT count(*) FROM " + table));
        assertTrue(src.allClosed(), src.toString());
        assertEquals(0, Support.sessionsAfterWait("xmlith-profile-timeout"));
    }


    @Test
    void capabilitiesAndIdentity(@TempDir Path dir) throws Exception {
        ConnectionSource src = Pg.source("xmlith-profile-id");
        JdbcOptions base = JdbcOptions.of(src, "orders");
        assertEquals(EnumSet.of(Capability.STAGED_DOCUMENT), new JdbcTypedSink(base).capabilities());
        assertEquals(EnumSet.of(Capability.DURABLE_BATCHES), new JdbcTypedSink(base.atLeastOnceBatches()).capabilities());
        assertEquals(EnumSet.of(Capability.DURABLE_BATCHES, Capability.IDEMPOTENT), new JdbcTypedSink(base.idempotentBatches("m")).capabilities());
        assertEquals(new JdbcTypedSink(base.idempotentBatches("m")).identity(), new JdbcTypedSink(JdbcOptions.of(src, "orders")
                .idempotentBatches("m").maxRowsPerExecute(7).maxRowsPerTransaction(9).statementTimeoutSeconds(3)).identity(),
                "limits are not part of the identity");
        List<JdbcOptions> different = List.of(base, base.atLeastOnceBatches(), base.idempotentBatches("m"), base.idempotentBatches("s", "m"),
                base.schema("x"), base.destination("db2"), base.column("s", "t"), base.allowTimestampTruncation(), base.allowEmptyStringAsNull(), base.utcInstantsAsLocalTimestamps(), base.dialect(JdbcDialect.POSTGRESQL), base.dialect(JdbcDialect.ORACLE), JdbcOptions.of(src,
                        "Orders"));
        assertEquals(different.size(), different.stream().map(o -> new JdbcTypedSink(o).identity()).distinct().count());
        assertNotEquals(new JdbcTypedSink(base.column("a", "b;c")).identity(), new JdbcTypedSink(base.column("a;b", "c")).identity());

        // the engine checks capabilities before any output
        String table = Support.corpusTable("");
        assertThrows(IllegalArgumentException.class, () -> Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, table)
                .atLeastOnceBatches()), TypedOptions.defaults()));
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        assertThrows(IllegalArgumentException.class, () -> Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(src,
                table)), 2));
        assertEquals(0, Pg.count("SELECT count(*) FROM " + table));
        assertEquals(0, Support.sessionsAfterWait("xmlith-profile-id"));
    }


    /**
     * G-JDBC-1 resolved (lead): {@code Pipeline.runTypedBatches} writes the initial checkpoint only after {@code sink.open}
     * accepted the run, so a mapping rejected at open leaves no checkpoint and the corrected mapping runs. {@link
     * JdbcTypedSink#verify} remains available as a pre-check that touches nothing.
     */
    @Test
    void rejectedMappingLeavesNoCheckpoint(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path ck = dir.resolve("ck");
        ConnectionSource src = Pg.source("xmlith-profile-gap");
        BatchSchema nanos = TypedCorpus.mapping(TypedCorpus.plan()).timestamps("ts", TimestampUnit.NANOS).build();
        BatchReport r = Support.batches(in, ck, nanos, new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), BatchOptions.of(2,
                ck), PipelineOptions.staged());
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, r.failure().code());
        assertEquals(0, Pg.count("SELECT count(*) FROM " + table));
        assertFalse(java.nio.file.Files.exists(ck.resolve("checkpoint.json")), "a rejected mapping binds no checkpoint");
        BatchReport fixed = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), 2);
        assertTrue(fixed.complete(), "the corrected mapping runs: " + fixed.failure());
        // pre-check: verify() rejects without creating anything
        Path ck2 = dir.resolve("ck2");
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches());
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, assertThrows(XmlException.class, () -> sink.verify(nanos)).code());
        assertFalse(java.nio.file.Files.exists(ck2));
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
    }

    /**
     * SPI gap G-JDBC-1 (reported by the adapter; RESOLVED by the lead: the BATCH core writes the initial checkpoint only
     * after {@code sink.open} accepted the run): a sink rejecting the run at {@code open}, before any output, leaves no
     * checkpoint that binds the rejected mapping. Failed before the fix; runs by default now.
     */
    @Test
    void gapRejectedOpenShouldNotBindTheCheckpoint(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path ck = dir.resolve("ck");
        ConnectionSource src = Pg.source("xmlith-profile-gap2");
        BatchSchema nanos = TypedCorpus.mapping(TypedCorpus.plan()).timestamps("ts", TimestampUnit.NANOS).build();
        Support.batches(in, ck, nanos, new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), BatchOptions.of(2, ck),
                PipelineOptions.staged());
        BatchReport corrected = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), 2);
        assertTrue(corrected.complete(), String.valueOf(corrected.failure()));
    }
}
