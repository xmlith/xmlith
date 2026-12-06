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

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.pipeline.internal.Stage;

/**
 * JDK-only reference {@link TypedBatchSink}: writes the canonical typed-value lines of
 * {@link TypedDigest} (so a file's SHA-256 equals the canonical digest of its rows). Two forms:
 * <ul>
 * <li>{@link #file(Path)} - STAGED_DOCUMENT: one file, staged privately and published no-clobber after the whole
 * document is valid;</li>
 * <li>{@link #batches(Path)} - DURABLE_BATCHES + IDEMPOTENT: immutable parts and a verified manifest through
 * {@link FileBatchSink} (extension {@code typed}).</li>
 * </ul>
 * It proves the SPI independently of optional adapters and is the oracle the adapters' readback is compared with.
 */
public final class ReferenceTypedSink implements TypedBatchSink {
    private final Path file;
    private final FileBatchSink parts;
    /** Streaming encoder (fixed scratch, reserved in the run's memory when attached). */
    private TypedDigest encoder;
    private Stage stage;
    private OutputStream out;

    private ReferenceTypedSink(Path file, FileBatchSink parts) {
        this.file = file;
        this.parts = parts;
    }

    public static ReferenceTypedSink file(Path target) {
        return new ReferenceTypedSink(Objects.requireNonNull(target).toAbsolutePath().normalize(), null);
    }

    public static ReferenceTypedSink batches(Path directory) {
        return new ReferenceTypedSink(null, new FileBatchSink(directory, "typed"));
    }

    @Override
    public Set<Capability> capabilities() {
        return parts != null ? EnumSet.of(Capability.DURABLE_BATCHES, Capability.IDEMPOTENT) : EnumSet.of(Capability.STAGED_DOCUMENT);
    }

    @Override
    public String identity() {
        return parts != null ? "reference-typed:" + parts.identity() : "reference-typed-file:" + file;
    }

    @Override
    public void attach(BatchMemory memory) {
        if (encoder == null) {
            encoder = TypedDigest.encoder(memory);
        }
    }

    @Override
    public void open(BatchSchema schema, BatchSink.Run run) {
        if (encoder == null) {
            encoder = TypedDigest.encoder(null); // driven without a run memory (standalone use)
        }
        if (parts != null) {
            parts.open(schema.source(), run);
        }
    }

    @Override
    public void beginBatch(BatchSink.BatchId id) {
        if (parts != null) {
            out = parts.begin(id);
        } else {
            stage = Stage.stagedFile(file, false, null, null);
            out = stage.stream();
        }
    }

    @Override
    public void accept(TypedBatch chunk) {
        try {
            for (int r = 0; r < chunk.rows(); r++) {
                encoder.writeRow(chunk, r, out);
            }
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot write typed rows: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    @Override
    public void prepare(BatchSink.BatchId id) {
        try {
            out.flush();
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "cannot flush typed rows: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    @Override
    public void commit(BatchSink.BatchId id, long logicalBytes, String sha256) {
        if (parts != null) {
            parts.commit(id, logicalBytes, sha256);
        } else {
            Stage s = stage;
            stage = null;
            s.commit();
        }
        out = null;
    }

    @Override
    public void discard(BatchSink.BatchId id) {
        if (parts != null) {
            parts.discard(id);
        } else if (stage != null) {
            Stage s = stage;
            stage = null;
            try {
                s.discard(null);
            } catch (RuntimeException ignored) {
                // private staging name
            }
        }
        out = null;
    }

    @Override
    public BatchSink.Committed committed(BatchSink.BatchId id, String sha256) {
        return parts != null ? parts.committed(id, sha256) : BatchSink.Committed.UNKNOWN;
    }

    @Override
    public void complete(long batches, long records, String chainSha256) {
        parts.complete(batches, records, chainSha256);
    }

    @Override
    public BatchSink.Committed completed(long batches, long records, String chainSha256) {
        return parts.completed(batches, records, chainSha256);
    }

    @Override
    public void abort(XmlException cause) {
        discard(null);
    }

    @Override
    public void close() {
        discard(null);
        try {
            if (parts != null) {
                parts.close();
            }
        } finally {
            if (encoder != null) {
                encoder.close();
            }
        }
    }
}
