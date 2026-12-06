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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.ColumnKind;
import io.github.xmlith.pipeline.typed.TimestampUnit;

/**
 * Catalog introspection and lossless type rules per dialect. Every query is parameterized; names are passed
 * as values (never concatenated). Read-only.
 */
final class Catalog {
    private Catalog() {
    }

    /**
     * One column as the catalog describes it: normalized lower-case type name; precision/scale (−1: unspecified);
     * fractional-second digits (−1: unspecified); character length (−1: unbounded or not a string); character set or null;
     * whether an integer type is unsigned; whether the type is a base type (not a domain or user type).
     */
    record ColumnInfo(String type, int precision, int scale, int fraction, long length, String charset, boolean unsigned, boolean base) {
    }

    /** The resolved schema/owner of unqualified names. */
    static String currentSchema(JdbcDialect d, Connection c) throws SQLException {
        String sql = switch (d) {
            case POSTGRESQL -> "SELECT pg_catalog.current_schema()";
            case ORACLE -> "SELECT SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') FROM DUAL";
            case MYSQL, MARIADB -> "SELECT DATABASE()";
            case H2 -> "SELECT CURRENT_SCHEMA";
            case SQLSERVER -> "SELECT SCHEMA_NAME()";
            case SQLITE -> "SELECT 'main'";
        };
        return scalar(c, sql);
    }

    /** Null when {@code table} exists and is a certified kind of table, else the problem. */
    static String relationProblem(JdbcDialect d, Connection c, String schema, String table, String quoted) throws SQLException {
        switch (d) {
            case POSTGRESQL -> {
                String kind = scalar(c, "SELECT c.relkind FROM pg_catalog.pg_class c WHERE c.oid = pg_catalog.to_regclass(?)", quoted);
                return kind == null ? "does not exist" : kind.equals("r") || kind.equals("p") ? null
                        : "is not an ordinary or partitioned table (relkind " + kind + "); not certified";
            }
            case ORACLE -> {
                String kind = scalar(c, "SELECT object_type FROM all_objects WHERE owner = ? AND object_name = ? AND object_type IN "
                        + "('TABLE', 'VIEW', 'SYNONYM', 'MATERIALIZED VIEW') ORDER BY CASE object_type WHEN 'TABLE' THEN 0 ELSE 1 END "
                        + "FETCH FIRST 1 ROW ONLY", schema, table);
                return kind == null ? "does not exist" : kind.equals("TABLE") ? null : "is a " + kind.toLowerCase(Locale.ROOT)
                        + ", not a table; not certified";
            }
            case MYSQL, MARIADB -> {
                List<String> row = row(c, "SELECT table_type, engine FROM information_schema.tables WHERE table_schema = ? AND table_name = ?",
                        schema, table);
                if (row == null) {
                    return "does not exist";
                }
                if (!"BASE TABLE".equals(row.get(0))) {
                    return "is a " + row.get(0) + ", not a base table; not certified";
                }
                return "InnoDB".equalsIgnoreCase(row.get(1)) ? null : "uses the " + row.get(1) + " storage engine: only the transactional "
                        + "InnoDB engine is certified (rows and markers must commit atomically)";
            }
            case H2, SQLSERVER -> {
                String kind = scalar(c, "SELECT table_type FROM information_schema.tables WHERE table_schema = ? AND table_name = ?", schema,
                        table);
                return kind == null ? "does not exist" : kind.equals("BASE TABLE") ? null : "is a " + kind + ", not a base table; not certified";
            }
            case SQLITE -> {
                List<String> row = row(c, "SELECT type, strict FROM pragma_table_list WHERE schema = ? AND name = ?", schema, table);
                if (row == null) {
                    return "does not exist";
                }
                if (!"table".equals(row.get(0))) {
                    return "is a " + row.get(0) + ", not a table; not certified";
                }
                return "1".equals(row.get(1)) ? null : "is not a STRICT table: SQLite type affinity could convert values (create it "
                        + "with STRICT)";
            }
            default -> throw new IllegalStateException(d.name());
        }
    }

    static Map<String, ColumnInfo> columns(JdbcDialect d, Connection c, String schema, String table, String quoted) throws SQLException {
        Map<String, ColumnInfo> m = new HashMap<>();
        switch (d) {
            case POSTGRESQL -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT a.attname, t.typname, t.typtype, a.atttypmod FROM pg_catalog.pg_attribute a "
                        + "JOIN pg_catalog.pg_type t ON t.oid = a.atttypid WHERE a.attrelid = pg_catalog.to_regclass(?) AND a.attnum > 0 "
                        + "AND NOT a.attisdropped")) {
                    ps.setString(1, quoted);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String type = rs.getString(2);
                            int mod = rs.getInt(4);
                            int p = -1;
                            int s = -1;
                            int f = -1;
                            long len = -1;
                            if (type.equals("numeric") && mod != -1) {
                                int x = mod - 4;
                                p = (x >> 16) & 0xFFFF;
                                s = ((x & 0x7FF) ^ 1024) - 1024; // sign-extended 11-bit scale (PostgreSQL 15+)
                            } else if (type.equals("timestamp") || type.equals("timestamptz")) {
                                f = mod == -1 ? 6 : mod;
                            } else if ((type.equals("varchar") || type.equals("bpchar")) && mod != -1) {
                                len = mod - 4;
                            }
                            m.put(rs.getString(1), new ColumnInfo(type, p, s, f, len, null, false, "b".equals(rs.getString(3))));
                        }
                    }
                }
            }
            case ORACLE -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT column_name, data_type, data_precision, data_scale, char_length "
                        + "FROM all_tab_columns WHERE owner = ? AND table_name = ?")) {
                    ps.setString(1, schema);
                    ps.setString(2, table);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String raw = rs.getString(2).toUpperCase(Locale.ROOT);
                            int p = intOr(rs, 3);
                            int s = intOr(rs, 4);
                            String type;
                            int f = -1;
                            if (raw.startsWith("TIMESTAMP")) {
                                f = s;
                                s = -1;
                                type = raw.endsWith("WITH LOCAL TIME ZONE") ? "timestamp with local time zone"
                                        : raw.endsWith("WITH TIME ZONE") ? "timestamp with time zone" : "timestamp";
                            } else {
                                type = raw.toLowerCase(Locale.ROOT);
                            }
                            boolean base = !raw.contains(".") && !raw.startsWith("\"");
                            m.put(rs.getString(1), new ColumnInfo(type, p, s, f, rs.getLong(5), null, false, base));
                        }
                    }
                }
            }
            case MYSQL, MARIADB -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT column_name, data_type, numeric_precision, numeric_scale, datetime_precision, "
                        + "character_maximum_length, character_set_name, column_type FROM information_schema.columns WHERE table_schema = ? "
                        + "AND table_name = ?")) {
                    ps.setString(1, schema);
                    ps.setString(2, table);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String type = rs.getString(2).toLowerCase(Locale.ROOT);
                            m.put(rs.getString(1), new ColumnInfo(type, intOr(rs, 3), intOr(rs, 4), intOr(rs, 5), longOr(rs, 6), rs.getString(7),
                                    String.valueOf(rs.getString(8)).toLowerCase(Locale.ROOT).contains("unsigned"), true));
                        }
                    }
                }
            }
            case H2, SQLSERVER -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT column_name, data_type, numeric_precision, numeric_scale, datetime_precision, "
                        + "character_maximum_length FROM information_schema.columns WHERE table_schema = ? AND table_name = ?")) {
                    ps.setString(1, schema);
                    ps.setString(2, table);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String type = rs.getString(2).toLowerCase(Locale.ROOT);
                            m.put(rs.getString(1), new ColumnInfo(type, intOr(rs, 3), intOr(rs, 4), intOr(rs, 5), longOr(rs, 6), null, false, true));
                        }
                    }
                }
            }
            case SQLITE -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT name, type FROM pragma_table_info(?, ?)")) {
                    ps.setString(1, table);
                    ps.setString(2, schema);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            m.put(rs.getString(1), new ColumnInfo(rs.getString(2).toLowerCase(Locale.ROOT), -1, -1, -1, -1, null, false, true));
                        }
                    }
                }
            }
            default -> throw new IllegalStateException(d.name());
        }
        return m;
    }

    static List<String> primaryKey(JdbcDialect d, Connection c, String schema, String table, String quoted) throws SQLException {
        List<String> pk = new ArrayList<>();
        String sql;
        String[] args;
        switch (d) {
            case POSTGRESQL -> {
                sql = "SELECT a.attname FROM pg_catalog.pg_index i JOIN pg_catalog.pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = "
                        + "ANY (i.indkey) WHERE i.indrelid = pg_catalog.to_regclass(?) AND i.indisprimary";
                args = new String[] {quoted};
            }
            case ORACLE -> {
                sql = "SELECT cc.column_name FROM all_constraints k JOIN all_cons_columns cc ON cc.owner = k.owner AND cc.constraint_name = "
                        + "k.constraint_name WHERE k.owner = ? AND k.table_name = ? AND k.constraint_type = 'P'";
                args = new String[] {schema, table};
            }
            case MYSQL, MARIADB -> {
                sql = "SELECT column_name FROM information_schema.key_column_usage WHERE table_schema = ? AND table_name = ? AND "
                        + "constraint_name = 'PRIMARY'";
                args = new String[] {schema, table};
            }
            case H2, SQLSERVER -> {
                sql = "SELECT k.column_name FROM information_schema.table_constraints t JOIN information_schema.key_column_usage k ON "
                        + "k.constraint_schema = t.constraint_schema AND k.constraint_name = t.constraint_name AND k.table_name = t.table_name "
                        + "WHERE t.table_schema = ? AND t.table_name = ? AND t.constraint_type = 'PRIMARY KEY'";
                args = new String[] {schema, table};
            }
            case SQLITE -> {
                sql = "SELECT name FROM pragma_table_info(?, ?) WHERE pk > 0";
                args = new String[] {table, schema};
            }
            default -> throw new IllegalStateException(d.name());
        }
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setString(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pk.add(rs.getString(1));
                }
            }
        }
        return pk;
    }

    /** Null when the database/session can store every value losslessly, else the problem. */
    static String environmentProblem(JdbcDialect d, Connection c) throws SQLException {
        return switch (d) {
            case POSTGRESQL -> {
                String e = scalar(c, "SELECT pg_catalog.current_setting('server_encoding')");
                yield "UTF8".equals(e) ? null : "the database encoding is " + e + ": UTF8 is required to store every string losslessly";
            }
            case ORACLE -> {
                String e = scalar(c, "SELECT value FROM nls_database_parameters WHERE parameter = 'NLS_CHARACTERSET'");
                yield "AL32UTF8".equals(e) ? null : "the database character set is " + e + ": AL32UTF8 is required for VARCHAR2/CLOB";
            }
            case MYSQL, MARIADB -> {
                String mode = String.valueOf(scalar(c, "SELECT @@SESSION.sql_mode"));
                yield mode.contains("STRICT_TRANS_TABLES") || mode.contains("STRICT_ALL_TABLES") ? null : "the session sql_mode (" + mode
                        + ") is not strict: MySQL/MariaDB would silently clamp or truncate invalid values";
            }
            case H2 -> {
                String mode = scalar(c, "SELECT setting_value FROM information_schema.settings WHERE setting_name = 'MODE'");
                yield mode == null || mode.equalsIgnoreCase("REGULAR") ? null : "H2 compatibility mode " + mode + " changes value semantics; "
                        + "only REGULAR is certified";
            }
            case SQLITE -> {
                String e = scalar(c, "PRAGMA encoding");
                yield e != null && e.toUpperCase(Locale.ROOT).startsWith("UTF-8") ? null : "the SQLite encoding is " + e;
            }
            case SQLSERVER -> null;
        };
    }


    /** Null when column type {@code t} stores every value of {@code col} exactly under dialect {@code d}, else the reason. */
    static String incompatibility(JdbcDialect d, BatchColumn col, ColumnInfo t, boolean truncateTime) {
        if (!t.base) {
            return "type " + t.type + " is not a base type (domains, enums, composites and user types are not certified)";
        }
        String ty = t.type;
        return switch (d) {
            case POSTGRESQL -> postgres(col, t, ty, truncateTime);
            case ORACLE -> oracle(col, t, ty, truncateTime);
            case MYSQL, MARIADB -> mysql(d, col, t, ty, truncateTime);
            case H2 -> h2(col, t, ty, truncateTime);
            case SQLSERVER -> sqlServer(col, t, ty, truncateTime);
            case SQLITE -> sqlite(col, ty);
        };
    }

    private static String postgres(BatchColumn col, ColumnInfo t, String ty, boolean truncate) {
        return switch (col.kind()) {
            case INT32 -> any(ty, "int4", "int8") ? null : "needs integer or bigint, found " + ty;
            case INT64 -> any(ty, "int8") ? null : "needs bigint, found " + ty;
            case FLOAT64 -> any(ty, "float8") ? null : "needs double precision, found " + ty;
            case BOOLEAN -> any(ty, "bool") ? null : "needs boolean, found " + ty;
            case PRESENCE -> any(ty, "int2", "int4", "int8") ? null : "needs smallint, integer or bigint, found " + ty;
            case OFFSET_SECONDS -> any(ty, "int4", "int8") ? null : "needs integer or bigint, found " + ty;
            case STRING -> ty.equals("text") || ty.equals("varchar") && t.length == -1 ? null : any(ty, "varchar", "bpchar")
                    ? "bounded/blank-padded character types may trim or pad values; use text or unbounded varchar" : "needs text, found " + ty;
            case DATE -> any(ty, "date") ? null : "needs date, found " + ty;
            case TIMESTAMP_LOCAL -> time(col, t, ty.equals("timestamp"), "timestamp (without time zone)", 6, truncate);
            case TIMESTAMP_INSTANT -> time(col, t, ty.equals("timestamptz"), "timestamptz (timestamp with time zone)", 6, truncate);
            case DECIMAL -> !ty.equals("numeric") ? "needs numeric, found " + ty : t.precision == -1 ? null : decimal(col, t.precision, t.scale);
        };
    }

    private static String oracle(BatchColumn col, ColumnInfo t, String ty, boolean truncate) {
        boolean number = ty.equals("number");
        return switch (col.kind()) {
            case INT32 -> integer(number, t, 10);
            case INT64 -> integer(number, t, 19);
            case PRESENCE -> integer(number, t, 1);
            case OFFSET_SECONDS -> integer(number, t, 5);
            case FLOAT64 -> ty.equals("binary_double") ? null : "needs BINARY_DOUBLE (NUMBER and FLOAT cannot hold NaN, ±Infinity or −0.0 "
                    + "and round binary fractions), found " + ty;
            case BOOLEAN -> ty.equals("boolean") || number && t.scale == 0 ? null : "needs BOOLEAN or NUMBER(1), found " + ty;
            case STRING -> any(ty, "varchar2", "nvarchar2", "clob", "nclob") ? null : any(ty, "char", "nchar")
                    ? "blank-padded CHAR/NCHAR pads values; use VARCHAR2, NVARCHAR2 or CLOB" : "needs VARCHAR2, NVARCHAR2 or CLOB, found " + ty;
            case DATE -> ty.equals("date") ? null : "needs DATE, found " + ty;
            case TIMESTAMP_LOCAL -> time(col, t, ty.equals("timestamp"), "TIMESTAMP", 9, truncate);
            case TIMESTAMP_INSTANT -> time(col, t, ty.equals("timestamp with time zone"), "TIMESTAMP WITH TIME ZONE (WITH LOCAL TIME ZONE "
                    + "depends on the session zone)", 9, truncate);
            case DECIMAL -> {
                if (!number) {
                    yield "needs NUMBER, found " + ty;
                }
                if (t.precision == -1 && t.scale == -1) {
                    yield col.precision() <= 38 ? null : "unconstrained NUMBER holds 38 significant digits";
                }
                yield decimal(col, t.precision == -1 ? 38 : t.precision, t.scale == -1 ? 0 : t.scale);
            }
        };
    }

    /** Oracle NUMBER for integers: scale 0 (or an unconstrained NUMBER) and enough digits. */
    private static String integer(boolean number, ColumnInfo t, int digits) {
        if (!number) {
            return "needs NUMBER(" + digits + ") or wider, found " + t.type;
        }
        if (t.scale > 0) {
            return "NUMBER with scale " + t.scale + " is not an integer type";
        }
        int p = t.precision == -1 ? 38 : t.precision;
        return p >= digits ? null : "NUMBER(" + p + ") is narrower than " + digits + " digits";
    }

    private static String mysql(JdbcDialect d, BatchColumn col, ColumnInfo t, String ty, boolean truncate) {
        if (t.unsigned && col.kind() != ColumnKind.BOOLEAN) {
            return "unsigned integer columns reject negative values; use a signed type";
        }
        return switch (col.kind()) {
            case INT32 -> any(ty, "int", "bigint") ? null : "needs INT or BIGINT, found " + ty;
            case INT64 -> any(ty, "bigint") ? null : "needs BIGINT, found " + ty;
            case PRESENCE -> any(ty, "tinyint", "smallint", "int", "bigint") ? null : "needs TINYINT, SMALLINT, INT or BIGINT, found " + ty;
            case OFFSET_SECONDS -> any(ty, "int", "bigint") ? null : "needs INT or BIGINT, found " + ty;
            case FLOAT64 -> any(ty, "double") ? null : "needs DOUBLE, found " + ty;
            case BOOLEAN -> any(ty, "tinyint") ? null : "needs BOOLEAN (TINYINT), found " + ty;
            case STRING -> {
                if (!ty.equals("longtext")) {
                    yield any(ty, "varchar", "char", "text", "tinytext", "mediumtext") ? "bounded character types trim excess trailing spaces "
                            + "even in strict mode; use LONGTEXT" : "needs LONGTEXT, found " + ty;
                }
                yield t.charset == null || t.charset.equals("utf8mb4") ? null : "character set " + t.charset + " cannot store every Unicode "
                        + "character; use utf8mb4";
            }
            case DATE -> any(ty, "date") ? null : "needs DATE, found " + ty;
            case TIMESTAMP_LOCAL -> time(col, t, ty.equals("datetime"), "DATETIME (TIMESTAMP converts through the session zone)", 6, truncate);
            case TIMESTAMP_INSTANT -> time(col, t, ty.equals("datetime"), "DATETIME holding the UTC wall-clock time", 6, truncate);
            case DECIMAL -> !ty.equals("decimal") ? "needs DECIMAL, found " + ty : decimal(col, t.precision, t.scale);
        };
    }

    private static String h2(BatchColumn col, ColumnInfo t, String ty, boolean truncate) {
        return switch (col.kind()) {
            case INT32 -> any(ty, "integer", "bigint") ? null : "needs INTEGER or BIGINT, found " + ty;
            case INT64 -> any(ty, "bigint") ? null : "needs BIGINT, found " + ty;
            case PRESENCE -> any(ty, "tinyint", "smallint", "integer", "bigint") ? null : "needs SMALLINT, INTEGER or BIGINT, found " + ty;
            case OFFSET_SECONDS -> any(ty, "integer", "bigint") ? null : "needs INTEGER or BIGINT, found " + ty;
            case FLOAT64 -> any(ty, "double precision") ? null : "needs DOUBLE PRECISION, found " + ty;
            case BOOLEAN -> any(ty, "boolean") ? null : "needs BOOLEAN, found " + ty;
            case STRING -> any(ty, "character varying", "character large object") ? null : ty.equals("character")
                    ? "fixed-length CHARACTER pads values; use CHARACTER VARYING" : "needs CHARACTER VARYING, found " + ty;
            case DATE -> any(ty, "date") ? null : "needs DATE, found " + ty;
            case TIMESTAMP_LOCAL -> time(col, t, ty.equals("timestamp"), "TIMESTAMP", 9, truncate);
            case TIMESTAMP_INSTANT -> time(col, t, ty.equals("timestamp with time zone"), "TIMESTAMP WITH TIME ZONE", 9, truncate);
            case DECIMAL -> !any(ty, "numeric", "decimal") ? "needs NUMERIC, found " + ty : decimal(col, t.precision, t.scale);
        };
    }

    private static String sqlServer(BatchColumn col, ColumnInfo t, String ty, boolean truncate) {
        return switch (col.kind()) {
            case INT32 -> any(ty, "int", "bigint") ? null : "needs INT or BIGINT, found " + ty;
            case INT64 -> any(ty, "bigint") ? null : "needs BIGINT, found " + ty;
            case PRESENCE -> any(ty, "tinyint", "smallint", "int", "bigint") ? null : "needs TINYINT, SMALLINT, INT or BIGINT, found " + ty;
            case OFFSET_SECONDS -> any(ty, "int", "bigint") ? null : "needs INT or BIGINT, found " + ty;
            case FLOAT64 -> ty.equals("float") && t.precision == 53 ? null : "needs FLOAT(53), found " + ty;
            case BOOLEAN -> any(ty, "bit") ? null : "needs BIT, found " + ty;
            case STRING -> ty.equals("nvarchar") && t.length == -1 ? null : "needs NVARCHAR(MAX) (bounded or non-Unicode types may "
                    + "truncate or replace characters), found " + ty + (t.length == -1 ? "" : "(" + t.length + ")");
            case DATE -> any(ty, "date") ? null : "needs DATE, found " + ty;
            case TIMESTAMP_LOCAL -> time(col, t, ty.equals("datetime2"), "DATETIME2", 7, truncate);
            case TIMESTAMP_INSTANT -> time(col, t, ty.equals("datetimeoffset"), "DATETIMEOFFSET", 7, truncate);
            case DECIMAL -> !any(ty, "decimal", "numeric") ? "needs DECIMAL, found " + ty : decimal(col, t.precision, t.scale);
        };
    }

    private static String sqlite(BatchColumn col, String ty) {
        return switch (col.kind()) {
            case INT32, INT64, PRESENCE, OFFSET_SECONDS, BOOLEAN -> ty.equals("integer") ? null : "needs INTEGER, found " + ty;
            case FLOAT64 -> ty.equals("real") ? null : "needs REAL, found " + ty;
            case STRING -> ty.equals("text") ? null : "needs TEXT, found " + ty;
            case DECIMAL, DATE, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> "the SQLite profile has no exact decimal or temporal type";
        };
    }

    /** decimal(P, S) holds decimal(p, s) iff S >= s and P − S >= p − s. */
    private static String decimal(BatchColumn col, int p, int s) {
        return s >= col.scale() && p - s >= col.precision() - col.scale() ? null : "(" + p + "," + s + ") would round or overflow decimal("
                + col.precision() + "," + col.scale() + ") values";
    }

    /** A timestamp type with at least the digits of the column unit (or the dialect resolution when truncating). */
    private static String time(BatchColumn col, ColumnInfo t, boolean typeOk, String want, int dialectDefault, boolean truncate) {
        if (!typeOk) {
            return "needs " + want + ", found " + t.type + " (a conversion would depend on a session time zone or drop the time)";
        }
        int digits = t.fraction == -1 ? dialectDefault : t.fraction;
        int need = digits(col.unit());
        if (truncate && need > digits) {
            return null; // explicitly allowed: the sink floors to the column's digits
        }
        return digits >= need ? null : want + "(" + digits + ") would round " + col.unit() + " values";
    }

    static int digits(TimestampUnit u) {
        return switch (u) {
            case MILLIS -> 3;
            case MICROS -> 6;
            case NANOS -> 9;
        };
    }

    private static boolean any(String ty, String... names) {
        for (String n : names) {
            if (ty.equals(n)) {
                return true;
            }
        }
        return false;
    }

    private static int intOr(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? -1 : (int) Math.min(Integer.MAX_VALUE, v);
    }

    private static long longOr(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? -1 : v;
    }

    static String scalar(Connection c, String sql, String... args) throws SQLException {
        List<String> r = row(c, sql, args);
        return r == null ? null : r.get(0);
    }

    static List<String> row(Connection c, String sql, String... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setString(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                List<String> l = new ArrayList<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    l.add(rs.getString(i));
                }
                return l;
            }
        }
    }
}
