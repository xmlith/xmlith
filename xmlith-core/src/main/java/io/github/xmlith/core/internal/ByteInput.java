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

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.SelectableChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Blocking byte producer behind the parser's sliding window. Implementations never read the
 * whole source at once; {@link #read} returns at least one byte or -1 at end of input.
 */
public abstract class ByteInput implements AutoCloseable {
    private boolean closed;

    /** Reads up to {@code len} bytes; returns the count (> 0) or -1 at end of input. */
    public abstract int read(byte[] b, int off, int len) throws IOException;

    /** True when this input (or the input it wraps) decompresses (its buffers are reserved by the parser). */
    public boolean decompressing() {
        return false;
    }

    /** Closes the underlying source if it is owned; a no-op for borrowed sources. Idempotent: the source is closed at most once. */
    @Override
    public final void close() throws IOException {
        if (!closed) {
            closed = true;
            doClose();
        }
    }

    abstract void doClose() throws IOException;

    /** True once {@link #close()} was called. */
    final boolean isClosed() {
        return closed;
    }

    /** Maximum consecutive zero-length reads tolerated from a blocking source before failing. */
    static final int MAX_ZERO_READS = 16;

    public static ByteInput of(InputStream in, boolean owned) {
        return new ByteInput() {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                for (int zeros = 0; ; zeros++) {
                    int n = in.read(b, off, len);
                    if (n != 0) {
                        return n;
                    }
                    if (zeros >= MAX_ZERO_READS) {
                        throw new IOException("input stream repeatedly returned 0 bytes");
                    }
                    Thread.yield();
                }
            }

            @Override
            void doClose() throws IOException {
                if (owned) {
                    in.close();
                }
            }
        };
    }

    public static ByteInput of(ReadableByteChannel ch, boolean owned) throws IOException {
        if (ch instanceof SelectableChannel sc && !sc.isBlocking()) {
            IOException x = new IOException("non-blocking channels are not supported by the blocking cursor");
            if (owned) {
                try {
                    ch.close();
                } catch (IOException e) {
                    x.addSuppressed(e);
                }
            }
            throw x;
        }
        return new ByteInput() {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                ByteBuffer bb = ByteBuffer.wrap(b, off, len);
                for (int zeros = 0; ; zeros++) {
                    int n = ch.read(bb);
                    if (n != 0) {
                        return n;
                    }
                    if (zeros >= MAX_ZERO_READS) {
                        throw new IOException("channel repeatedly returned 0 bytes");
                    }
                    Thread.yield();
                }
            }

            @Override
            void doClose() throws IOException {
                if (owned) {
                    ch.close();
                }
            }
        };
    }

    public static ByteInput of(Path path) throws IOException {
        return of(FileChannel.open(path, StandardOpenOption.READ), true);
    }

    /** Reads from the remaining bytes of a (read-only view of a) buffer; never changes the caller's buffer. */
    public static ByteInput of(ByteBuffer src) {
        ByteBuffer view = src.duplicate();
        return new ByteInput() {
            @Override
            public int read(byte[] b, int off, int len) {
                int n = Math.min(len, view.remaining());
                if (n == 0) {
                    return -1;
                }
                view.get(b, off, n);
                return n;
            }

            @Override
            void doClose() {
            }
        };
    }
}
