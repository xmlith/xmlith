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
package io.github.xmlith.parquet;

import java.util.Objects;

/**
 * Configuration of a {@link ParquetTypedSink} (EXPERIMENTAL). Immutable; {@code with...} methods return copies.
 *
 * <p><b>Writer layout</b> ({@link #codec}, page and row-group targets) is passed to the Hardwood writer and is part of
 * the sink {@link ParquetTypedSink#identity() identity}: resuming a BATCH run with a different layout is
 * {@code CHECKPOINT_MISMATCH}. <b>Limits</b> ({@link #maxPartRows}, {@link #maxPartBytes}, {@link #maxScratchBytes}) are
 * not part of the identity: they fail a group with {@code OUTPUT_SIZE_LIMIT} / {@code WORKING_MEMORY_LIMIT} before it is
 * published, and a resume may raise them.
 *
 * <p>Defaults are conservative: no compression, 1 MiB / 20,000-row pages, 16 MiB / 1,048,576-row row groups (Hardwood's
 * own default buffer target is 128 MiB), parts of at most 64 Mi rows and 1 GiB, 32 MiB of Xmlith-owned conversion
 * scratch. See {@code docs/integrations/parquet.md} for what each bound does and does not cover.
 *
 * @param codec page compression
 * @param pageTargetBytes encoded bytes at which a data page is cut (>= 4)
 * @param pageTargetRows records at which a data page is cut (>= 1)
 * @param rowGroupBufferTargetBytes bytes the third-party writer may buffer for one open row group before it is
 *     flushed (its memory control; the writer may exceed it transiently, see the integration notes) (>= 1)
 * @param rowGroupTargetRows records at which a row group is cut (>= 1)
 * @param maxPartRows rows one Parquet file (STAGED document or BATCH part) may hold; above it the group fails with
 *     {@code OUTPUT_SIZE_LIMIT}; bounds the footer and page-index metadata the writer keeps until the file is finished
 * @param maxPartBytes bytes one Parquet file may reach (checked on every write into staging, footer included)
 * @param maxScratchBytes Xmlith-owned conversion buffers held while one chunk is handed to the writer (exact-length
 *     copies of partial chunks, BOOLEAN/PRESENCE/INT64-decimal conversions, per-cell {@code byte[]} of STRING and
 *     binary DECIMAL values); reserved before allocation, released after the chunk; exceeding it is
 *     {@code WORKING_MEMORY_LIMIT}. Every reservation is also drawn from the run's {@code BatchMemory} when the engine
 *     attaches it ({@code TypedBatchSink.attach}; SPI gap G-1 resolved), so the run's high-water includes it.
 * @param writerThreads platform threads of the writer's encoding pool ({@code HardwoodContext.create(n)}); 0 = the
 *     calling thread only. Output bytes are identical for every value (verified). Default {@code min(4, processors)}.
 *     The pool uses platform threads, so it is unaffected by the JDK 25.0.0–25.0.2 virtual-thread defect JDK-8369227
 *     (§JDK-8369227); readback stays single-threaded over a mapped file, which starts no virtual thread.
 */
public record ParquetOptions(Codec codec, int pageTargetBytes, int pageTargetRows, long rowGroupBufferTargetBytes, long rowGroupTargetRows,
        long maxPartRows, long maxPartBytes, long maxScratchBytes, int writerThreads) {

    /** Page compression codecs supported by the adapter (both JDK-only: GZIP uses {@code java.util.zip}). */
    public enum Codec {
        UNCOMPRESSED,
        GZIP
    }

    public static final int DEFAULT_PAGE_TARGET_BYTES = 1 << 20;
    public static final int DEFAULT_PAGE_TARGET_ROWS = 20_000;
    public static final long DEFAULT_ROW_GROUP_BUFFER_TARGET_BYTES = 16L << 20;
    public static final long DEFAULT_ROW_GROUP_TARGET_ROWS = 1L << 20;
    public static final long DEFAULT_MAX_PART_ROWS = 64L << 20;
    public static final long DEFAULT_MAX_PART_BYTES = 1L << 30;
    public static final long DEFAULT_MAX_SCRATCH_BYTES = 32L << 20;
    public static final int DEFAULT_WRITER_THREADS = Math.min(4, Runtime.getRuntime().availableProcessors());

    public ParquetOptions {
        Objects.requireNonNull(codec, "codec");
        if (pageTargetBytes < 4 || pageTargetRows < 1 || rowGroupBufferTargetBytes < 1 || rowGroupTargetRows < 1 || maxPartRows < 1
                || maxPartBytes < 64 || maxScratchBytes < 1 || writerThreads < 0 || writerThreads > 64) {
            throw new IllegalArgumentException("Parquet options out of range (pageTargetBytes ≥ 4, maxPartBytes ≥ 64, others ≥ 1)");
        }
    }

    public static ParquetOptions defaults() {
        return new ParquetOptions(Codec.UNCOMPRESSED, DEFAULT_PAGE_TARGET_BYTES, DEFAULT_PAGE_TARGET_ROWS, DEFAULT_ROW_GROUP_BUFFER_TARGET_BYTES,
                DEFAULT_ROW_GROUP_TARGET_ROWS, DEFAULT_MAX_PART_ROWS, DEFAULT_MAX_PART_BYTES, DEFAULT_MAX_SCRATCH_BYTES,
                DEFAULT_WRITER_THREADS);
    }

    public ParquetOptions withCodec(Codec v) {
        return new ParquetOptions(v, pageTargetBytes, pageTargetRows, rowGroupBufferTargetBytes, rowGroupTargetRows, maxPartRows, maxPartBytes,
                maxScratchBytes, writerThreads);
    }

    public ParquetOptions withPageTarget(int bytes, int rows) {
        return new ParquetOptions(codec, bytes, rows, rowGroupBufferTargetBytes, rowGroupTargetRows, maxPartRows, maxPartBytes, maxScratchBytes, writerThreads);
    }

    public ParquetOptions withRowGroupTarget(long bufferBytes, long rows) {
        return new ParquetOptions(codec, pageTargetBytes, pageTargetRows, bufferBytes, rows, maxPartRows, maxPartBytes, maxScratchBytes, writerThreads);
    }

    public ParquetOptions withMaxPart(long rows, long bytes) {
        return new ParquetOptions(codec, pageTargetBytes, pageTargetRows, rowGroupBufferTargetBytes, rowGroupTargetRows, rows, bytes,
                maxScratchBytes, writerThreads);
    }

    public ParquetOptions withMaxScratchBytes(long v) {
        return new ParquetOptions(codec, pageTargetBytes, pageTargetRows, rowGroupBufferTargetBytes, rowGroupTargetRows, maxPartRows, maxPartBytes, v, writerThreads);
    }

    /**
     * Canonical layout identity: codec, page and row-group targets, the mapping profile version and the writer build
     * ({@code created_by}). Limits are excluded (see the class comment).
     */
    public String identity() {
        return "codec=" + codec + ",page=" + pageTargetBytes + "/" + pageTargetRows + ",rowGroup=" + rowGroupBufferTargetBytes + "/"
                + rowGroupTargetRows + ",profile=" + ParquetMapping.PROFILE_VERSION + ",writer=" + ParquetMapping.writerBuild();
    }

    /** Writer encoding pool size (0 = calling thread only). */
    public ParquetOptions withWriterThreads(int n) {
        return new ParquetOptions(codec, pageTargetBytes, pageTargetRows, rowGroupBufferTargetBytes, rowGroupTargetRows, maxPartRows, maxPartBytes,
                maxScratchBytes, n);
    }
}
