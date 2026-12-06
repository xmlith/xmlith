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
package io.github.xmlith.query.internal;

import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;

/**
 * Query/transform run memory in the cursor's projection partition: reserve before allocating or growing,
 * released at lease end (completion, failure, close) through the cursor's lease hook, or explicitly. A run over an
 * index uses the index's own budget.
 */
public final class RunMemory {
    private MemoryBudget budget;
    private long reserved;
    private long highWater;

    private RunMemory(MemoryBudget budget) {
        this.budget = budget;
    }

    /** Attaches to {@code c}'s budget and registers the release on its lease-end hook when {@code ownLeaseEnd}. */
    public static RunMemory attach(XmlCursor c, boolean ownLeaseEnd) {
        if (!(c instanceof CursorImpl ci)) {
            return new RunMemory(null);
        }
        RunMemory r = new RunMemory(ci.budget());
        if (ownLeaseEnd) {
            ci.onLeaseEnd(r::release);
        }
        return r;
    }

    public static RunMemory of(MemoryBudget budget) {
        return new RunMemory(budget);
    }

    public void reserve(long bytes, XmlLocation where) {
        if (bytes <= 0) {
            return;
        }
        if (reserved < 0) {
            throw new IllegalStateException("run memory already released");
        }
        if (budget != null && !budget.tryReserveProjection(bytes)) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "query needs " + bytes + " more bytes of working memory (in use: "
                    + budget.used() + ")", where, budget.limit(), null);
        }
        reserved += bytes;
        highWater = Math.max(highWater, reserved);
    }

    public void unreserve(long bytes) {
        if (reserved >= bytes && bytes > 0) {
            if (budget != null) {
                budget.releaseProjection(bytes);
            }
            reserved -= bytes;
        }
    }

    public void release() {
        if (budget != null && reserved > 0) {
            budget.releaseProjection(reserved);
        }
        budget = null;
        reserved = -1;
    }

    public long highWater() {
        return highWater;
    }

    public boolean released() {
        return reserved < 0;
    }
}
