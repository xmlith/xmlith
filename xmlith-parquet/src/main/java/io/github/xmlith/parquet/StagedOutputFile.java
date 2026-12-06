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
package io.github.xmlith.parquet;

import dev.hardwood.AbstractOutputFile;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * Hardwood {@code OutputFile} over an Xmlith staging stream ({@code Stage.stagedFile(...).stream()}): the writer
 * appends the Parquet bytes front to back into Xmlith's private staging file. Its {@code close()} (called by the
 * writer once the footer is written) only flushes: <b>publication stays with Xmlith</b> ({@code Stage.commit}: fsync,
 * no-clobber hard link, directory fsync) and its {@code discard()} leaves removal of the staging file to
 * {@code Stage.discard}. Every write is checked against the part byte limit before it reaches the stream.
 */
final class StagedOutputFile extends AbstractOutputFile {
    private final OutputStream out;
    private final long maxBytes;
    private byte[] copy;
    private long written;

    /** The part byte limit was reached ({@code OUTPUT_SIZE_LIMIT}); an IOException so the writer fails cleanly. */
    static final class LimitReached extends IOException {
        private static final long serialVersionUID = 1L;

        LimitReached(String m) {
            super(m);
        }
    }

    StagedOutputFile(String destination, OutputStream out, long maxBytes) {
        super(destination);
        this.out = out;
        this.maxBytes = maxBytes;
    }

    @Override
    protected void doWrite(ByteBuffer data) throws IOException {
        int n = data.remaining();
        if (written + n > maxBytes) {
            throw new LimitReached("the Parquet file would exceed maxPartBytes (" + maxBytes + " bytes)");
        }
        if (data.hasArray()) {
            out.write(data.array(), data.arrayOffset() + data.position(), n);
            data.position(data.limit());
        } else {
            // a direct or read-only buffer: copied through one bounded scratch array (64 KiB)
            if (copy == null) {
                copy = new byte[1 << 16];
            }
            while (data.hasRemaining()) {
                int k = Math.min(copy.length, data.remaining());
                data.get(copy, 0, k);
                out.write(copy, 0, k);
            }
        }
        written += n;
    }

    @Override
    protected void doClose() throws IOException {
        out.flush(); // the footer is in staging; Xmlith publishes it in commit
    }

    long written() {
        return written;
    }
}
