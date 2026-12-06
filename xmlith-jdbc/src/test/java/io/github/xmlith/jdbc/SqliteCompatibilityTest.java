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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * SQLite lightweight compatibility: STRICT tables, integers, booleans, finite doubles and strings only;
 * decimals must be mapped as text and temporals are not certified (rejected at open). Single-writer database: no
 * concurrency or disconnection tests.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SqliteCompatibilityTest {
    final Db db = new Db.Sqlite();

    @BeforeAll
    void start() {
        db.start();
        System.out.println("EVIDENCE sqlite server " + db.version() + "; image " + db.image() + "; arch " + System.getProperty("os.arch")
                + "; java " + System.getProperty("java.version"));
    }

    @AfterAll
    void stop() {
        db.stop();
    }

    static TransformPlan plan() {
        return Transform.records("/feed/r", TypedCorpus.NS).required("id", "@id", FieldType.LONG).field(FieldSpec.of("s", "s", FieldType.STRING)
                .nillable()).field("s2", "s2", FieldType.STRING).field("i", "i", FieldType.INT).field("l", "l", FieldType.LONG)
                .field("dt", "dt", FieldType.DECIMAL).field("f", "f", FieldType.DOUBLE).field("b", "b", FieldType.BOOLEAN)
                .field(FieldSpec.of("df", "df", FieldType.LONG).defaultValue("42")).toSink();
    }

    static BatchSchema schema() {
        return TypedMapping.of(plan()).presenceColumn("s").text("dt").rejectNonFinite("f").build();
    }

    static final TypedOptions TYPED = TypedOptions.defaults();

    /** The corpus with the non-finite {@code <f>} of rows 3, 4, 5 removed (all six rows reach SQLite). */
    static List<TypedCorpus.Row> finiteRows() {
        List<TypedCorpus.Row> rows = new ArrayList<>();
        for (TypedCorpus.Row r : TypedCorpus.ROWS) {
            rows.add(r.id() >= 3 && r.id() <= 5 ? new TypedCorpus.Row(r.id(), r.xml().replaceAll("<f>[^<]*</f>", ""), null) : r);
        }
        return rows;
    }

    static byte[] finite() {
        return TypedCorpus.feed(finiteRows()).getBytes(StandardCharsets.UTF_8);
    }

    String table(String extra) {
        String t = db.name("lite");
        db.exec("CREATE TABLE " + db.q(t) + " (\"id\" INTEGER NOT NULL, \"s\" TEXT, \"s__presence\" INTEGER NOT NULL, \"s2\" TEXT, "
                + "\"i\" INTEGER, \"l\" INTEGER, \"dt\" TEXT, \"f\" REAL, \"b\" INTEGER, \"df\" INTEGER" + extra + ") STRICT");
        return t;
    }

    JdbcOptions options(ConnectionSource src, String table) {
        return JdbcOptions.of(src, table).dialect(JdbcDialect.SQLITE).allowNegativeZeroAsZero();
    }

    /** The native reference lines of the same feed and mapping, with SQLite's documented −0.0 -> +0.0. */
    String expected(Path dir, byte[] xml) throws Exception {
        Path ref = dir.resolve("ref-" + System.nanoTime());
        assertTrue(Pipeline.runTyped(Support.E, plan(), XmlSource.bytes(xml), schema(), ReferenceTypedSink.file(ref), PipelineOptions.staged(),
                TYPED).committed());
        return Files.readString(ref).replace(";V8000000000000000;", ";V0000000000000000;");
    }

    TypedReport staged(byte[] xml, JdbcTypedSink sink) {
        return Pipeline.runTyped(Support.E, plan(), XmlSource.bytes(xml), schema(), sink, PipelineOptions.staged(), TYPED);
    }

    BatchReport batches(Path in, Path ck, JdbcTypedSink sink) {
        return Pipeline.runTypedBatches(Support.E, plan(), XmlSource.path(in), schema(), sink, PipelineOptions.staged(), BatchOptions.of(2, ck),
                TYPED);
    }

    @Test
    void corpusSubsetReadsBackAndUnsupportedKindsAreRejected(@TempDir Path dir) throws Exception {
        String t = table("");
        Tracking src = new Tracking(db.source("lite"));
        TypedReport r = staged(finite(), new JdbcTypedSink(options(src, t)));
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(0, r.rejected());
        assertEquals(expected(dir, finite()), CompatibilitySuite.readback(db, t, schema()));
        // the non-finite values themselves fail before output (SQLite would store NaN as NULL)
        String nf = table("");
        TypedReport fail = staged(TypedCorpus.feedBytes(), new JdbcTypedSink(options(src, nf)));
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, fail.transform().failure().code());
        assertEquals(0, db.rows(nf));
        TypedReport rej = Pipeline.runTyped(Support.E, plan(), XmlSource.bytes(TypedCorpus.feedBytes()), schema(), new JdbcTypedSink(options(src,
                nf)), PipelineOptions.staged(), TypedOptions.defaults().rejectingRecords());
        assertEquals(3, rej.rejected());
        assertEquals(3, db.rows(nf));
        assertTrue(src.allClosed(), src.toString());
        // at-least-once batches: one transaction per group, same readback
        String alo = table("");
        Tracking src2 = new Tracking(db.source("lite"));
        BatchReport b = batches(Support.feed(dir, finite()), dir.resolve("ck-alo"), new JdbcTypedSink(options(src2, alo)
                .atLeastOnceBatches()));
        assertTrue(b.complete(), String.valueOf(b.failure()));
        assertEquals(3, src2.commits.get(), "one transaction per group");
        assertEquals(expected(dir, finite()), CompatibilitySuite.readback(db, alo, schema()));
        assertTrue(src2.allClosed(), src2.toString());
        // the full corpus mapping (decimals, dates, timestamps) is refused before any connection
        String full = db.name("full");
        XmlException x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(src, full)).verify(TypedCorpus.schema()));
        assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, x.code());
        // a non-STRICT table could convert values through type affinity
        String loose = db.name("loose");
        db.exec("CREATE TABLE " + db.q(loose) + " (\"id\" INTEGER, \"s\" TEXT, \"s__presence\" INTEGER, \"s2\" TEXT, \"i\" INTEGER, "
                + "\"l\" INTEGER, \"dt\" TEXT, \"f\" REAL, \"b\" INTEGER, \"df\" INTEGER)");
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(options(src, loose)).verify(schema()));
        assertTrue(x.getMessage().contains("STRICT"), x.getMessage());
        x = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(src, t).dialect(JdbcDialect.SQLITE)).verify(schema()));
        assertTrue(x.getMessage().contains("allowNegativeZeroAsZero"), x.getMessage());
        System.out.println("EVIDENCE sqlite subset (id, s+presence, s2, i, l, dt as text, f finite, b, df) STAGED readback = native reference "
                + "with -0.0 -> +0.0 (non-finite f of rows 3-5 removed from the feed; the values fail conversion before output: NaN would become NULL); decimals/temporals and non-STRICT tables rejected at open");
    }

    @Test
    void transactionsAndIdempotency(@TempDir Path dir) throws Exception {
        Path in = Support.feed(dir, finite());
        String t = table("");
        String marker = db.markerTable();
        Tracking src = new Tracking(db.source("lite"));
        src.loseAckOnCommit = 2;
        BatchReport first = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src, t).idempotentBatches(marker)));
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, first.failure().code());
        Tracking src2 = new Tracking(db.source("lite"));
        BatchReport resumed = batches(in, dir.resolve("ck"), new JdbcTypedSink(options(src2, t).idempotentBatches(marker)));
        assertTrue(resumed.complete(), String.valueOf(resumed.failure()));
        assertEquals(1, resumed.batchesReconciled());
        assertEquals(6, db.rows(t), "every row exactly once");
        assertEquals(4, db.rows(marker));
        BatchReport replay = batches(in, dir.resolve("ck2"), new JdbcTypedSink(options(src2, t).idempotentBatches(marker)));
        assertTrue(replay.complete());
        assertEquals(6, db.rows(t), "a fresh checkpoint of the same document writes nothing");
        // rollback of a mid-document failure and of a constraint violation
        String r = table("");
        List<TypedCorpus.Row> rows = finiteRows();
        rows.add(new TypedCorpus.Row(9, "<i>2147483648</i>", null));
        TypedReport bad = staged(TypedCorpus.feed(rows).getBytes(StandardCharsets.UTF_8), new JdbcTypedSink(options(src2, r).maxRowsPerExecute(1)));
        assertFalse(bad.committed());
        assertEquals(0, db.rows(r));
        String ck = table(", CHECK (\"id\" <> 6)");
        TypedReport chk = staged(finite(), new JdbcTypedSink(options(src2, ck)));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, chk.transform().failure().code());
        assertEquals(0, db.rows(ck));
        assertTrue(src.allClosed() && src2.allClosed(), src + " / " + src2);
        System.out.println("EVIDENCE sqlite lost commit acknowledgement: resume reconciled 1, rows 6, markers 4; fresh checkpoint writes nothing; "
                + "mid-document failure and CHECK violation leave zero rows");
    }
}
