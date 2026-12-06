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

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ColumnKind;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.project.FieldType;

/**
 * Optional JDBC destination of typed batches, using {@code java.sql}/{@code javax.sql} only; the driver
 * is supplied by the caller through {@link ConnectionSource}. One shared implementation for every {@link JdbcDialect}
 * (PostgreSQL, Oracle, MySQL, MariaDB, H2, SQLite, SQL Server; certification per database in
 * {@code docs/integrations/jdbc.md}). Rows are written with a prepared, parameterized {@code INSERT} into an existing
 * table and bound with their native types (never as text): INT32 {@code setInt}, INT64 {@code setLong}, FLOAT64
 * {@code setDouble} (Oracle: as BINARY_DOUBLE), BOOLEAN {@code setBoolean}, DECIMAL {@code setBigDecimal}, STRING
 * {@code setString}, DATE {@code LocalDate}, TIMESTAMP_LOCAL {@code LocalDateTime}, TIMESTAMP_INSTANT
 * {@code OffsetDateTime} at UTC (MySQL/MariaDB only by explicit decision: the UTC {@code LocalDateTime}), PRESENCE
 * {@code setShort}, OFFSET_SECONDS {@code setInt}; nulls with {@code setNull} and the matching type. No server or JVM
 * default time zone is involved.
 *
 * <p><b>Delivery profiles</b> ({@link JdbcOptions.Delivery}): STAGED_DOCUMENT - one transaction for the whole document;
 * BATCHES_AT_LEAST_ONCE - one transaction per group, {@link #committed} answers UNKNOWN; BATCHES_IDEMPOTENT - the
 * group's marker row is claimed first and committed with the group's rows in one transaction; the marker (read on a
 * fresh connection) decides reconciliation. A failure inside {@code Connection.commit()} is reported as
 * {@code OUTPUT_COMMIT_UNKNOWN} and is never retried without reconciliation.
 *
 * <p><b>Checks at {@link #open}</b> (before any row): the dialect (explicit, verified against the product, or detected;
 * unknown products are refused); the mapping is representable by the dialect (decimal precision/scale, fractional-second
 * digits, non-finite doubles, offset-aware instants, Oracle empty strings) - else {@code TRANSFORM_UNSUPPORTED}; the
 * database/session (encoding, strict mode, compatibility mode); the data table exists as a certified table kind (InnoDB,
 * STRICT) with every mapped column, each of a type that stores the kind losslessly; the marker table exists with its
 * columns and primary key. Nothing is ever created or altered. {@link #verify} runs the same checks without a run (call
 * it before a BATCH run: the engine writes its checkpoint before {@code open}).
 *
 * <p>Driven by the engine on one thread; not thread-safe; one instance per run. Diagnostics carry the SQLState and
 * vendor code with a generic description; the driver exception (which may contain row values) is kept only as the cause.
 */
public final class JdbcTypedSink implements TypedBatchSink {
    /** Marker key prefix of the completion row of a run identity. */
    static final String COMPLETE_PREFIX = "complete:";
    /** Digest of a claimed, not yet committed marker (never visible to other transactions). */
    static final String PENDING = "pending";
    /** Stored digest chain of a run with zero batches (Oracle stores '' as NULL). */
    static final String EMPTY_CHAIN = "empty";
    /** {@code oracle.jdbc.OracleTypes.BINARY_DOUBLE}: binds an IEEE double (NaN, ±Infinity, −0.0) instead of NUMBER. */
    static final int ORACLE_BINARY_DOUBLE = 101;
    /** {@code microsoft.sql.Types.DATETIMEOFFSET}. */
    static final int SQLSERVER_DATETIMEOFFSET = -155;
    static final List<String> MARKER_COLUMNS = List.of("batch_key", "run_id", "run_identity", "batch_index", "typed_sha256", "row_count",
            "committed_at");
    /** v2 marker table of the database-marker recovery profile. */
    static final List<String> RECOVERY_MARKER_COLUMNS = List.of("batch_key", "run_id", "run_identity", "batch_index", "first_record",
            "record_count", "typed_sha256", "row_count", "status", "committed_at");
    static final String ST_PENDING = "PENDING";
    static final String ST_COMMITTED = "COMMITTED";
    static final String ST_COMPLETE = "COMPLETE";

    private final JdbcOptions options;
    private final String identity;

    private Plan plan;
    private BatchSink.Run run;
    private Connection conn;
    private PreparedStatement insert;
    private PreparedStatement markerInsert;
    private PreparedStatement markerUpdate;
    private BatchSink.BatchId group;
    private boolean duplicate;
    private long groupRows;
    private int pending;
    private boolean uncertain;
    private boolean closed;

    private long rowsWritten;
    private long groupsCommitted;
    private long duplicateGroups;
    private long connectionsOpened;

    public JdbcTypedSink(JdbcOptions options) {
        this.options = Objects.requireNonNull(options, "options");
        StringBuilder id = new StringBuilder("jdbc-typed-sink/v2");
        field(id, "dialect", options.dialect() == null ? "detect" : options.dialect().name());
        field(id, "destination", options.destination());
        field(id, "schema", options.schema() == null ? "" : options.schema());
        field(id, "table", options.table());
        field(id, "delivery", options.delivery().name());
        field(id, "markerSchema", options.markerSchema() == null ? "" : options.markerSchema());
        field(id, "marker", options.markerTable() == null ? "" : options.markerTable());
        for (Map.Entry<String, String> e : options.columns().entrySet()) {
            field(id, "column", e.getKey());
            field(id, "as", e.getValue());
        }
        field(id, "time", options.truncatesTime() ? "floor" : "reject");
        field(id, "emptyString", options.emptyStringAsNull() ? "null" : "reject");
        field(id, "instants", options.utcInstants() ? "utc-local" : "reject");
        field(id, "negativeZero", options.negativeZeroAsZero() ? "zero" : "reject");
        this.identity = id.toString();
    }

    private static void field(StringBuilder b, String name, String value) {
        b.append(';').append(name).append('=').append(value.length()).append(':').append(value);
    }

    /** PostgreSQL marker-table DDL (see {@link #markerTableDdl(JdbcDialect, String, String)}). */
    public static String markerTableDdl(String table) {
        return markerTableDdl(JdbcDialect.POSTGRESQL, null, table);
    }

    public static String markerTableDdl(String schema, String table) {
        return markerTableDdl(JdbcDialect.POSTGRESQL, schema, table);
    }

    /**
     * Marker-table DDL for {@link JdbcOptions#idempotentBatches(String)} in dialect {@code d}. Run it explicitly when
     * provisioning; the sink only verifies the table at {@code open}. Rows: one per committed group (key = the batch
     * idempotency key, typed digest, rows inserted) and one completion row per run identity (key {@code complete:<run identity>}, {@code batch_index} = number of batches, {@code typed_sha256} = digest chain or {@code empty}, {@code row_count} = committed destination rows).
     * Column names are quoted lower case.
     */
    public static String markerTableDdl(JdbcDialect d, String schema, String table) {
        Objects.requireNonNull(d, "dialect");
        return d.markerDdl((schema == null ? "" : d.quote("schema", schema) + ".") + d.quote("table", table));
    }

    /**
     * v2 marker-table DDL for {@link JdbcOptions#markerRecoveryBatches(String)}: the v1 columns plus
     * {@code first_record}, {@code record_count} (the batch's output-record ordinal range) and {@code status}
     * ({@code PENDING} claim, {@code COMMITTED}, {@code COMPLETE}). Provision it explicitly; the sink only verifies it.
     */
    public static String recoveryMarkerTableDdl(JdbcDialect d, String schema, String table) {
        Objects.requireNonNull(d, "dialect");
        return d.markerDdl((schema == null ? "" : d.quote("schema", schema) + ".") + d.quote("table", table), true);
    }

    @Override
    public Set<Capability> capabilities() {
        return switch (options.delivery()) {
            case STAGED_DOCUMENT -> EnumSet.of(Capability.STAGED_DOCUMENT);
            case BATCHES_AT_LEAST_ONCE -> EnumSet.of(Capability.DURABLE_BATCHES);
            case BATCHES_IDEMPOTENT -> EnumSet.of(Capability.DURABLE_BATCHES, Capability.IDEMPOTENT);
            case BATCHES_MARKER_RECOVERY -> EnumSet.of(Capability.DURABLE_BATCHES, Capability.IDEMPOTENT, Capability.DESTINATION_RECOVERY);
        };
    }

    private boolean recovery() {
        return options.delivery() == JdbcOptions.Delivery.BATCHES_MARKER_RECOVERY;
    }

    @Override
    public String identity() {
        return identity;
    }

    public JdbcOptions options() {
        return options;
    }

    /** The dialect of the open run (explicit or detected), or null before {@code open}. */
    public JdbcDialect dialect() {
        return plan == null ? null : plan.dialect;
    }

    /**
     * Runs every {@link #open} check for {@code schema} on a fresh connection and closes it, without starting a run or
     * writing anything. Throws {@code TRANSFORM_UNSUPPORTED} or {@code SINK_IO_ERROR} like {@code open}.
     */
    public void verify(BatchSchema schema) {
        Objects.requireNonNull(schema, "schema");
        if (options.dialect() != null) {
            mapping(schema, options.dialect()); // before any connection
        }
        try (Connection c = fresh()) {
            c.setAutoCommit(false);
            prepare(c, schema);
            c.rollback();
        } catch (SQLException e) {
            throw io("cannot verify the destination", e);
        }
    }

    @Override
    public void open(BatchSchema schema, BatchSink.Run run) {
        if (closed) {
            throw new IllegalStateException("sink closed");
        }
        if (conn != null) {
            throw new IllegalStateException("sink already open");
        }
        Objects.requireNonNull(schema, "schema");
        Objects.requireNonNull(run, "run");
        if (options.dialect() != null) {
            mapping(schema, options.dialect()); // mapping-only rejections open no connection
        }
        Plan p;
        try {
            conn = fresh();
            conn.setAutoCommit(false);
            p = prepare(conn, schema);
            conn.rollback(); // ends the catalog transaction; every group starts a new one
            insert = statement(p.insertSql);
            if (p.marker != null) {
                markerInsert = statement(p.markerInsertSql);
                markerUpdate = statement(p.markerUpdateSql);
            }
        } catch (SQLException e) {
            closeResources();
            throw io("cannot open the destination " + options.table(), e);
        } catch (RuntimeException e) {
            closeResources();
            throw e;
        }
        this.plan = p;
        this.run = run;
    }

    private PreparedStatement statement(String sql) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(sql);
        timeout(ps);
        return ps;
    }

    /** Everything resolved for a run. */
    private record Plan(JdbcDialect dialect, String table, String marker, ColumnKind[] kinds, TimestampUnit[] units, int[] keepDigits,
            int[] nullTypes, String insertSql, String markerInsertSql, String markerUpdateSql) {
    }

    /** The mapping-level checks of dialect {@code d} (no database access); returns the SQL column names. */
    private List<String> mapping(BatchSchema schema, JdbcDialect d) {
        Map<String, String> renames = options.columns();
        for (String k : renames.keySet()) {
            if (schema.indexOf(k) < 0) {
                throw unsupported("column rename of '" + k + "': the typed schema has no such column");
            }
        }
        List<String> cols = new ArrayList<>(schema.size());
        Set<String> seen = new HashSet<>();
        String db = d.product();
        for (int c = 0; c < schema.size(); c++) {
            BatchColumn col = schema.column(c);
            String name = renames.getOrDefault(col.name(), col.name());
            try {
                d.check("column '" + col.name() + "'", name);
            } catch (IllegalArgumentException e) {
                throw unsupported(e.getMessage() + " (map it to a valid name with JdbcOptions.column)");
            }
            if (!seen.add(name)) {
                throw unsupported("two typed columns are mapped to SQL column " + d.quote("column", name));
            }
            cols.add(name);
            String where = "column '" + col.name() + "': ";
            switch (col.kind()) {
                case DECIMAL -> {
                    if (col.precision() > d.maxDecimalPrecision() || col.scale() > d.maxDecimalScale()) {
                        throw unsupported(where + "decimal(" + col.precision() + "," + col.scale() + ") exceeds " + db + "'s exact decimals"
                                + (d.maxDecimalPrecision() == 0 ? " (none in this profile; map it with TypedMapping.text)" : " (precision ≤ "
                                        + d.maxDecimalPrecision() + ", scale ≤ " + d.maxDecimalScale() + ")"));
                    }
                }
                case FLOAT64 -> {
                    if (!d.nonFiniteDoubles() && !col.rejectNonFinite()) {
                        throw unsupported(where + db + " cannot store NaN or ±Infinity; declare TypedMapping.rejectNonFinite() so that "
                                + "non-finite values fail conversion before any output");
                    }
                    if (!d.signedZero() && !options.negativeZeroAsZero()) {
                        throw unsupported(where + db + " stores −0.0 as +0.0; accept the loss of the sign of zero explicitly with "
                                + "JdbcOptions.allowNegativeZeroAsZero()");
                    }
                }
                case DATE, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> {
                    if (d.maxFractionDigits() == 0) {
                        throw unsupported(where + "the " + db + " profile has no certified temporal type");
                    }
                    if (col.kind() != ColumnKind.DATE && Catalog.digits(col.unit()) > d.maxFractionDigits() && !options.truncatesTime()) {
                        throw unsupported(where + col.unit() + " timestamps cannot be stored losslessly by " + db + " (" + d.maxFractionDigits()
                                + " fractional digits); map a coarser unit or allow JdbcOptions.allowTimestampTruncation()");
                    }
                    if (col.kind() == ColumnKind.TIMESTAMP_INSTANT && !d.instantType() && !(options.utcInstants()
                            && (d == JdbcDialect.MYSQL || d == JdbcDialect.MARIADB))) {
                        throw unsupported(where + db + " has no offset-aware timestamp type" + (d == JdbcDialect.MYSQL || d == JdbcDialect.MARIADB
                                ? "; store the UTC wall-clock time in DATETIME only by explicit decision "
                                        + "(JdbcOptions.utcInstantsAsLocalTimestamps(); keep the offset with OffsetPolicy.INSTANT_WITH_OFFSET)" : ""));
                    }
                }
                case STRING -> {
                    if (d.emptyStringIsNull() && col.sourceType() == FieldType.STRING && !options.emptyStringAsNull()) {
                        int pc = schema.indexOf(col.name() + "__presence");
                        if (pc < 0 || schema.column(pc).kind() != ColumnKind.PRESENCE) {
                            throw unsupported(where + db + " stores an empty string as NULL: add a presence column (TypedMapping"
                                    + ".presenceColumn) to keep the distinction, or accept the loss with JdbcOptions.allowEmptyStringAsNull()");
                        }
                    }
                }
                default -> {
                }
            }
        }
        return cols;
    }

    /** Resolves the dialect and verifies the database, the data table and the marker table on {@code c}. */
    private Plan prepare(Connection c, BatchSchema schema) throws SQLException {
        JdbcDialect detected = JdbcDialect.detect(c);
        JdbcDialect d = options.dialect();
        if (detected == null) {
            throw io("the database " + c.getMetaData().getDatabaseProductName() + " " + c.getMetaData().getDatabaseProductVersion()
                    + " is not a supported dialect (" + java.util.Arrays.toString(JdbcDialect.values()) + "); never assumed", null);
        }
        if (d != null && d != detected) {
            throw io("JdbcOptions.dialect is " + d + " but the database is " + detected, null);
        }
        d = detected;
        if (recovery() && !d.markerRecoveryVerified()) {
            throw unsupported("the database-marker recovery profile is not verified on " + d.product() + " (verified: "
                    + JdbcDialect.VERIFIED_MARKER_RECOVERY + "); use idempotentBatches");
        }
        if (d != JdbcDialect.SQLITE) { // SQLite transactions are serializable only
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED); // before the first statement of a transaction
        }
        List<String> cols = mapping(schema, d);
        String env = Catalog.environmentProblem(d, c);
        if (env != null) {
            throw io(env, null);
        }
        String current = null;
        String tableSchema = options.schema();
        if (tableSchema == null || options.markerSchema() == null) {
            current = Catalog.currentSchema(d, c);
        }
        String table = d.qualified(options.schema(), options.table());
        String tSchema = tableSchema != null ? tableSchema : current;
        String problem = Catalog.relationProblem(d, c, tSchema, options.table(), table);
        if (problem != null) {
            throw io("the data table " + table + " " + problem + "; the sink never creates or alters tables", null);
        }
        Map<String, Catalog.ColumnInfo> info = Catalog.columns(d, c, tSchema, options.table(), table);
        int n = schema.size();
        int[] keep = new int[n];
        for (int i = 0; i < n; i++) {
            String name = cols.get(i);
            Catalog.ColumnInfo t = info.get(name);
            BatchColumn col = schema.column(i);
            if (t == null) {
                throw io("table " + table + " has no column " + d.quote("column", name) + " (for typed column '" + col.name() + "'); the sink "
                        + "never creates or alters tables", null);
            }
            String why = Catalog.incompatibility(d, col, t, options.truncatesTime());
            if (why != null) {
                throw unsupported("column " + d.quote("column", name) + " of " + table + " cannot store typed column '" + col.name() + "' ("
                        + col.kind() + describe(col) + ") losslessly in " + d.product() + ": " + why);
            }
            if (col.unit() != null) {
                int columnDigits = t.fraction() == -1 ? Math.min(6, d.maxFractionDigits()) : t.fraction();
                keep[i] = Math.min(Catalog.digits(col.unit()), Math.min(columnDigits, d.maxFractionDigits()));
            }
        }
        String marker = null;
        String markerInsertSql = null;
        String markerUpdateSql = null;
        if (options.markers()) {
            marker = d.qualified(options.markerSchema(), options.markerTable());
            if (marker.equals(table)) {
                throw unsupported("the marker table must not be the data table");
            }
            String mSchema = options.markerSchema() != null ? options.markerSchema() : current;
            String mp = Catalog.relationProblem(d, c, mSchema, options.markerTable(), marker);
            if (mp != null) {
                throw io("the marker table " + marker + " " + mp + " (provision it explicitly with JdbcTypedSink." + ddlName() + ")", null);
            }
            Map<String, Catalog.ColumnInfo> m = Catalog.columns(d, c, mSchema, options.markerTable(), marker);
            for (String name : recovery() ? RECOVERY_MARKER_COLUMNS : MARKER_COLUMNS) {
                String why = markerColumnProblem(d, name, m.get(name));
                if (why != null) {
                    throw io("marker table " + marker + ": column \"" + name + "\" " + why + " (create it with JdbcTypedSink." + ddlName() + ")",
                            null);
                }
            }
            List<String> pk = Catalog.primaryKey(d, c, mSchema, options.markerTable(), marker);
            if (!pk.equals(List.of("batch_key"))) {
                throw io("marker table " + marker + ": the primary key must be exactly (batch_key), found " + pk + " (idempotency relies on "
                        + "it)", null);
            }
            String cl = markerColumns(d, recovery());
            if (recovery()) {
                markerInsertSql = "INSERT INTO " + marker + " (" + cl + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
                markerUpdateSql = "UPDATE " + marker + " SET " + mc(d, "typed_sha256") + " = ?, " + mc(d, "row_count") + " = ?, "
                        + mc(d, "committed_at") + " = ?, " + mc(d, "record_count") + " = ?, " + mc(d, "status") + " = ? WHERE "
                        + mc(d, "batch_key") + " = ? AND " + mc(d, "typed_sha256") + " = ? AND " + mc(d, "status") + " = ?";
            } else {
                markerInsertSql = "INSERT INTO " + marker + " (" + cl + ") VALUES (?, ?, ?, ?, ?, ?, ?)";
                markerUpdateSql = "UPDATE " + marker + " SET " + mc(d, "typed_sha256") + " = ?, " + mc(d, "row_count") + " = ?, "
                        + mc(d, "committed_at") + " = ? WHERE " + mc(d, "batch_key") + " = ? AND " + mc(d, "typed_sha256") + " = ?";
            }
        }
        ColumnKind[] kinds = new ColumnKind[n];
        TimestampUnit[] units = new TimestampUnit[n];
        int[] nulls = new int[n];
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(table).append(" (");
        for (int i = 0; i < n; i++) {
            kinds[i] = schema.column(i).kind();
            units[i] = schema.column(i).unit();
            nulls[i] = nullType(d, kinds[i]);
            sql.append(i == 0 ? "" : ", ").append(d.quote("column", cols.get(i)));
        }
        sql.append(") VALUES (");
        for (int i = 0; i < n; i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        sql.append(')');
        return new Plan(d, table, marker, kinds, units, keep, nulls, sql.toString(), markerInsertSql, markerUpdateSql);
    }

    private static String mc(JdbcDialect d, String name) {
        return d.quote() + name + d.quote();
    }

    private String ddlName() {
        return recovery() ? "recoveryMarkerTableDdl" : "markerTableDdl";
    }

    private static String markerColumns(JdbcDialect d, boolean recovery) {
        StringBuilder b = new StringBuilder();
        for (String c : recovery ? RECOVERY_MARKER_COLUMNS : MARKER_COLUMNS) {
            b.append(b.length() == 0 ? "" : ", ").append(mc(d, c));
        }
        return b.toString();
    }

    /** Null when a marker column has a usable type (the DDL's or an equivalent), else the problem. */
    static String markerColumnProblem(JdbcDialect d, String name, Catalog.ColumnInfo t) {
        if (t == null) {
            return "is missing";
        }
        String ty = t.type();
        boolean ok = switch (name) {
            case "batch_index", "row_count", "first_record", "record_count" -> switch (d) {
                case POSTGRESQL -> ty.equals("int8");
                case ORACLE -> ty.equals("number") && t.scale() <= 0 && (t.precision() == -1 || t.precision() >= 19);
                case SQLITE -> ty.equals("integer");
                default -> ty.equals("bigint");
            };
            case "committed_at" -> switch (d) {
                case POSTGRESQL -> ty.equals("timestamptz");
                case ORACLE, H2 -> ty.equals("timestamp with time zone");
                case MYSQL, MARIADB -> ty.equals("datetime");
                case SQLSERVER -> ty.equals("datetimeoffset");
                case SQLITE -> ty.equals("text");
            };
            default -> (ty.equals("text") || ty.equals("varchar") || ty.equals("varchar2") || ty.equals("nvarchar2") || ty.equals("nvarchar")
                    || ty.equals("character varying")) && (t.length() == -1 || t.length() >= COMPLETE_PREFIX.length() + 64);
        };
        return ok ? null : "has type " + ty + (t.length() > 0 ? "(" + t.length() + ")" : "") + ", not the marker DDL's";
    }

    static int nullType(JdbcDialect d, ColumnKind k) {
        return switch (k) {
            case INT32, OFFSET_SECONDS -> Types.INTEGER;
            case INT64 -> Types.BIGINT;
            case FLOAT64 -> d == JdbcDialect.ORACLE ? ORACLE_BINARY_DOUBLE : Types.DOUBLE;
            case BOOLEAN -> Types.BOOLEAN;
            case DECIMAL -> Types.NUMERIC;
            case STRING -> Types.VARCHAR;
            case DATE -> Types.DATE;
            case TIMESTAMP_LOCAL -> Types.TIMESTAMP;
            case TIMESTAMP_INSTANT -> !d.instantType() ? Types.TIMESTAMP : d == JdbcDialect.SQLSERVER ? SQLSERVER_DATETIMEOFFSET
                    : Types.TIMESTAMP_WITH_TIMEZONE;
            case PRESENCE -> Types.SMALLINT;
        };
    }

    private static String describe(BatchColumn c) {
        return c.kind() == ColumnKind.DECIMAL ? "(" + c.precision() + "," + c.scale() + ")" : c.unit() != null ? "[" + c.unit() + "]" : "";
    }

    @Override
    public void beginBatch(BatchSink.BatchId id) {
        requireOpen();
        if (group != null) {
            throw new IllegalStateException("group " + group.index() + " is still open");
        }
        group = Objects.requireNonNull(id, "id");
        groupRows = 0;
        pending = 0;
        duplicate = false;
        if (plan.marker != null) {
            // the marker row is claimed first: a concurrent submitter of the same key waits on the primary key and then
            // fails with a duplicate key, so a duplicate never inserts data rows
            try {
                markerInsert.setString(1, id.key());
                markerInsert.setString(2, run.runId());
                markerInsert.setString(3, run.identity());
                markerInsert.setLong(4, id.index());
                if (recovery()) {
                    markerInsert.setLong(5, id.firstRecord());
                    markerInsert.setLong(6, 0);
                    markerInsert.setString(7, PENDING);
                    markerInsert.setLong(8, 0);
                    markerInsert.setString(9, ST_PENDING);
                    bindNow(markerInsert, 10);
                } else {
                    markerInsert.setString(5, PENDING);
                    markerInsert.setLong(6, 0);
                    bindNow(markerInsert, 7);
                }
                markerInsert.executeUpdate();
            } catch (SQLException e) {
                rollbackQuietly();
                if (plan.dialect.duplicateKey(e)) {
                    duplicate = true;
                    duplicateGroups++;
                    return;
                }
                group = null;
                throw io("cannot claim the marker of batch " + id.index(), e);
            }
        }
    }

    @Override
    public void accept(TypedBatch chunk) {
        if (group == null) {
            throw new IllegalStateException("accept outside a group");
        }
        if (duplicate) {
            return; // the group is already committed under this key; commit() verifies its digest
        }
        try {
            for (int r = 0; r < chunk.rows(); r++) {
                if (++groupRows > options.maxRowsPerTransaction()) {
                    throw new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, "the transaction exceeds maxRowsPerTransaction ("
                            + options.maxRowsPerTransaction() + " rows)" + (options.delivery() == JdbcOptions.Delivery.STAGED_DOCUMENT
                                    ? "; STAGED delivery writes the whole document in one transaction" : "; lower batchRecords"),
                            XmlLocation.UNKNOWN, options.maxRowsPerTransaction(), null);
                }
                bind(chunk, r);
                insert.addBatch();
                if (++pending == options.maxRowsPerExecute()) {
                    flush();
                }
            }
        } catch (SQLException e) {
            throw io("cannot insert the rows of batch " + group.index(), e);
        } catch (XmlException e) {
            throw e;
        } catch (RuntimeException e) {
            // some drivers reject a bound value with an unchecked exception (e.g. ojdbc IllegalArgumentException)
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "the driver rejected a value of batch " + group.index() + " ("
                    + e.getClass().getSimpleName() + ")", XmlLocation.UNKNOWN, -1, e);
        }
    }

    private void bind(TypedBatch b, int r) throws SQLException {
        ColumnKind[] kinds = plan.kinds;
        boolean oracle = plan.dialect == JdbcDialect.ORACLE;
        for (int c = 0; c < kinds.length; c++) {
            int p = c + 1;
            if (b.isNull(c, r)) {
                insert.setNull(p, plan.nullTypes[c]);
                continue;
            }
            switch (kinds[c]) {
                case INT32, OFFSET_SECONDS -> insert.setInt(p, b.getInt(c, r));
                case INT64 -> insert.setLong(p, b.getLong(c, r));
                case FLOAT64 -> {
                    if (oracle) {
                        insert.setObject(p, b.getDouble(c, r), ORACLE_BINARY_DOUBLE);
                    } else {
                        insert.setDouble(p, b.getDouble(c, r));
                    }
                }
                case BOOLEAN -> insert.setBoolean(p, b.getBoolean(c, r));
                case DECIMAL -> insert.setBigDecimal(p, b.getDecimal(c, r));
                case STRING -> insert.setString(p, b.getString(c, r));
                case DATE -> {
                    int day = b.getInt(c, r);
                    refuseAltered(c, ColumnKind.DATE, day);
                    insert.setObject(p, LocalDate.ofEpochDay(day));
                }
                case TIMESTAMP_LOCAL -> {
                    long s = seconds(b.getLong(c, r), plan.units[c]);
                    refuseAltered(c, ColumnKind.TIMESTAMP_LOCAL, s);
                    insert.setObject(p, LocalDateTime.ofEpochSecond(s, nanos(b.getLong(c, r), plan.units[c], plan.keepDigits[c]), ZoneOffset.UTC));
                }
                case TIMESTAMP_INSTANT -> {
                    long s = seconds(b.getLong(c, r), plan.units[c]);
                    int ns = nanos(b.getLong(c, r), plan.units[c], plan.keepDigits[c]);
                    refuseAltered(c, ColumnKind.TIMESTAMP_INSTANT, s);
                    if (plan.dialect.instantType()) {
                        insert.setObject(p, OffsetDateTime.ofInstant(Instant.ofEpochSecond(s, ns), ZoneOffset.UTC));
                    } else {
                        insert.setObject(p, LocalDateTime.ofEpochSecond(s, ns, ZoneOffset.UTC)); // explicit UTC wall clock
                    }
                }
                case PRESENCE -> insert.setShort(p, b.getByte(c, r));
            }
        }
    }

    /** A value the database or its driver would store altered is refused (the group fails and rolls back), never stored. */
    private void refuseAltered(int c, ColumnKind kind, long epochSecondOrDay) {
        String why = plan.dialect.temporalProblem(kind, epochSecondOrDay);
        if (why != null) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "column " + (c + 1) + ": " + why + " — refused instead of being stored "
                    + "altered by " + plan.dialect.product(), XmlLocation.UNKNOWN);
        }
    }

    /** Whole seconds (floor) of a count of {@code u} since the epoch. */
    static long seconds(long v, TimestampUnit u) {
        return Math.floorDiv(v, u.perSecond());
    }

    /** Nanosecond-of-second of a count of {@code u}, floored to {@code keepDigits} fractional digits. */
    static int nanos(long v, TimestampUnit u, int keepDigits) {
        long ns = Math.floorMod(v, u.perSecond()) * u.nanosPerUnit();
        long step = 1;
        for (int i = keepDigits; i < 9; i++) {
            step *= 10;
        }
        return (int) (ns - ns % step);
    }

    private void bindNow(PreparedStatement ps, int i) throws SQLException {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (plan.dialect == JdbcDialect.SQLITE) {
            ps.setString(i, now.toString());
        } else if (plan.dialect.instantType()) {
            ps.setObject(i, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
        } else {
            ps.setObject(i, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        }
    }

    private void flush() throws SQLException {
        if (pending == 0) {
            return;
        }
        int expected = pending;
        int[] counts = insert.executeBatch();
        pending = 0;
        checkUpdateCounts(counts, expected, group == null ? -1 : group.index());
    }

    /**
     * The insertion contract: every batched {@code INSERT ... VALUES} inserts exactly one row. The driver must
     * report one count per statement, each 1 or {@link Statement#SUCCESS_NO_INFO} (the driver does not report counts;
     * nothing to verify). A count of 0 (a trigger, rule or policy suppressed the row), more than 1, EXECUTE_FAILED or a
     * missing count contradicts the contract: the group fails (OUTPUT_COMMIT_FAILED) and is rolled back, so a committed
     * transaction is never reported as delivered rows the database says it did not insert.
     */
    static void checkUpdateCounts(int[] counts, int expected, long batch) throws SQLException {
        if (counts == null || counts.length != expected) {
            throw new UpdateCountViolation("the driver reported " + (counts == null ? "no" : counts.length) + " update counts for " + expected
                    + " batched inserts of batch " + batch);
        }
        int zero = 0;
        int other = 0;
        for (int n : counts) {
            if (n == Statement.EXECUTE_FAILED) {
                throw new SQLException("a batched insert reported EXECUTE_FAILED", "XX000");
            }
            if (n == 0) {
                zero++;
            } else if (n != 1 && n != Statement.SUCCESS_NO_INFO) {
                other++;
            }
        }
        if (zero > 0 || other > 0) {
            throw new UpdateCountViolation("the database reported " + zero + " of " + expected + " batched inserts of batch " + batch
                    + " affected no row" + (other > 0 ? " and " + other + " an unexpected count" : "") + " (expected 1 each): the destination "
                    + "contradicts the insertion contract (a trigger, rule or policy must not suppress or multiply rows)");
        }
    }

    /** An update count contradicting the insertion contract (reported with its message, which never quotes values). */
    static final class UpdateCountViolation extends SQLException {
        private static final long serialVersionUID = 1L;

        UpdateCountViolation(String m) {
            super(m, "XX000");
        }
    }

    @Override
    public void prepare(BatchSink.BatchId id) {
        requireGroup(id);
        if (duplicate) {
            return;
        }
        try {
            flush();
        } catch (SQLException e) {
            throw io("cannot insert the rows of batch " + group.index(), e);
        }
    }

    @Override
    public void commit(BatchSink.BatchId id, long logicalBytes, String sha256) {
        requireGroup(id);
        if (duplicate) {
            // another submission committed this key first: nothing of ours was written; the content must be identical
            group = null;
            BatchSink.Committed c = committed(id, Objects.requireNonNull(sha256, "sha256"));
            if (c != BatchSink.Committed.YES) {
                throw mismatch("the marker of batch " + id.index() + " existed when the group began but is gone now (external deletion of "
                        + "the marker table's rows breaks the ownership assumption)");
            }
            return;
        }
        if (groupRows != id.rows()) {
            rollbackQuietly();
            group = null;
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, "batch " + id.index() + ": the sink received " + groupRows + " rows but the "
                    + "engine committed " + id.rows() + " (rolled back, nothing committed)", XmlLocation.UNKNOWN);
        }
        try {
            flush();
            if (plan.marker != null) {
                markerUpdate.setString(1, Objects.requireNonNull(sha256, "sha256"));
                markerUpdate.setLong(2, groupRows);
                bindNow(markerUpdate, 3);
                if (recovery()) {
                    markerUpdate.setLong(4, id.records());
                    markerUpdate.setString(5, ST_COMMITTED);
                    markerUpdate.setString(6, id.key());
                    markerUpdate.setString(7, PENDING);
                    markerUpdate.setString(8, ST_PENDING);
                } else {
                    markerUpdate.setString(4, id.key());
                    markerUpdate.setString(5, PENDING);
                }
                if (markerUpdate.executeUpdate() != 1) {
                    throw new SQLException("the claimed marker row of batch " + id.index() + " is missing", "XX000");
                }
            }
        } catch (SQLException e) {
            rollbackQuietly();
            group = null;
            throw io("cannot write batch " + id.index() + " (rolled back, nothing committed)", e);
        }
        try {
            conn.commit();
        } catch (SQLException e) {
            uncertain = true;
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, "the commit of batch " + id.index() + " failed after it may have taken "
                    + "effect (" + sqlState(e) + "): the outcome is unknown and is never retried without reconciliation"
                    + (plan.marker != null ? " (a resume asks the marker table on a fresh connection)" : ""), XmlLocation.UNKNOWN, -1, e);
        }
        rowsWritten += groupRows;
        groupsCommitted++;
        group = null;
    }

    @Override
    public void discard(BatchSink.BatchId id) {
        if (conn == null) {
            group = null;
            return;
        }
        if (insert != null) {
            try {
                insert.clearBatch();
            } catch (SQLException | RuntimeException ignored) {
                // the connection may be broken
            }
        }
        pending = 0;
        if (!uncertain) {
            rollbackQuietly(); // never after a commit of unknown outcome
        }
        group = null;
        duplicate = false;
    }

    @Override
    public BatchSink.Committed committed(BatchSink.BatchId id, String sha256) {
        if (!options.markers()) {
            return BatchSink.Committed.UNKNOWN;
        }
        requireRun();
        if (group != null && !duplicate && group.key().equals(id.key()) && !uncertain) {
            // this transaction claimed the key: no committed marker existed at the claim, and our uncommitted claim keeps
            // anyone else from committing one. Reading it on a fresh connection would block on our own lock where reads
            // take shared locks (SQL Server READ COMMITTED).
            return BatchSink.Committed.NO;
        }
        Marker m = readMarker(id.key());
        if (m == null) {
            return BatchSink.Committed.NO;
        }
        if (!m.runIdentity.equals(run.identity()) || m.index != id.index()) {
            throw mismatch("marker key of batch " + id.index() + " belongs to another run identity or index (batch_index " + m.index + ")");
        }
        if (!m.sha.equals(sha256)) {
            throw mismatch("batch " + id.index() + " is committed in " + plan.table + " with different content (typed digest " + m.sha
                    + ", this run " + sha256 + ")");
        }
        if (m.rows != id.rows()) {
            throw mismatch("the marker of batch " + id.index() + " records " + m.rows + " rows but the batch has " + id.rows());
        }
        if (recovery() && (!ST_COMMITTED.equals(m.status) || m.first != id.firstRecord() || m.records != id.records())) {
            throw mismatch("the marker of batch " + id.index() + " records status " + m.status + ", records " + m.first + "+" + m.records
                    + " but the batch is " + id.firstRecord() + "+" + id.records());
        }
        return BatchSink.Committed.YES;
    }

    /** A marker row; {@code first}, {@code records} and {@code status} only in the v2 table (else -1, -1, null). */
    private record Marker(String runIdentity, long index, String sha, long rows, long first, long records, String status) {
    }

    /** Reads a marker on a fresh connection (never on the run connection, whose state may be unknown). */
    private Marker readMarker(String key) {
        JdbcDialect d = plan.dialect;
        try (Connection c = fresh()) {
            c.setAutoCommit(true);
            String v2 = recovery() ? ", " + mc(d, "first_record") + ", " + mc(d, "record_count") + ", " + mc(d, "status") : "";
            try (PreparedStatement ps = c.prepareStatement("SELECT " + mc(d, "run_identity") + ", " + mc(d, "batch_index") + ", "
                    + mc(d, "typed_sha256") + ", " + mc(d, "row_count") + v2 + " FROM " + plan.marker + " WHERE " + mc(d, "batch_key") + " = ?")) {
                timeout(ps);
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    return recovery() ? new Marker(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6),
                            rs.getString(7)) : new Marker(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getLong(4), -1, -1, null);
                }
            }
        } catch (SQLException e) {
            throw io("cannot read the marker table " + plan.marker + " (reconciliation impossible; the outcome stays unknown)", e);
        }
    }

    @Override
    public void complete(long batches, long records, String chainSha256) {
        if (!options.markers()) {
            return; // at-least-once and STAGED have no durable completion record
        }
        requireOpen();
        JdbcDialect d = plan.dialect;
        String key = COMPLETE_PREFIX + run.identity();
        String stored = chainSha256.isEmpty() ? EMPTY_CHAIN : chainSha256;
        try {
            // the destination decides: exactly batches 0..n-1 of this run identity, chained to the run's digest chain
            String chain = "";
            long n = 0;
            long rows = 0;
            long outputRecords = 0;
            String v2 = recovery() ? ", " + mc(d, "first_record") + ", " + mc(d, "record_count") + ", " + mc(d, "status") : "";
            try (PreparedStatement ps = conn.prepareStatement("SELECT " + mc(d, "batch_index") + ", " + mc(d, "typed_sha256") + ", "
                    + mc(d, "row_count") + v2 + " FROM "
                    + plan.marker + (recovery() ? d.recoveryScanHint() : "") + " WHERE " + mc(d, "run_identity") + " = ? AND " + mc(d, "batch_key")
                    + " <> ? ORDER BY "
                    + mc(d, "batch_index"))) {
                timeout(ps);
                ps.setFetchSize(1000);
                ps.setString(1, run.identity());
                ps.setString(2, key);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getLong(1) != n) {
                            throw mismatch("the marker table holds batch " + rs.getLong(1) + " where batch " + n + " was expected");
                        }
                        if (recovery() && (!ST_COMMITTED.equals(rs.getString(6)) || rs.getLong(4) != outputRecords)) {
                            throw mismatch("the marker of batch " + n + " has status " + rs.getString(6) + ", first record " + rs.getLong(4)
                                    + " (expected " + outputRecords + ")");
                        }
                        chain = FileBatchSink.chain(chain, rs.getString(2));
                        rows += rs.getLong(3);
                        outputRecords += recovery() ? rs.getLong(5) : 0;
                        n++;
                    }
                }
            }
            if (n != batches || !chain.equals(chainSha256) || rows != records) {
                throw mismatch("the marker table records " + n + " batches, " + rows + " rows, chain " + chain + " but the run committed "
                        + batches + ", " + records + " rows, chain " + chainSha256);
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + plan.marker + " (" + markerColumns(d, recovery()) + ") VALUES (?, "
                    + "?, ?, ?, ?, ?, ?" + (recovery() ? ", ?, ?, ?)" : ")"))) {
                timeout(ps);
                ps.setString(1, key);
                ps.setString(2, run.runId());
                ps.setString(3, run.identity());
                ps.setLong(4, batches);
                if (recovery()) {
                    ps.setLong(5, 0);
                    ps.setLong(6, outputRecords);
                    ps.setString(7, stored);
                    ps.setLong(8, records);
                    ps.setString(9, ST_COMPLETE);
                    bindNow(ps, 10);
                } else {
                    ps.setString(5, stored);
                    ps.setLong(6, records);
                    bindNow(ps, 7);
                }
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            rollbackQuietly();
            if (d.duplicateKey(e)) {
                if (completed(batches, records, chainSha256) != BatchSink.Committed.YES) {
                    throw mismatch("the completion marker vanished after a conflict");
                }
                return; // another submission recorded the same completion
            }
            throw io("cannot record the completion of the run", e);
        } catch (RuntimeException e) {
            rollbackQuietly();
            throw e;
        }
        try {
            conn.commit();
        } catch (SQLException e) {
            uncertain = true;
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, "the commit of the completion marker failed after it may have taken "
                    + "effect (" + sqlState(e) + "): resume to reconcile", XmlLocation.UNKNOWN, -1, e);
        }
    }

    @Override
    public BatchSink.Committed completed(long batches, long records, String chainSha256) {
        if (!options.markers()) {
            return BatchSink.Committed.UNKNOWN; // no completion record: the sink cannot tell
        }
        requireRun();
        Marker m = readMarker(COMPLETE_PREFIX + run.identity());
        if (m == null) {
            return BatchSink.Committed.NO;
        }
        String stored = chainSha256.isEmpty() ? EMPTY_CHAIN : chainSha256;
        if (!m.runIdentity.equals(run.identity()) || m.index != batches || m.rows != records || !stored.equals(m.sha)
                || (recovery() && !ST_COMPLETE.equals(m.status))) {
            throw mismatch("the completion marker of this run identity records " + m.index + " batches, " + m.rows + " records, chain "
                    + m.sha + (recovery() ? ", status " + m.status : "") + "; the run has " + batches + ", " + records + ", " + chainSha256);
        }
        return BatchSink.Committed.YES;
    }

    /**
     * The committed prefix of the open run identity, from one ordered scan of the v2 marker table on a fresh
     * connection (streamed with a fetch size of 1,000 where the driver supports it). Refuses (CHECKPOINT_MISMATCH) a gap, a
     * marker whose status is not COMMITTED, a non-contiguous ordinal range, impossible counts, a malformed digest and a
     * completion row that does not describe exactly the batches found.
     */
    @Override
    public CommittedPrefix committedPrefix() {
        if (!recovery()) {
            throw new UnsupportedOperationException("committedPrefix needs markerRecoveryBatches");
        }
        requireRun();
        JdbcDialect d = plan.dialect;
        String complete = COMPLETE_PREFIX + run.identity();
        long n = 0;
        long records = 0;
        long rows = 0;
        String chain = "";
        Marker done = null;
        try (Connection c = fresh()) {
            c.setAutoCommit(false); // PostgreSQL streams only inside a transaction
            try (PreparedStatement ps = c.prepareStatement("SELECT " + mc(d, "batch_key") + ", " + mc(d, "batch_index") + ", "
                    + mc(d, "first_record") + ", " + mc(d, "record_count") + ", " + mc(d, "row_count") + ", " + mc(d, "typed_sha256") + ", "
                    + mc(d, "status") + " FROM " + plan.marker + d.recoveryScanHint() + " WHERE " + mc(d, "run_identity") + " = ? ORDER BY "
                    + mc(d, "batch_index"))) {
                timeout(ps);
                ps.setFetchSize(1000);
                ps.setString(1, run.identity());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String key = rs.getString(1);
                        long index = rs.getLong(2);
                        long first = rs.getLong(3);
                        long count = rs.getLong(4);
                        long r = rs.getLong(5);
                        String sha = rs.getString(6);
                        String status = rs.getString(7);
                        if (complete.equals(key)) {
                            if (done != null || !ST_COMPLETE.equals(status)) {
                                throw mismatch("the completion marker of this run identity is corrupted (status " + status + ")");
                            }
                            done = new Marker(run.identity(), index, sha, r, first, count, status);
                            continue;
                        }
                        if (!ST_COMMITTED.equals(status)) {
                            throw mismatch("the marker of batch " + index + " has status " + status + " (corrupted marker): resume refused");
                        }
                        if (index != n) {
                            throw mismatch("the marker table holds batch " + index + " where batch " + n + " was expected (missing marker): "
                                    + "resume refused");
                        }
                        if (first != records || count < 1 || r < 0 || r > count || sha == null || !sha.matches("[0-9a-f]{64}")) {
                            throw mismatch("the marker of batch " + index + " is inconsistent (records " + first + "+" + count + ", rows " + r
                                    + ", expected first record " + records + "): resume refused");
                        }
                        chain = FileBatchSink.chain(chain, sha);
                        records += count;
                        rows += r;
                        n++;
                    }
                }
            } finally {
                c.rollback();
            }
        } catch (SQLException e) {
            throw io("cannot read the marker table " + plan.marker + " (recovery impossible)", e);
        }
        if (done != null && (done.index != n || done.rows != rows || done.records != records
                || !(n == 0 ? EMPTY_CHAIN : chain).equals(done.sha))) {
            throw mismatch("the completion marker records " + done.index + " batches, " + done.records + " records, " + done.rows
                    + " rows, chain " + done.sha + " but the batch markers are " + n + ", " + records + ", " + rows + ", " + chain);
        }
        return new CommittedPrefix(n, records, rows, chain, done != null);
    }

    @Override
    public void abort(XmlException cause) {
        discard(group);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (conn != null && !uncertain) {
            rollbackQuietly();
        }
        closeResources();
    }

    private void closeResources() {
        for (Statement s : new Statement[] {insert, markerInsert, markerUpdate}) {
            if (s != null) {
                try {
                    s.close();
                } catch (SQLException | RuntimeException ignored) {
                    // closing
                }
            }
        }
        insert = markerInsert = markerUpdate = null;
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException | RuntimeException ignored) {
                // closing
            }
            conn = null;
        }
        group = null;
    }

    /** Rows committed by this sink instance (duplicates excluded). */
    public long rowsWritten() {
        return rowsWritten;
    }

    public long groupsCommitted() {
        return groupsCommitted;
    }

    /** Groups whose batch key was found already committed when the group began (no row of them was sent). */
    public long duplicateGroups() {
        return duplicateGroups;
    }

    /** Connections obtained from the {@link ConnectionSource} (run connection plus fresh reconciliation connections). */
    public long connectionsOpened() {
        return connectionsOpened;
    }

    private Connection fresh() throws SQLException {
        Connection c = options.source().open();
        if (c == null) {
            throw new SQLException("the connection source returned null", "08001");
        }
        connectionsOpened++;
        return c;
    }

    private void timeout(Statement s) throws SQLException {
        if (options.statementTimeoutSeconds() > 0) {
            s.setQueryTimeout(options.statementTimeoutSeconds());
        }
    }

    private void rollbackQuietly() {
        if (conn == null) {
            return;
        }
        try {
            conn.rollback();
        } catch (SQLException | RuntimeException ignored) {
            // a broken connection: the server rolls the transaction back when the session ends
        }
    }

    private void requireOpen() {
        if (conn == null || run == null) {
            throw new IllegalStateException(closed ? "sink closed" : "sink not open");
        }
        if (uncertain) {
            throw new XmlException(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, "a previous commit has an unknown outcome: reconcile (resume) first",
                    XmlLocation.UNKNOWN);
        }
    }

    private void requireRun() {
        if (run == null) {
            throw new IllegalStateException("sink not open");
        }
    }

    private void requireGroup(BatchSink.BatchId id) {
        requireOpen();
        if (group == null || !group.key().equals(id.key())) {
            throw new IllegalStateException("no open group for batch " + id.index());
        }
    }

    static XmlException unsupported(String m) {
        return new XmlException(XmlErrorCode.TRANSFORM_UNSUPPORTED, m, XmlLocation.UNKNOWN);
    }

    static XmlException mismatch(String m) {
        return new XmlException(XmlErrorCode.CHECKPOINT_MISMATCH, m, XmlLocation.UNKNOWN);
    }

    /** SINK_IO_ERROR with the SQLState and a generic class description; the driver exception is only the cause. */
    static XmlException io(String m, SQLException e) {
        if (e instanceof UpdateCountViolation v) {
            return new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, m + ": " + v.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
        return new XmlException(XmlErrorCode.SINK_IO_ERROR, e == null ? m : m + " (" + sqlState(e) + ")", XmlLocation.UNKNOWN, -1, e);
    }

    /**
     * {@code SQLState 23514: integrity constraint violation} (plus the vendor code when there is one) - never the server
     * message, which may quote row values.
     */
    static String sqlState(SQLException e) {
        SQLException x = e;
        if (e instanceof BatchUpdateException && e.getNextException() != null) {
            x = e.getNextException();
        }
        String s = x.getSQLState();
        if (s == null && x.getCause() instanceof SQLException c) {
            s = c.getSQLState();
        }
        String vendor = x.getErrorCode() != 0 ? ", vendor code " + x.getErrorCode() : "";
        if (s == null || s.length() != 5) {
            return "SQLState unknown" + vendor + ", " + x.getClass().getSimpleName();
        }
        String cls = switch (s.substring(0, 2)) {
            case "08" -> "connection exception";
            case "22" -> "data exception";
            case "23" -> "integrity constraint violation";
            case "25" -> "invalid transaction state";
            case "40" -> "transaction rollback";
            case "42" -> "syntax error or access rule violation";
            case "53" -> "insufficient resources";
            case "54" -> "program limit exceeded";
            case "57" -> s.equals("57014") ? "query canceled" : "operator intervention";
            case "58" -> "system error";
            case "HY" -> "driver error";
            case "XX" -> "internal error";
            default -> "class " + s.substring(0, 2);
        };
        return "SQLState " + s + ": " + cls + vendor;
    }
}
