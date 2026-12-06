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
package io.github.xmlith.testkit;

import java.io.InputStream;

/**
 * Delivers bytes in caller-defined chunk sizes (cycled), to exercise every buffer boundary.
 * A chunk size of 0 is skipped (zero-length reads are not produced: InputStream.read must
 * block until at least one byte is available).
 */
public final class ChunkedInputStream extends InputStream {
    private final byte[] data;
    private final int[] chunks;
    private int pos;
    private int k;
    private boolean closed;
    private int closeCount;

    public ChunkedInputStream(byte[] data, int... chunks) {
        this.data = data;
        this.chunks = chunks;
    }

    @Override
    public int read() {
        return pos < data.length ? data[pos++] & 0xFF : -1;
    }

    @Override
    public int read(byte[] b, int off, int len) {
        if (pos >= data.length) {
            return -1;
        }
        int c = Math.max(1, chunks[k++ % chunks.length]);
        int n = Math.min(Math.min(c, len), data.length - pos);
        System.arraycopy(data, pos, b, off, n);
        pos += n;
        return n;
    }

    @Override
    public void close() {
        closed = true;
        closeCount++;
    }

    /** Number of times {@link #close()} was called. */
    public int closeCount() {
        return closeCount;
    }

    public boolean isClosed() {
        return closed;
    }
}
