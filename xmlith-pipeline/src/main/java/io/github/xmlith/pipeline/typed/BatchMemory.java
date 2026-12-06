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

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/**
 * Memory accounting of a typed-batch run: the native builder's column buffers and the adapter's accounted
 * buffers (for example the Arrow allocator limit, carved out with {@link #reserve}) draw from one limit. Every
 * buffer is reserved before it is allocated, growth reserves the new capacity while the old one is live (transient
 * copy included), and every reservation is released exactly once. Not covered: third-party internal allocations the
 * adapter cannot observe (reported separately), JVM object headers, GC overhead and RSS. Thread-safe.
 */
public final class BatchMemory {
    private final long limit;
    private long used;
    private long highWater;

    public BatchMemory(long limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        this.limit = limit;
    }

    /** Reserves {@code bytes} or throws WORKING_MEMORY_LIMIT (reserving nothing). */
    public synchronized void reserve(long bytes, String what) {
        if (bytes < 0) {
            throw new IllegalArgumentException("negative reservation");
        }
        if (bytes > limit - used) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "typed batch memory limit " + limit + " bytes exceeded by " + what + " ("
                    + bytes + " bytes requested, " + used + " in use)", XmlLocation.UNKNOWN, limit, null);
        }
        used += bytes;
        highWater = Math.max(highWater, used);
    }

    public synchronized void release(long bytes) {
        if (bytes < 0 || bytes > used) {
            throw new IllegalStateException("released more than reserved");
        }
        used -= bytes;
    }

    public long limit() {
        return limit;
    }

    public synchronized long used() {
        return used;
    }

    public synchronized long highWater() {
        return highWater;
    }
}
