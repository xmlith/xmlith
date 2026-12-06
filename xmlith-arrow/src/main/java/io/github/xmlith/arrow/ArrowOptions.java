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
package io.github.xmlith.arrow;

import java.util.Objects;
import org.apache.arrow.vector.ipc.message.IpcOption;

/**
 * Options of an {@link ArrowTypedSink}.
 *
 * @param allocatorLimit explicit limit in bytes of the sink's own off-heap Arrow {@code RootAllocator} (default 64 MiB).
 *        It bounds the Arrow vectors of one chunk being written and the buffers of one record batch being read back
 *        for reconciliation; exceeding it fails the run with {@code WORKING_MEMORY_LIMIT}. It does not bound the
 *        engine's own typed-batch buffers ({@code TypedOptions.maxMemoryBytes}), Arrow's on-heap IPC metadata, or the
 *        JVM heap: the budgets are additive.
 * @param ipc Arrow IPC options (metadata version, legacy stream framing); default {@link IpcOption#DEFAULT} (V5,
 *        continuation markers). Part of the sink identity because it changes the bytes written.
 */
public record ArrowOptions(long allocatorLimit, IpcOption ipc) {
    /** Default allocator limit: 64 MiB. */
    public static final long DEFAULT_ALLOCATOR_LIMIT = 64L << 20;

    public ArrowOptions {
        if (allocatorLimit <= 0) {
            throw new IllegalArgumentException("allocatorLimit must be positive: " + allocatorLimit);
        }
        Objects.requireNonNull(ipc, "ipc");
        Objects.requireNonNull(ipc.metadataVersion, "ipc.metadataVersion");
    }

    public static ArrowOptions defaults() {
        return new ArrowOptions(DEFAULT_ALLOCATOR_LIMIT, IpcOption.DEFAULT);
    }

    public ArrowOptions withAllocatorLimit(long bytes) {
        return new ArrowOptions(bytes, ipc);
    }

    public ArrowOptions withIpc(IpcOption option) {
        return new ArrowOptions(allocatorLimit, option);
    }

    /** Canonical text of the IPC options (bound into sink identities). */
    String ipcIdentity() {
        return "metadata=" + ipc.metadataVersion.name() + (ipc.write_legacy_ipc_format ? ",legacy" : "");
    }
}
