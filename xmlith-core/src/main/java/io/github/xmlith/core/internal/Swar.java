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

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * Word-at-a-time (SIMD-within-a-register) candidate detection over 8 bytes, using the standard bounds-checked
 * byte-array view {@link VarHandle} (no Unsafe, no incubator modules).
 *
 * <p>Every mask flags at least the bytes of interest; the lowest flagged byte is exact (borrow-based tests can only
 * produce false positives above a true positive). Callers locate the first flagged byte with
 * {@link #firstIndex(long)} and let the grammar decide what it is: masks are hints, never grammar.
 */
public final class Swar {
    private Swar() {
    }

    static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    static final long ONES = 0x0101010101010101L;
    static final long HIGHS = 0x8080808080808080L;

    static final long LT = '<' * ONES;
    static final long GT = '>' * ONES;
    static final long AMP = '&' * ONES;
    static final long CR = '\r' * ONES;
    static final long DQ = '"' * ONES;
    static final long SQ = '\'' * ONES;
    static final long RB = ']' * ONES;
    static final long DASH = '-' * ONES;
    static final long QM = '?' * ONES;

    static long word(byte[] b, int p) {
        return (long) LONG.get(b, p);
    }

    /** Flags bytes equal to the byte replicated in {@code pattern}. */
    static long eq(long w, long pattern) {
        long x = w ^ pattern;
        return (x - ONES) & ~x & HIGHS;
    }

    /** Flags bytes below {@code n} (n <= 0x80); bytes >= 0x80 are never flagged by this test. */
    static long below(long w, int n) {
        return (w - n * ONES) & ~w & HIGHS;
    }

    /** Index (0..7) of the lowest flagged byte of a non-zero mask. */
    static int firstIndex(long mask) {
        return Long.numberOfTrailingZeros(mask) >>> 3;
    }

    /** Content text candidates: '<', '&', '>', controls (incl. TAB/LF/CR), bytes >= 0x80. */
    static long text(long w) {
        return (w & HIGHS) | below(w, 0x20) | eq(w, LT) | eq(w, AMP) | eq(w, GT);
    }

    /** Attribute value candidates: quotes, '<', '&', controls, bytes >= 0x80. */
    static long attr(long w) {
        return (w & HIGHS) | below(w, 0x20) | eq(w, DQ) | eq(w, SQ) | eq(w, LT) | eq(w, AMP);
    }

    /** Raw section candidates: controls, bytes >= 0x80 and the section terminator lead byte. */
    static long raw(long w, long terminator) {
        return (w & HIGHS) | below(w, 0x20) | eq(w, terminator);
    }
}
