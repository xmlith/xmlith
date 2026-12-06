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
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import io.github.xmlith.XmlErrorCode;

/**
 * Strict transcoding of a non-UTF-8 byte source or a {@link Reader} into UTF-8 for the single
 * semantic core. Byte input is decoded with a {@link CharsetDecoder} that REPORTs
 * malformed and unmappable input (UTF-16: unpaired surrogates and an odd final byte are errors);
 * character input is checked for unpaired surrogates. Errors carry the offset in the original input.
 * The raw input is bounded by {@code maxInput}. Buffers are fixed ({@link #BUFFER_BYTES}, reserved by
 * the parser in the session budget).
 */
public final class TranscodingInput extends ByteInput {
    static final int RAW = 8192;
    static final int CHARS = 4096;
    /** Accounting estimate of this input's buffers. */
    public static final long BUFFER_BYTES = MemoryBudget.bytesOf(RAW, 1) + MemoryBudget.bytesOf(CHARS, 2) + 256;

    private final ByteInput raw;
    private final Reader reader;
    private final CharsetDecoder dec;
    private final ByteBuffer in;
    private final CharBuffer chars;
    private final long maxInput;
    private long rawBase;          // original offset of in[0]
    private long consumed;         // raw bytes (or chars) read from the source
    private boolean rawEof;
    private boolean flushed;
    private int pendingHigh = -1;  // high surrogate waiting for its low surrogate
    private long pendingHighAt;     // original char offset of that high surrogate (Reader input)
    /** Push mode (feeder): a raw read of 0 means "no bytes yet", and read() then returns 0, not -1. */
    private boolean starved;

    /** Push-mode transcoder over a raw input that returns 0 when it has no bytes yet. */
    public static TranscodingInput push(ByteInput raw, Charset cs, int skip, long maxInput) throws IOException {
        return new TranscodingInput(raw, cs, skip, maxInput);
    }

    /** Byte source in {@code cs}; {@code skip} BOM bytes are dropped first (they count in offsets). */
    TranscodingInput(ByteInput raw, Charset cs, int skip, long maxInput) throws IOException {
        this.raw = raw;
        this.reader = null;
        this.dec = cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        this.in = ByteBuffer.allocate(RAW);
        this.in.flip();
        this.chars = CharBuffer.allocate(CHARS);
        this.chars.flip();
        this.maxInput = maxInput;
        while (skip > 0) {
            fill();
            int n = Math.min(skip, in.remaining());
            if (n == 0 && (rawEof || starved)) {
                break;
            }
            in.position(in.position() + n);
            skip -= n;
        }
    }

    /** Character source. */
    TranscodingInput(Reader reader, long maxInput) {
        this.raw = null;
        this.reader = reader;
        this.dec = null;
        this.in = null;
        this.chars = CharBuffer.allocate(CHARS);
        this.chars.flip();
        this.maxInput = maxInput;
    }

    private void fill() throws IOException {
        if (rawEof) {
            return;
        }
        int keep = in.remaining();
        rawBase += in.position();
        in.compact();
        int room = in.remaining();
        int n = raw.read(in.array(), in.position(), room);
        if (n < 0) {
            rawEof = true;
        } else if (n == 0) {
            starved = true;
        } else {
            in.position(in.position() + n);
            consumed += n;
            if (consumed > maxInput) {
                throw new InputFailure(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", maxInput, maxInput);
            }
        }
        in.flip();
        assert in.remaining() >= keep;
    }

    /**
     * A decoder error found after characters of the same decode call: those characters are
     * delivered first and the error is raised on the next refill (document order).
     */
    private InputFailure decodeError;

    /** Returns true if characters decoded before the failure are available (the failure is then deferred). */
    private boolean defer(InputFailure f) throws InputFailure {
        if (chars.position() > 0) {
            decodeError = f;
            return true;
        }
        throw f;
    }

    /** Refills {@link #chars} (compacting); returns false at end of input with no chars left. */
    private boolean moreChars() throws IOException {
        chars.compact();
        if (decodeError != null) {
            InputFailure f = decodeError;
            decodeError = null;
            flushed = true; // terminal: never decode past the error
            throw f;
        }
        try {
            if (reader != null) {
                int n = reader.read(chars);
                if (n < 0) {
                    return chars.flip().hasRemaining();
                }
                consumed += n;
                if (consumed > maxInput) {
                    throw new InputFailure(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", maxInput, maxInput);
                }
                return true;
            }
            if (flushed) {
                return chars.position() > 0;
            }
            for (;;) {
                CoderResult r = dec.decode(in, chars, rawEof);
                if (r.isError()) {
                    return defer(new InputFailure(XmlErrorCode.INVALID_ENCODED_CHARACTER,
                            (r.isMalformed() ? "malformed " : "unmappable ") + dec.charset().name() + " input", rawBase + in.position(), -1));
                }
                if (chars.position() > 0 && (r.isOverflow() || !rawEof)) {
                    return true;
                }
                if (rawEof) {
                    if (!flushed) {
                        CoderResult f = dec.flush(chars);
                        flushed = true;
                        if (f.isError()) {
                            return defer(new InputFailure(XmlErrorCode.INVALID_ENCODED_CHARACTER, "truncated " + dec.charset().name()
                                    + " input", rawBase + in.position(), -1));
                        }
                    }
                    return chars.position() > 0;
                }
                fill();
                if (starved) {
                    return chars.position() > 0;
                }
            }
        } finally {
            chars.flip();
        }
    }

    // UTF-8 bytes of one code point that did not fit the caller's buffer
    private final byte[] pend = new byte[4];
    private int pendPos;
    private int pendLen;

    /** A decoding failure found after some output was produced: reported on the next read (document order). */
    private InputFailure deferred;

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (deferred != null) {
            InputFailure f = deferred;
            deferred = null;
            throw f;
        }
        try {
            return read0(b, off, len);
        } catch (Deferred d) {
            deferred = d.failure;
            return d.produced;
        }
    }

    /** Carries already-produced output past a failure. */
    private static final class Deferred extends RuntimeException {
        final InputFailure failure;
        final int produced;

        Deferred(InputFailure failure, int produced) {
            super(null, null, false, false);
            this.failure = failure;
            this.produced = produced;
        }
    }

    private int read0(byte[] b, int off, int len) throws IOException {
        int o = off;
        int end = off + len;
        while (pendPos < pendLen && o < end) {
            b[o++] = pend[pendPos++];
        }
        while (o < end) {
            if (!chars.hasRemaining()) {
                boolean more;
                try {
                    more = moreChars();
                } catch (InputFailure f) {
                    if (o > off) {
                        throw new Deferred(f, o - off);
                    }
                    throw f;
                }
                if (!more) {
                    break;
                }
            }
            while (chars.hasRemaining() && o < end) {
                char c = chars.get();
                if (c < 0x80 && pendingHigh < 0) {
                    b[o++] = (byte) c;
                } else if (o + 4 <= end) {
                    try {
                        o = encode(c, b, o);
                    } catch (InputFailure f) {
                        if (o > off) {
                            throw new Deferred(f, o - off);
                        }
                        throw f;
                    }
                } else {
                    pendLen = encode(c, pend, 0);
                    pendPos = 0;
                    while (pendPos < pendLen && o < end) {
                        b[o++] = pend[pendPos++];
                    }
                }
            }
        }
        if (o == off && starved) {
            starved = false;
            return 0; // push mode: nothing decodable yet
        }
        starved = false;
        if (o == off) {
            if (pendingHigh >= 0) {
                throw new InputFailure(XmlErrorCode.INVALID_ENCODED_CHARACTER, "unpaired high surrogate at end of input",
                        reader != null ? pendingHighAt : -1, -1);
            }
            return -1;
        }
        return o - off;
    }

    /** Original offset (chars) of the char just taken from {@link #chars}; -1 for byte input. */
    private long charAt() {
        return reader != null ? consumed - chars.remaining() - 1 : -1;
    }

    private int encode(char c, byte[] b, int o) throws IOException {
        if (pendingHigh >= 0) {
            if (!Character.isLowSurrogate(c)) {
                throw surrogate(reader != null ? pendingHighAt : -1);
            }
            int cp = Character.toCodePoint((char) pendingHigh, c);
            pendingHigh = -1;
            return Utf8.encode(cp, b, o);
        }
        if (Character.isHighSurrogate(c)) {
            pendingHigh = c;
            pendingHighAt = charAt();
            return o;
        }
        if (Character.isLowSurrogate(c)) {
            throw surrogate(charAt());
        }
        return Utf8.encode(c, b, o);
    }

    private InputFailure surrogate(long at) {
        return new InputFailure(XmlErrorCode.INVALID_ENCODED_CHARACTER, "unpaired surrogate", at, -1);
    }

    @Override
    public boolean decompressing() {
        return raw != null && raw.decompressing();
    }

    @Override
    void doClose() throws IOException {
        if (raw != null) {
            raw.close();
        } else if (ownsReader) {
            reader.close();
        }
    }

    private boolean ownsReader;

    static TranscodingInput reader(Reader r, boolean owned, long maxInput) {
        TranscodingInput t = new TranscodingInput(r, maxInput);
        t.ownsReader = owned;
        return t;
    }
}
