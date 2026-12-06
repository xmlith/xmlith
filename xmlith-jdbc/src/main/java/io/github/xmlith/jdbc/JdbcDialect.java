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

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;

/**
 * Database dialect of the JDBC adapter: the small set of differences one shared implementation needs  -
 * identifier quoting and limits, marker-table DDL, which typed kinds a database stores losslessly (numeric precision
 * and scale, fractional-second digits, non-finite doubles, offset-aware timestamps, empty strings), duplicate-key
 * classification and catalog introspection ({@code Catalog}). Selected explicitly with {@link JdbcOptions#dialect} or
 * detected at {@code open} from the driver metadata (the server version string tells MariaDB from MySQL); an unknown
 * product is refused, never treated as PostgreSQL. Certification per database × delivery profile:
 * {@code docs/integrations/jdbc.md}.
 */
public enum JdbcDialect {
    /** PostgreSQL >= 12 (certified: 17.6). */
    POSTGRESQL("PostgreSQL", '"', 63, true, false, true, true, true, 1000, 1000, 6),
    /**
     * Oracle Database >= 23ai (certified: 23.26 Free). Empty strings are NULL; doubles as BINARY_DOUBLE (NaN, ±Infinity kept,
     * −0.0 stored as +0.0).
     */
    ORACLE("Oracle", '"', 128, true, true, true, false, true, 38, 127, 9),
    /** MySQL >= 8.0 with InnoDB and a strict sql_mode (certified: 8.4). No NaN/±Infinity/−0.0, no offset-aware timestamp. */
    MYSQL("MySQL", '`', 64, false, false, false, false, false, 65, 30, 6),
    /** MariaDB >= 10.6 with InnoDB and a strict sql_mode (certified: 11.8). No NaN/±Infinity/−0.0, no offset-aware timestamp. */
    MARIADB("MariaDB", '`', 64, false, false, false, false, false, 65, 38, 6),
    /** H2 2.x in REGULAR mode (development use; never a substitute for a production database). −0.0 is stored as +0.0. */
    H2("H2", '"', 256, false, false, true, false, true, 100_000, 100_000, 9),
    /** SQLite >= 3.37 STRICT tables: integers, booleans, finite doubles and strings only (lightweight profile). */
    SQLITE("SQLite", '"', 1024, false, false, false, false, false, 0, 0, 0),
    /** Microsoft SQL Server >= 2019 (certified: 2022 under amd64 emulation). No NaN/±Infinity; DATETIMEOFFSET for instants. */
    SQLSERVER("Microsoft SQL Server", '"', 128, false, false, false, true, true, 38, 38, 7);

    private final String product;
    private final char quote;
    private final int maxIdentifier;
    private final boolean identifierBytes;
    private final boolean emptyStringIsNull;
    private final boolean nonFiniteDoubles;
    private final boolean signedZero;
    private final boolean instantType;
    private final int maxDecimalPrecision;
    private final int maxDecimalScale;
    private final int maxFractionDigits;

    JdbcDialect(String product, char quote, int maxIdentifier, boolean identifierBytes, boolean emptyStringIsNull, boolean nonFiniteDoubles,
            boolean signedZero, boolean instantType, int maxDecimalPrecision, int maxDecimalScale, int maxFractionDigits) {
        this.product = product;
        this.quote = quote;
        this.maxIdentifier = maxIdentifier;
        this.identifierBytes = identifierBytes;
        this.emptyStringIsNull = emptyStringIsNull;
        this.nonFiniteDoubles = nonFiniteDoubles;
        this.signedZero = signedZero;
        this.instantType = instantType;
        this.maxDecimalPrecision = maxDecimalPrecision;
        this.maxDecimalScale = maxDecimalScale;
        this.maxFractionDigits = maxFractionDigits;
    }

    /** Whether a double column keeps the sign of −0.0 (verified per database; otherwise −0.0 reads back as +0.0). */
    public boolean signedZero() {
        return signedZero;
    }

    /** 1582-10-15T00:00Z, the first Gregorian day (epoch second / epoch day). */
    static final long GREGORIAN_SECOND = -12_219_292_800L;
    static final long GREGORIAN_DAY = -141_427L;
    /** 1582-10-05, the first of the ten days the Julian->Gregorian switch skipped (epoch day). */
    static final long CUTOVER_GAP_DAY = -141_437L;
    /** 0001-01-01T00:00Z and 9999-12-31T23:59:59Z (epoch seconds): the range of MySQL/MariaDB DATETIME. */
    static final long YEAR_1_SECOND = -62_135_596_800L;
    static final long YEAR_9999_END_SECOND = 253_402_300_799L;

    /**
     * Null when a temporal value (epoch second of a TIMESTAMP_*, or epoch day of a DATE) is stored unchanged by this
     * dialect and its certified driver; otherwise why it is refused (observed, asserted by the compatibility suite):
     * <ul>
     * <li>SQL Server (mssql-jdbc 13.6): DATETIMEOFFSET values before 1582-10-15T00:00Z are stored shifted by the
     * Julian/Gregorian difference; DATETIME2 and DATE values in 1582-10-05...14 are stored ten days later;</li>
     * <li>MySQL/MariaDB: instants stored as UTC DATETIME outside years 1–9999 (year 0 is read back as year 1).</li>
     * </ul>
     */
    String temporalProblem(io.github.xmlith.pipeline.typed.ColumnKind kind, long epochSecondOrDay) {
        switch (this) {
            case SQLSERVER -> {
                return switch (kind) {
                    case TIMESTAMP_INSTANT -> epochSecondOrDay < GREGORIAN_SECOND ? "an instant before 1582-10-15T00:00Z (mssql-jdbc stores "
                            + "DATETIMEOFFSET values before the Gregorian cutover shifted)" : null;
                    case TIMESTAMP_LOCAL -> epochSecondOrDay >= CUTOVER_GAP_DAY * 86_400 && epochSecondOrDay < GREGORIAN_DAY * 86_400
                            ? "a local timestamp in 1582-10-05..14 (mssql-jdbc stores it ten days later)" : null;
                    case DATE -> epochSecondOrDay >= CUTOVER_GAP_DAY && epochSecondOrDay < GREGORIAN_DAY
                            ? "a date in 1582-10-05..14 (mssql-jdbc stores it ten days later)" : null;
                    default -> null;
                };
            }
            case MYSQL, MARIADB -> {
                return kind == io.github.xmlith.pipeline.typed.ColumnKind.TIMESTAMP_INSTANT && (epochSecondOrDay < YEAR_1_SECOND
                        || epochSecondOrDay > YEAR_9999_END_SECOND) ? "an instant outside 0001-01-01..9999-12-31 UTC (DATETIME range; "
                                + "year 0 would be read back as year 1)" : null;
            }
            default -> {
                return null;
            }
        }
    }

    /** The product name reported by {@code DatabaseMetaData.getDatabaseProductName()}. */
    public String product() {
        return product;
    }

    /** The identifier quote character. */
    public char quote() {
        return quote;
    }

    /** Longest identifier, in UTF-8 bytes ({@link #identifierBytes()}) or characters. */
    public int maxIdentifier() {
        return maxIdentifier;
    }

    public boolean identifierBytes() {
        return identifierBytes;
    }

    /** Whether the database stores a zero-length string as NULL (Oracle). */
    public boolean emptyStringIsNull() {
        return emptyStringIsNull;
    }

    /** Whether a double column stores NaN and ±Infinity. */
    public boolean nonFiniteDoubles() {
        return nonFiniteDoubles;
    }

    /** Whether the database has an offset-aware timestamp type (an instant stored independently of any session zone). */
    public boolean instantType() {
        return instantType;
    }

    /** Largest exact decimal precision (0: no exact decimal type in this profile). */
    public int maxDecimalPrecision() {
        return maxDecimalPrecision;
    }

    public int maxDecimalScale() {
        return maxDecimalScale;
    }

    /** Fractional-second digits of the finest timestamp type (0: no temporal types in this profile). */
    public int maxFractionDigits() {
        return maxFractionDigits;
    }

    /** Detects the dialect of {@code c}; null when the product is not one of the known dialects. */
    public static JdbcDialect detect(Connection c) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        String p = md.getDatabaseProductName();
        String v = md.getDatabaseProductVersion();
        if (p == null) {
            return null;
        }
        for (JdbcDialect d : values()) {
            if (d.product.equalsIgnoreCase(p)) {
                // MySQL drivers report MySQL for MariaDB servers: the version string decides
                return d == MYSQL && v != null && v.toLowerCase(Locale.ROOT).contains("mariadb") ? MARIADB : d;
            }
        }
        return null;
    }

    /** Validates {@code name} for this dialect (see {@code SqlNames}); returns it unchanged. */
    String check(String what, String name) {
        SqlNames.check(what, name, quote, maxIdentifier, identifierBytes);
        if ((this == MYSQL || this == MARIADB) && name.endsWith(" ")) {
            throw new IllegalArgumentException(what + ": MySQL/MariaDB identifiers must not end with a space");
        }
        return name;
    }

    /** The quoted identifier. */
    String quote(String what, String name) {
        return quote + check(what, name) + quote;
    }

    String qualified(String schema, String table) {
        return (schema == null ? "" : quote("schema", schema) + ".") + quote("table", table);
    }

    /** Whether {@code e} reports a duplicate primary/unique key (the marker claim lost against a committed key). */
    boolean duplicateKey(SQLException e) {
        for (SQLException x = e; x != null; x = x.getNextException()) {
            String s = x.getSQLState();
            int code = x.getErrorCode();
            boolean dup = switch (this) {
                case POSTGRESQL -> "23505".equals(s);
                case ORACLE -> code == 1;
                case MYSQL, MARIADB -> code == 1062;
                case H2 -> code == 23505 || "23505".equals(s);
                case SQLITE -> (code == 19 || code == 1555 || code == 2067) && String.valueOf(x.getMessage()).contains("constraint failed: ")
                        && (String.valueOf(x.getMessage()).contains("UNIQUE") || String.valueOf(x.getMessage()).contains("PRIMARY"));
                case SQLSERVER -> code == 2627 || code == 2601;
            };
            if (dup) {
                return true;
            }
            if (x.getCause() instanceof SQLException c && c != x && duplicateKey(c)) {
                return true;
            }
        }
        return false;
    }

    /** PostgreSQL-style marker DDL for this dialect (column names quoted, lowercase). */
    /**
     * Whether the database-marker recovery profile passed this dialect's compatibility suite; the sink refuses the
     * profile on any other dialect (Only verified databases are advertised).
     */
    public boolean markerRecoveryVerified() {
        return VERIFIED_MARKER_RECOVERY.contains(this);
    }

    /** `CompatibilitySuite` marker-recovery tests passed (SQL Server: amd64 container under emulation on arm64). */
    static final java.util.Set<JdbcDialect> VERIFIED_MARKER_RECOVERY = java.util.EnumSet.of(POSTGRESQL, ORACLE, MYSQL, MARIADB, H2, SQLSERVER);

    String markerDdl(String qualified) {
        return markerDdl(qualified, false);
    }

    /**
     * Table hint of the v2 marker scans by run identity (prefix, completion). SQL Server's locking READ COMMITTED
     * would make an unindexed scan wait behind other runs' uncommitted claimed markers; the v2 DDL declares an index on
     * {@code (run_identity, batch_index)} there and the scan is forced to seek it, so it reads (and can wait for) only its
     * own identity's rows. (READPAST was rejected: it also skips the run's own committed rows while a concurrent duplicate
     * submitter holds them.) The MVCC databases read committed versions and need no hint.
     */
    String recoveryScanHint() {
        return this == SQLSERVER ? " WITH (FORCESEEK)" : "";
    }

    /** v1 marker table, or with {@code recovery} the v2 table (adds first_record, record_count, status). */
    String markerDdl(String qualified, boolean recovery) {
        String q = String.valueOf(quote);
        String text = switch (this) {
            case POSTGRESQL, SQLITE -> "text";
            case ORACLE -> "VARCHAR2(128 CHAR)";
            case MYSQL, MARIADB -> "VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin";
            case H2 -> "CHARACTER VARYING(128)";
            case SQLSERVER -> "NVARCHAR(128) COLLATE Latin1_General_BIN2"; // matches the driver's nvarchar parameters: index seeks
        };
        String big = switch (this) {
            case ORACLE -> "NUMBER(19)";
            case SQLITE -> "INTEGER";
            default -> "bigint";
        };
        String ts = switch (this) {
            case POSTGRESQL -> "timestamptz";
            case ORACLE, H2 -> "TIMESTAMP(6) WITH TIME ZONE";
            case MYSQL, MARIADB -> "DATETIME(6)";
            case SQLSERVER -> "DATETIMEOFFSET(6)";
            case SQLITE -> "TEXT";
        };
        String key = this == SQLITE ? "TEXT" : text;
        StringBuilder b = new StringBuilder("CREATE TABLE ").append(qualified).append(" (\n");
        b.append("  ").append(q).append("batch_key").append(q).append("    ").append(key).append(" NOT NULL PRIMARY KEY,\n");
        b.append("  ").append(q).append("run_id").append(q).append("       ").append(text).append(" NOT NULL,\n");
        b.append("  ").append(q).append("run_identity").append(q).append(" ").append(text).append(" NOT NULL,\n");
        b.append("  ").append(q).append("batch_index").append(q).append("  ").append(big).append(" NOT NULL,\n");
        if (recovery) {
            b.append("  ").append(q).append("first_record").append(q).append(" ").append(big).append(" NOT NULL,\n");
            b.append("  ").append(q).append("record_count").append(q).append(" ").append(big).append(" NOT NULL,\n");
        }
        b.append("  ").append(q).append("typed_sha256").append(q).append(" ").append(text).append(" NOT NULL,\n");
        b.append("  ").append(q).append("row_count").append(q).append("    ").append(big).append(" NOT NULL,\n");
        if (recovery) {
            b.append("  ").append(q).append("status").append(q).append("       ").append(text).append(" NOT NULL,\n");
        }
        b.append("  ").append(q).append("committed_at").append(q).append(" ").append(ts).append(" NOT NULL");
        if (recovery && this == SQLSERVER) { // scans by run identity seek this index (recoveryScanHint)
            b.append(",\n  INDEX ").append(q).append("ix_run_identity").append(q).append(" NONCLUSTERED (").append(q).append("run_identity")
                    .append(q).append(", ").append(q).append("batch_index").append(q).append(")");
        }
        b.append("\n)");
        if (this == MYSQL || this == MARIADB) {
            b.append(" ENGINE=InnoDB");
        } else if (this == SQLITE) {
            b.append(" STRICT");
        }
        return b.toString();
    }

    /** UTF-8 length or character length of an identifier, as this dialect limits it. */
    int identifierLength(String name) {
        return identifierBytes ? name.getBytes(StandardCharsets.UTF_8).length : name.codePointCount(0, name.length());
    }
}
