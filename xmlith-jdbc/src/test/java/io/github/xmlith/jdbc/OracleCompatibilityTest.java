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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/** The JDBC compatibility suite against Oracle Database 23.26 Free (gvenzl/oracle-free slim-faststart, ARM64). */
@org.junit.jupiter.api.Tag("jdbc-matrix") // container database: run with -Dsurefire.excludedGroups=spi-gap (docs/integrations/jdbc.md)
class OracleCompatibilityTest extends CompatibilitySuite {
    private final Db db = new Db.Oracle();

    @Override
    Db db() {
        return db;
    }

    /**
     * Oracle-specific (a genuine semantic difference): '' is NULL. With a presence column for every string column the
     * distinction is kept without any lossy decision - PRESENT_EMPTY (2) restores ''.
     */
    @Test
    void presenceColumnsKeepEmptyStringsLosslessly(@TempDir Path dir) throws Exception {
        BatchSchema s = TypedCorpus.mapping(TypedCorpus.plan()).presenceColumn("s2").build();
        String table = db.corpusTable(Map.of(), ", " + db.q("s2__presence") + " NUMBER(5) NOT NULL");
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(db.source("xmlith-o-presence"), table).dialect(JdbcDialect.ORACLE)
                .allowNegativeZeroAsZero());
        assertDoesNotThrow(() -> sink.verify(s), "no allowEmptyStringAsNull needed");
        TypedReport r = Pipeline.runTyped(Support.E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), s, sink,
                PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        Path ref = dir.resolve("ref");
        assertTrue(Pipeline.runTyped(Support.E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), s, ReferenceTypedSink.file(ref),
                PipelineOptions.staged(), TypedOptions.defaults()).committed());
        String expected = Files.readString(ref).replace(";V8000000000000000;", ";V0000000000000000;"); // −0.0 -> +0.0 (accepted)
        assertEquals(expected, readback(db, table, s));
        assertEquals("2", db.string("SELECT " + db.q("s2__presence") + " FROM " + db.q(table) + " WHERE " + db.q("id") + " = 3"));
        evidence("presence columns keep '' losslessly (s2__presence = 2 restores the NULL stored by Oracle)");
    }
}
