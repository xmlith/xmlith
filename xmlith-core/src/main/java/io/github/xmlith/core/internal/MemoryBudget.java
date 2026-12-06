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
package io.github.xmlith.core.internal;

/**
 * Engine-managed working-memory reservation for one session.
 *
 * <p><b>Contract.</b> Every engine-owned array, table, stack and scratch buffer reserves its
 * capacity estimate ({@link #bytesOf}) <em>before</em> it is allocated and releases it exactly
 * once when it is dropped. Growth is transactional and includes the transient copy: the new
 * capacity is reserved while the old array is still live, and the old capacity is released only
 * after the copy ({@link #grow}). The reserved total is therefore an upper bound of the managed
 * engine arrays reachable at any instant, including during a resize, and {@link #highWater()}
 * is the peak of that bound.
 *
 * <p><b>Partitions</b>. The limit is shared by the kernel (parser window, names,
 * attributes, namespaces, scratch) and the projection layer (record arenas, slot arrays, lists,
 * value caches, matcher state, conversion scratch). Both draw from the same {@link #used} total, so
 * {@code maxWorkingMemoryBytes} bounds their sum; each partition also keeps its own current and
 * peak usage so kernel, projection and combined high-water are reported separately.
 *
 * <p>Not covered: caller-owned input arrays, user objects, JVM object headers of engine objects
 * other than arrays, GC overhead and process RSS. Those are reported separately (heap, RSS).
 * Not thread-safe (session confined).
 */
public final class MemoryBudget {
    private final long limit;
    private long used;
    private long highWater;
    private long projectionUsed;
    private long projectionHighWater;
    private long kernelHighWater;

    public MemoryBudget(long limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        this.limit = limit;
    }

    /** Kernel partition: attempts to reserve {@code bytes}; returns false (reserving nothing) if the limit would be exceeded. */
    public boolean tryReserve(long bytes) {
        if (!reserve0(bytes)) {
            return false;
        }
        long kernel = used - projectionUsed;
        if (kernel > kernelHighWater) {
            kernelHighWater = kernel;
        }
        return true;
    }

    /** Kernel partition release. */
    public void release(long bytes) {
        if (bytes < 0 || bytes > used - projectionUsed) {
            throw new IllegalStateException("budget released more than reserved");
        }
        used -= bytes;
    }

    /** Projection partition: attempts to reserve {@code bytes} from the shared limit. */
    public boolean tryReserveProjection(long bytes) {
        if (!reserve0(bytes)) {
            return false;
        }
        projectionUsed += bytes;
        if (projectionUsed > projectionHighWater) {
            projectionHighWater = projectionUsed;
        }
        return true;
    }

    /** Projection partition release. */
    public void releaseProjection(long bytes) {
        if (bytes < 0 || bytes > projectionUsed) {
            throw new IllegalStateException("projection budget released more than reserved");
        }
        projectionUsed -= bytes;
        used -= bytes;
    }

    private boolean reserve0(long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("negative reservation");
        }
        if (bytes > limit - used) {
            return false;
        }
        used += bytes;
        if (used > highWater) {
            highWater = used;
        }
        return true;
    }

    /**
     * Grows a reservation from {@code oldBytes} to {@code newBytes} around a copy: reserves the
     * new capacity first (old and new arrays coexist during the copy), runs {@code copy}, then
     * releases the old capacity. Returns false, changing nothing, if the new capacity does not fit.
     */
    public boolean grow(long oldBytes, long newBytes, Runnable copy) {
        if (!tryReserve(newBytes)) {
            return false;
        }
        try {
            copy.run();
        } catch (RuntimeException | Error e) {
            release(newBytes);
            throw e;
        }
        release(oldBytes);
        return true;
    }

    /** Starts a new document in a reused session: no reservation may be outstanding; high-water restarts. */
    public void reset() {
        if (used != 0) {
            throw new IllegalStateException("reservations outstanding at reset: " + used);
        }
        highWater = 0;
        kernelHighWater = 0;
        projectionHighWater = 0;
    }

    public long used() {
        return used;
    }

    /** Combined (kernel + projection) peak. */
    public long highWater() {
        return highWater;
    }

    public long kernelHighWater() {
        return kernelHighWater;
    }

    public long projectionHighWater() {
        return projectionHighWater;
    }

    public long projectionUsed() {
        return projectionUsed;
    }

    public long limit() {
        return limit;
    }

    /** Array accounting estimate: header + payload (computed in long arithmetic; never overflows for int sizes). */
    public static long bytesOf(int elements, int elementSize) {
        return 16L + (long) elements * elementSize;
    }

    /**
     * Next capacity for doubling growth to hold at least {@code need} elements, or -1 if that
     * exceeds the maximum array length. Never overflows.
     */
    public static int nextCapacity(int current, long need, int minimum) {
        long cap = Math.max(Math.max((long) current * 2, need), minimum);
        return cap > MAX_ARRAY ? (need <= MAX_ARRAY ? MAX_ARRAY : -1) : (int) cap;
    }

    /** Thrown by fixed initial reservations that do not fit; converted to a WORKING_MEMORY_LIMIT error by the parser. */
    public static final class Exhausted extends RuntimeException {
        public Exhausted() {
            super("working memory budget exhausted", null, false, false);
        }
    }

    /** Largest array length the engine allocates. */
    public static final int MAX_ARRAY = Integer.MAX_VALUE - 16;
}
