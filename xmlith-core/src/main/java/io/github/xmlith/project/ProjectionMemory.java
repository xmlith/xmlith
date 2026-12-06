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
package io.github.xmlith.project;

import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;

/**
 * Projection partition of the document's shared working-memory budget. Every
 * engine-owned projection structure reserves its estimate here <em>before</em> it is allocated;
 * the partition total is released exactly once when the lease ends (completion, failure, close).
 *
 * <p>Estimates (bytes): arrays {@link MemoryBudget#bytesOf}; an object header {@link #OBJECT};
 * a reference slot {@link #REF}; a String of an n-byte UTF-8 value {@code 40 + 2n} (upper bound
 * for either String coder); a boxed primitive {@link #BOXED}; BigInteger/BigDecimal {@code 96 + n};
 * java.time values {@link #TIME}. Conversion scratch is reserved transiently as {@code 32 + 2n}.
 */
final class ProjectionMemory {
    static final long OBJECT = 16;
    static final int REF = 8;
    static final long BOXED = 24;
    static final long TIME = 128;
    static final long LIST = 24;

    private final CursorImpl cursor;
    private MemoryBudget budget;
    private long reserved;

    ProjectionMemory(CursorImpl cursor) {
        this.cursor = cursor;
        this.budget = cursor.budget();
    }

    /** Reserves {@code bytes} or fails the extraction with WORKING_MEMORY_LIMIT (nothing reserved). */
    void reserve(long bytes) {
        if (budget == null) {
            throw new IllegalStateException("projection memory already released");
        }
        if (!budget.tryReserveProjection(bytes)) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "projection needs " + bytes + " more bytes of working memory"
                    + " (in use: " + budget.used() + ", of which projection " + budget.projectionUsed() + ")",
                    location(), budget.limit(), null);
        }
        reserved += bytes;
    }

    private io.github.xmlith.XmlLocation location() {
        try {
            return cursor.location();
        } catch (IllegalStateException notYet) {
            return io.github.xmlith.XmlLocation.UNKNOWN; // before the first event
        }
    }

    /** Reserves {@code bytes} if it fits; false (nothing reserved) otherwise. For optional structures (caches). */
    boolean tryReserve(long bytes) {
        if (budget == null || !budget.tryReserveProjection(bytes)) {
            return false;
        }
        reserved += bytes;
        return true;
    }

    void release(long bytes) {
        if (budget == null) {
            return; // everything was released at lease end
        }
        if (bytes > reserved) {
            throw new IllegalStateException("projection released more than reserved");
        }
        budget.releaseProjection(bytes);
        reserved -= bytes;
    }

    /** Releases the whole partition (idempotent); later reservations fail. */
    void releaseAll() {
        if (budget != null) {
            budget.releaseProjection(reserved);
            reserved = 0;
            budget = null;
        }
    }

    long reserved() {
        return reserved;
    }

    static long string(int utf8Len) {
        return 40L + 2L * utf8Len;
    }

    static long scratch(int utf8Len) {
        return 32L + 2L * utf8Len;
    }
}
