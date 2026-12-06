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
package io.github.xmlith.bench;

import java.io.OutputStream;
import java.util.Arrays;

/** Reusable growable in-memory output (P2 write workloads): reset per operation, never shrinks. Single-threaded. */
public final class ByteSink extends OutputStream {
    private byte[] buf;
    private int n;

    public ByteSink(int initial) {
        buf = new byte[initial];
    }

    public ByteSink reset() {
        n = 0;
        return this;
    }

    @Override
    public void write(int b) {
        if (n == buf.length) {
            buf = Arrays.copyOf(buf, buf.length * 2);
        }
        buf[n++] = (byte) b;
    }

    @Override
    public void write(byte[] b, int off, int len) {
        if (n + len > buf.length) {
            buf = Arrays.copyOf(buf, Math.max(buf.length * 2, n + len));
        }
        System.arraycopy(b, off, buf, n, len);
        n += len;
    }

    public int size() {
        return n;
    }

    public byte[] toByteArray() {
        return Arrays.copyOf(buf, n);
    }
}
