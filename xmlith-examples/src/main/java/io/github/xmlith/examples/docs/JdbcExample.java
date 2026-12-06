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
package io.github.xmlith.examples.docs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jdbc.JdbcDialect;
import io.github.xmlith.jdbc.JdbcOptions;
import io.github.xmlith.jdbc.JdbcTypedSink;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: typed rows into a JDBC table (H2 in memory) with each delivery profile. */
public final class JdbcExample {
    private JdbcExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static byte[] orders(int n) {
        StringBuilder b = new StringBuilder("<orders>");
        for (int i = 1; i <= n; i++) {
            b.append("<o id='").append(i).append("'><amount>").append(i).append(".25</amount><day>2026-12-0").append(1 + i % 9)
                    .append("</day></o>");
        }
        return b.append("</orders>").toString().getBytes(StandardCharsets.UTF_8);
    }

    static long count(DataSource ds, String table) throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static long distinctIds(DataSource ds) throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT COUNT(DISTINCT \"id\") FROM \"orders\"")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static void sql(DataSource ds, String... statements) throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            for (String q : statements) {
                s.execute(q);
            }
        }
    }

    static DataSource database() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:xmlith-docs-jdbc-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    static final String CREATE_ORDERS = "CREATE TABLE \"orders\" (\"id\" BIGINT NOT NULL, \"amount\" DECIMAL(10,2), \"day\" DATE)";

    // tag::plan[]
    static final TransformPlan PLAN = Transform.records("/orders/o", Namespaces.none())
            .required("id", "@id", FieldType.LONG)
            .field("amount", "amount", FieldType.DECIMAL)
            .field("day", "day", FieldType.DATE)
            .toSink();
    static final BatchSchema SCHEMA = TypedMapping.of(PLAN).decimal("amount", 10, 2).build();
    // end::plan[]

    static void staged(Path dir) throws Exception {
        DataSource dataSource = database();
        sql(dataSource, CREATE_ORDERS);
        XmlEngine engine = XmlEngine.secure();
        Path input = dir.resolve("orders.xml");
        Files.write(input, orders(10));
        // tag::staged[]
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders")
                .dialect(JdbcDialect.H2)      // explicit; verified against the database product at open
                .stagedDocument());           // the default profile: one transaction for the whole document
        TypedReport report = Pipeline.runTyped(engine, PLAN, XmlSource.path(input), SCHEMA, sink,
                PipelineOptions.staged(), TypedOptions.defaults());
        if (!report.committed()) {
            throw report.transform().failure(); // nothing was inserted
        }
        // end::staged[]
        check(report.rows() == 10 && count(dataSource, "orders") == 10, "10 rows: " + report.rows());

        // a document that fails part-way leaves zero rows (rows already inserted are rolled back)
        byte[] broken = new String(orders(10), StandardCharsets.UTF_8).replace("</orders>", "<o id='11'>").getBytes(StandardCharsets.UTF_8);
        TypedReport failed = Pipeline.runTyped(engine, PLAN, XmlSource.bytes(broken), SCHEMA,
                new JdbcTypedSink(JdbcOptions.of(dataSource, "orders").dialect(JdbcDialect.H2)), PipelineOptions.staged(), TypedOptions.defaults());
        check(!failed.committed(), "malformed document not committed");
        check(count(dataSource, "orders") == 10, "no row of the failed document remains");
    }

    static void idempotent(Path dir) throws Exception {
        DataSource dataSource = database();
        sql(dataSource, CREATE_ORDERS);
        XmlEngine engine = XmlEngine.secure();
        Path input = dir.resolve("orders.xml");
        Files.write(input, orders(10));
        Path checkpointDirectory = dir.resolve("ck");
        // tag::idempotent[]
        // provision the marker table once, explicitly (the sink verifies it but never creates anything)
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(JdbcTypedSink.markerTableDdl(JdbcDialect.H2, null, "orders_batches"));
        }
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders")
                .dialect(JdbcDialect.H2)
                .idempotentBatches("orders_batches")
                .destination("orders-db")          // stable label of this database, part of the sink identity
                .maxRowsPerExecute(1_000));
        sink.verify(SCHEMA);                       // every open-time check, before the engine writes a checkpoint
        BatchReport report = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, sink,
                PipelineOptions.staged(), BatchOptions.of(4, checkpointDirectory), TypedOptions.defaults());
        if (!report.complete()) {
            throw report.failure();                // committed batches stay; rerun the same call to resume
        }
        // end::idempotent[]
        check(report.guarantee() == BatchSink.Guarantee.IDEMPOTENT, "idempotent guarantee");
        check(sink.capabilities().contains(TypedBatchSink.Capability.IDEMPOTENT), "IDEMPOTENT capability");
        check(report.batchesCommitted() == 3 && report.committedRecords() == 10, "3 batches, 10 rows: " + report);
        check(count(dataSource, "orders") == 10 && count(dataSource, "orders_batches") == 4, "10 rows, 3 batch markers + completion");

        // the identical document delivered again under a new checkpoint directory writes nothing
        JdbcTypedSink again = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders").dialect(JdbcDialect.H2)
                .idempotentBatches("orders_batches").destination("orders-db").maxRowsPerExecute(1_000));
        BatchReport replay = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, again,
                PipelineOptions.staged(), BatchOptions.of(4, dir.resolve("ck-other")), TypedOptions.defaults());
        check(replay.complete(), "replay complete: " + replay);
        check(again.rowsWritten() == 0 && again.duplicateGroups() == 3, "no row sent: " + again.rowsWritten() + "/" + again.duplicateGroups());
        check(count(dataSource, "orders") == 10, "still 10 rows");
    }

    static void markerRecovery(Path dir) throws Exception {
        DataSource dataSource = database();
        sql(dataSource, CREATE_ORDERS);
        XmlEngine engine = XmlEngine.secure();
        Path input = dir.resolve("orders.xml");
        Files.write(input, orders(10));
        // tag::marker-recovery[]
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(JdbcTypedSink.recoveryMarkerTableDdl(JdbcDialect.H2, null, "orders_markers"));
        }
        JdbcOptions options = JdbcOptions.of(dataSource, "orders")
                .dialect(JdbcDialect.H2)
                .markerRecoveryBatches("orders_markers");   // opt-in: the marker table is the recovery record
        BatchReport report = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA,
                new JdbcTypedSink(options), PipelineOptions.staged(),
                BatchOptions.of(4, dir.resolve("run-record")), TypedOptions.defaults());
        // end::marker-recovery[]
        check(report.complete() && report.committedRecords() == 10, "complete: " + report);
        check(JdbcDialect.H2.markerRecoveryVerified() && !JdbcDialect.SQLITE.markerRecoveryVerified(), "verified dialects");
        check(new JdbcTypedSink(options).capabilities().contains(TypedBatchSink.Capability.DESTINATION_RECOVERY), "DESTINATION_RECOVERY");
    }

    static void markerRecoveryAfterLostRunRecord(Path dir) throws Exception {
        DataSource dataSource = database();
        sql(dataSource, CREATE_ORDERS, JdbcTypedSink.recoveryMarkerTableDdl(JdbcDialect.H2, null, "orders_markers"));
        XmlEngine engine = XmlEngine.secure();
        Path input = dir.resolve("orders.xml");
        Files.write(input, orders(10));
        JdbcOptions options = JdbcOptions.of(dataSource, "orders").dialect(JdbcDialect.H2).markerRecoveryBatches("orders_markers");
        // the first attempt stops part-way (an output limit here), leaving a committed prefix in the database
        BatchReport first = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, new JdbcTypedSink(options),
                PipelineOptions.staged().withMaxOutputBytes(LIMIT), BatchOptions.of(4, dir.resolve("run-record-1")), TypedOptions.defaults());
        check(!first.complete() && first.batchesCommitted() > 0, "interrupted with a committed prefix: " + first);
        long prefix = count(dataSource, "orders");
        check(prefix == first.committedRecords() && prefix > 0 && prefix < 10, "prefix rows " + prefix);
        // the local run record is lost: another checkpoint directory; the markers decide what is committed
        BatchReport second = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, new JdbcTypedSink(options),
                PipelineOptions.staged(), BatchOptions.of(4, dir.resolve("run-record-2")), TypedOptions.defaults());
        check(second.complete(), "completed from the destination's markers: " + second);
        check(second.batchesSkipped() == first.batchesCommitted(), "prefix verified, not rewritten: " + second);
        check(count(dataSource, "orders") == 10 && distinctIds(dataSource) == 10, "exactly once");
    }

    static final long LIMIT = 100;

    static void atLeastOnce(Path dir) throws Exception {
        DataSource dataSource = database();
        sql(dataSource, CREATE_ORDERS);
        XmlEngine engine = XmlEngine.secure();
        Path input = dir.resolve("orders.xml");
        Files.write(input, orders(10));
        // tag::at-least-once[]
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders")
                .dialect(JdbcDialect.H2)
                .atLeastOnceBatches());               // one transaction per batch, no marker table
        BatchReport report = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, sink,
                PipelineOptions.staged(), BatchOptions.of(4, dir.resolve("ck")), TypedOptions.defaults());
        // report.guarantee() == BatchSink.Guarantee.AT_LEAST_ONCE
        // end::at-least-once[]
        check(report.complete() && report.guarantee() == BatchSink.Guarantee.AT_LEAST_ONCE, "at-least-once: " + report);
        check(count(dataSource, "orders") == 10, "10 rows");
    }

    static void unsupportedMapping() throws Exception {
        DataSource dataSource = database();
        sql(dataSource, "CREATE TABLE \"orders\" (\"id\" BIGINT NOT NULL, \"amount\" DECIMAL(6,2), \"day\" DATE)");
        XmlErrorCode code = null;
        try {
            new JdbcTypedSink(JdbcOptions.of(dataSource, "orders").dialect(JdbcDialect.H2)).verify(SCHEMA);
        } catch (io.github.xmlith.XmlException e) {
            code = e.code();
        }
        check(code == XmlErrorCode.TRANSFORM_UNSUPPORTED, "lossy column type refused at verify: " + code);
    }

    public static void main(String[] args) throws Exception {
        staged(Files.createTempDirectory("xmlith-docs-jdbc-a"));
        idempotent(Files.createTempDirectory("xmlith-docs-jdbc-b"));
        markerRecovery(Files.createTempDirectory("xmlith-docs-jdbc-c"));
        markerRecoveryAfterLostRunRecord(Files.createTempDirectory("xmlith-docs-jdbc-d"));
        atLeastOnce(Files.createTempDirectory("xmlith-docs-jdbc-e"));
        unsupportedMapping();
        System.out.println("JdbcExample OK");
    }
}
