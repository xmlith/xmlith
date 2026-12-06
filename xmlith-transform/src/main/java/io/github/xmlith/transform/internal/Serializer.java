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
package io.github.xmlith.transform.internal;

import io.github.xmlith.query.internal.RunMemory;

/**
 * The engine's own output writers (JSON/NDJSON, CSV, XML records, rewrite): byte accounting for {@code RunProgress}
 * And run-memory reservation of their buffers and caches.
 */
public interface Serializer {
    /** Bytes produced, including those still buffered. */
    long bytesProduced();

    /** Bytes handed to the output stream without error. */
    long bytesDelivered();

    /** Records whose {@code accept} completed. */
    long recordsWritten();

    /** An output write or flush failed: the stream may hold more than {@link #bytesDelivered()}. */
    boolean ioFailed();

    /**
     * Reserves the writer's buffers and caches in the run memory (before they grow); later growth reserves before
     * allocation. Called once by the execution before the first record.
     */
    void attach(RunMemory memory);

    /** Parallel worker writer: records only, no document framing (no '[', header, ']'). */
    void fragmentMode();

    /** Worker: the next record starts a new batch fragment (JSON array: no leading comma). */
    void beginBatch();

    /**
     * Merger: appends a worker fragment of {@code records} records, adding the framing a sequential run writes between
     * records (JSON array: one comma between non-empty fragments), counted against maxOutputBytes.
     */
    void appendFragment(byte[] b, int off, int len, long records);

    /** Flushes buffered bytes to the output stream. */
    void flushOutput();
}
