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

import io.github.xmlith.XmlCursor;

/**
 * Worker-local record hooks of a parallel run, for example native validation: each worker gets its own
 * hook; per-record outcomes (validation errors) are merged by the run in document order, so error lists, limits and
 * fail-fast decisions equal the sequential run's.
 */
public interface ParallelHooks {
    /** A new hook owned by one worker thread. */
    WorkerHook newWorker();

    /**
     * Merges the outcome of record {@code ordinal} (0-based) in document order (ordered runs) or completion order;
     * called under the run's merge lock. Returns the failure when the run must stop at this record (fail-fast, error
     * limit), else null.
     */
    io.github.xmlith.XmlException merge(long ordinal, Object outcome);

    /** A worker's hook. */
    interface WorkerHook extends RecordHook {
        /** Binds the next record's fragment cursor (before its events). */
        void bind(XmlCursor fragment);

        /** The last record's outcome for {@link ParallelHooks#merge} (null when there is nothing to merge). */
        Object takeOutcome();

        /**
         * The failure that a stop signal raised by this hook means (for example a fail-fast validation stop), or null
         * if {@code e} is not this hook's.
         */
        io.github.xmlith.XmlException stopped(RuntimeException e);

        /** Run-memory high-water of this worker's hook state (bytes). */
        long memoryHighWater();

        /** Releases the worker's state. */
        void close();
    }
}
