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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * Immutable configuration of a {@link JdbcTypedSink}. Every method returns a copy.
 *
 * <pre>{@code
 * JdbcOptions o = JdbcOptions.of(dataSource, "orders").dialect(JdbcDialect.POSTGRESQL).schema("sales")
 *         .idempotentBatches("xmlith_batches")      // DURABLE_BATCHES + IDEMPOTENT (marker table)
 *         .column("s__presence", "s_presence")      // optional column renames
 *         .maxRowsPerExecute(1_000).maxRowsPerTransaction(100_000);
 * }</pre>
 *
 * <p>Table, schema, marker and column names are validated SQL identifiers and always quoted with the dialect's quote:
 * names are case-sensitive and never parsed from dotted strings. The data table (and, for the idempotent profile, the
 * marker table) must already exist: the sink never creates or alters schemas. Without {@link #dialect} the dialect is
 * detected at {@code open} from the driver metadata; an unknown database is refused.
 */
public final class JdbcOptions {
    /** How groups are delivered. */
    public enum Delivery {
        /**
         * STAGED publication ({@code Pipeline.runTyped} with {@code PipelineOptions.staged()}): the whole document is one
         * database transaction, committed only after complete parsing and validation and rolled back otherwise; bounded
         * by {@link #maxRowsPerTransaction()}.
         */
        STAGED_DOCUMENT,
        /**
         * BATCH publication ({@code Pipeline.runTypedBatches}): one transaction per group, no marker. A group whose commit
         * acknowledgement is lost may be delivered again on resume ({@code committed} answers UNKNOWN, so the engine
         * refuses the resume unless duplicates are accepted).
         */
        BATCHES_AT_LEAST_ONCE,
        /**
         * BATCH publication with a marker table: the group's rows and its marker row (batch key, typed digest) are
         * written in one transaction; {@code committed} reads the marker on a fresh connection (YES / NO /
         * CHECKPOINT_MISMATCH). Exactly-once under the ownership assumption.
         */
        BATCHES_IDEMPOTENT,
        /**
         * BATCH publication with database-marker recovery (opt-in): as {@link #BATCHES_IDEMPOTENT}, with the v2
         * marker table ({@link JdbcTypedSink#recoveryMarkerTableDdl}: ordinal range, rows, digest, status). The markers
         * committed with the groups are the authoritative recovery record: the engine writes one local run record per run
         * instead of a durable checkpoint per group, and a resume continues after the verified contiguous prefix the
         * marker table holds. Per-batch atomicity and a committed prefix, not whole-document atomicity. Only on dialects
         * whose compatibility suite verified it ({@link JdbcDialect#markerRecoveryVerified()}).
         */
        BATCHES_MARKER_RECOVERY
    }

    public static final int DEFAULT_MAX_ROWS_PER_EXECUTE = 1_000;
    public static final long DEFAULT_MAX_ROWS_PER_TRANSACTION = 1_000_000;

    private final ConnectionSource source;
    private final JdbcDialect dialect;
    private final String schema;
    private final String table;
    private final Map<String, String> columns;
    private final Delivery delivery;
    private final String markerSchema;
    private final String markerTable;
    private final int maxRowsPerExecute;
    private final long maxRowsPerTransaction;
    private final int statementTimeoutSeconds;
    private final boolean truncateTime;
    private final boolean emptyStringAsNull;
    private final boolean utcInstants;
    private final boolean negativeZero;
    private final String destination;

    private JdbcOptions(ConnectionSource source, JdbcDialect dialect, String schema, String table, Map<String, String> columns,
            Delivery delivery, String markerSchema, String markerTable, int maxRowsPerExecute, long maxRowsPerTransaction,
            int statementTimeoutSeconds, boolean truncateTime, boolean emptyStringAsNull, boolean utcInstants, boolean negativeZero, String destination) {
        this.source = source;
        this.dialect = dialect;
        this.schema = schema;
        this.table = table;
        this.columns = columns;
        this.delivery = delivery;
        this.markerSchema = markerSchema;
        this.markerTable = markerTable;
        this.maxRowsPerExecute = maxRowsPerExecute;
        this.maxRowsPerTransaction = maxRowsPerTransaction;
        this.statementTimeoutSeconds = statementTimeoutSeconds;
        this.truncateTime = truncateTime;
        this.emptyStringAsNull = emptyStringAsNull;
        this.utcInstants = utcInstants;
        this.negativeZero = negativeZero;
        this.destination = destination;
    }

    private JdbcOptions with(JdbcDialect d, String s, String t, Map<String, String> c, Delivery dl, String ms, String mt, int rpe, long rpt,
            int timeout, boolean trunc, boolean empty, boolean utc, String dest) {
        return new JdbcOptions(source, d, s, t, c, dl, ms, mt, rpe, rpt, timeout, trunc, empty, utc, negativeZero, dest);
    }

    /** STAGED_DOCUMENT delivery into {@code table} (resolved like an unqualified name of the connection). */
    public static JdbcOptions of(ConnectionSource source, String table) {
        return new JdbcOptions(Objects.requireNonNull(source, "source"), null, null, SqlNames.check("table", table), Map.of(),
                Delivery.STAGED_DOCUMENT, null, null, DEFAULT_MAX_ROWS_PER_EXECUTE, DEFAULT_MAX_ROWS_PER_TRANSACTION, 0, false, false, false,
                false, "");
    }

    public static JdbcOptions of(DataSource dataSource, String table) {
        return of(ConnectionSource.of(dataSource), table);
    }

    /**
     * Selects the dialect explicitly (part of the sink identity). The database product is still verified at {@code open}
     * (a mismatch is refused); mapping-only rejections then happen before any connection is opened.
     */
    public JdbcOptions dialect(JdbcDialect d) {
        return with(Objects.requireNonNull(d, "dialect"), schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute,
                maxRowsPerTransaction, statementTimeoutSeconds, truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /** Schema (owner, database) of the data table; otherwise the connection's current schema decides. */
    public JdbcOptions schema(String v) {
        return with(dialect, SqlNames.check("schema", v), table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute,
                maxRowsPerTransaction, statementTimeoutSeconds, truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /** Writes typed column {@code batchColumn} (a {@code BatchSchema} column name) into SQL column {@code sqlColumn}. */
    public JdbcOptions column(String batchColumn, String sqlColumn) {
        Objects.requireNonNull(batchColumn, "batchColumn");
        Map<String, String> m = new LinkedHashMap<>(columns);
        m.put(batchColumn, SqlNames.check("column", sqlColumn));
        return with(dialect, schema, table, Collections.unmodifiableMap(m), delivery, markerSchema, markerTable, maxRowsPerExecute,
                maxRowsPerTransaction, statementTimeoutSeconds, truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /** STAGED_DOCUMENT delivery (the default). */
    public JdbcOptions stagedDocument() {
        return delivery(Delivery.STAGED_DOCUMENT, null, null);
    }

    /** DURABLE_BATCHES, at-least-once (no marker). */
    public JdbcOptions atLeastOnceBatches() {
        return delivery(Delivery.BATCHES_AT_LEAST_ONCE, null, null);
    }

    /** DURABLE_BATCHES + IDEMPOTENT with the marker table {@code markerTable} (see {@link JdbcTypedSink#markerTableDdl}). */
    public JdbcOptions idempotentBatches(String markerTable) {
        return delivery(Delivery.BATCHES_IDEMPOTENT, null, SqlNames.check("marker table", markerTable));
    }

    public JdbcOptions idempotentBatches(String markerSchema, String markerTable) {
        return delivery(Delivery.BATCHES_IDEMPOTENT, SqlNames.check("marker schema", markerSchema), SqlNames.check("marker table",
                markerTable));
    }

    /**
     * DURABLE_BATCHES + IDEMPOTENT + destination recovery with the v2 marker table {@code markerTable} (see
     * {@link JdbcTypedSink#recoveryMarkerTableDdl}).
     */
    public JdbcOptions markerRecoveryBatches(String markerTable) {
        return delivery(Delivery.BATCHES_MARKER_RECOVERY, null, SqlNames.check("marker table", markerTable));
    }

    public JdbcOptions markerRecoveryBatches(String markerSchema, String markerTable) {
        return delivery(Delivery.BATCHES_MARKER_RECOVERY, SqlNames.check("marker schema", markerSchema), SqlNames.check("marker table",
                markerTable));
    }

    /** Whether the delivery writes markers (idempotent or marker recovery). */
    boolean markers() {
        return delivery == Delivery.BATCHES_IDEMPOTENT || delivery == Delivery.BATCHES_MARKER_RECOVERY;
    }

    private JdbcOptions delivery(Delivery d, String ms, String mt) {
        return with(dialect, schema, table, columns, d, ms, mt, maxRowsPerExecute, maxRowsPerTransaction, statementTimeoutSeconds,
                truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /** Rows bound before one {@code executeBatch} (default 1,000). */
    public JdbcOptions maxRowsPerExecute(int v) {
        if (v < 1) {
            throw new IllegalArgumentException("maxRowsPerExecute must be at least 1");
        }
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, v, maxRowsPerTransaction, statementTimeoutSeconds,
                truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /**
     * Rows of one database transaction (default 1,000,000): the whole document (STAGED) or one group (BATCH). A larger
     * transaction fails with {@code OUTPUT_SIZE_LIMIT} and is rolled back.
     */
    public JdbcOptions maxRowsPerTransaction(long v) {
        if (v < 1) {
            throw new IllegalArgumentException("maxRowsPerTransaction must be at least 1");
        }
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute, v, statementTimeoutSeconds,
                truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /** {@code Statement.setQueryTimeout} for every statement of the sink (0 = none, the default). */
    public JdbcOptions statementTimeoutSeconds(int v) {
        if (v < 0) {
            throw new IllegalArgumentException("statementTimeoutSeconds must not be negative");
        }
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute, maxRowsPerTransaction, v,
                truncateTime, emptyStringAsNull, utcInstants, destination);
    }

    /**
     * Explicitly allows timestamp columns finer than the target column (for example NANOS into PostgreSQL's microseconds):
     * the sink floors each value to the column's fractional digits itself (databases would round). Lossy; without it such
     * a mapping is rejected at {@code open}.
     */
    public JdbcOptions allowTimestampTruncation() {
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute, maxRowsPerTransaction,
                statementTimeoutSeconds, true, emptyStringAsNull, utcInstants, destination);
    }

    /**
     * Oracle: explicitly accepts that a present empty string becomes NULL in string columns that have no presence
     * companion column (Oracle stores '' as NULL). Lossy; without it such a mapping is rejected at {@code open}. Columns
     * with a {@code <name>__presence} companion keep the distinction (presence 2 = empty) and need no decision.
     */
    public JdbcOptions allowEmptyStringAsNull() {
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute, maxRowsPerTransaction,
                statementTimeoutSeconds, truncateTime, true, utcInstants, destination);
    }

    /**
     * MySQL/MariaDB (no offset-aware timestamp type): explicitly stores TIMESTAMP_INSTANT values as their UTC wall-clock
     * time in a DATETIME column (exact for the instant; the column itself carries no zone - readers must know it is UTC;
     * the original offset is kept only by an {@code OFFSET_SECONDS} companion). Without it such a mapping is rejected.
     */
    public JdbcOptions utcInstantsAsLocalTimestamps() {
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute, maxRowsPerTransaction,
                statementTimeoutSeconds, truncateTime, emptyStringAsNull, true, destination);
    }

    /**
     * Explicitly accepts that −0.0 reads back as +0.0 on databases that do not keep the sign of zero (Oracle BINARY_DOUBLE,
     * MySQL, MariaDB, H2, SQLite; see {@link JdbcDialect#signedZero()}). Lossy; without it a FLOAT64 column is rejected at
     * {@code open} on those databases.
     */
    public JdbcOptions allowNegativeZeroAsZero() {
        return new JdbcOptions(source, dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute,
                maxRowsPerTransaction, statementTimeoutSeconds, truncateTime, emptyStringAsNull, utcInstants, true, destination);
    }

    public boolean negativeZeroAsZero() {
        return negativeZero;
    }

    /**
     * A stable label of the database (for example {@code "prod-eu/orders-db"}), part of the sink identity bound into
     * checkpoints. The connection source itself is opaque, so two databases with identical table names are told apart
     * only by this label (default empty).
     */
    public JdbcOptions destination(String label) {
        return with(dialect, schema, table, columns, delivery, markerSchema, markerTable, maxRowsPerExecute, maxRowsPerTransaction,
                statementTimeoutSeconds, truncateTime, emptyStringAsNull, utcInstants, Objects.requireNonNull(label, "label"));
    }

    public ConnectionSource source() {
        return source;
    }

    /** The explicitly selected dialect, or null (detected at open). */
    public JdbcDialect dialect() {
        return dialect;
    }

    /** Schema of the data table, or null. */
    public String schema() {
        return schema;
    }

    public String table() {
        return table;
    }

    /** Column renames (typed column -> SQL column). */
    public Map<String, String> columns() {
        return columns;
    }

    public Delivery delivery() {
        return delivery;
    }

    public String markerSchema() {
        return markerSchema;
    }

    public String markerTable() {
        return markerTable;
    }

    public int maxRowsPerExecute() {
        return maxRowsPerExecute;
    }

    public long maxRowsPerTransaction() {
        return maxRowsPerTransaction;
    }

    public int statementTimeoutSeconds() {
        return statementTimeoutSeconds;
    }

    public boolean truncatesTime() {
        return truncateTime;
    }

    public boolean emptyStringAsNull() {
        return emptyStringAsNull;
    }

    public boolean utcInstants() {
        return utcInstants;
    }

    public String destination() {
        return destination;
    }
}
