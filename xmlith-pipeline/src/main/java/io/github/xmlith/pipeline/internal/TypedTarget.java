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
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.typed.BatchMemory;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatchBuilder;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedDigest;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordView;

/** BATCH target over a {@link TypedBatchSink}: groups are typed batches digested canonically. */
public final class TypedTarget implements BatchTarget {
    private final BatchSchema schema;
    private final TypedBatchSink sink;
    private final TypedOptions options;
    private final BatchMemory memory;
    private final TypedBatchBuilder builder;
    /** One streaming digest for every group of the run (fixed scratch reserved in the run's memory). */
    private final TypedDigest digest;

    public TypedTarget(BatchSchema schema, TypedBatchSink sink, TypedOptions options) {
        if (!sink.capabilities().contains(TypedBatchSink.Capability.DURABLE_BATCHES)) {
            throw new IllegalArgumentException(sink.identity() + " does not support BATCH publication (no DURABLE_BATCHES capability)");
        }
        if (sink.capabilities().contains(TypedBatchSink.Capability.DESTINATION_RECOVERY)
                && !sink.capabilities().contains(TypedBatchSink.Capability.IDEMPOTENT)) {
            throw new IllegalArgumentException(sink.identity() + ": DESTINATION_RECOVERY needs the IDEMPOTENT capability");
        }
        this.schema = schema;
        this.sink = sink;
        this.options = options;
        this.memory = new BatchMemory(options.maxMemoryBytes());
        this.builder = new TypedBatchBuilder(schema, options, memory);
        this.digest = TypedDigest.streaming(memory);
        sink.attach(memory);
    }

    public BatchMemory memory() {
        return memory;
    }

    public BatchReport.Typed stats() {
        return new BatchReport.Typed(builder.rows(), builder.rejected(), builder.firstRejection(), memory.highWater());
    }

    @Override
    public String identity() {
        return sink.identity();
    }

    @Override
    public BatchSink.Guarantee guarantee() {
        return sink.capabilities().contains(TypedBatchSink.Capability.IDEMPOTENT) ? BatchSink.Guarantee.IDEMPOTENT
                : BatchSink.Guarantee.AT_LEAST_ONCE;
    }

    @Override
    public boolean destinationRecovery() {
        return sink.capabilities().contains(TypedBatchSink.Capability.DESTINATION_RECOVERY);
    }

    @Override
    public TypedBatchSink.CommittedPrefix committedPrefix() {
        return sink.committedPrefix();
    }

    @Override
    public String mapping() {
        return CanonicalId.of("typed-mapping").field("schema").str(schema.identity()).field("onConversionError")
                .str(options.onConversionError().name()).hex();
    }

    @Override
    public void open(OutputShape shape, BatchSink.Run run) {
        sink.open(schema, run);
    }

    @Override
    public Group begin(BatchSink.BatchId id, boolean replay, long limit, String limitMessage) {
        if (!replay) {
            sink.beginBatch(id);
        }
        TypedDigest d = digest;
        d.reset();
        builder.start(d, limit, limitMessage, replay ? null : sink::accept);
        return new Group() {
            String sha;
            long rows;
            long length;

            @Override
            public void accept(RecordView record) {
                builder.append(record);
            }

            @Override
            public void finish() {
                builder.endGroup();
                sha = d.hex();
                length = d.bytes();
                rows = builder.groupRows();
            }

            @Override
            public long rows() {
                return rows;
            }

            @Override
            public long length() {
                return length;
            }

            @Override
            public String sha256() {
                return sha;
            }
        };
    }

    @Override
    public void commit(BatchSink.BatchId id, long length, String sha256) {
        sink.prepare(id);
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
        try {
            sink.close();
        } finally {
            try {
                builder.close();
            } finally {
                digest.close(); // idempotent: close runs on more than one path
            }
        }
    }
}
