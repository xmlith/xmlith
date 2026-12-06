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
package io.github.xmlith;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Description of a byte input. Sources are inert descriptors; the engine opens them.
 *
 * <p><b>Ownership:</b> a {@link Bytes} or {@link Buffer} source is borrowed: the caller must
 * not modify the bytes while a cursor uses them. A {@link PathSource} is opened and closed by
 * the cursor. For {@link Stream} and {@link Channel} the {@code closeWithCursor} flag states
 * whether closing the cursor closes the stream or channel. If opening fails for any reason, a
 * path's channel and a stream or channel handed over with {@code closeWithCursor} are closed
 * exactly once; borrowed streams and channels are never closed.
 *
 * <p><b>Encodings</b>: byte sources are detected per XML 1.0 Appendix F - UTF-8, UTF-16 (with
 * BOM, or UTF-16LE/BE declared), and documented ASCII-compatible single-byte charsets; others are
 * rejected. A {@link ReaderSource} supplies characters: the declaration's encoding is then
 * informational, byte offsets in locations are unavailable (-1), and {@code maxInputBytes} limits
 * characters. For every transcoded input the original byte offset is unavailable except in
 * encoding errors.
 */
public sealed interface XmlSource {

    /** Optional caller-supplied identifier used in diagnostics; never a payload. */
    String systemId();

    static XmlSource bytes(byte[] data) {
        return new Bytes(data, 0, data.length, null);
    }

    static XmlSource bytes(byte[] data, int offset, int length) {
        Objects.checkFromIndexSize(offset, length, data.length);
        return new Bytes(data, offset, length, null);
    }

    /** Reads the remaining bytes of {@code buffer} without changing its position. */
    static XmlSource byteBuffer(ByteBuffer buffer) {
        return new Buffer(buffer.duplicate().asReadOnlyBuffer(), null);
    }

    static XmlSource path(Path path) {
        return new PathSource(Objects.requireNonNull(path, "path"), null);
    }

    static XmlSource inputStream(InputStream in, boolean closeWithCursor) {
        return new Stream(Objects.requireNonNull(in, "in"), closeWithCursor, null);
    }

    static XmlSource channel(ReadableByteChannel channel, boolean closeWithCursor) {
        return new Channel(Objects.requireNonNull(channel, "channel"), closeWithCursor, null);
    }

    /** Character input; unpaired surrogates are errors. */
    static XmlSource reader(java.io.Reader reader, boolean closeWithCursor) {
        return new ReaderSource(Objects.requireNonNull(reader, "reader"), closeWithCursor, null);
    }

    /**
     * Gzip-compressed XML (RFC 1952; concatenated members allowed), decompressed strictly with the JDK
     * {@code Inflater} under {@code limits}: truncated, corrupt or trailing-garbage input fails with
     * COMPRESSED_INPUT_INVALID, exceeded bounds with COMPRESSED_INPUT_LIMIT. The compressed source is a byte source
     * (bytes, buffer, path, stream or channel). Counters are available from {@link Gzip#stats()}.
     */
    static Gzip gzip(XmlSource compressed, GzipLimits limits) {
        Objects.requireNonNull(compressed, "compressed");
        Objects.requireNonNull(limits, "limits");
        if (compressed instanceof ReaderSource || compressed instanceof Gzip) {
            throw new IllegalArgumentException("a gzip source wraps a byte source");
        }
        return new Gzip(compressed, limits, new GzipStats(), compressed.systemId());
    }

    record Gzip(XmlSource compressed, GzipLimits limits, GzipStats stats, String systemId) implements XmlSource {
        public Gzip {
            Objects.requireNonNull(compressed, "compressed");
            Objects.requireNonNull(limits, "limits");
            Objects.requireNonNull(stats, "stats");
        }
    }

    record Bytes(byte[] data, int offset, int length, String systemId) implements XmlSource {
        public Bytes {
            Objects.requireNonNull(data, "data");
            Objects.checkFromIndexSize(offset, length, data.length);
        }
    }

    record Buffer(ByteBuffer buffer, String systemId) implements XmlSource {
        public Buffer {
            Objects.requireNonNull(buffer, "buffer");
        }
    }

    record PathSource(Path path, String systemId) implements XmlSource {
    }

    record Stream(InputStream in, boolean closeWithCursor, String systemId) implements XmlSource {
    }

    record Channel(ReadableByteChannel channel, boolean closeWithCursor, String systemId) implements XmlSource {
    }

    record ReaderSource(java.io.Reader reader, boolean closeWithCursor, String systemId) implements XmlSource {
    }
}
