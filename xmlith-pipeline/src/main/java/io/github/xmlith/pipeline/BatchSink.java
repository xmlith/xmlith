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
package io.github.xmlith.pipeline;

import java.io.OutputStream;
import io.github.xmlith.XmlException;
import io.github.xmlith.transform.OutputShape;

/**
 * Destination of serialized BATCH publication (amended). Each batch is one self-contained document
 * of the plan's format (NDJSON/JSON/CSV/XML records) with a stable idempotency key. Lifecycle, driven by the engine on
 * one thread, batches strictly in order:
 *
 * <pre>
 * open -> ( begin -> [engine streams the batch into the returned staging stream] -> commit | discard )* -> complete | abort
 *      -> close
 * </pre>
 *
 * The engine never accumulates a batch in memory: it streams the serialized batch into {@link #begin}'s staging stream
 * through a counting, digesting, limit-enforcing wrapper (per-batch and cumulative byte limits), then calls
 * {@link #commit} with the exact length and SHA-256 of what was written. A sink must keep staged content private until
 * {@code commit} and must bound its own staging (file staging is recommended; an in-memory sink must enforce its own
 * cap). Exactly-once delivery is claimed only for an {@link Guarantee#IDEMPOTENT} sink whose {@link #committed} answers
 * YES or NO; an {@link Guarantee#AT_LEAST_ONCE} sink may receive a batch again after a crash between its commit and the
 * checkpoint. On resume the engine replays every batch the checkpoint records as committed and asks {@link #committed}
 * for each: YES confirms it, NO means the destination lost a committed batch (the run is refused), UNKNOWN means the
 * sink cannot tell (the replayed content digest chain alone verifies it).
 */
public interface BatchSink extends AutoCloseable {
    /** Delivery guarantee the sink provides for re-commits of a key. */
    enum Guarantee {
        /** Committing an already committed key is a no-op or an overwrite with identical content (verified). */
        IDEMPOTENT,
        /** A re-commit may duplicate the batch. */
        AT_LEAST_ONCE
    }

    /** Reconciliation answer: published (with identical content), not published, or not determinable. */
    enum Committed { YES, NO, UNKNOWN }

    /**
     * One batch: its index, its segment of transform output records, the destination rows it carries, and its
     * idempotency key (canonical, derived from the run identity). Segmentation is by transform output records (stable
     * across replays): batch {@code index} holds output records {@code firstRecord .. firstRecord + records - 1}.
     * {@code rows} is the number of rows the batch delivers to the destination: equal to {@code records} for serialized
     * batches; for typed batches the records minus those rejected by the typed mapping under {@code REJECT_RECORD} (a
     * batch may carry zero rows when all its records were rejected). {@code records} and {@code rows} are 0 when a batch
     * begins and final when it is prepared, committed or reconciled.
     */
    record BatchId(long index, long firstRecord, long records, long rows, String key) {
        public BatchId {
            if (rows < 0 || rows > records) {
                throw new IllegalArgumentException("rows " + rows + " outside 0.." + records);
            }
        }

        /** A batch whose every output record is a destination row (serialized batches). */
        public BatchId(long index, long firstRecord, long records, String key) {
            this(index, firstRecord, records, records, key);
        }
    }

    /**
     * The run: {@code runId} is stable across resumes of one checkpoint, {@code identity} is the canonical run identity
     * (source, plan, bindings, schema, limits, sink, segmentation), {@code resumed} is true when a checkpoint is
     * continued.
     */
    record Run(String runId, String identity, boolean resumed) {
    }

    Guarantee guarantee();

    /** Stable identity of the destination (part of the checkpoint identity; a changed sink is rejected). */
    String identity();

    /**
     * Once per run before any batch. A sink with a durable destination must take exclusive ownership of it here
     * (RUN_IN_PROGRESS when another run holds it) and release it in {@link #close}.
     */
    void open(OutputShape shape, Run run);

    /** Starts staging batch {@code id}; returns a private stream the engine writes the batch into (not closed by it). */
    OutputStream begin(BatchId id);

    /** Publishes the staged batch atomically under {@code id.key()}; {@code length}/{@code sha256} describe its bytes. */
    void commit(BatchId id, long length, String sha256);

    /** Drops the staged batch (reconciled as already committed, or a failure). Never throws. */
    void discard(BatchId id);

    /** Whether batch {@code id} with content digest {@code sha256} is published; a conflicting publication throws. */
    Committed committed(BatchId id, String sha256);

    /**
     * The whole document was parsed and validated and every batch committed and reconciled: the sink publishes its
     * final manifest. It must verify that the published batches are exactly {@code batches} (digests, in order) before
     * declaring completion. {@code records} is the number of destination rows committed by all batches (the sum of
     * {@link BatchId#rows()}).
     */
    void complete(long batches, long records, String chainSha256);

    /**
     * Whether the final manifest of {@link #complete} is already published for exactly these batches (called after every
     * committed batch was reconciled). YES, NO, or a CHECKPOINT_MISMATCH failure when a manifest exists that describes
     * different batches or another run.
     */
    Committed completed(long batches, long records, String chainSha256);

    /** The run failed: drop staged content; committed batches stay. Never throws. */
    void abort(XmlException cause);

    /** Releases ownership and resources (after complete or abort). Never throws. */
    @Override
    void close();
}
