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
package io.github.xmlith.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Encodings;
import io.github.xmlith.core.internal.InputFailure;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.core.internal.PushInput;
import io.github.xmlith.core.internal.Sources;
import io.github.xmlith.core.internal.TranscodingInput;

/**
 * Nonblocking XML parser: the caller pushes chunks and polls events; no thread is created and no call
 * blocks. Same grammar, limits, values, locations and errors as {@link XmlEngine#open} over the concatenated bytes,
 * for every chunking.
 *
 * <pre>{@code
 * try (AsyncXmlFeeder f = engine.openAsync()) {
 *     for (;;) {
 *         switch (f.poll()) {
 *             case EVENT -> handle(f.cursor());            // accessors of the current event
 *             case NEED_INPUT -> {
 *                 int n = channel.read(buf);              // the caller's own (nonblocking) I/O
 *                 if (n < 0) f.endOfInput(); else { buf.flip(); f.feed(buf); buf.compact(); }
 *             }
 *             case END -> { return; }
 *             case ERROR -> throw f.failure();
 *         }
 *     }
 * }
 * }</pre>
 *
 * <ul>
 * <li><b>Chunk ownership: copy.</b> {@code feed} copies the bytes it accepts before returning; the caller keeps and
 * may reuse its buffer at once. It returns the number of bytes accepted (possibly fewer than offered: feed the rest
 * after polling).</li>
 * <li><b>Backpressure.</b> {@code feed} is allowed only while {@link #needsInput()} is true. Buffered bytes stay at
 * most max(initial window, 2 × the largest token), within the working-memory budget.</li>
 * <li><b>Linear work.</b> A token split across chunks is rescanned from its start only after enough new bytes arrived
 * (doubling, or 1/8 growth containing {@code <} or {@code >}); total rescanning is at most ~9 × the token length.</li>
 * <li>An empty chunk is not end of input: call {@link #endOfInput()}. {@link #cancel()} makes the next poll an
 * {@code ERROR} with {@code CANCELLED}.</li>
 * <li>Single-threaded: one thread at a time (callers may hand the feeder between threads with their own
 * happens-before). The cursor's views are valid until the next {@code poll}; {@code cursor().next()} is
 * unsupported.</li>
 * </ul>
 */
public final class AsyncXmlFeeder implements AutoCloseable {
    /** Result of {@link #poll()}. */
    public enum Status {
        /** A new event is current ({@code cursor().event()}). */
        EVENT,
        /** Feed more bytes (or call {@link #endOfInput()}), then poll again. */
        NEED_INPUT,
        /** END_DOCUMENT is current; the document is complete and well-formed. */
        END,
        /** Terminal failure ({@link #failure()}). */
        ERROR
    }

    /** Transcoded inputs: raw queue and UTF-8 staging sizes (fixed, reserved). */
    private static final int RAW_QUEUE = 16 * 1024;
    private static final int UTF8_STAGE = 8 * 1024;

    private final XmlLimits limits;
    // detection phase
    private byte[] head = new byte[Encodings.HEAD];
    private int headLen;
    private boolean ended;
    // parsing phase
    private Parser parser;
    private CursorImpl cursor;
    private TranscodingInput transcoder;
    private PushInput raw;
    private byte[] stage;
    private int stagePos;
    private int stageLen;
    private boolean transcoderDone;
    // retry policy
    private boolean waiting = true;
    private long attempt;
    private long grown;
    private boolean terminator;
    private long scannedTo;
    // terminal
    private Status terminal;
    private XmlException failure;
    private boolean cancelled;
    private boolean closed;

    AsyncXmlFeeder(XmlLimits limits) {
        this.limits = limits;
    }

    /** True when the feeder needs bytes (or {@link #endOfInput()}) before {@link #poll()} can make progress. */
    public boolean needsInput() {
        return terminal == null && !closed && !cancelled && !ended && waiting && !ready();
    }

    private boolean ready() {
        if (ended) {
            return true;
        }
        if (parser == null) {
            return false;
        }
        long a = attempt;
        return grown >= Math.max(1, a) || terminator && grown >= Math.max(1, a >> 3);
    }

    /** Copies up to {@code len} bytes of {@code b}; returns the number accepted. */
    public int feed(byte[] b, int off, int len) {
        Objects.checkFromIndexSize(off, len, b.length);
        if (!needsInput()) {
            throw new IllegalStateException(closed ? "feeder closed" : ended ? "feed() after endOfInput()"
                    : terminal != null ? "feeder terminated" : "feed() while the feeder does not need input: poll() first");
        }
        if (len == 0) {
            return 0;
        }
        try {
            if (parser == null) {
                int n = Math.min(len, head.length - headLen);
                System.arraycopy(b, off, head, headLen, n);
                headLen += n;
                if (Sources.detectionComplete(head, headLen)) {
                    start();
                }
                return n;
            }
            if (transcoder == null) {
                int n = parser.feed(b, off, len);
                if (n == 0) {
                    grown = Long.MAX_VALUE; // the input limit was reached: the next poll reports it
                }
                note(n);
                return n;
            }
            int n = raw.offer(b, off, len);
            pump();
            return n;
        } catch (XmlException e) {
            fail(e);
            return 0;
        }
    }

    /** Consumes bytes from {@code b}'s position (advancing it); returns the number accepted. */
    public int feed(ByteBuffer b) {
        if (b.hasArray()) {
            int n = feed(b.array(), b.arrayOffset() + b.position(), b.remaining());
            b.position(b.position() + n);
            return n;
        }
        byte[] tmp = new byte[Math.min(b.remaining(), 64 * 1024)];
        ByteBuffer d = b.duplicate();
        d.get(tmp);
        int n = feed(tmp, 0, tmp.length);
        b.position(b.position() + n);
        return n;
    }

    /** Declares the end of input (distinct from an empty chunk). Idempotent. */
    public void endOfInput() {
        if (closed || ended) {
            return;
        }
        ended = true;
        try {
            if (parser == null) {
                start();
            }
            if (transcoder != null) {
                raw.end();
                pump();
            } else {
                parser.endOfInput();
            }
        } catch (XmlException e) {
            fail(e);
        }
    }

    /** Detects the encoding from the head bytes and starts the parser (the head is fed first). */
    private void start() {
        Encodings.Detected d = Encodings.detect(head, 0, headLen);
        if (d.family() == Encodings.Family.CHARS) {
            throw new XmlException(XmlErrorCode.UNSUPPORTED_ENCODING, "character input has no feeder", XmlLocation.UNKNOWN);
        }
        if (!d.transcoded()) {
            parser = Parser.async(limits, d, 0);
            cursor = new CursorImpl(parser);
            cursor.asyncMode();
            int n = parser.feed(head, 0, headLen);
            if (n < headLen) {
                stage = head; // the window is smaller than the head (tiny budget): the rest is fed on later polls
                stagePos = n;
                stageLen = headLen;
            } else {
                head = null;
            }
            note(n);
        } else {
            long extra = MemoryBudget.bytesOf(RAW_QUEUE, 1) + MemoryBudget.bytesOf(UTF8_STAGE, 1) + TranscodingInput.BUFFER_BYTES;
            parser = Parser.async(limits, d, extra);
            cursor = new CursorImpl(parser);
            cursor.asyncMode();
            raw = new PushInput(Math.max(RAW_QUEUE, headLen));
            raw.offer(head, 0, headLen);
            head = null;
            stage = new byte[UTF8_STAGE];
            try {
                transcoder = TranscodingInput.push(raw, d.charset(), d.bomLength(), limits.maxInputBytes());
            } catch (InputFailure f) {
                parser.inputFailed(f);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            pump();
        }
        if (ended && transcoder == null) {
            parser.endOfInput();
        }
    }

    /** Moves staged bytes into the parser window (transcoded inputs: decodes the raw queue first). */
    private void pump() {
        for (;;) {
            while (stagePos < stageLen) {
                // the window compacts or grows (under the budget) when full; bounded by one raw queue or head
                int n = parser.feed(stage, stagePos, stageLen - stagePos);
                if (n == 0) {
                    return; // input limit reached: the next scan reports it
                }
                stagePos += n;
                note(n);
            }
            if (transcoder == null) {
                if (stage == head) {
                    head = null;
                    stage = null;
                }
                return;
            }
            if (transcoderDone) {
                return;
            }
            int n;
            try {
                n = transcoder.read(stage, 0, stage.length);
            } catch (InputFailure f) {
                parser.inputFailed(f);
                transcoderDone = true;
                grown = Long.MAX_VALUE;
                return;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            if (n < 0) {
                transcoderDone = true;
                parser.endOfInput();
                return;
            }
            if (n == 0) {
                return; // raw queue drained
            }
            stagePos = 0;
            stageLen = n;
        }
    }

    /** Records newly fed bytes for the retry policy (scans only the new bytes for a token terminator). */
    private void note(int n) {
        if (n <= 0) {
            return;
        }
        grown += n;
        if (!terminator) {
            terminator = parser.containsSince(scannedTo, (byte) '<', (byte) '>');
        }
        scannedTo = parser.windowEndOffset();
    }

    /** Advances to the next event if the fed bytes allow it. */
    public Status poll() {
        if (closed) {
            throw new IllegalStateException("feeder closed");
        }
        if (terminal != null) {
            return terminal;
        }
        if (cancelled) {
            fail(new XmlException(XmlErrorCode.CANCELLED, "feeder cancelled", XmlLocation.UNKNOWN));
            return terminal;
        }
        if (parser == null || waiting && !ready()) {
            if (ended && parser == null) {
                // endOfInput() before any byte: an empty document
                try {
                    start();
                } catch (XmlException e) {
                    fail(e);
                    return terminal;
                }
            } else {
                return Status.NEED_INPUT;
            }
        }
        if (transcoder != null || stage != null) {
            try {
                pump();
            } catch (XmlException e) {
                fail(e);
                return terminal;
            }
        }
        for (;;) {
            waiting = false;
            XmlEvent e;
            try {
                e = cursor.pollAsync();
            } catch (XmlException x) {
                failure = x;
                terminal = Status.ERROR;
                return terminal;
            }
            if (e == XmlEvent.END_DOCUMENT) {
                terminal = Status.END;
                return terminal;
            }
            if (e != null) {
                return Status.EVENT;
            }
            waiting = true;
            attempt = parser.pendingBytes();
            grown = 0;
            terminator = false;
            scannedTo = parser.windowEndOffset();
            if (transcoder != null || stage != null) {
                try {
                    pump(); // staged or decoded bytes count as new input
                } catch (XmlException x) {
                    fail(x);
                    return terminal;
                }
            }
            if (!ready()) {
                return Status.NEED_INPUT;
            }
        }
    }

    private void fail(XmlException e) {
        if (terminal == null) {
            failure = e;
            terminal = Status.ERROR;
            if (cursor != null) {
                cursor.failAsync(e);
            }
        }
    }

    /** The current event's accessors (valid until the next poll). */
    public XmlCursor cursor() {
        if (cursor == null) {
            throw new IllegalStateException("no event yet: poll() first");
        }
        return cursor;
    }

    /** The terminal failure, or null. */
    public XmlException failure() {
        return failure;
    }

    /** Requests cancellation: the next poll returns ERROR (CANCELLED). Idempotent; never blocks. */
    public void cancel() {
        cancelled = true;
    }

    /** Bytes accepted so far (raw input bytes for transcoded inputs). */
    public long fedBytes() {
        return parser == null ? headLen : parser.fedBytes();
    }

    /** Bytes currently buffered by the engine (window from the pending token start, plus staged bytes). */
    public long bufferedBytes() {
        long b = parser == null ? headLen : parser.pendingBytes();
        if (stage != null) {
            b += stageLen - stagePos;
        }
        if (raw != null) {
            b += raw.queued();
        }
        return b;
    }

    /** Bytes rescanned by attempts that needed more input (linearity evidence). */
    public long rescannedBytes() {
        return parser == null ? 0 : parser.rescannedBytes();
    }

    /** Releases the parser workspace; idempotent. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (cursor != null) {
            cursor.close();
        }
        head = null;
        stage = null;
        raw = null;
        transcoder = null;
    }
}
