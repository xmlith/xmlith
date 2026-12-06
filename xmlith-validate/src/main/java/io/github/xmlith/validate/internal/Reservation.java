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
package io.github.xmlith.validate.internal;

import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;

/**
 * Validation working memory in the cursor's projection partition. Reserve before allocating; released at
 * lease end (registered here for validation-only runs, or forwarded by the binding reader's tap for fused runs).
 */
public final class Reservation {
    private MemoryBudget budget;
    private long reserved;

    private Reservation(MemoryBudget budget) {
        this.budget = budget;
    }

    /** Attaches to {@code c}'s budget; {@code ownLeaseEnd}: register the release on the cursor's single lease-end hook. */
    /** A reservation in an explicit budget (parallel worker partition). */
    public static Reservation of(MemoryBudget budget) {
        return new Reservation(budget);
    }

    public static Reservation attach(XmlCursor c, boolean ownLeaseEnd) {
        if (!(c instanceof CursorImpl ci)) {
            return new Reservation(null);
        }
        Reservation r = new Reservation(ci.budget());
        if (ownLeaseEnd) {
            ci.onLeaseEnd(r::release);
        }
        return r;
    }

    public void reserve(long bytes, XmlLocation where) {
        if (budget == null) {
            if (reserved < 0) {
                throw new IllegalStateException("validation memory already released");
            }
            return;
        }
        if (!budget.tryReserveProjection(bytes)) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "validation needs " + bytes + " more bytes of working memory (in use: "
                    + budget.used() + ")", where, budget.limit(), null);
        }
        reserved += bytes;
    }

    public void release() {
        if (budget != null) {
            budget.releaseProjection(reserved);
            budget = null;
        }
        reserved = -1;
    }

    public long reserved() {
        return reserved;
    }

    public boolean released() {
        return reserved < 0;
    }
}
