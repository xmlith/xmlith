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

import io.github.xmlith.XmlLocation;
import io.github.xmlith.query.internal.RunMemory;

/** A growable byte buffer whose growth is reserved in {@link RunMemory} before allocation. */
final class Bytes {
    byte[] a;
    int len;
    private final RunMemory mem;

    Bytes(RunMemory mem, int initial) {
        this.mem = mem;
        mem.reserve(initial, XmlLocation.UNKNOWN);
        this.a = new byte[initial];
    }

    void ensure(int extra, XmlLocation where) {
        long need = (long) len + extra;
        if (need <= a.length) {
            return;
        }
        if (need > Integer.MAX_VALUE - 16) {
            throw new io.github.xmlith.XmlException(io.github.xmlith.XmlErrorCode.QUERY_LIMIT, "buffer above 2 GiB", where);
        }
        int cap = (int) Math.min(Integer.MAX_VALUE - 16L, Math.max(need, (long) a.length * 2));
        int old = a.length;
        mem.reserve(cap, where); // the new capacity while the old array is live
        a = java.util.Arrays.copyOf(a, cap);
        mem.unreserve(old);
    }

    /** A location computed only when an error is raised (the per-event hot path never builds one). */
    interface Here {
        XmlLocation get();
    }

    void append(byte[] b, int off, int n, Here where) {
        if ((long) len + n > a.length) {
            ensure(n, where.get());
        }
        System.arraycopy(b, off, a, len, n);
        len += n;
    }

    void append(byte[] b, int off, int n, XmlLocation where) {
        ensure(n, where);
        System.arraycopy(b, off, a, len, n);
        len += n;
    }
}
