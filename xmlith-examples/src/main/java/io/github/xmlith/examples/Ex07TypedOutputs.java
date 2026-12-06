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
package io.github.xmlith.examples;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.h2.jdbcx.JdbcDataSource;
import io.github.xmlith.XmlSource;
import io.github.xmlith.arrow.ArrowOptions;
import io.github.xmlith.arrow.ArrowTypedReader;
import io.github.xmlith.arrow.ArrowTypedSink;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.jdbc.JdbcDialect;
import io.github.xmlith.jdbc.JdbcOptions;
import io.github.xmlith.jdbc.JdbcTypedSink;
import io.github.xmlith.parquet.ParquetOptions;
import io.github.xmlith.parquet.ParquetReadback;
import io.github.xmlith.parquet.ParquetTypedSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Typed outputs: one record transform and one explicit typed mapping written to Arrow IPC, Hadoop-free Parquet
 * (experimental adapter) and a JDBC table (H2 here; PostgreSQL, Oracle, MySQL, MariaDB, SQL Server verified by the
 * adapter's matrix). Each adapter is an optional module; the JVM needs the Arrow --add-opens flag only for Arrow.
 */
public final class Ex07TypedOutputs {
    static final byte[] XML = ("<orders><o id='1'><amount>9.50</amount><day>2026-12-05</day></o>"
            + "<o id='2'><amount>3.00</amount><day>2026-12-06</day></o></orders>").getBytes(StandardCharsets.UTF_8);

    public static String run(Path dir) throws Exception {
        TransformPlan plan = Transform.records("/orders/o", Namespaces.none()).required("id", "@id", FieldType.LONG)
                .field("amount", "amount", FieldType.DECIMAL).field("day", "day", FieldType.DATE).toSink();
        BatchSchema schema = TypedMapping.of(plan).decimal("amount", 10, 2).build();
        XmlEngine e = XmlEngine.secure();
        TypedReport a = Pipeline.runTyped(e, plan, XmlSource.bytes(XML), schema, ArrowTypedSink.file(dir.resolve("o.arrow"), ArrowOptions.defaults()),
                PipelineOptions.staged(), TypedOptions.defaults());
        TypedReport p = Pipeline.runTyped(e, plan, XmlSource.bytes(XML), schema, ParquetTypedSink.file(dir.resolve("o.parquet"),
                ParquetOptions.defaults()), PipelineOptions.staged(), TypedOptions.defaults());
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:xmlith-ex07;DB_CLOSE_DELAY=-1");
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE \"orders\" (\"id\" BIGINT NOT NULL, \"amount\" DECIMAL(10,2), \"day\" DATE)");
        }
        TypedReport j = Pipeline.runTyped(e, plan, XmlSource.bytes(XML), schema, new JdbcTypedSink(JdbcOptions.of(ds, "orders")
                .dialect(JdbcDialect.H2).stagedDocument()), PipelineOptions.staged(), TypedOptions.defaults());
        long dbRows;
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM \"orders\"")) {
            rs.next();
            dbRows = rs.getLong(1);
        }
        return "arrow=" + a.rows() + "/" + ArrowTypedReader.fileLines(dir.resolve("o.arrow")).size() + " parquet=" + p.rows() + "/"
                + ParquetReadback.lines(dir.resolve("o.parquet")).size() + " jdbc=" + j.rows() + "/" + dbRows;
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run(java.nio.file.Files.createTempDirectory("xmlith-ex07")));
    }
}
