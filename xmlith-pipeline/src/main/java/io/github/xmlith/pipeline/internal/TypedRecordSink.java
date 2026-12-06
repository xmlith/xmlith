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
import io.github.xmlith.pipeline.typed.BatchMemory;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatchBuilder;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedDigest;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransactionalSink;

/**
 * STAGED / PROVISIONAL typed run: the whole document is one group of a {@link TypedBatchSink}, driven by
 * the existing record-sink publication path (STAGED: prepare/commit only after complete parsing and validation;
 * rollback otherwise; a failed commit is reported COMMIT_UNKNOWN). PROVISIONAL: the group is committed at
 * {@code finish}.
 */
public final class TypedRecordSink implements TransactionalSink, AutoCloseable {
    private final BatchSchema schema;
    private final TypedBatchSink sink;
    private final boolean staged;
    private final long maxBytes;
    private final BatchMemory memory;
    private final TypedBatchBuilder builder;
    private final TypedDigest digest;
    private final String runId = java.util.UUID.randomUUID().toString();
    private BatchSink.BatchId id;
    private long candidates;
    private String sha;
    private boolean open;

    public TypedRecordSink(BatchSchema schema, TypedBatchSink sink, TypedOptions options, boolean staged, long maxBytes) {
        this.schema = schema;
        this.sink = sink;
        this.staged = staged;
        this.maxBytes = maxBytes;
        this.memory = new BatchMemory(options.maxMemoryBytes());
        this.builder = new TypedBatchBuilder(schema, options, memory);
        sink.attach(memory);
        this.digest = options.digest() ? TypedDigest.streaming(memory) : null; // fixed scratch, reserved
    }

    @Override
    public void open(OutputShape shape) {
        String identity = CanonicalId.of("typed-document-run").field("schema").str(schema.identity()).field("sink").str(sink.identity())
                .field("run").str(runId).hex();
        sink.open(schema, new BatchSink.Run(runId, identity, false));
        open = true;
        id = new BatchSink.BatchId(0, 0, 0, CanonicalId.of("batch-key").field("run").str(identity).field("index").num(0).hex());
        sink.beginBatch(id);
        builder.start(digest, maxBytes, "the output bound maxOutputBytes (" + (digest != null ? "canonical logical" : "native typed")
                + " bytes) is reached", sink::accept);
    }

    @Override
    public void accept(RecordView record) {
        candidates++;
        builder.append(record);
    }

    @Override
    public void finish() {
        builder.endGroup();
        sha = digest != null ? digest.hex() : null;
        id = new BatchSink.BatchId(0, 0, candidates, builder.groupRows(), id.key());
        if (!staged) {
            sink.prepare(id);
            sink.commit(id, bytes(), sha);
        }
    }

    private long bytes() {
        return digest != null ? digest.bytes() : builder.groupBytes();
    }

    @Override
    public void prepare() {
        sink.prepare(id);
    }

    @Override
    public void commit() {
        sink.commit(id, bytes(), sha);
    }

    @Override
    public void rollback() {
        sink.discard(id);
        sink.abort(new XmlException(io.github.xmlith.XmlErrorCode.OUTPUT_COMMIT_FAILED, "rolled back", io.github.xmlith.XmlLocation.UNKNOWN));
    }

    @Override
    public void abort(XmlException cause) {
        if (open) {
            sink.discard(id);
            sink.abort(cause);
        }
    }

    /** Rows handed to the sink (PROVISIONAL failures deliver only complete chunks). */
    public long rows() {
        return builder.delivered();
    }

    public long rejected() {
        return builder.rejected();
    }

    public XmlException firstRejection() {
        return builder.firstRejection();
    }

    /** Canonical logical bytes when digesting, else native typed bytes. */
    public long logicalBytes() {
        return bytes();
    }

    /** Canonical typed-value digest of the document's rows (after {@code finish}, with {@code TypedOptions.digest}), else null. */
    public String sha256() {
        return sha;
    }

    public long memoryHighWater() {
        return memory.highWater();
    }

    @Override
    public void close() {
        try {
            sink.close();
        } finally {
            try {
                builder.close();
            } finally {
                if (digest != null) {
                    digest.close();
                }
            }
        }
    }
}
