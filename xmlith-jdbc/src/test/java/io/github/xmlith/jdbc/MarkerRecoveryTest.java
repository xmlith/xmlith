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
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.TransformPlan;

/**
 * Database-marker recovery profile on PostgreSQL: identity changes refused by the local run record,
 * completion only after the whole document was parsed and validated, the dialect gate, and real process kills (a child JVM
 * halted at every crash point and destroyed at random times) followed by a resume that must deliver every row exactly once.
 * The transaction-dependent cases run on every database through {@link CompatibilitySuite}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.Timeout(value = 15, unit = TimeUnit.MINUTES)
class MarkerRecoveryTest {
    private final Db db = new Db.Postgres();

    @BeforeAll
    void start() {
        db.start();
    }

    @AfterAll
    void stop() {
        db.stop();
    }

    JdbcTypedSink sink(String table, String marker) {
        return new JdbcTypedSink(JdbcOptions.of(db.source("xmlith-mrec"), table).dialect(JdbcDialect.POSTGRESQL).markerRecoveryBatches(marker));
    }

    BatchReport run(TransformPlan plan, BatchSchema schema, Path in, Path ck, String table, String marker, long batch, Bindings b,
            TypedOptions t, RunControl control) {
        PipelineOptions o = PipelineOptions.staged().withBindings(b);
        if (control != null) {
            o = o.withControl(control);
        }
        return Pipeline.runTypedBatches(Support.E, plan, XmlSource.path(in), schema, sink(table, marker), o, BatchOptions.of(batch, ck), t);
    }

    static TransformPlan filtered() {
        return TypedCorpus.fields().variables(Variables.none().decimal("min")).filter("@id > $min").toSink();
    }

    static List<TypedCorpus.Row> rows(int n) {
        List<TypedCorpus.Row> r = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            TypedCorpus.Row c = TypedCorpus.ROWS.get(k % TypedCorpus.ROWS.size());
            r.add(new TypedCorpus.Row(k + 1, c.xml(), c.expected()));
        }
        return r;
    }

    /** Each change of the run configuration after a committed prefix is refused before anything is written. */
    @Test
    void changedConfigurationIsRefusedByTheRunRecord(@TempDir Path dir) throws Exception {
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        TransformPlan fp = filtered();
        BatchSchema fs = TypedCorpus.mapping(fp).build();
        Bindings zero = Bindings.none().with("min", 0);
        record Change(String name, TransformPlan plan, BatchSchema schema, long batch, Bindings b, TypedOptions t, boolean source) {
        }
        List<Change> changes = List.of(
                new Change("source", fp, fs, 2, zero, TypedOptions.defaults(), true),
                new Change("plan", TypedCorpus.plan(), TypedCorpus.schema(), 2, Bindings.none(), TypedOptions.defaults(), false),
                new Change("variables", fp, fs, 2, Bindings.none().with("min", 1), TypedOptions.defaults(), false),
                new Change("mapping", fp, fs, 2, zero, TypedOptions.defaults().rejectingRecords(), false),
                new Change("batch configuration", fp, fs, 3, zero, TypedOptions.defaults(), false));
        for (Change c : changes) {
            String table = db.corpusTable("");
            String marker = db.recoveryMarkerTable();
            Path ck = dir.resolve("ck-" + c.name().replace(' ', '-'));
            Path src = dir.resolve("in-" + c.name().replace(' ', '-') + ".xml");
            Files.copy(in, src);
            RunControl control = new RunControl();
            BatchReport first = Support.hooked(p -> {
                if (p.equals("after-sink-commit")) {
                    control.cancel();
                }
            }, () -> run(fp, fs, src, ck, table, marker, 2, zero, TypedOptions.defaults(), control));
            assertEquals(XmlErrorCode.CANCELLED, first.failure().code());
            if (c.source()) {
                Files.writeString(src, Files.readString(src).replace("<r id='6'>", "<r id='7'>"), StandardCharsets.UTF_8);
            }
            XmlErrorCode code;
            String why;
            try {
                BatchReport r = run(c.plan(), c.schema(), src, ck, table, marker, c.batch(), c.b(), c.t(), null);
                code = r.failure() == null ? null : r.failure().code();
                why = String.valueOf(r.failure());
            } catch (XmlException e) { // an identity mismatch is thrown before the sink is opened (as in checkpoint mode)
                code = e.code();
                why = e.getMessage();
            }
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, code, c.name() + ": " + why);
            assertTrue(why.contains("differs"), c.name() + ": " + why);
            assertEquals(2, db.rows(table), c.name());
            assertEquals(1, db.rows(marker), c.name());
        }
    }

    /** Batches committed before a malformed end stay; the run is not complete and no completion marker exists, also on resume. */
    @Test
    void noCompletionBeforeTheWholeDocumentIsParsed(@TempDir Path dir) throws Exception {
        String table = db.corpusTable("");
        String marker = db.recoveryMarkerTable();
        String xml = TypedCorpus.feed(TypedCorpus.ROWS).replace("</feed>", "<r id='99'><s>x</s></feed>");
        Path in = Support.feed(dir, xml.getBytes(StandardCharsets.UTF_8));
        for (int attempt = 0; attempt < 2; attempt++) {
            BatchReport r = run(TypedCorpus.plan(), TypedCorpus.schema(), in, dir.resolve("ck"), table, marker, 2, Bindings.none(),
                    TypedOptions.defaults(), null);
            assertFalse(r.complete());
            assertEquals(6, db.rows(table), "the committed prefix stays");
            assertEquals(3, db.rows(marker), "three batch markers, no completion marker");
            assertEquals(0, db.count("SELECT COUNT(*) FROM " + db.q(marker) + " WHERE " + db.q("status") + " = 'COMPLETE'"));
        }
    }

    /** The profile is refused on a dialect whose compatibility suite has not verified it (SQLite: not designed for it). */
    @Test
    void unverifiedDialectIsRefusedAtOpen() {
        Db sqlite = new Db.Sqlite();
        sqlite.start();
        try {
            assertFalse(JdbcDialect.SQLITE.markerRecoveryVerified());
            assertTrue(JdbcDialect.POSTGRESQL.markerRecoveryVerified());
            XmlException e = assertThrows(XmlException.class, () -> new JdbcTypedSink(JdbcOptions.of(sqlite.source("xmlith-mrec-sqlite"),
                    "absent").markerRecoveryBatches("absent_marker")).verify(TypedCorpus.schema()));
            assertEquals(XmlErrorCode.TRANSFORM_UNSUPPORTED, e.code());
            assertTrue(e.getMessage().contains("not verified"), e.getMessage());
        } finally {
            sqlite.stop();
        }
    }

    /**
     * Real process kills: a child JVM is halted (exit 137, like kill -9) at every crash point of the profile - after the run
     * record, before/after a batch commit (first and a later batch), before/after the completion marker, after the
     * completion record - and destroyed at random times; each time the parent resumes and the table must equal an
     * uninterrupted load exactly (no lost, no duplicated row), with one marker per batch and one completion marker.
     */
    @Test
    void realProcessKillsRecoverExactlyOnce(@TempDir Path dir) throws Exception {
        int n = 1200;
        Path in = Support.feed(dir, TypedCorpus.feed(rows(n)).getBytes(StandardCharsets.UTF_8));
        String refTable = db.corpusTable("");
        String refMarker = db.recoveryMarkerTable();
        assertTrue(MarkerKillChild.run(db.source("xmlith-mrec-ref"), refTable, refMarker, in, dir.resolve("ck-ref")).complete());
        BatchSchema schema = TypedCorpus.schema();
        String reference = CompatibilitySuite.readback(db, refTable, schema);
        long batches = n / MarkerKillChild.BATCH;
        var c = Pg.container();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String[]> points = new ArrayList<>(List.of(new String[] {"after-run-record", "1"}, new String[] {"before-sink-commit", "1"},
                new String[] {"after-sink-commit", "1"}, new String[] {"before-sink-commit", "17"}, new String[] {"after-sink-commit", "17"},
                new String[] {"before-sink-complete", "1"}, new String[] {"after-sink-complete", "1"},
                new String[] {"after-complete-checkpoint", "1"}));
        // random kills inside the measured run time of an uninterrupted child (JVM start-up included)
        long t0 = System.nanoTime();
        String tt = db.corpusTable("");
        String tm = db.recoveryMarkerTable();
        Process timed = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), MarkerKillChild.class.getName(), c.getJdbcUrl(),
                c.getUsername(), c.getPassword(), tt, tm, in.toString(), dir.resolve("ck-timed").toString(), "none", "0")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(timed.waitFor(5, TimeUnit.MINUTES));
        assertEquals(0, timed.exitValue());
        long runMs = (System.nanoTime() - t0) / 1_000_000;
        SplittableRandom rnd = new SplittableRandom(75);
        for (int i = 0; i < 4; i++) {
            points.add(new String[] {"none", "0", String.valueOf(rnd.nextLong(Math.max(2, runMs / 10)))});
        }
        List<String> results = new ArrayList<>();
        for (String[] p : points) {
            String table = db.corpusTable("");
            String marker = db.recoveryMarkerTable();
            Path ck = dir.resolve("ck-" + results.size());
            Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), MarkerKillChild.class.getName(),
                    c.getJdbcUrl(), c.getUsername(), c.getPassword(), table, marker, in.toString(), ck.toString(), p[0], p[1])
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            int exit;
            if (p.length > 2) {
                // kill shortly after the first committed rows appear (robust under load), plus a random delay
                long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
                while (child.isAlive() && db.rows(table) == 0 && System.nanoTime() < deadline) {
                    Thread.sleep(2);
                }
                Thread.sleep(Long.parseLong(p[2]));
                child.destroyForcibly();
                exit = child.waitFor();
            } else {
                assertTrue(child.waitFor(5, TimeUnit.MINUTES));
                exit = child.exitValue();
                assertEquals(137, exit, p[0] + "#" + p[1] + ": halted at the crash point");
            }
            long before = db.rows(table);
            AtomicInteger committed = new AtomicInteger();
            BatchReport r = MarkerKillChild.run(db.source("xmlith-mrec-resume"), table, marker, in, ck);
            committed.set((int) r.batchesCommitted());
            assertTrue(r.complete(), p[0] + "#" + p[1] + ": " + r.failure());
            assertEquals(reference, CompatibilitySuite.readback(db, table, schema), p[0] + "#" + p[1] + ": exactly the reference rows");
            assertEquals(batches + 1, db.rows(marker), p[0] + "#" + p[1]);
            assertEquals(n, db.rows(table));
            results.add(String.format("%s#%s exit %d: rows before resume %d, resume committed %d verified %d, rows %d, markers %d", p[0],
                    p.length > 2 ? "first rows+" + p[2] + "ms" : p[1], exit, before, committed.get(), r.batchesSkipped(), db.rows(table), db.rows(marker)));
        }
        assertTrue(results.stream().anyMatch(l -> l.startsWith("none") && l.contains("exit 137") && !l.contains("rows before resume 0,")
                && !l.contains("rows before resume " + n + ",")), "at least one random kill landed inside the batches: " + results);
        results.add(0, "uninterrupted child run (JVM start-up included): " + runMs + " ms; " + n + " rows, " + batches + " batches");
        Path target = Path.of(System.getProperty("user.dir"), "target");
        Files.createDirectories(target);
        Files.write(target.resolve("marker-process-kill-results.txt"), results);
        results.forEach(l -> System.out.println("EVIDENCE postgres marker kill " + l));
    }
}
