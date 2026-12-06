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

import io.github.xmlith.transform.OnError;

/**
 * Bounds of a typed-batch run.
 *
 * @param maxChunkRows rows per native batch chunk handed to the sink (default 8,192)
 * @param maxChunkBytes data bytes per chunk (fixed-width values plus UTF-8 text; default 8 MiB); a single row larger
 *     than this fails with OUTPUT_SIZE_LIMIT
 * @param maxMemoryBytes limit of {@link BatchMemory} shared by the builder and the adapter (default 64 MiB)
 * @param onConversionError FAIL (default): a mapping conversion error (decimal overflow, inexact rescale, timestamp
 *     range, non-finite value) ends the run; REJECT_RECORD: the record is excluded and counted, the first error kept
 * @param digest STAGED/PROVISIONAL runs: also compute the canonical typed-value digest of the document (off by default:
 *     not needed for their guarantees; {@code maxOutputBytes} then counts native typed bytes, fixed-width values plus
 *     UTF-8). BATCH runs always digest every batch (reconciliation) and count canonical logical bytes.
 */
public record TypedOptions(int maxChunkRows, long maxChunkBytes, long maxMemoryBytes, OnError onConversionError, boolean digest) {
    public TypedOptions {
        if (maxChunkRows < 1 || maxChunkBytes < 64 || maxMemoryBytes < 1) {
            throw new IllegalArgumentException("typed batch bounds must be positive (maxChunkBytes ≥ 64)");
        }
        if (onConversionError == null) {
            throw new IllegalArgumentException("onConversionError");
        }
    }

    public static TypedOptions defaults() {
        return new TypedOptions(8192, 8L << 20, 64L << 20, OnError.FAIL, false);
    }

    public TypedOptions withChunk(int rows, long bytes) {
        return new TypedOptions(rows, bytes, maxMemoryBytes, onConversionError, digest);
    }

    public TypedOptions withMaxMemoryBytes(long v) {
        return new TypedOptions(maxChunkRows, maxChunkBytes, v, onConversionError, digest);
    }

    public TypedOptions rejectingRecords() {
        return new TypedOptions(maxChunkRows, maxChunkBytes, maxMemoryBytes, OnError.REJECT_RECORD, digest);
    }

    /** STAGED/PROVISIONAL: compute the canonical document digest ({@code TypedReport.sha256}). */
    public TypedOptions withDigest(boolean v) {
        return new TypedOptions(maxChunkRows, maxChunkBytes, maxMemoryBytes, onConversionError, v);
    }
}
