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

import java.nio.file.Path;
import java.util.Objects;

/**
 * BATCH publication settings.
 *
 * @param batchRecords output records per batch
 * @param checkpointDirectory where the checkpoint manifest lives (caller-configured; {@link #sidecar} offers
 *     {@code <dir>/.checkpoint} beside a local file sink)
 * @param acceptDuplicates for an at-least-once sink, continue past a batch whose commit outcome is unknown (the batch may
 *     then be delivered twice); false fails with CHECKPOINT_UNCERTAIN
 * @param maxBatchBytes hard bound of one serialized batch including headers, delimiters and trailers (default 64 MiB):
 *     a batch (or a single record) that would exceed it fails the run with OUTPUT_SIZE_LIMIT before the batch is
 *     committed; lower {@code batchRecords} for larger records. The cumulative bound is
 *     {@link PipelineOptions#maxOutputBytes()} over all committed batches of the checkpoint
 */
public record BatchOptions(long batchRecords, Path checkpointDirectory, boolean acceptDuplicates, long maxBatchBytes) {
    public static final long DEFAULT_MAX_BATCH_BYTES = 64L << 20;

    public BatchOptions {
        Objects.requireNonNull(checkpointDirectory, "checkpointDirectory");
        if (batchRecords < 1) {
            throw new IllegalArgumentException("batchRecords must be positive");
        }
        if (maxBatchBytes < 1) {
            throw new IllegalArgumentException("maxBatchBytes must be positive");
        }
    }

    public static BatchOptions of(long batchRecords, Path checkpointDirectory) {
        return new BatchOptions(batchRecords, checkpointDirectory, false, DEFAULT_MAX_BATCH_BYTES);
    }

    public BatchOptions withMaxBatchBytes(long v) {
        return new BatchOptions(batchRecords, checkpointDirectory, acceptDuplicates, v);
    }

    /** The predictable sidecar checkpoint directory of a local file batch sink directory. */
    public static Path sidecar(Path outputDirectory) {
        return outputDirectory.resolve(".checkpoint");
    }

    public BatchOptions acceptingDuplicates() {
        return new BatchOptions(batchRecords, checkpointDirectory, true, maxBatchBytes);
    }
}
