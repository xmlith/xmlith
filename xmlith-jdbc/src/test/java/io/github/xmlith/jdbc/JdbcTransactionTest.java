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
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.transform.TransactionState;
import io.github.xmlith.pipeline.typed.TimestampUnit;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.transform.RunControl;

/**
 * Transactions, failures, recovery and idempotency against PostgreSQL: rollback, row bounds, lost commit
 * acknowledgements, concurrent duplicate submission, conflicting content, disconnection, constraint violations,
 * invalid values, partial batches, cancellation, changed mappings and resource cleanup.
 */
class JdbcTransactionTest {
    static final TypedOptions ONE_ROW_CHUNKS = TypedOptions.defaults().withChunk(1, 1L << 20);

    static byte[] corpusPlus(String badXml) {
        List<TypedCorpus.Row> rows = new java.util.ArrayList<>(TypedCorpus.ROWS);
        rows.add(new TypedCorpus.Row(9, badXml, null));
        return TypedCorpus.feed(rows).getBytes(StandardCharsets.UTF_8);
    }

    static long rows(String table) {
        return Pg.count("SELECT count(*) FROM " + table);
    }

    static long distinctIds(String table) {
        return Pg.count("SELECT count(DISTINCT id) FROM " + table);
    }

    static void noLeaks(Tracking src, String app) throws InterruptedException {
        assertTrue(src.allClosed(), src.toString());
        assertEquals(0, Support.sessionsAfterWait(app), "no session left in pg_stat_activity for " + app);
    }


    /** Rows really reached the server (one executeBatch per row) before the failure; the transaction leaves nothing. */
    @Test
    void stagedMidDocumentFailureRollsBackEverything() throws Exception {
        String table = Support.corpusTable("");
        Tracking src = new Tracking("xmlith-tx-rollback");
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).maxRowsPerExecute(1));
        TypedReport r = Support.staged(corpusPlus("<i>2147483648</i>"), sink, ONE_ROW_CHUNKS);
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, r.transform().failure().code());
        assertEquals(TransactionState.ROLLED_BACK, r.transform().transaction());
        // a chunk is handed over when the next record starts: rows 1..5 were executed before record 7 failed
        assertEquals(5, src.executeBatches.get(), "valid rows were executed on the server before the failure");
        assertEquals(0, src.commits.get());
        assertEquals(0, rows(table), "STAGED: zero rows after a mid-document failure");
        noLeaks(src, "xmlith-tx-rollback");
        System.out.println("EVIDENCE staged rollback: executeBatch=" + src.executeBatches + " commits=0 rows=" + rows(table));
    }

    @Test
    void stagedTransactionRowBound() throws Exception {
        String table = Support.corpusTable("");
        Tracking src = new Tracking("xmlith-tx-bound");
        TypedReport r = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, table).maxRowsPerExecute(1)
                .maxRowsPerTransaction(5)), ONE_ROW_CHUNKS);
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, r.transform().failure().code());
        assertTrue(r.transform().failure().getMessage().contains("maxRowsPerTransaction"));
        assertEquals(0, rows(table));
        noLeaks(src, "xmlith-tx-bound");
        TypedReport ok = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, table).maxRowsPerTransaction(6)),
                TypedOptions.defaults());
        assertTrue(ok.committed(), String.valueOf(ok.transform().failure()));
        assertEquals(6, rows(table));
    }

    /**
     * STAGED has no marker: a commit whose acknowledgement is lost is OUTPUT_COMMIT_UNKNOWN (never rolled back, never
     * retried); here it did take effect. A commit that failed before taking effect is reported the same way, because the
     * sink cannot tell the two apart.
     */
    @Test
    void stagedCommitOfUnknownOutcome() throws Exception {
        String lost = Support.corpusTable("");
        Tracking src = new Tracking("xmlith-tx-staged-ack");
        src.loseAckOnCommit = 1;
        TypedReport r = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, lost)), TypedOptions.defaults());
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, r.transform().failure().code());
        assertEquals(TransactionState.COMMIT_UNKNOWN, r.transform().transaction());
        assertEquals(6, rows(lost), "the lost acknowledgement hid a commit that took effect");
        noLeaks(src, "xmlith-tx-staged-ack");
        String failed = Support.corpusTable("");
        Tracking src2 = new Tracking("xmlith-tx-staged-fail");
        src2.failCommit = 1;
        TypedReport f = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src2, failed)), TypedOptions.defaults());
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, f.transform().failure().code());
        assertEquals(0, rows(failed));
        noLeaks(src2, "xmlith-tx-staged-fail");
    }


    @Test
    void idempotentLostAcknowledgementReconcilesWithoutDuplicates(@TempDir Path dir) throws Exception {
        for (String constraint : new String[] {"", ", PRIMARY KEY (id)"}) {
            String table = Support.corpusTable(constraint);
            String marker = Support.markerTable();
            Path in = Support.feed(dir, TypedCorpus.feedBytes());
            Path ck = dir.resolve("ck" + constraint.length());
            Tracking src = new Tracking("xmlith-tx-lostack");
            src.loseAckOnCommit = 2; // batch 1 commits, then the acknowledgement is lost
            BatchReport first = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2);
            assertFalse(first.complete());
            assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, first.failure().code());
            assertEquals(0, first.lastCommittedBatch(), "the checkpoint does not know batch 1 committed");
            assertEquals(4, rows(table), "batch 1 is in the database");
            assertEquals(2, Pg.count("SELECT count(*) FROM " + marker));
            noLeaks(src, "xmlith-tx-lostack");

            Tracking src2 = new Tracking("xmlith-tx-lostack");
            JdbcTypedSink sink2 = new JdbcTypedSink(JdbcOptions.of(src2, table).idempotentBatches(marker));
            BatchReport resumed = Support.batches(in, ck, sink2, 2);
            assertTrue(resumed.complete(), String.valueOf(resumed.failure()));
            assertEquals(1, resumed.batchesSkipped(), "batch 0 replayed and verified (YES)");
            assertEquals(1, resumed.batchesReconciled(), "batch 1 reconciled through the marker (YES): not re-inserted");
            assertEquals(1, resumed.batchesCommitted());
            assertEquals(1, sink2.duplicateGroups(), "batch 1's marker was found committed when the group began");
            assertEquals(1, src2.executeBatches.get(), "only batch 2's rows were sent: no row of batch 1 was re-sent");
            assertEquals(6, rows(table), "no duplicate rows");
            assertEquals(6, distinctIds(table));
            assertEquals(4, Pg.count("SELECT count(*) FROM " + marker));
            assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
            noLeaks(src2, "xmlith-tx-lostack");
            System.out.println("EVIDENCE lost ack idempotent" + (constraint.isEmpty() ? "" : " (primary key on id)") + ": first run rows=4 "
                    + "markers=2 code=OUTPUT_COMMIT_UNKNOWN; resume skipped=1 reconciled=1 committed=1 rows=" + rows(table) + " distinct="
                    + distinctIds(table) + " markers=" + Pg.count("SELECT count(*) FROM " + marker));
        }
    }

    @Test
    void atLeastOnceLostAcknowledgementIsRefusedUnlessDuplicatesAccepted(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking("xmlith-tx-alo");
        src.loseAckOnCommit = 2;
        BatchReport first = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), 2);
        assertEquals(XmlErrorCode.OUTPUT_COMMIT_UNKNOWN, first.failure().code());
        assertEquals(4, rows(table));
        BatchReport refused = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()), 2);
        assertFalse(refused.complete());
        assertEquals(XmlErrorCode.CHECKPOINT_UNCERTAIN, refused.failure().code());
        assertEquals(4, rows(table), "the refused resume rolled its rows back");
        BatchReport dup = Support.batches(in, ck, TypedCorpus.schema(), new JdbcTypedSink(JdbcOptions.of(src, table).atLeastOnceBatches()),
                BatchOptions.of(2, ck).acceptingDuplicates(), PipelineOptions.staged());
        assertTrue(dup.complete(), String.valueOf(dup.failure()));
        assertEquals(8, rows(table), "at-least-once: batch 1 delivered twice");
        assertEquals(6, distinctIds(table));
        noLeaks(src, "xmlith-tx-alo");
        System.out.println("EVIDENCE lost ack at-least-once: resume refused CHECKPOINT_UNCERTAIN rows=4; accepting duplicates rows=" + rows(table)
                + " distinct=" + distinctIds(table));
        // with a natural key the database itself rejects the duplicate: the group fails and nothing of it is written
        String keyed = Support.corpusTable(", PRIMARY KEY (id)");
        Path ck2 = dir.resolve("ck2");
        Tracking src2 = new Tracking("xmlith-tx-alo-pk");
        src2.loseAckOnCommit = 2;
        Support.batches(in, ck2, new JdbcTypedSink(JdbcOptions.of(src2, keyed).atLeastOnceBatches()), 2);
        BatchReport pk = Support.batches(in, ck2, TypedCorpus.schema(), new JdbcTypedSink(JdbcOptions.of(src2, keyed).atLeastOnceBatches()),
                BatchOptions.of(2, ck2).acceptingDuplicates(), PipelineOptions.staged());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, pk.failure().code());
        assertTrue(pk.failure().getMessage().contains("SQLState 23505"), pk.failure().getMessage());
        assertEquals(4, rows(keyed));
        noLeaks(src2, "xmlith-tx-alo-pk");
    }


    /**
     * Two runs of the same identity (separate checkpoints) submit the same batch keys concurrently on two connections.
     * Run B provably waits on run A's uncommitted marker (a lock wait in pg_stat_activity), then finds the key committed
     * and writes nothing: exactly one marker and one copy of the rows per key.
     */
    @Test
    void concurrentDuplicateSubmissionWritesOnce(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        JdbcTypedSink a = new JdbcTypedSink(JdbcOptions.of(Pg.source("xmlith-dup-a"), table).idempotentBatches(marker));
        JdbcTypedSink b = new JdbcTypedSink(JdbcOptions.of(Pg.source("xmlith-dup-b"), table).idempotentBatches(marker));
        assertEquals(a.identity(), b.identity());
        CountDownLatch aHolds = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean();
        AtomicBoolean lockWait = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Thread[] ta = new Thread[1];
        try {
            BatchReport[] r = Support.hooked(p -> {
                if (Thread.currentThread() == ta[0] && p.equals("before-sink-commit") && first.compareAndSet(false, true)) {
                    aHolds.countDown(); // A holds its uncommitted marker of batch 0
                    for (int i = 0; i < 600 && !lockWait.get(); i++) {
                        if (Pg.count("SELECT count(*) FROM pg_stat_activity WHERE application_name = 'xmlith-dup-b' AND wait_event_type = 'Lock'")
                                > 0) {
                            lockWait.set(true);
                        } else {
                            sleep(50);
                        }
                    }
                }
            }, () -> {
                try {
                    Future<BatchReport> fa = pool.submit(() -> {
                        ta[0] = Thread.currentThread();
                        return Support.batches(in, dir.resolve("ck-a"), a, 2);
                    });
                    assertTrue(aHolds.await(60, TimeUnit.SECONDS));
                    Future<BatchReport> fb = pool.submit(() -> Support.batches(in, dir.resolve("ck-b"), b, 2));
                    return new BatchReport[] {fa.get(120, TimeUnit.SECONDS), fb.get(120, TimeUnit.SECONDS)};
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertTrue(r[0].complete(), String.valueOf(r[0].failure()));
            assertTrue(r[1].complete(), String.valueOf(r[1].failure()));
        } finally {
            pool.shutdownNow();
        }
        assertTrue(lockWait.get(), "run B waited on run A's marker lock");
        assertTrue(b.duplicateGroups() >= 1);
        assertEquals(3, a.groupsCommitted() + b.groupsCommitted(), "each key committed once");
        assertEquals(3, a.duplicateGroups() + b.duplicateGroups(), "each key found committed once by the other run");
        assertEquals(6, rows(table));
        assertEquals(6, distinctIds(table));
        assertEquals(4, Pg.count("SELECT count(*) FROM " + marker), "exactly one marker per key and one completion marker");
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
        assertEquals(0, Support.sessionsAfterWait("xmlith-dup-a") + Support.sessionsAfterWait("xmlith-dup-b"));
        System.out.println("EVIDENCE concurrent duplicate submission: lock wait observed=" + lockWait.get() + "; A committed=" + a.groupsCommitted()
                + " dup=" + a.duplicateGroups() + "; B committed=" + b.groupsCommitted() + " dup=" + b.duplicateGroups() + "; rows=" + rows(table)
                + " markers=" + Pg.count("SELECT count(*) FROM " + marker));
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A key committed with other content is CHECKPOINT_MISMATCH: on replay (resume), on a fresh run, and through the SPI. */
    @Test
    void conflictingContentForACommittedKey(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Tracking src = new Tracking("xmlith-tx-conflict");
        assertTrue(Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2).complete());
        String sha1 = Support.markerShas(marker).get(1);
        String identity = Pg.string("SELECT run_identity FROM " + marker + " WHERE batch_index = 1 AND batch_key NOT LIKE 'complete:%'");
        String key1 = Pg.string("SELECT batch_key FROM " + marker + " WHERE batch_index = 1 AND batch_key NOT LIKE 'complete:%'");
        String other = "0".repeat(64);

        // SPI: YES for the same digest, NO for an unknown key, CHECKPOINT_MISMATCH for a different digest or completion
        try (JdbcTypedSink s = new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker))) {
            s.open(TypedCorpus.schema(), new BatchSink.Run(java.util.UUID.randomUUID().toString(), identity, true));
            assertEquals(BatchSink.Committed.YES, s.committed(new BatchSink.BatchId(1, 2, 2, key1), sha1));
            assertEquals(BatchSink.Committed.NO, s.committed(new BatchSink.BatchId(9, 18, 2, "f".repeat(64)), sha1));
            XmlException x = assertThrows(XmlException.class, () -> s.committed(new BatchSink.BatchId(1, 2, 2, key1), other));
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, x.code());
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> s.committed(new BatchSink.BatchId(2, 2, 2,
                    key1), sha1)).code(), "a key recorded for another index");
            assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, assertThrows(XmlException.class, () -> s.completed(3, 6, other)).code());
        }

        // the destination holds other content for batch 1 (tampered marker): a resume of the checkpoint is refused
        Pg.exec("UPDATE " + marker + " SET typed_sha256 = '" + other + "' WHERE batch_key = '" + key1 + "'");
        BatchReport replay = Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, replay.failure().code());
        // a fresh run with the same identity finds the key committed with other content: refused, nothing written
        BatchReport fresh = Support.batches(in, dir.resolve("ck-fresh"), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(
                marker)), 2);
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, fresh.failure().code());
        assertTrue(fresh.failure().getMessage().contains("different content"), fresh.failure().getMessage());
        assertEquals(6, rows(table));
        assertEquals(4, Pg.count("SELECT count(*) FROM " + marker));
        noLeaks(src, "xmlith-tx-conflict");
    }


    @Test
    void disconnectionMidRunRollsBackAndResumes(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking("xmlith-tx-term");
        AtomicInteger commits = new AtomicInteger();
        AtomicInteger killed = new AtomicInteger();
        BatchReport first = Support.hooked(p -> {
            if (p.equals("before-sink-commit") && commits.incrementAndGet() == 2) {
                killed.set((int) Support.terminate("xmlith-tx-term")); // batch 1's rows are inserted, not committed
            }
        }, () -> Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2));
        assertEquals(1, killed.get(), "the sink's backend was terminated");
        assertFalse(first.complete());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, first.failure().code(), String.valueOf(first.failure()));
        assertEquals(0, first.lastCommittedBatch());
        assertEquals(2, rows(table), "batch 1 rolled back with the session");
        assertEquals(1, Pg.count("SELECT count(*) FROM " + marker));
        noLeaks(src, "xmlith-tx-term");
        BatchReport resumed = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2);
        assertTrue(resumed.complete(), String.valueOf(resumed.failure()));
        assertEquals(1, resumed.batchesSkipped());
        assertEquals(0, resumed.batchesReconciled(), "batch 1 was not committed (marker NO): published by the resume");
        assertEquals(2, resumed.batchesCommitted());
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
        assertEquals(4, Pg.count("SELECT count(*) FROM " + marker));
        noLeaks(src, "xmlith-tx-term");
        System.out.println("EVIDENCE pg_terminate_backend before batch 1 commit: " + first.failure().getMessage().replace('\n', ' ')
                + "; rows after failure=2; resume rows=" + rows(table) + " markers=4");
    }

    @Test
    void stagedDisconnectionLeavesNothing() throws Exception {
        String table = Support.corpusTable("");
        Tracking src = new Tracking("xmlith-tx-term-staged");
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, table).maxRowsPerExecute(1));
        TypedReport r = Support.stagedWith(TypedCorpus.feedBytes(), PipelineOptions.staged(), ONE_ROW_CHUNKS, Support.afterAccept(sink, n -> {
                    if (n == 2) {
                        Support.terminate("xmlith-tx-term-staged");
                    }
                }));
        assertFalse(r.committed());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r.transform().failure().code());
        assertEquals(0, rows(table));
        noLeaks(src, "xmlith-tx-term-staged");
        TypedReport again = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, table)), TypedOptions.defaults());
        assertTrue(again.committed(), String.valueOf(again.transform().failure()));
        assertEquals(6, rows(table));
    }


    /**
     * A CHECK violation on the second row of the last group, with one executeBatch per row: the group's first row was
     * executed successfully, yet nothing of the group remains (partial batch failure); the committed prefix stays.
     * The diagnostic carries the SQLState, never the failing row's values.
     */
    @Test
    void constraintViolationAndPartialBatchFailure(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable(", CONSTRAINT no_six CHECK (id <> 6)");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Tracking src = new Tracking("xmlith-tx-check");
        BatchReport r = Support.batches(in, dir.resolve("ck"), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)
                .maxRowsPerExecute(1)), 2);
        assertFalse(r.complete());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, r.failure().code());
        assertTrue(r.failure().getMessage().contains("SQLState 23514: integrity constraint violation"), r.failure().getMessage());
        assertFalse(r.failure().getMessage().contains("Failing row") || r.failure().getMessage().contains("1.7976931348623157"),
                "no row values in the diagnostic");
        assertEquals(1, r.lastCommittedBatch());
        assertEquals(4, rows(table), "groups 0 and 1 stay committed");
        assertEquals(0, Pg.count("SELECT count(*) FROM " + table + " WHERE id = 5"), "row 5 was executed but rolled back with its group");
        assertEquals(2, Pg.count("SELECT count(*) FROM " + marker));
        noLeaks(src, "xmlith-tx-check");

        String notNull = Support.corpusTable(", CHECK (true)");
        Pg.exec("ALTER TABLE " + notNull + " ALTER COLUMN s2 SET NOT NULL");
        TypedReport s = Support.staged(TypedCorpus.feedBytes(), new JdbcTypedSink(JdbcOptions.of(src, notNull)), TypedOptions.defaults());
        assertEquals(XmlErrorCode.SINK_IO_ERROR, s.transform().failure().code());
        assertTrue(s.transform().failure().getMessage().contains("SQLState 23502"), s.transform().failure().getMessage());
        assertEquals(0, rows(notNull));
        noLeaks(src, "xmlith-tx-check");
    }

    /**
     * Invalid values: every corpus error case fails with its engine code and nothing is published (zero rows, although
     * earlier rows had been executed). Years outside 0001–9999 are rejected by the converter profile itself (binding
     * {@code Values}: "supported: 0001-9999"), so every DATE/TIMESTAMP the engine produces lies inside PostgreSQL's
     * ranges; database-side rejections come from constraints ({@link #constraintViolationAndPartialBatchFailure}).
     */
    @Test
    void invalidValuesWriteNothing() throws Exception {
        String table = Support.corpusTable("");
        Tracking src = new Tracking("xmlith-tx-invalid");
        for (TypedCorpus.Bad b : TypedCorpus.ERRORS) {
            TypedReport r = Support.staged(corpusPlus(b.xml()), new JdbcTypedSink(JdbcOptions.of(src, table).maxRowsPerExecute(1)),
                    ONE_ROW_CHUNKS);
            assertFalse(r.committed(), b.name());
            assertEquals(b.code(), r.transform().failure().code(), b.name());
            assertEquals(0, rows(table), b.name());
        }
        for (String year : new String[] {"<dd>-5000-01-01</dd>", "<dd>10000-01-01</dd>", "<ts>0000-01-01T00:00:00</ts>"}) {
            TypedReport r = Support.staged(corpusPlus(year), new JdbcTypedSink(JdbcOptions.of(src, table)), TypedOptions.defaults());
            assertEquals(XmlErrorCode.TRANSFORM_CONVERSION, r.transform().failure().code(), year);
            assertEquals(0, rows(table));
        }
        noLeaks(src, "xmlith-tx-invalid");
    }


    @Test
    void cancellationKeepsTheCommittedPrefixAndResumes(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking("xmlith-tx-cancel");
        RunControl control = new RunControl();
        BatchReport first = Support.hooked(p -> {
            if (p.equals("after-checkpoint")) {
                control.cancel();
            }
        }, () -> Support.batches(in, ck, TypedCorpus.schema(), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)),
                BatchOptions.of(2, ck), PipelineOptions.staged().withControl(control)));
        assertEquals(XmlErrorCode.CANCELLED, first.failure().code());
        assertEquals(0, first.lastCommittedBatch());
        assertEquals(2, rows(table), "cancellation never rolls back committed batches");
        noLeaks(src, "xmlith-tx-cancel");
        BatchReport resumed = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2);
        assertTrue(resumed.complete(), String.valueOf(resumed.failure()));
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));

        String staged = Support.corpusTable("");
        RunControl c2 = new RunControl();
        JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(src, staged).maxRowsPerExecute(1));
        TypedReport r = Support.stagedWith(TypedCorpus.feedBytes(), PipelineOptions.staged().withControl(c2), ONE_ROW_CHUNKS, Support.afterAccept(sink, n -> {
                    if (n == 3) {
                        c2.cancel();
                    }
                }));
        assertEquals(XmlErrorCode.CANCELLED, r.transform().failure().code());
        assertEquals(0, rows(staged), "a cancelled STAGED document publishes nothing");
        noLeaks(src, "xmlith-tx-cancel");
    }


    @Test
    void changedMappingIsRefusedOnResume(@TempDir Path dir) throws Exception {
        String table = Support.corpusTable("");
        String marker = Support.markerTable();
        Path in = Support.feed(dir, TypedCorpus.feedBytes());
        Path ck = dir.resolve("ck");
        Tracking src = new Tracking("xmlith-tx-mapping");
        try {
            Support.hooked(p -> {
                if (p.equals("after-checkpoint")) {
                    throw new IllegalStateException("crash after batch 0");
                }
            }, () -> Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2));
        } catch (IllegalStateException expected) {
            // the injected crash
        }
        assertEquals(2, rows(table));
        XmlException changed = assertThrows(XmlException.class, () -> Support.batches(in, ck, TypedCorpus.mapping(TypedCorpus.plan())
                .timestamps("ts", TimestampUnit.MILLIS).build(), new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)),
                BatchOptions.of(2, ck), PipelineOptions.staged()));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, changed.code());
        assertTrue(changed.getMessage().contains("mapping"), changed.getMessage());
        assertEquals(2, rows(table));
        BatchReport ok = Support.batches(in, ck, new JdbcTypedSink(JdbcOptions.of(src, table).idempotentBatches(marker)), 2);
        assertTrue(ok.complete(), String.valueOf(ok.failure()));
        assertEquals(TypedCorpus.expected(), Support.readback(table, TypedCorpus.schema()));
        noLeaks(src, "xmlith-tx-mapping");
    }
}
