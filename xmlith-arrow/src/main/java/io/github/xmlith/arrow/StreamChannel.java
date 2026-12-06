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
package io.github.xmlith.arrow;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.WritableByteChannel;

/**
 * Channel adapter over a staging or caller stream for the Arrow IPC writers. {@link #close()} never closes the stream:
 * the stage publishes (flush, fsync, link) after the writer is done, and a caller's stream belongs to the caller.
 * Direct buffers (Arrow record batch bodies) are copied through one reused 64 KiB heap buffer.
 */
final class StreamChannel implements WritableByteChannel {
    private final OutputStream out;
    private byte[] copy;
    private boolean open = true;

    StreamChannel(OutputStream out) {
        this.out = out;
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        if (!open) {
            throw new ClosedChannelException();
        }
        int n = src.remaining();
        if (src.hasArray()) {
            out.write(src.array(), src.arrayOffset() + src.position(), n);
            src.position(src.limit());
            return n;
        }
        if (copy == null) {
            copy = new byte[1 << 16];
        }
        while (src.hasRemaining()) {
            int k = Math.min(copy.length, src.remaining());
            src.get(copy, 0, k);
            out.write(copy, 0, k);
        }
        return n;
    }

    void flush() throws IOException {
        out.flush();
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() {
        open = false; // the underlying stream stays open (see class comment)
    }
}
