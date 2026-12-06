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
package io.github.xmlith.pipeline.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;

/** A file channel that digests every byte the parser reads (BATCH: the parsed bytes must be the identified bytes). */
public final class DigestChannel implements ReadableByteChannel {
    private final FileChannel ch;
    private final MessageDigest md;
    private long n;

    public DigestChannel(Path p) throws IOException {
        this.ch = FileChannel.open(p, StandardOpenOption.READ);
        try {
            this.md = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        int start = dst.position();
        int r = ch.read(dst);
        if (r > 0) {
            ByteBuffer d = dst.duplicate();
            d.position(start).limit(start + r);
            md.update(d);
            n += r;
        }
        return r;
    }

    private boolean closedByReader;

    /** Digests the bytes not read by the parser (normally none), closes the file and returns the hex SHA-256. */
    public String finish() throws IOException {
        try {
            ByteBuffer b = ByteBuffer.allocate(1 << 16);
            while (ch.read(b) > 0) {
                b.flip();
                md.update(b);
                b.clear();
            }
            return HexFormat.of().formatHex(md.digest());
        } finally {
            ch.close();
        }
    }

    /** Closes the file without a digest (failure paths). */
    public void release() {
        try {
            ch.close();
        } catch (IOException ignored) {
            // read-only
        }
    }

    public long bytes() {
        return n;
    }

    @Override
    public boolean isOpen() {
        return !closedByReader && ch.isOpen();
    }

    /** The parser's close: the file stays open for {@link #finish()} (which closes it) or {@link #release()}. */
    @Override
    public void close() {
        closedByReader = true;
    }

    /** Full-content SHA-256 of a file (the source identity, computed before a BATCH run). */
    public static String sha256(Path p) throws IOException {
        try (DigestChannel d = new DigestChannel(p)) {
            return d.finish();
        }
    }
}
