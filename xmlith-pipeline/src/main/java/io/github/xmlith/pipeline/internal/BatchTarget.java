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
package io.github.xmlith.pipeline.internal;

import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordView;

/**
 * The destination side of the one BATCH core: serialized batches ({@link BatchSink}) and typed
 * batches ({@code TypedBatchSink}) share checkpointing, identity, replay verification, byte bounds and completion; only
 * group production differs. A group's {@link Group#sha256()} is the content digest used for reconciliation (serialized:
 * the bytes; typed: the canonical typed-value digest) and {@link Group#length()} its byte size (serialized bytes or
 * logical typed bytes) counted against {@code maxBatchBytes} / {@code maxOutputBytes}.
 */
public interface BatchTarget {
    String identity();

    BatchSink.Guarantee guarantee();

    /** Canonical identity of the output mapping (bound into the checkpoint identity). */
    String mapping();

    void open(OutputShape shape, BatchSink.Run run);

    /**
     * Starts group {@code id}: {@code replay} true means digest only (verification of an already committed batch; nothing
     * reaches the destination). The group must throw OUTPUT_SIZE_LIMIT with {@code limitMessage} before its length would
     * exceed {@code limit}.
     */
    Group begin(BatchSink.BatchId id, boolean replay, long limit, String limitMessage);

    void commit(BatchSink.BatchId id, long length, String sha256);

    void discard(BatchSink.BatchId id);

    BatchSink.Committed committed(BatchSink.BatchId id, String sha256);

    /** {@code rows}: destination rows committed by all batches. */
    void complete(long batches, long rows, String chainSha256);

    BatchSink.Committed completed(long batches, long rows, String chainSha256);

    /** Whether the destination's markers are the recovery authority (typed DESTINATION_RECOVERY sinks only). */
    default boolean destinationRecovery() {
        return false;
    }

    /** The destination's committed prefix of the open run. */
    default io.github.xmlith.pipeline.typed.TypedBatchSink.CommittedPrefix committedPrefix() {
        throw new UnsupportedOperationException("no destination recovery");
    }

    void abort(XmlException cause);

    void close();

    /** One group being produced. */
    interface Group {
        void accept(RecordView record);

        /** Ends the group (flushes); then {@link #length()} and {@link #sha256()} are final. */
        void finish();

        long length();

        String sha256();

        /** Destination rows of the group after {@link #finish()} (serialized: every record; typed: accepted rows). */
        long rows();
    }

    /** The serialized-format target over a {@link BatchSink}. */
    static BatchTarget serialized(io.github.xmlith.transform.TransformPlan plan, BatchSink sink) {
        return new BatchTarget() {
            @Override
            public String identity() {
                return sink.identity();
            }

            @Override
            public BatchSink.Guarantee guarantee() {
                return sink.guarantee();
            }

            @Override
            public String mapping() {
                return CanonicalId.of("serialized-mapping").field("format").str(plan.format().name()).hex();
            }

            @Override
            public void open(OutputShape shape, BatchSink.Run run) {
                sink.open(shape, run);
            }

            @Override
            public Group begin(BatchSink.BatchId id, boolean replay, long limit, String limitMessage) {
                java.io.OutputStream target = replay ? java.io.OutputStream.nullOutputStream() : sink.begin(id);
                BatchRun.Bounded b = new BatchRun.Bounded(target, limit, limitMessage);
                io.github.xmlith.transform.RecordSink w = plan.newSink(b, limit);
                w.open(plan.shape());
                return new Group() {
                    long rows;

                    @Override
                    public void accept(RecordView record) {
                        w.accept(record);
                        rows++;
                    }

                    @Override
                    public long rows() {
                        return rows;
                    }

                    @Override
                    public void finish() {
                        w.finish();
                        b.flushQuietly();
                        sha = b.hex();
                    }

                    String sha;

                    @Override
                    public long length() {
                        return b.count;
                    }

                    @Override
                    public String sha256() {
                        return sha;
                    }
                };
            }

            @Override
            public void commit(BatchSink.BatchId id, long length, String sha256) {
                sink.commit(id, length, sha256);
            }

            @Override
            public void discard(BatchSink.BatchId id) {
                sink.discard(id);
            }

            @Override
            public BatchSink.Committed committed(BatchSink.BatchId id, String sha256) {
                return sink.committed(id, sha256);
            }

            @Override
            public void complete(long batches, long records, String chainSha256) {
                sink.complete(batches, records, chainSha256);
            }

            @Override
            public BatchSink.Committed completed(long batches, long records, String chainSha256) {
                return sink.completed(batches, records, chainSha256);
            }

            @Override
            public void abort(XmlException cause) {
                sink.abort(cause);
            }

            @Override
            public void close() {
                sink.close();
            }
        };
    }
}
