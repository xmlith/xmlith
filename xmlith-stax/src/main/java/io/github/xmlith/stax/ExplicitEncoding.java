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
package io.github.xmlith.stax;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import javax.xml.stream.XMLStreamException;
import io.github.xmlith.core.internal.Encodings;

/**
 * {@code createXMLStreamReader(InputStream, encoding)}. The caller's encoding is
 * external encoding information (XML 1.0 Appendix F) and decodes the bytes; the rules are:
 * <ol>
 * <li>it must be an encoding the engine supports for byte input ({@link Encodings#supportedList()});</li>
 * <li>{@code maxInputBytes} limits <em>raw bytes</em> read from the stream (BOM included): a stream with
 *     more bytes fails with INPUT_SIZE_LIMIT, whatever the character count;</li>
 * <li>a byte order mark must agree with it (UTF-8 BOM only for UTF-8, FE FF for UTF-16/UTF-16BE,
 *     FF FE for UTF-16/UTF-16LE) and is removed; UTF-16 without a BOM is an error (as for detected input);</li>
 * <li>decoding is strict: malformed or unmappable bytes are errors;</li>
 * <li>an encoding named in the XML declaration must denote the same charset (UTF-16 is also compatible
 *     with UTF-16BE/LE); a different or unknown name is ENCODING_MISMATCH.</li>
 * </ol>
 * A genuine {@code Reader} source stays character-based: there {@code maxInputBytes} limits characters.
 */
final class ExplicitEncoding {
    private ExplicitEncoding() {
    }

    /** Raised (inside the decoder) when the raw stream exceeds the byte limit. */
    static final class RawLimitExceeded extends IOException {
        final long limit;

        RawLimitExceeded(long limit) {
            super("INPUT_SIZE_LIMIT: the byte stream exceeds maxInputBytes " + limit + " (raw bytes, explicit encoding)");
            this.limit = limit;
        }
    }

    /** Counts raw bytes; reading byte {@code limit + 1} fails. Never reads more than {@code limit + 1} bytes. */
    static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private final long limit;
        private long count;

        LimitedInputStream(InputStream in, long limit) {
            this.in = in;
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (count > limit) {
                throw new RawLimitExceeded(limit);
            }
            int want = (int) Math.min(len, limit + 1 - count);
            int n = in.read(b, off, Math.max(want, 1));
            if (n > 0) {
                count += n;
                if (count > limit) {
                    throw new RawLimitExceeded(limit);
                }
            }
            return n;
        }

        @Override
        public void close() {
            // the caller owns the stream (StAX contract)
        }
    }

    /** The decoding reader and the effective charset (UTF-16 resolved to its byte order by the BOM). */
    record Opened(Reader reader, Charset effective) {
    }

    /** Validated decoding reader over {@code stream}. */
    static Opened open(InputStream stream, String encoding, long maxInputBytes) throws XMLStreamException {
        Charset cs = Encodings.byteCharset(encoding);
        if (cs == null) {
            throw new XMLStreamException("UNSUPPORTED_ENCODING: " + encoding + " (supported: " + Encodings.supportedList() + ")");
        }
        PushbackInputStream in = new PushbackInputStream(new LimitedInputStream(stream, maxInputBytes), 3);
        byte[] head = new byte[3];
        int n;
        try {
            n = 0;
            while (n < 3) {
                int r = in.read(head, n, 3 - n);
                if (r < 0) {
                    break;
                }
                n += r;
            }
        } catch (RawLimitExceeded e) {
            throw new XMLStreamException(e.getMessage(), e);
        } catch (IOException e) {
            throw new XMLStreamException("SOURCE_IO_ERROR: reading the stream failed", e);
        }
        int bom = 0;
        Charset decode = cs;
        boolean utf8Bom = n >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF;
        boolean be = n >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF;
        boolean le = n >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE;
        if (utf8Bom) {
            if (cs != StandardCharsets.UTF_8) {
                throw mismatch("a UTF-8 byte order mark contradicts the explicit encoding " + encoding);
            }
            bom = 3;
        } else if (be || le) {
            boolean ok = cs == StandardCharsets.UTF_16 || cs == (be ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE);
            if (!ok) {
                throw mismatch("a UTF-16" + (be ? "BE" : "LE") + " byte order mark contradicts the explicit encoding " + encoding);
            }
            bom = 2;
            decode = be ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
        } else if (cs == StandardCharsets.UTF_16) {
            throw mismatch("encoding UTF-16 requires a byte order mark");
        }
        if (n > bom) {
            try {
                in.unread(head, bom, n - bom);
            } catch (IOException e) {
                throw new XMLStreamException("SOURCE_IO_ERROR", e);
            }
        }
        return new Opened(new InputStreamReader(in, decode.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)), decode);
    }

    /** Declaration consistency (rule 5); {@code declared} is null when the declaration names no encoding. */
    static void checkDeclared(String explicit, Charset effective, String declared) throws XMLStreamException {
        if (declared == null) {
            return;
        }
        Charset d = Encodings.byteCharset(declared);
        if (d == null) {
            throw mismatch("the declaration names encoding " + declared + ", which is not the explicit encoding " + explicit);
        }
        boolean utf16 = effective == StandardCharsets.UTF_16BE || effective == StandardCharsets.UTF_16LE;
        boolean compatible = d.equals(effective) || (utf16 && d == StandardCharsets.UTF_16);
        if (!compatible) {
            throw mismatch("the declaration names encoding " + declared + " but the explicit encoding is " + explicit);
        }
    }

    private static XMLStreamException mismatch(String msg) {
        return new XMLStreamException("ENCODING_MISMATCH: " + msg);
    }

    /** The raw-limit failure in a cause chain, or null. */
    static RawLimitExceeded rawLimit(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof RawLimitExceeded r) {
                return r;
            }
        }
        return null;
    }
}
