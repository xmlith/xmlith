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
import java.nio.ByteBuffer;

/**
 * Source preparation with encoding detection. UTF-8 input keeps the zero-copy fast path
 * (in-memory arrays are parsed in place; streams are only wrapped to replay the detection head);
 * every other supported encoding is transcoded to UTF-8 strictly. The caller owns closing the
 * returned input on later failures.
 */
public final class Sources {
    private Sources() {
    }

    /** Either an in-memory UTF-8 array ({@code in == null}) or a UTF-8 byte input. */
    public record Prepared(byte[] data, int off, int len, ByteInput in, Encodings.Detected enc) {
    }

    /** In-memory bytes. */
    public static Prepared bytes(byte[] data, int off, int len, long maxInput) throws IOException {
        Encodings.Detected d = Encodings.detect(data, off, Math.min(len, Encodings.HEAD));
        if (!d.transcoded()) {
            return new Prepared(data, off, len, null, d);
        }
        if (len > maxInput) {
            throw new io.github.xmlith.XmlException(io.github.xmlith.XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes",
                    new io.github.xmlith.XmlLocation(maxInput, -1, -1), maxInput, null);
        }
        ByteInput raw = ByteInput.of(ByteBuffer.wrap(data, off, len));
        return new Prepared(null, 0, 0, new TranscodingInput(raw, d.charset(), d.bomLength(), maxInput), d);
    }

    /** An acquired byte input (detection reads only as many bytes as it needs, then replays them). */
    public static Prepared stream(ByteInput in, long maxInput) throws IOException {
        Prefix p = Prefix.read(in);
        Encodings.Detected d = Encodings.detect(p.head, 0, p.len);
        if (!d.transcoded()) {
            return new Prepared(null, 0, 0, p, d);
        }
        return new Prepared(null, 0, 0, new TranscodingInput(p, d.charset(), d.bomLength(), maxInput), d);
    }

    /**
     * Test and conformance support: a streaming parser with an explicit initial window over a raw
     * byte input, with the same encoding detection as {@code XmlEngine.open}.
     */
    public static Parser parser(io.github.xmlith.XmlLimits limits, ByteInput raw, int window) throws IOException {
        Prepared p = stream(raw, limits.maxInputBytes());
        return new Parser(limits, p.in(), window, p.enc());
    }

    /**
     * True when {@code n} head bytes suffice to detect the encoding (at least 4 bytes and, for an ASCII-family XML
     * declaration, its {@code ?>} or {@link Encodings#HEAD} bytes) - the blocking detection's rule, for the feeder.
     */
    public static boolean detectionComplete(byte[] head, int n) {
        return n >= Encodings.HEAD || n >= 4 && !Prefix.needMore(head, n);
    }

    /** Character input. */
    public static Prepared reader(java.io.Reader r, boolean owned, long maxInput) {
        return new Prepared(null, 0, 0, TranscodingInput.reader(r, owned, maxInput), Encodings.Detected.CHARS);
    }

    /** Replays the detection head, then reads the underlying input. */
    static final class Prefix extends ByteInput {
        private final ByteInput in;
        private final byte[] head;
        private final int len;
        private int pos;

        private Prefix(ByteInput in, byte[] head, int len) {
            this.in = in;
            this.head = head;
            this.len = len;
        }

        /** Reads at least 4 bytes (or to EOF) and, for an ASCII-family XML declaration, up to its "?>" (<= HEAD). */
        static Prefix read(ByteInput in) throws IOException {
            byte[] h = new byte[Encodings.HEAD];
            int n = 0;
            while (n < h.length) {
                if (n >= 4 && !needMore(h, n)) {
                    break;
                }
                int r = in.read(h, n, h.length - n);
                if (r < 0) {
                    break;
                }
                n += r;
            }
            return new Prefix(in, h, n);
        }

        static boolean needMore(byte[] h, int n) {
            String x = "<?xml";
            for (int i = 0; i < 5; i++) {
                if (i >= n) {
                    return true; // still a possible "<?xml" prefix
                }
                if (h[i] != x.charAt(i)) {
                    return false; // no ASCII declaration to read (other signatures need only 4 bytes)
                }
            }
            for (int i = 5; i + 1 < n; i++) {
                if (h[i] == '?' && h[i + 1] == '>') {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean decompressing() {
            return in.decompressing();
        }

        @Override
        public int read(byte[] b, int off, int l) throws IOException {
            if (isClosed()) {
                throw new IOException("input closed");
            }
            if (pos < len) {
                int k = Math.min(l, len - pos);
                System.arraycopy(head, pos, b, off, k);
                pos += k;
                return k;
            }
            return in.read(b, off, l);
        }

        @Override
        void doClose() throws IOException {
            in.close();
        }
    }
}
