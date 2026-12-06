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

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One database under test (the parameter of the compatibility suite): lifecycle, connections tagged with an
 * application name, administration (sessions, kill, lock waits), dialect-specific test DDL. Containers are pinned by
 * digest and started one at a time (each suite class starts its database and stops it afterwards; PostgreSQL is shared
 * with the vendor-specific PostgreSQL tests).
 */
abstract class Db {
    private static final AtomicInteger NAMES = new AtomicInteger();

    abstract String id();

    abstract JdbcDialect dialect();

    abstract void start();

    abstract void stop();

    /** Connections of the system under test, identifiable as {@code app} where the database supports it. */
    abstract ConnectionSource source(String app);

    /** Owner connection (DDL, readback) in the schema the sink resolves by default. */
    Connection admin() throws SQLException {
        return source("xmlith-admin").open();
    }

    /** The pinned image, or "embedded". */
    abstract String image();

    /** Sessions of {@code app} still connected (server view). */
    abstract long sessions(String app);

    /** Terminates every session of {@code app}; returns how many. */
    abstract long kill(String app);

    /** Whether a session of {@code app} waits on a lock. */
    abstract boolean lockWaiting(String app);

    String q(String name) {
        return dialect().quote() + name + dialect().quote();
    }

    /** Unique per JVM (shares the counter of {@link Pg#name}: both create tables in the shared PostgreSQL database). */
    String name(String prefix) {
        return Pg.name(prefix);
    }

    /** DDL types of the corpus columns (in TypedCorpus.COLUMNS order). */
    abstract List<String> corpusTypes();

    /** Column types that must be rejected at open for the corpus mapping (column, type). */
    abstract List<String[]> rejectedTypes();

    /** Alternative column types the dialect rules accept (each map is one table: column -> type); all must round-trip. */
    abstract List<java.util.Map<String, String>> acceptedTypes();

    String tableSuffix() {
        return "";
    }

    String corpusTable(String extra) {
        return corpusTable(java.util.Map.of(), extra);
    }

    /** A corpus table with some column types replaced ({@code overrides}: column -> DDL type). */
    String corpusTable(java.util.Map<String, String> overrides, String extra) {
        String t = name("corpus");
        List<String> types = corpusTypes();
        StringBuilder b = new StringBuilder("CREATE TABLE ").append(q(t)).append(" (");
        for (int i = 0; i < types.size(); i++) {
            String col = io.github.xmlith.pipeline.typed.TypedCorpus.COLUMNS.get(i);
            b.append(i == 0 ? "" : ", ").append(q(col)).append(' ').append(overrides.getOrDefault(col, types.get(i)));
        }
        exec(b.append(extra).append(')').append(tableSuffix()).toString());
        return t;
    }

    /** A table with the given quoted columns ({@code name type} pairs). */
    String table(String name, String... columns) {
        StringBuilder b = new StringBuilder("CREATE TABLE ").append(q(name)).append(" (");
        for (int i = 0; i < columns.length; i += 2) {
            b.append(i == 0 ? "" : ", ").append(q(columns[i])).append(' ').append(columns[i + 1]);
        }
        exec(b.append(')').append(tableSuffix()).toString());
        return name;
    }

    String markerTable() {
        String m = name("marker");
        exec(JdbcTypedSink.markerTableDdl(dialect(), null, m));
        return m;
    }

    /** A fresh v2 marker table of the database-marker recovery profile. */
    String recoveryMarkerTable() {
        String m = name("rmarker");
        exec(JdbcTypedSink.recoveryMarkerTableDdl(dialect(), null, m));
        return m;
    }

    void exec(String sql) {
        try (Connection c = admin(); Statement s = c.createStatement()) {
            s.execute(sql);
            if (!c.getAutoCommit()) {
                c.commit();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    long count(String sql) {
        String s = string(sql);
        return Long.parseLong(s.trim());
    }

    String string(String sql) {
        try (Connection c = admin(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    long rows(String table) {
        return count("SELECT COUNT(*) FROM " + q(table));
    }

    String version() {
        try (Connection c = admin()) {
            return c.getMetaData().getDatabaseProductName() + " " + c.getMetaData().getDatabaseProductVersion().replaceAll("\\s+", " ") + "; driver "
                    + c.getMetaData().getDriverName() + " " + c.getMetaData().getDriverVersion();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static long scalar(Connection c, String sql, String... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setString(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Override
    public String toString() {
        return id();
    }


    static final class Postgres extends Db {
        String id() {
            return "postgresql";
        }

        JdbcDialect dialect() {
            return JdbcDialect.POSTGRESQL;
        }

        void start() {
            Pg.container();
        }

        void stop() {
            // shared with the vendor-specific PostgreSQL tests; removed at JVM exit
        }

        ConnectionSource source(String app) {
            return Pg.source(app);
        }

        String image() {
            return Pg.IMAGE;
        }

        long sessions(String app) {
            return Pg.sessions(app);
        }

        long kill(String app) {
            return Support.terminate(app);
        }

        boolean lockWaiting(String app) {
            try (Connection c = Pg.admin()) {
                return scalar(c, "SELECT count(*) FROM pg_stat_activity WHERE application_name = ? AND wait_event_type = 'Lock'", app) > 0;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return List.of(java.util.Map.of("i", "bigint", "s__presence", "bigint", "ot__offset", "bigint", "d", "numeric", "s2", "varchar"),
                    java.util.Map.of("s__presence", "integer", "d", "numeric(22,6)", "ts", "timestamp(6)", "ot", "timestamptz(6)"));
        }

        List<String[]> rejectedTypes() {
            return List.of(new String[] {"d", "numeric(10,2)"}, new String[] {"s2", "varchar(50)"}, new String[] {"ot", "timestamp"},
                    new String[] {"ts", "timestamptz"}, new String[] {"f", "real"});
        }

        List<String> corpusTypes() {
            return List.of("bigint NOT NULL", "text", "smallint NOT NULL", "text", "integer", "bigint", "numeric(38,0)", "numeric(20,4)",
                    "numeric(10,2)", "text", "double precision", "boolean", "date", "timestamp", "timestamptz", "integer", "bigint");
        }
    }


    static final class Oracle extends Db {
        static final String IMAGE = "gvenzl/oracle-free@sha256:cebd977833411a42170777d8e9ccf616a028a2bb137ae96498354ab6c7510268";
        private OracleContainer c;

        String id() {
            return "oracle";
        }

        JdbcDialect dialect() {
            return JdbcDialect.ORACLE;
        }

        void start() {
            Support.requireDocker();
            c = new OracleContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("gvenzl/oracle-free"));
            c.withStartupTimeout(java.time.Duration.ofMinutes(5));
            c.start();
        }

        void stop() {
            if (c != null) {
                c.stop();
            }
        }

        String image() {
            return IMAGE + " (gvenzl/oracle-free:23.26.4-slim-faststart)";
        }

        /**
         * Oracle Free's listener refuses connections for a moment while dedicated server processes of closed sessions exit
         * (ORA-12516/12519/12520 under a burst of test connections): the test source retries those only.
         */
        ConnectionSource source(String app) {
            return () -> {
                Properties p = new Properties();
                p.setProperty("user", c.getUsername());
                p.setProperty("password", c.getPassword());
                p.setProperty("v$session.program", app);
                for (int attempt = 0;; attempt++) {
                    try {
                        return DriverManager.getConnection(c.getJdbcUrl(), p);
                    } catch (SQLException e) {
                        int code = e.getErrorCode();
                        if (attempt >= 40 || code != 12516 && code != 12519 && code != 12520) {
                            throw e;
                        }
                        JdbcTransactionTest.sleep(250);
                    }
                }
            };
        }

        Connection dba() throws SQLException {
            Properties p = new Properties();
            p.setProperty("user", "system");
            p.setProperty("password", c.getPassword());
            p.setProperty("v$session.program", "xmlith-dba");
            for (int attempt = 0;; attempt++) { // the same transient listener refusals as source()
                try {
                    return DriverManager.getConnection(c.getJdbcUrl(), p);
                } catch (SQLException e) {
                    int code = e.getErrorCode();
                    if (attempt >= 40 || code != 12516 && code != 12519 && code != 12520) {
                        throw e;
                    }
                    JdbcTransactionTest.sleep(250);
                }
            }
        }

        long sessions(String app) {
            try (Connection d = dba()) {
                return scalar(d, "SELECT COUNT(*) FROM v$session WHERE program = ?", app);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        long kill(String app) {
            long n = 0;
            try (Connection d = dba()) {
                List<String> ids = new ArrayList<>();
                try (PreparedStatement ps = d.prepareStatement("SELECT sid || ',' || serial# FROM v$session WHERE program = ?")) {
                    ps.setString(1, app);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ids.add(rs.getString(1));
                        }
                    }
                }
                for (String id : ids) {
                    if (!id.matches("\\d+,\\d+")) {
                        throw new IllegalStateException(id);
                    }
                    try (Statement s = d.createStatement()) {
                        s.execute("ALTER SYSTEM KILL SESSION '" + id + "' IMMEDIATE");
                        n++;
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return n;
        }

        boolean lockWaiting(String app) {
            try (Connection d = dba()) {
                return scalar(d, "SELECT COUNT(*) FROM v$session WHERE program = ? AND blocking_session IS NOT NULL", app) > 0;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return List.of(java.util.Map.of("b", "NUMBER(1)", "s2", "NVARCHAR2(2000)", "s__presence", "NUMBER(1)", "i", "NUMBER(19)", "d", "NUMBER",
                    "ot__offset", "NUMBER(5)"), java.util.Map.of("s2", "CLOB", "dt", "NCLOB", "ts", "TIMESTAMP(9)", "bi", "NUMBER"));
        }

        List<String[]> rejectedTypes() {
            return List.of(new String[] {"d", "NUMBER(10,2)"}, new String[] {"s2", "CHAR(10)"}, new String[] {"ot", "TIMESTAMP(6)"},
                    new String[] {"ot", "TIMESTAMP(6) WITH LOCAL TIME ZONE"}, new String[] {"ts", "TIMESTAMP(6) WITH TIME ZONE"},
                    new String[] {"f", "NUMBER"}, new String[] {"ts", "TIMESTAMP(3)"});
        }

        List<String> corpusTypes() {
            return List.of("NUMBER(19) NOT NULL", "VARCHAR2(4000 CHAR)", "NUMBER(5) NOT NULL", "VARCHAR2(4000 CHAR)", "NUMBER(10)", "NUMBER(19)",
                    "NUMBER(38)", "NUMBER(20,4)", "NUMBER(10,2)", "VARCHAR2(4000 CHAR)", "BINARY_DOUBLE", "BOOLEAN", "DATE", "TIMESTAMP(6)",
                    "TIMESTAMP(6) WITH TIME ZONE", "NUMBER(10)", "NUMBER(19)");
        }
    }


    /** MySQL server driven by MariaDB Connector/J (LGPL): MySQL Connector/J is GPL-2.0 and excluded by the owner rule. */
    static final class MySql extends Db {
        static final String IMAGE = "mysql@sha256:dda33f32f0a2dce4cdbf3ffc3ea4db2a99d8f3fa4f22ad41986995f5b9fa46e5";
        private MySQLContainer c;

        String id() {
            return "mysql";
        }

        JdbcDialect dialect() {
            return JdbcDialect.MYSQL;
        }

        void start() {
            Support.requireDocker();
            c = new MySQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("mysql")) {
                @Override
                public String getDriverClassName() {
                    return "org.mariadb.jdbc.Driver";
                }

                @Override
                public String getJdbcUrl() {
                    return "jdbc:mariadb://" + getHost() + ":" + getMappedPort(3306) + "/" + getDatabaseName() + "?allowPublicKeyRetrieval=true";
                }
            };
            c.withStartupTimeout(java.time.Duration.ofMinutes(3));
            c.start();
        }

        void stop() {
            if (c != null) {
                c.stop();
            }
        }

        String image() {
            return IMAGE + " (mysql:8.4.13)";
        }

        ConnectionSource source(String app) {
            return mysqlSource(c, app);
        }

        long sessions(String app) {
            return mysqlSessions(c, app);
        }

        long kill(String app) {
            return mysqlKill(c, app);
        }

        boolean lockWaiting(String app) {
            return mysqlLockWaiting(c, app, true);
        }

        String tableSuffix() {
            return " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";
        }

        List<String[]> rejectedTypes() {
            return mysqlRejected();
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return mysqlAccepted();
        }

        List<String> corpusTypes() {
            return mysqlTypes();
        }
    }

    static final class MariaDb extends Db {
        static final String IMAGE = "mariadb@sha256:f9c8e1499321d4fef75cd16828bfa6e64a108710ab50c27a27e27812f22afc24";
        private MariaDBContainer c;

        String id() {
            return "mariadb";
        }

        JdbcDialect dialect() {
            return JdbcDialect.MARIADB;
        }

        void start() {
            Support.requireDocker();
            c = new MariaDBContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("mariadb"));
            c.withCommand("--performance-schema=ON"); // session_connect_attrs identify the sessions of a test
            c.withStartupTimeout(java.time.Duration.ofMinutes(3));
            c.start();
        }

        void stop() {
            if (c != null) {
                c.stop();
            }
        }

        String image() {
            return IMAGE + " (mariadb:11.8.10)";
        }

        ConnectionSource source(String app) {
            return mysqlSource(c, app);
        }

        long sessions(String app) {
            return mysqlSessions(c, app);
        }

        long kill(String app) {
            return mysqlKill(c, app);
        }

        boolean lockWaiting(String app) {
            return mysqlLockWaiting(c, app, false);
        }

        String tableSuffix() {
            return " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";
        }

        List<String[]> rejectedTypes() {
            return mysqlRejected();
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return mysqlAccepted();
        }

        List<String> corpusTypes() {
            return mysqlTypes();
        }
    }

    static List<java.util.Map<String, String>> mysqlAccepted() {
        return List.of(java.util.Map.of("i", "BIGINT", "s__presence", "TINYINT NOT NULL", "ot__offset", "BIGINT", "d", "DECIMAL(30,10)",
                "bi", "DECIMAL(65,0)"));
    }

    static List<String[]> mysqlRejected() {
        return List.of(new String[] {"d", "DECIMAL(10,2)"}, new String[] {"s2", "VARCHAR(50)"}, new String[] {"s2", "TEXT"},
                new String[] {"s2", "LONGTEXT CHARACTER SET latin1"}, new String[] {"ts", "TIMESTAMP(6)"}, new String[] {"f", "FLOAT"},
                new String[] {"i", "INT UNSIGNED"}, new String[] {"ts", "DATETIME(3)"});
    }

    static List<String> mysqlTypes() {
        return List.of("BIGINT NOT NULL", "LONGTEXT", "SMALLINT NOT NULL", "LONGTEXT", "INT", "BIGINT", "DECIMAL(38,0)", "DECIMAL(20,4)",
                "DECIMAL(10,2)", "LONGTEXT", "DOUBLE", "BOOLEAN", "DATE", "DATETIME(6)", "DATETIME(6)", "INT", "BIGINT");
    }

    /** Sessions are told apart by the connection attribute program_name (performance_schema) or, without it, by user. */
    static ConnectionSource mysqlSource(JdbcDatabaseContainer<?> c, String app) {
        return () -> {
            Properties p = new Properties();
            p.setProperty("user", c.getUsername());
            p.setProperty("password", c.getPassword());
            p.setProperty("connectionAttributes", "program_name:" + app);
            return DriverManager.getConnection(c.getJdbcUrl(), p);
        };
    }

    static Connection mysqlRoot(JdbcDatabaseContainer<?> c) throws SQLException {
        Properties p = new Properties();
        p.setProperty("user", "root");
        p.setProperty("password", c.getPassword());
        p.setProperty("connectionAttributes", "program_name:xmlith-root");
        return DriverManager.getConnection(c.getJdbcUrl(), p);
    }

    /** Connection ids of {@code app} (performance_schema.session_connect_attrs; MariaDB enables it in the test container). */
    static List<Long> mysqlIds(Connection root, String app) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = root.prepareStatement("SELECT processlist_id FROM performance_schema.session_connect_attrs WHERE "
                + "attr_name = 'program_name' AND attr_value = ?")) {
            ps.setString(1, app);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
        }
        return ids;
    }

    static long mysqlSessions(JdbcDatabaseContainer<?> c, String app) {
        try (Connection r = mysqlRoot(c)) {
            return mysqlIds(r, app).size();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static long mysqlKill(JdbcDatabaseContainer<?> c, String app) {
        try (Connection r = mysqlRoot(c)) {
            long n = 0;
            for (long id : mysqlIds(r, app)) {
                try (Statement s = r.createStatement()) {
                    s.execute("KILL CONNECTION " + id);
                    n++;
                }
            }
            return n;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code information_schema.INNODB_TRX} is served from a cache that InnoDB refreshes only when its last read is more
     * than 100 ms ago, and every read resets that time ({@code storage/innobase/trx/trx0i_s.cc} {@code can_cache_be_updated}:
     * MySQL 8.4 {@code cache_min_idle_time{100}} ms, MariaDB 11.8 {@code CACHE_MIN_IDLE_TIME_NS}): reads closer together keep
     * returning the snapshot taken before the waiter started. Reads are therefore spaced at least this far apart.
     */
    private static final long INNODB_TRX_SPACING_NANOS = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(150);
    private static long innodbTrxLastRead = System.nanoTime() - INNODB_TRX_SPACING_NANOS;

    private static synchronized void spaceInnodbTrxRead() {
        long wait = innodbTrxLastRead + INNODB_TRX_SPACING_NANOS - System.nanoTime();
        if (wait > 0) {
            java.util.concurrent.locks.LockSupport.parkNanos(wait);
        }
        innodbTrxLastRead = System.nanoTime();
    }

    /**
     * True when a session of {@code app} waits for an InnoDB lock. MySQL: {@code performance_schema.data_lock_waits}, read
     * live from the lock system ({@code INNODB_LOCK_WAITS} was removed in 8.0, {@code INNODB_TRX} is cached).
     * MariaDB has no {@code data_lock_waits}: {@code INNODB_TRX} with reads spaced beyond its cache idle time.
     */
    static boolean mysqlLockWaiting(JdbcDatabaseContainer<?> c, String app, boolean performanceSchemaLocks) {
        try (Connection r = mysqlRoot(c)) {
            List<Long> ids = mysqlIds(r, app);
            if (ids.isEmpty()) {
                return false;
            }
            String sql;
            if (performanceSchemaLocks) {
                sql = "SELECT t.processlist_id FROM performance_schema.data_lock_waits w JOIN performance_schema.threads t "
                        + "ON t.thread_id = w.requesting_thread_id";
            } else {
                spaceInnodbTrxRead();
                sql = "SELECT trx_mysql_thread_id FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'";
            }
            try (Statement s = r.createStatement(); ResultSet rs = s.executeQuery(sql)) {
                while (rs.next()) {
                    if (ids.contains(rs.getLong(1))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }


    static final class H2 extends Db {
        private final String url = "jdbc:h2:mem:xmlith_" + ProcessHandle.current().pid() + "_" + NAMES.incrementAndGet()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=60000";
        private Connection keepAlive;

        String id() {
            return "h2";
        }

        JdbcDialect dialect() {
            return JdbcDialect.H2;
        }

        void start() {
            try {
                keepAlive = DriverManager.getConnection(url, "sa", "");
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        void stop() {
            try (Statement s = keepAlive.createStatement()) {
                s.execute("SHUTDOWN");
            } catch (SQLException e) {
                // closing
            }
        }

        String image() {
            return "embedded (in-memory)";
        }

        /** H2 has no per-connection application name: sessions are counted against the keep-alive baseline. */
        ConnectionSource source(String app) {
            return () -> DriverManager.getConnection(url, "sa", "");
        }

        long sessions(String app) {
            try (Connection c = admin()) {
                return scalar(c, "SELECT COUNT(*) FROM information_schema.sessions") - 2; // the keep-alive and this connection
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        long kill(String app) {
            long n = 0;
            try (Connection c = admin()) {
                long self = scalar(c, "SELECT SESSION_ID()");
                long keep = scalar(keepAlive, "SELECT SESSION_ID()");
                List<Long> ids = new ArrayList<>();
                try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT session_id FROM information_schema.sessions")) {
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                }
                for (long id : ids) {
                    if (id != self && id != keep) {
                        try (Statement s = c.createStatement()) {
                            s.execute("CALL ABORT_SESSION(" + id + ")");
                            n++;
                        }
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return n;
        }

        /** H2 reports no blocker for MVStore row locks: a marker INSERT still executing after 0.5 s is the observed wait. */
        boolean lockWaiting(String app) {
            try (Connection c = admin()) {
                return scalar(c, "SELECT COUNT(*) FROM information_schema.sessions WHERE executing_statement LIKE 'INSERT INTO \"%marker%' "
                        + "AND executing_statement_start < CURRENT_TIMESTAMP - INTERVAL '0.5' SECOND") > 0;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return List.of(java.util.Map.of("i", "BIGINT", "s__presence", "TINYINT NOT NULL", "ot__offset", "BIGINT", "d", "DECIMAL(30,8)", "s2",
                    "CHARACTER LARGE OBJECT", "ts", "TIMESTAMP(9)"));
        }

        List<String[]> rejectedTypes() {
            return List.of(new String[] {"d", "NUMERIC(10,2)"}, new String[] {"s2", "CHARACTER(10)"}, new String[] {"ot", "TIMESTAMP(6)"},
                    new String[] {"f", "REAL"}, new String[] {"ts", "TIMESTAMP(3)"});
        }

        List<String> corpusTypes() {
            return List.of("BIGINT NOT NULL", "CHARACTER VARYING", "SMALLINT NOT NULL", "CHARACTER VARYING", "INTEGER", "BIGINT", "NUMERIC(38,0)",
                    "NUMERIC(20,4)", "NUMERIC(10,2)", "CHARACTER VARYING", "DOUBLE PRECISION", "BOOLEAN", "DATE", "TIMESTAMP(6)",
                    "TIMESTAMP(6) WITH TIME ZONE", "INTEGER", "BIGINT");
        }
    }


    static final class Sqlite extends Db {
        private Path file;

        String id() {
            return "sqlite";
        }

        JdbcDialect dialect() {
            return JdbcDialect.SQLITE;
        }

        void start() {
            try {
                file = Files.createTempFile("xmlith-sqlite-", ".db");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }

        void stop() {
            try {
                Files.deleteIfExists(file);
            } catch (java.io.IOException e) {
                // temporary file
            }
        }

        String image() {
            return "embedded (file)";
        }

        ConnectionSource source(String app) {
            return () -> DriverManager.getConnection("jdbc:sqlite:" + file);
        }

        long sessions(String app) {
            return 0; // no server: the Tracking source proves every connection closed
        }

        long kill(String app) {
            throw new UnsupportedOperationException("SQLite has no server sessions");
        }

        boolean lockWaiting(String app) {
            return false;
        }

        List<String[]> rejectedTypes() {
            return List.of();
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return List.of();
        }

        List<String> corpusTypes() {
            throw new UnsupportedOperationException("the SQLite profile stores no decimals or temporals: see SqliteCompatibilityTest");
        }
    }


    static final class SqlServer extends Db {
        static final String IMAGE = "mcr.microsoft.com/mssql/server@sha256:4525e3efac9f3e241cb003bb2ff2a82818b502f37e12049d788b1a9fa7e13b7f";
        private MSSQLServerContainer c;

        String id() {
            return "sqlserver";
        }

        JdbcDialect dialect() {
            return JdbcDialect.SQLSERVER;
        }

        void start() {
            Support.requireDocker();
            String arch = System.getProperty("os.arch");
            org.junit.jupiter.api.Assumptions.assumeTrue(arch.equals("amd64") || arch.equals("x86_64") || Boolean.getBoolean("xmlith.jdbc.sqlserver.emulated"),
                    "SQL Server has no linux/arm64 image: NOT_RUN on " + arch + " unless -Dxmlith.jdbc.sqlserver.emulated=true");
            c = new MSSQLServerContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("mcr.microsoft.com/mssql/server"));
            c.acceptLicense();
            c.withStartupTimeout(java.time.Duration.ofMinutes(4));
            c.start();
        }

        void stop() {
            if (c != null) {
                c.stop();
            }
        }

        String image() {
            return IMAGE + " (mssql/server:2022-CU28-ubuntu-22.04, linux/amd64 under emulation)";
        }

        ConnectionSource source(String app) {
            return () -> {
                Properties p = new Properties();
                p.setProperty("user", c.getUsername());
                p.setProperty("password", c.getPassword());
                p.setProperty("applicationName", app);
                return DriverManager.getConnection(c.getJdbcUrl(), p);
            };
        }

        long sessions(String app) {
            try (Connection a = admin()) {
                return scalar(a, "SELECT COUNT(*) FROM sys.dm_exec_sessions WHERE program_name = ?", app);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        long kill(String app) {
            long n = 0;
            try (Connection a = admin()) {
                List<Long> ids = new ArrayList<>();
                try (PreparedStatement ps = a.prepareStatement("SELECT session_id FROM sys.dm_exec_sessions WHERE program_name = ?")) {
                    ps.setString(1, app);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ids.add(rs.getLong(1));
                        }
                    }
                }
                for (long id : ids) {
                    try (Statement s = a.createStatement()) {
                        s.execute("KILL " + id);
                        n++;
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            return n;
        }

        boolean lockWaiting(String app) {
            try (Connection a = admin()) {
                return scalar(a, "SELECT COUNT(*) FROM sys.dm_exec_requests r JOIN sys.dm_exec_sessions s ON s.session_id = r.session_id "
                        + "WHERE s.program_name = ? AND r.blocking_session_id <> 0", app) > 0;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        List<java.util.Map<String, String>> acceptedTypes() {
            return List.of(java.util.Map.of("i", "BIGINT", "s__presence", "TINYINT NOT NULL", "ot__offset", "BIGINT", "d", "NUMERIC(30,8)", "ts",
                    "DATETIME2(7)", "ot", "DATETIMEOFFSET(7)"));
        }

        List<String[]> rejectedTypes() {
            return List.of(new String[] {"d", "DECIMAL(10,2)"}, new String[] {"s2", "NVARCHAR(50)"}, new String[] {"s2", "VARCHAR(MAX)"},
                    new String[] {"ot", "DATETIME2(6)"}, new String[] {"f", "REAL"});
        }

        List<String> corpusTypes() {
            return List.of("BIGINT NOT NULL", "NVARCHAR(MAX)", "SMALLINT NOT NULL", "NVARCHAR(MAX)", "INT", "BIGINT", "DECIMAL(38,0)",
                    "DECIMAL(20,4)", "DECIMAL(10,2)", "NVARCHAR(MAX)", "FLOAT(53)", "BIT", "DATE", "DATETIME2(6)", "DATETIMEOFFSET(6)", "INT",
                    "BIGINT");
        }
    }
}
