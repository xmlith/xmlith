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
package io.github.xmlith.pipeline.typed;

import java.util.Set;
import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchSink;

/**
 * Streaming destination of typed batches. The engine drives it on one thread, groups strictly in order:
 *
 * <pre>
 * open -> ( beginBatch -> accept* -> prepare -> commit | discard )* -> completed / complete | abort -> close
 * </pre>
 *
 * A <em>group</em> is one durable commit unit: a BATCH-publication batch ({@code BatchOptions.batchRecords} records) or,
 * for STAGED and PROVISIONAL publication, the whole document. A group consumes any number of bounded chunks
 * ({@link #accept}); the engine never materializes a group in memory. Chunks are <b>borrowed</b> (valid only during
 * {@code accept}; see {@link TypedBatch}). {@code commit} receives the canonical typed-value digest of the group
 * ({@link TypedDigest}) and its logical byte size, which the sink stores where it can reconcile them later.
 * Not every sink supports every publication mode: {@link #capabilities()} is checked before any output and an
 * unsupported mode is rejected.
 */
public interface TypedBatchSink extends AutoCloseable {
    /** What the sink guarantees. */
    enum Capability {
        /** STAGED: the whole document is one group published atomically only after complete parsing and validation. */
        STAGED_DOCUMENT,
        /** PROVISIONAL: rows are delivered as they are produced; a failure leaves delivered rows (not atomic). */
        PROVISIONAL,
        /** BATCH: durable per-group commits with {@link #committed} reconciliation and {@link #completed} verification. */
        DURABLE_BATCHES,
        /** {@link #committed} answers YES or NO reliably (exactly-once with checkpoints); otherwise at-least-once. */
        IDEMPOTENT,
        /**
         * BATCH: the destination's transactional markers are the authoritative recovery record. Each group's rows
         * and its marker (key, ordinal range, rows, typed digest) commit in one transaction, and {@link #committedPrefix}
         * reports the run's committed groups as a verified contiguous prefix. The engine then keeps one local run record
         * per run (identity binding and lock) instead of a durable checkpoint per group. Requires DURABLE_BATCHES and
         * IDEMPOTENT.
         */
        DESTINATION_RECOVERY
    }

    /**
     * The committed prefix a DESTINATION_RECOVERY sink holds for the open run identity: groups
     * {@code 0..batches-1}, their output records and destination rows, the digest chain of their typed digests (empty for
     * zero groups), and whether the completion record of exactly these groups exists.
     */
    record CommittedPrefix(long batches, long records, long rows, String chainSha256, boolean completed) {
        public CommittedPrefix {
            java.util.Objects.requireNonNull(chainSha256, "chainSha256");
            if (batches < 0 || records < batches || rows < 0 || rows > records || (batches == 0) != chainSha256.isEmpty()) {
                throw new IllegalArgumentException("impossible committed prefix " + batches + "/" + records + "/" + rows);
            }
        }
    }

    Set<Capability> capabilities();

    /** Stable identity of the destination (bound into checkpoints). */
    String identity();

    /**
     * Called by the engine before {@link #open}: the run's {@link BatchMemory} (limit {@code TypedOptions.maxMemoryBytes}),
     * so that an adapter accounts its own heap buffers in the shared budget and the run's high-water includes them
     * (resolves SPI gap G-1). Off-heap memory (e.g. an Arrow allocator) keeps its own explicit limit.
     * Default: ignored.
     */
    default void attach(BatchMemory memory) {
    }

    /** Once per run, before any group; exclusive ownership of a durable destination is taken here. */
    void open(BatchSchema schema, BatchSink.Run run);

    void beginBatch(BatchSink.BatchId id);

    /** A bounded chunk of the current group (borrowed). */
    void accept(TypedBatch chunk);

    /** All chunks of the group were accepted: make the group durable-ready (flush, finalize footers) without publishing. */
    default void prepare(BatchSink.BatchId id) {
    }

    /**
     * Publishes the group atomically. {@code sha256} is its canonical typed-value digest - always for BATCH groups; for a
     * STAGED/PROVISIONAL document only when {@code TypedOptions.digest} is set, otherwise null. {@code logicalBytes} is
     * the canonical size when digested, else the native typed size.
     */
    void commit(BatchSink.BatchId id, long logicalBytes, String sha256);

    /** Drops the current group's staged content. Never throws. */
    void discard(BatchSink.BatchId id);

    /** Reconciliation (DURABLE_BATCHES): YES (published with this digest), NO, UNKNOWN; a conflicting publication throws. */
    BatchSink.Committed committed(BatchSink.BatchId id, String sha256);

    /** BATCH: every group committed; publish the final manifest/marker after verifying the destination. */
    default void complete(long batches, long records, String chainSha256) {
    }

    /** BATCH: whether the final state for exactly these batches is published (YES/NO, or a CHECKPOINT_MISMATCH failure). */
    default BatchSink.Committed completed(long batches, long records, String chainSha256) {
        return BatchSink.Committed.NO;
    }

    /**
     * DESTINATION_RECOVERY: after {@link #open}, the committed prefix of the run identity read from the
     * destination with one ordered scan; CHECKPOINT_MISMATCH when the markers are not a contiguous, consistent prefix
     * (gap, wrong status, ordinals, counts or digest syntax, or a completion record of another batch count).
     */
    default CommittedPrefix committedPrefix() {
        throw new UnsupportedOperationException(identity() + " has no DESTINATION_RECOVERY capability");
    }

    /** The run failed: drop staged content; committed groups stay. Never throws. */
    void abort(XmlException cause);

    /** Releases ownership and resources. Idempotent; never throws. */
    @Override
    void close();
}
