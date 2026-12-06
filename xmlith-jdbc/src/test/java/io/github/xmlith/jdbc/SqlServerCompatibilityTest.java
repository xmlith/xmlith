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

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedReport;

/** The JDBC compatibility suite against SQL Server 2022 CU28 (linux/amd64 image under emulation on ARM64; screening only). */
@org.junit.jupiter.api.Tag("jdbc-matrix") // container database: run with -Dsurefire.excludedGroups=spi-gap (docs/integrations/jdbc.md)
class SqlServerCompatibilityTest extends CompatibilitySuite {
    private final Db db = new Db.SqlServer();

    @Override
    Db db() {
        return db;
    }

    /**
     * The driver defect the sink guards against (plain JDBC, server-side text): mssql-jdbc 13.6.3 stores DATETIMEOFFSET
     * values before 1582-10-15T00:00Z shifted by the Julian/Gregorian difference, and DATETIME2/DATE values in
     * 1582-10-05...14 ten days later; other values are exact. If a driver update fixes this, this test fails and the sink's
     * refusal ({@code JdbcDialect.temporalProblem}) can be relaxed.
     */
    @Test
    void driverShiftsPreGregorianValues() throws Exception {
        String t = db.name("shift");
        db.exec("CREATE TABLE " + db.q(t) + " (id INT, z DATETIMEOFFSET(6), l DATETIME2(6), d DATE)");
        String[] sent = {"0001-01-01T00:00Z", "1200-12-31T23:59:59.999999Z", "1582-10-04T00:00Z", "1582-10-05T00:00Z", "1582-10-14T23:59:59.999999Z",
            "1582-10-15T00:00Z", "1900-01-01T00:00Z"};
        try (Connection c = db.admin()) {
            for (int i = 0; i < sent.length; i++) {
                OffsetDateTime z = OffsetDateTime.parse(sent[i]);
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + db.q(t) + " VALUES (?, ?, ?, ?)")) {
                    ps.setInt(1, i);
                    ps.setObject(2, z);
                    ps.setObject(3, z.toLocalDateTime());
                    ps.setObject(4, z.toLocalDate());
                    ps.executeUpdate();
                }
            }
            List<String> got = new ArrayList<>();
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT CONVERT(varchar(40), z, 127), CONVERT(varchar(40), l, "
                    + "126), CONVERT(varchar(20), d, 23) FROM " + db.q(t) + " ORDER BY id")) {
                while (rs.next()) {
                    got.add(rs.getString(1) + " | " + rs.getString(2) + " | " + rs.getString(3));
                }
            }
            assertEquals(List.of(
                    "0001-01-03T00:00:00Z | 0001-01-01T00:00:00 | 0001-01-01",
                    "1200-12-24T23:59:59.999999Z | 1200-12-31T23:59:59.999999 | 1200-12-31",
                    "1582-09-24T00:00:00Z | 1582-10-04T00:00:00 | 1582-10-04",
                    "1582-09-25T00:00:00Z | 1582-10-15T00:00:00 | 1582-10-15",
                    "1582-10-04T23:59:59.999999Z | 1582-10-24T23:59:59.999999 | 1582-10-24",
                    "1582-10-15T00:00:00Z | 1582-10-15T00:00:00 | 1582-10-15",
                    "1900-01-01T00:00:00Z | 1900-01-01T00:00:00 | 1900-01-01"), got, "server-side text of the values mssql-jdbc stored");
        }
        evidence("mssql-jdbc 13.6.3 stores DATETIMEOFFSET before 1582-10-15Z shifted (0001-01-01Z -> 0001-01-03Z, 1200-12-31 -> 1200-12-24) "
                + "and DATETIME2/DATE in 1582-10-05..14 ten days later; values from 1582-10-15 and local values outside the gap exact");
    }

    /** The sink refuses exactly those values (the group fails, zero rows) and stores the boundary values exactly. */
    @Test
    void preGregorianValuesAreRefusedNotShifted() throws Exception {
        Tracking src = new Tracking(db.source("xmlith-ss-range"));
        String[][] refused = {{"<ot>0001-01-01T00:00:00+14:00</ot>"}, {"<ot>1582-10-14T23:59:59.999999Z</ot>"}, {"<ts>1582-10-05T00:00:00</ts>"},
            {"<dd>1582-10-14</dd>"}};
        for (String[] x : refused) {
            String table = db.corpusTable("");
            TypedReport r = staged(feed(x[0]), new JdbcTypedSink(options(src, table)), typed());
            assertFalse(r.committed(), x[0]);
            assertEquals(XmlErrorCode.SINK_IO_ERROR, r.transform().failure().code(), x[0]);
            assertTrue(r.transform().failure().getMessage().contains("stored altered"), r.transform().failure().getMessage());
            assertEquals(0, db.rows(table), x[0]);
        }
        String table = db.corpusTable("");
        TypedReport ok = staged(feed("<ot>1582-10-15T00:00:00Z</ot><ts>1582-10-04T23:59:59.999999</ts><dd>1582-10-15</dd>"), new JdbcTypedSink(
                options(src, table)), typed());
        assertTrue(ok.committed(), String.valueOf(ok.transform().failure()));
        assertEquals("1582-10-15T00:00Z|1582-10-04T23:59:59.999999|1582-10-15", read(table));
        noLeaks(src, "xmlith-ss-range");
        evidence("sink refuses (SINK_IO_ERROR, zero rows) instants before 1582-10-15Z and local timestamps/dates in 1582-10-05..14; "
                + "1582-10-15Z, 1582-10-04T23:59:59.999999 and 1582-10-15 stored exactly");
    }

    static byte[] feed(String body) {
        return TypedCorpus.feed(List.of(new TypedCorpus.Row(1, body, null))).getBytes(StandardCharsets.UTF_8);
    }

    String read(String table) throws Exception {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT " + db.q("ot") + ", " + db.q("ts")
                + ", " + db.q("dd") + " FROM " + db.q(table))) {
            rs.next();
            return rs.getObject(1, OffsetDateTime.class) + "|" + rs.getObject(2, LocalDateTime.class) + "|" + rs.getObject(3, LocalDate.class);
        }
    }
}
