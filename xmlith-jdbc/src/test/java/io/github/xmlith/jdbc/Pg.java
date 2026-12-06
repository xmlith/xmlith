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
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The shared PostgreSQL test database: one Testcontainers container per test JVM (removed by the Testcontainers reaper
 * when the JVM exits), image pinned by digest. Every test creates its own uniquely named tables.
 */
final class Pg {
    /** {@code postgres:17.6-alpine} pinned by its repository digest. */
    static final String IMAGE = "postgres@sha256:ef257d85f76e48da1c64832459b59fcaba1a4dac97bf5d7450c77753542eee94";
    private static PostgreSQLContainer container;
    private static final AtomicInteger NAMES = new AtomicInteger();

    private Pg() {
    }

    static synchronized PostgreSQLContainer container() {
        if (container == null) {
            Support.requireDocker();
            PostgreSQLContainer c = new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));
            c.start();
            container = c;
        }
        return container;
    }

    /** A connection source opening driver connections tagged with {@code applicationName} (visible in pg_stat_activity). */
    static ConnectionSource source(String applicationName) {
        PostgreSQLContainer c = container();
        String url = c.getJdbcUrl();
        String user = c.getUsername();
        String password = c.getPassword();
        return () -> {
            Properties p = new Properties();
            p.setProperty("user", user);
            p.setProperty("password", password);
            p.setProperty("ApplicationName", applicationName);
            return DriverManager.getConnection(url, p);
        };
    }

    /** An administrative connection (autocommit). */
    static Connection admin() throws SQLException {
        return source("xmlith-admin").open();
    }

    static void exec(String sql) {
        try (Connection c = admin(); Statement s = c.createStatement()) {
            s.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    static long count(String sql) {
        try (Connection c = admin(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    static String string(String sql) {
        try (Connection c = admin(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException(sql + ": " + e.getMessage(), e);
        }
    }

    /** A fresh unique table name with {@code prefix}. */
    static String name(String prefix) {
        return prefix + "_" + ProcessHandle.current().pid() + "_" + NAMES.incrementAndGet();
    }

    /** Sessions still connected under {@code applicationName}. */
    static long sessions(String applicationName) {
        try (Connection c = admin(); var ps = c.prepareStatement("SELECT count(*) FROM pg_stat_activity WHERE application_name = ?")) {
            ps.setString(1, applicationName);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
