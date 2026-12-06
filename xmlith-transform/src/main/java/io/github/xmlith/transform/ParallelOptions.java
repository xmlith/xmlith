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
package io.github.xmlith.transform;

/**
 * Parallel record execution settings. {@code workers = 1} is the sequential fused path.
 *
 * @param workers fixed worker-thread count (1 = sequential)
 * @param ordered output in document order (default); false = completion order (each record contiguous, exactly once)
 * @param batchRecords records per dispatched batch (upper bound)
 * @param batchBytes record bytes per dispatched batch (upper bound; a larger single record forms its own batch)
 * @param creditBytes bound of record bytes queued or in workers plus result bytes awaiting output (byte credits;
 *     one batch larger than the bound is admitted only when nothing else is in flight)
 * @param workerMemoryBytes per-worker partition: half for the worker's parser, half for run, validation and writer
 *     state
 * @param executionBudgetBytes the whole configuration (coordinator parser + workers + credits) must fit, checked
 *     before any input is read
 */
public record ParallelOptions(int workers, boolean ordered, int batchRecords, int batchBytes, long creditBytes, long workerMemoryBytes,
        long executionBudgetBytes) {

    public ParallelOptions {
        if (workers < 1 || workers > 1024 || batchRecords < 1 || batchBytes < 1 || creditBytes < 1 || workerMemoryBytes < 128 * 1024
                || executionBudgetBytes < 1) {
            throw new IllegalArgumentException("invalid parallel options");
        }
    }

    public static ParallelOptions sequential() {
        return workers(1);
    }

    /** {@code n} workers, ordered output, 256-record / 256 KiB batches, 64 MiB credits, 32 MiB per worker, 1 GiB budget. */
    public static ParallelOptions workers(int n) {
        return new ParallelOptions(n, true, 256, 256 * 1024, 64L << 20, 32L << 20, 1L << 30);
    }

    public ParallelOptions unordered() {
        return new ParallelOptions(workers, false, batchRecords, batchBytes, creditBytes, workerMemoryBytes, executionBudgetBytes);
    }

    public ParallelOptions withBatch(int records, int bytes) {
        return new ParallelOptions(workers, ordered, records, bytes, creditBytes, workerMemoryBytes, executionBudgetBytes);
    }

    public ParallelOptions withCredits(long bytes) {
        return new ParallelOptions(workers, ordered, batchRecords, batchBytes, bytes, workerMemoryBytes, executionBudgetBytes);
    }

    public ParallelOptions withMemory(long perWorker, long budget) {
        return new ParallelOptions(workers, ordered, batchRecords, batchBytes, creditBytes, perWorker, budget);
    }
}
