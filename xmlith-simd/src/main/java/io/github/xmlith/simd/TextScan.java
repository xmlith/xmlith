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
package io.github.xmlith.simd;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * Content-text candidate search (bytes &lt; 0x20, &ge; 0x80, '&lt;', '&amp;', '&gt;' - the set of
 * {@code Swar.text} in xmlith-core): first index in [p, lim) that is a candidate, or {@code lim}.
 * {@link #swar} mirrors the core kernel exactly; {@link #vector} is the Vector API variant.
 */
public final class TextScan {
    private TextScan() {
    }

    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    private static final long ONES = 0x0101010101010101L;
    private static final long HIGHS = 0x8080808080808080L;

    private static long eq(long w, long pattern) {
        long x = w ^ pattern;
        return (x - ONES) & ~x & HIGHS;
    }

    private static boolean candidate(byte c) {
        return c < 0x20 || c == '<' || c == '&' || c == '>'; // signed: bytes >= 0x80 are negative
    }

    /** Mirror of the xmlith-core SWAR kernel (Swar.text + exact first-byte check). */
    public static int swar(byte[] b, int p, int lim) {
        for (; p + 8 <= lim; p += 8) {
            long w = (long) LONG.get(b, p);
            long m = (w & HIGHS) | ((w - 0x20 * ONES) & ~w & HIGHS) | eq(w, '<' * ONES) | eq(w, '&' * ONES) | eq(w, '>' * ONES);
            if (m != 0) {
                int q = p + (Long.numberOfTrailingZeros(m) >>> 3);
                if (candidate(b[q])) {
                    return q;
                }
                return swar(b, q + 1, lim); // false positive (never in practice for this mask): continue
            }
        }
        for (; p < lim; p++) {
            if (candidate(b[p])) {
                return p;
            }
        }
        return lim;
    }

    /** Vector API variant (requires jdk.incubator.vector). */
    public static int vector(byte[] b, int p, int lim) {
        return VectorTextScan.scan(b, p, lim);
    }
}
