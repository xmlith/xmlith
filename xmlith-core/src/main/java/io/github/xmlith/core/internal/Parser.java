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
import java.util.Arrays;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;

/**
 * Scanner and grammar state machine for the SECURE_XML10 profile over strict UTF-8.
 *
 * <p><b>Structure.</b> {@link #next()} is a non-recursive loop over the document states
 * INIT -> PROLOG -> CONTENT (depth &gt; 0) -> EPILOG -> DONE. Each call scans exactly one token
 * (start tag, end tag, text run, CDATA section, comment, PI) starting at {@link #tok}. Token
 * scanning has no externally visible side effects until the token is committed, so a token
 * can be re-scanned from {@code tok} (the property a future non-blocking feeder relies on).
 *
 * <p><b>Input window.</b> {@link #buf}[{@link #pos}, {@link #limit}) holds unconsumed input.
 * For in-memory sources the window is the caller's array (no copy). For streaming sources
 * {@link #more()} compacts the window down to {@code tok}, grows it under the memory budget
 * when one token exceeds it, and reads more bytes. Every index that lives across a refill
 * ({@link #pos}, {@link #tok}, {@link #mark}, attribute spans) is shifted by {@code more()};
 * scanners pass their cursor index through {@link #ensure(int, int)} / {@link #need(int, int)}
 * which return the shifted index.
 *
 * <p><b>Values</b> are validated completely during scanning (UTF-8, Char production,
 * references, {@code ]]>}, limits) and recorded as raw spans plus flags; normalization into
 * logical values is lazy ({@link ValueCodec}).
 */
public final class Parser {

    public static final int F_REF = 1;       // contains a reference
    public static final int F_CR = 2;        // contains a literal CR
    public static final int F_WS = 4;        // attribute value contains literal TAB/LF (normalized to space)
    public static final int F_NONASCII = 8;  // contains bytes >= 0x80
    public static final int F_NEEDS_NORMALIZATION = F_REF | F_CR | F_WS;
    /** The normalized value is in {@link #nbuf} at {@link #tNorm} / {@link #aNorm} (eager normalization). */
    public static final int F_NORMALIZED = 16;

    public static final int MODE_TEXT = 0;
    public static final int MODE_ATTR = 1;
    public static final int MODE_RAW = 2;    // CDATA, comment, PI data: only line ends

    private static final int S_INIT = 0;
    private static final int S_PROLOG = 1;
    private static final int S_CONTENT = 2;
    private static final int S_EPILOG = 3;
    private static final int S_DONE = 4;

    private static final int INITIAL_WINDOW = 64 * 1024;
    /** Smallest window the budget adaptation will choose. */
    private static final int MIN_WINDOW = 512;
    private static final byte[] NO_BYTES = new byte[0];
    private static final int[] NO_INTS = new int[0];
    private static final long[] NO_LONGS = new long[0];

    private long maxInput;
    private final long configuredMaxInput;
    /** Record-size limit for the projection layer (XmlLimits.maxRecordBytes). */
    final long maxRecordBytes;
    /** Detected input encoding: declaration consistency and byte-offset availability. */
    private Encodings.Detected enc = Encodings.Detected.UTF8;
    private boolean declarationSeen;
    /** XML declaration pseudo-attributes (null when absent), for compatibility adapters (StAX). */
    String declVersion;
    String declEncoding;
    Boolean declStandalone;
    private final int maxDepth;
    private final int maxAttrs;
    private final int maxNameLen;
    private final int maxAttrLen;
    private final int maxTextLen;

    final MemoryBudget budget;
    final InternTable.Quota quota;
    final SymbolTable syms;
    final UriTable uris;
    final NamespaceScopes scopes;
    private LocationTracker loc;
    /** Location of END_DOCUMENT, kept after the document state is released. */
    private XmlLocation endLocation;
    private boolean released;

    byte[] buf;
    int pos;
    int limit;
    /** Absolute source offset of buf[0]. */
    long base;
    private ByteInput src;
    private boolean eof;
    private long totalRead;
    private long windowReserved;
    /** Start of the token being scanned / of the current event. */
    int tok;
    /** Start of the name or value being scanned (shifted by refills). */
    int mark;
    private int savings;
    /** Raw index up to which the current dirty value has been copied into {@link #nbuf} (shifted by refills). */
    private int copied;
    /** Code point produced by the last {@link #reference(int)}. */
    private int refCp;

    private int state = S_INIT;
    private boolean pendingEnd;
    private boolean popPending;
    int depth;
    private int[] stSym = new int[32];
    private int[] stUri = new int[32];
    private int[] stMark = new int[32];

    XmlEvent event;
    long eventOffset;
    int elemSym;
    int elemUri;
    /** Raw attributes of the current start tag (namespace declarations removed after commit). */
    int nAttr;
    int[] aSym = new int[16];
    int[] aUri = new int[16];
    int[] aStart = new int[16];
    int[] aEnd = new int[16];
    int[] aFlags = new int[16];
    int[] aLen = new int[16];
    int nNs;
    int[] nsPrefix = new int[8];
    int[] nsUri = new int[8];
    int tStart;
    int tEnd;
    int tFlags;
    int tLen;
    int tNorm;
    int[] aNorm = new int[16];
    /** Eagerly normalized values of the current event (dirty text, or dirty attribute values of a start tag). */
    byte[] nbuf = new byte[0];
    int nLen;
    private long nReserved = MemoryBudget.bytesOf(0, 1) + MemoryBudget.bytesOf(16, 4);
    int tMode;
    int piTarget;

    byte[] scratch = new byte[0];
    private long scratchReserved;
    private long arraysReserved;
    private int dupGen;
    private int[] dupStamp = NO_INTS;
    /**
     * Experiment A: tag-name prediction. {@code predict[key & (PRED-1)]} holds symbol + 1 of the start-tag
     * name that followed the tag identified by key ({@code sym << 1} after a start tag, {@code sym << 1 | 1} after an
     * end tag); {@code predictAttr[prev & (PRED-1)]} the attribute name that followed {@code prev} (the element symbol
     * for the first attribute). A prediction is only a candidate: it is accepted only if the input bytes equal the
     * symbol's bytes and the next byte cannot continue a name, so the result is exactly the generic scan's. Entries
     * are symbol IDs of this document only (bounds-checked; a stale ID cannot match other bytes).
     */
    private static final int PRED = 512;
    private int[] predict = NO_INTS;
    private int[] predictAttr = NO_INTS;
    private int lastTagKey;
    /**
     * Experiment D: the prediction tables are allocated (and reserved) only after this many start tags of a document,
     * so small documents parsed by fresh parsers do not pay for them; a session keeps them across documents.
     */
    private int predictCountdown = 64;
    private long[] dupKey = NO_LONGS;

    /** In-memory source: the caller's array is the window (borrowed, never modified). */
    public Parser(XmlLimits limits, byte[] data, int off, int len) {
        this(limits, null, 0);
        this.buf = data;
        this.pos = off;
        this.limit = off + len;
        this.base = -off;
        this.eof = true;
        this.totalRead = len;
    }

    /** Streaming source; the initial window adapts to the working-memory budget. */
    public Parser(XmlLimits limits, ByteInput src) {
        this(limits, src, -1);
    }

    /** Streaming source in a detected encoding (transcoded inputs deliver UTF-8; offsets are then unavailable). */
    public Parser(XmlLimits limits, ByteInput src, Encodings.Detected detected) {
        this(limits, src, -1, detected);
    }

    public Parser(XmlLimits limits, ByteInput src, int initialWindow) {
        this(limits, src, initialWindow, Encodings.Detected.UTF8);
    }

    /**
     * Streaming source with an explicit initial window size (minimum 8 bytes; -1 adapts to the
     * budget; ignored for in-memory sources). Small windows are used by tests to force compaction
     * and growth at every input position.
     *
     * @throws XmlException {@link XmlErrorCode#WORKING_MEMORY_LIMIT} if the initial state does not
     *         fit the budget (nothing is acquired; the caller still owns {@code src})
     */
    public Parser(XmlLimits limits, ByteInput src, int initialWindow, Encodings.Detected detected) {
        this.configuredMaxInput = limits.maxInputBytes();
        this.maxRecordBytes = limits.maxRecordBytes();
        this.enc = detected;
        // transcoded inputs enforce maxInputBytes on the original input (TranscodingInput)
        this.maxInput = detected.transcoded() ? Long.MAX_VALUE / 4 : configuredMaxInput;
        this.maxDepth = limits.maxDepth();
        this.maxAttrs = limits.maxAttributes();
        this.maxNameLen = limits.maxNameLength();
        this.maxAttrLen = limits.maxAttributeValueLength();
        this.maxTextLen = limits.maxTextLength();
        this.budget = new MemoryBudget(limits.maxWorkingMemoryBytes());
        this.quota = new InternTable.Quota(limits.maxDistinctNames());
        arraysReserved = 3 * MemoryBudget.bytesOf(32, 4) + 6 * MemoryBudget.bytesOf(16, 4) + 2 * MemoryBudget.bytesOf(8, 4);
        scratchReserved = MemoryBudget.bytesOf(0, 1);
        try {
            if (!budget.tryReserve(arraysReserved + scratchReserved + nReserved)) {
                throw new MemoryBudget.Exhausted();
            }
            this.syms = new SymbolTable(quota, budget);
            this.uris = new UriTable(quota, budget);
            this.scopes = new NamespaceScopes(budget);
        } catch (MemoryBudget.Exhausted e) {
            throw initialBudget();
        }
        this.src = src;
        this.loc = new LocationTracker(0);
        if (src instanceof TranscodingInput) {
            if (!budget.tryReserve(TranscodingInput.BUFFER_BYTES)) {
                throw initialBudget();
            }
            arraysReserved += TranscodingInput.BUFFER_BYTES;
        }
        if (src != null && src.decompressing()) {
            if (!budget.tryReserve(GzipInput.BUFFER_BYTES)) {
                throw initialBudget();
            }
            arraysReserved += GzipInput.BUFFER_BYTES; // gzip buffers and inflater state
        }
        if (src != null) {
            int w = initialWindow;
            if (w < 0) {
                w = adaptiveWindow();
            } else if (w < 8) {
                throw new IllegalArgumentException("initial window must be at least 8 bytes");
            }
            windowReserved = MemoryBudget.bytesOf(w, 1);
            if (!budget.tryReserve(windowReserved)) {
                windowReserved = 0;
                throw initialBudget();
            }
            buf = new byte[w];
            window = buf;
        }
    }

    /** Initial window adapted to the budget: at most a quarter of the remaining budget, so it can still double once. */
    private int adaptiveWindow() {
        long room = (budget.limit() - budget.used()) / 4 - 16;
        int w = INITIAL_WINDOW;
        while (w > MIN_WINDOW && w > room) {
            w >>= 1;
        }
        return w;
    }

    private XmlException initialBudget() {
        return new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "working memory budget is too small for the initial parser state",
                XmlLocation.UNKNOWN, budget.limit(), null);
    }

    /**
     * Makes more input available. Compacts the window down to {@link #tok} when it is full,
     * grows it (under budget) when the current token fills it, then reads.
     *
     * @return the shift applied to window indices (>= 0), or -1 at end of input
     */
    private int more() {
        if (eof) {
            return -1;
        }
        if (async) {
            // Never compact, grow or read during a scan; the feeder supplies bytes between tokens
            if (inputFailure != null) {
                InputFailure f = inputFailure;
                XmlLocation l = locate(limit);
                throw new XmlException(f.code, f.getMessage(), new XmlLocation(f.offset, l.line(), l.column()), f.limit, f);
            }
            if (overLimit) {
                throw fail(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", limit, maxInput);
            }
            if (asyncEnded) {
                eof = true;
                return -1;
            }
            throw NeedInput.INSTANCE;
        }
        int shift = 0;
        if (limit == buf.length) {
            int floor = pinAbs < 0 ? tok : (int) Math.min(tok, pinAbs - base);
            if (floor > 0) {
                shift = floor;
                loc.beforeDiscard(buf, base, base + shift);
                System.arraycopy(buf, shift, buf, 0, limit - shift);
                limit -= shift;
                pos -= shift;
                tok -= shift;
                mark -= shift;
                copied -= shift;
                base += shift;
                tStart -= shift;
                for (int i = 0; i < nAttr; i++) {
                    aStart[i] -= shift;
                    aEnd[i] -= shift;
                }
            } else {
                int newCap = MemoryBudget.nextCapacity(buf.length, buf.length + 1L, 8);
                if (newCap < 0) {
                    throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "token exceeds the maximum window size", limit, budget.limit());
                }
                long ob = MemoryBudget.bytesOf(buf.length, 1);
                long nb = MemoryBudget.bytesOf(newCap, 1);
                if (!budget.grow(ob, nb, () -> buf = window = Arrays.copyOf(buf, newCap))) {
                    throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "token does not fit the working memory budget", limit,
                            budget.limit());
                }
                windowReserved += nb - ob;
            }
        }
        int n;
        try {
            long room = maxInput - totalRead + 1; // read at most one byte beyond the limit to detect overflow
            n = src.read(buf, limit, (int) Math.min(buf.length - limit, room));
        } catch (InputFailure f) {
            XmlLocation l = locate(limit);
            throw new XmlException(f.code, f.getMessage(), new XmlLocation(f.offset, l.line(), l.column()), f.limit, f);
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "source read failed: " + e.getClass().getSimpleName(),
                    new XmlLocation(enc.transcoded() ? -1 : base + limit, -1, -1), -1, e);
        }
        if (n < 0) {
            eof = true;
            return shift == 0 ? -1 : shift;
        }
        totalRead += n;
        limit += n;
        if (totalRead > maxInput) {
            throw fail(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", (int) (maxInput - base), maxInput);
        }
        return shift;
    }

    /**
     * Tries to make {@code buf[p + k]} available and returns {@code p} shifted by any window
     * compaction. The returned index is always valid; at end of input {@code p + k >= limit}
     * (callers test availability explicitly).
     */
    private int ensure(int p, int k) {
        while (p + k >= limit) {
            int before = limit;
            int sh = more();
            if (sh < 0) {
                return p;
            }
            p -= sh;
            if (sh == 0 && limit == before && eof) {
                return p;
            }
        }
        return p;
    }

    /** As {@link #ensure} but end of input is an error. */
    private int need(int p, int k) {
        p = ensure(p, k);
        if (p + k >= limit) {
            throw fail(XmlErrorCode.UNEXPECTED_EOF, "unexpected end of input", limit, -1);
        }
        return p;
    }

    XmlException fail(XmlErrorCode code, String message, int at, long limitValue) {
        return new XmlException(code, message, locate(at), limitValue, null);
    }

    XmlException fail(XmlErrorCode code, String message, int at) {
        return fail(code, message, at, -1);
    }

    XmlLocation locate(int index) {
        int i = Math.max(0, Math.min(index, limit));
        return original(loc.at(buf, base, base + tok, base + i));
    }

    /** Transcoded input: positions are in the UTF-8 transcoding, so the original byte offset is unavailable. */
    private XmlLocation original(XmlLocation l) {
        return enc.transcoded() ? new XmlLocation(-1, l.line(), l.column()) : l;
    }

    public XmlLocation eventLocation() {
        if (released) {
            return endLocation != null ? endLocation : new XmlLocation(eventOffset, -1, -1);
        }
        if (event == XmlEvent.START_DOCUMENT) {
            return new XmlLocation(0, 1, 1);
        }
        if (eventOffset < base) {
            return new XmlLocation(eventOffset, -1, -1);
        }
        return original(loc.event(buf, base, eventOffset));
    }

    public XmlEvent next() {
        if (pendingEnd) {
            pendingEnd = false;
            popPending = true;
            event = XmlEvent.END_ELEMENT;
            return event;
        }
        if (popPending) {
            popPending = false;
            pop();
        }
        nAttr = 0;
        nNs = 0;
        if (async) {
            save();
            try {
                return scan();
            } catch (NeedInput n) {
                restore();
                throw n;
            }
        }
        return scan();
    }

    /** Scans exactly one token from {@link #pos} (the deferred END/pop of the previous event already applied). */
    private XmlEvent scan() {
        switch (state) {
            case S_INIT -> {
                startDocument();
                state = S_PROLOG;
                eventOffset = 0;
                return event = XmlEvent.START_DOCUMENT;
            }
            case S_DONE -> throw new IllegalStateException("END_DOCUMENT already reached");
            default -> {
            }
        }
        if (depth > 0) {
            return content();
        }
        return outsideRoot();
    }

    /** Prolog or epilog: whitespace, comments, PIs, and (prolog only) the document element. */
    private XmlEvent outsideRoot() {
        int p = pos;
        for (;;) {
            if (p >= limit) {
                tok = p;
                p = ensure(p, 0);
                if (p >= limit) {
                    pos = limit;
                    if (state == S_EPILOG) {
                        state = S_DONE;
                        eventOffset = base + limit;
                        tok = limit;
                        return event = XmlEvent.END_DOCUMENT;
                    }
                    throw fail(XmlErrorCode.NO_ROOT_ELEMENT, "no document element", limit);
                }
            }
            byte c = buf[p];
            if (c == ' ' || c == '\t') {
                p++;
                continue;
            }
            if (c == '\n') {
                loc.lf(base + p++, base + tok);
                continue;
            }
            if (c == '\r') {
                loc.cr(base + p++, base + tok);
                continue;
            }
            if (c != '<') {
                throw fail(XmlErrorCode.CONTENT_OUTSIDE_ROOT, "character data outside the document element", p);
            }
            break;
        }
        tok = p;
        p = need(p, 1);
        byte c1 = buf[p + 1];
        if (c1 == '?') {
            return pi(p);
        }
        if (c1 == '!') {
            p = need(p, 3);
            if (buf[p + 2] == '-' && buf[p + 3] == '-') {
                return comment(p);
            }
            if (state == S_PROLOG && tokStartsWith("<!DOCTYPE")) {
                throw fail(XmlErrorCode.DOCTYPE_PROHIBITED, "DOCTYPE declarations are prohibited by the secure profile", tok);
            }
            if (tokStartsWith("<![CDATA[")) {
                throw fail(XmlErrorCode.CONTENT_OUTSIDE_ROOT, "CDATA section outside the document element", tok);
            }
            throw fail(XmlErrorCode.MALFORMED_MARKUP, "invalid markup declaration", tok);
        }
        if (c1 == '/') {
            throw fail(XmlErrorCode.MALFORMED_END_TAG, "end tag outside the document element", p);
        }
        if (state == S_EPILOG) {
            throw fail(XmlErrorCode.MULTIPLE_ROOTS, "content after the document element", p);
        }
        return startTag(p);
    }

    private XmlEvent content() {
        int p = pos;
        tok = p;
        if (p >= limit) {
            p = ensure(p, 0);
            if (p >= limit) {
                throw fail(XmlErrorCode.UNCLOSED_ELEMENT, "end of input inside an element", limit);
            }
        }
        if (buf[p] != '<') {
            return text(p);
        }
        p = need(p, 1);
        byte c1 = buf[p + 1];
        if (c1 == '/') {
            return endTag(p);
        }
        if (c1 == '!') {
            p = need(p, 3);
            if (buf[p + 2] == '-' && buf[p + 3] == '-') {
                return comment(p);
            }
            if (buf[p + 2] == '[' && tokStartsWith("<![CDATA[")) {
                return cdata(tok);
            }
            throw fail(XmlErrorCode.MALFORMED_MARKUP, "invalid markup in content", tok);
        }
        if (c1 == '?') {
            return pi(p);
        }
        return startTag(p);
    }

    /**
     * True if the bytes at {@link #tok} equal the ASCII string (refilling as needed). Anchored on
     * {@code tok}, which window compaction shifts, so callers re-derive positions from {@code tok}.
     */
    private boolean tokStartsWith(String s) {
        int p = ensure(tok, s.length() - 1);
        if (p + s.length() - 1 >= limit) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (buf[p + i] != s.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private void startDocument() {
        if (src == null && totalRead > maxInput) {
            throw new XmlException(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes",
                    new XmlLocation(maxInput, -1, -1), maxInput, null);
        }
        tok = pos;
        ensure(pos, 3);
        int p = pos;
        int n = Math.min(4, limit - pos);
        int b0 = n > 0 ? buf[p] & 0xFF : -1;
        int b1 = n > 1 ? buf[p + 1] & 0xFF : -1;
        int b2 = n > 2 ? buf[p + 2] & 0xFF : -1;
        int b3 = n > 3 ? buf[p + 3] & 0xFF : -1;
        if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
            p += 3;
        } else if ((b0 == 0xFE && b1 == 0xFF) || (b0 == 0xFF && b1 == 0xFE) || (b0 == 0 && b1 == 0 && b2 == 0xFE && b3 == 0xFF)) {
            throw fail(XmlErrorCode.UNSUPPORTED_ENCODING, "UTF-16/UTF-32 byte order mark: only UTF-8 is supported", p);
        } else if ((b0 == 0 && b1 == 0x3C) || (b0 == 0x3C && b1 == 0 && (b2 == 0x3F || b2 == 0))
                || (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0x3C)) {
            throw fail(XmlErrorCode.UNSUPPORTED_ENCODING, "UTF-16/UTF-32 encoding signature: only UTF-8 is supported", p);
        } else if (b0 == 0x4C && b1 == 0x6F && b2 == 0xA7 && b3 == 0x94) {
            throw fail(XmlErrorCode.UNSUPPORTED_ENCODING, "EBCDIC encoding signature: only UTF-8 is supported", p);
        }
        pos = p;
        tok = p;
        if (tokStartsWith("<?xml")) {
            p = ensure(tok, 5);
            if (p + 5 < limit) {
                byte c = buf[p + 5];
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    xmlDeclaration(p);
                } else if (c == '?') {
                    throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "XML declaration without version", p);
                }
            }
        }
        if (!declarationSeen) {
            Encodings.Problem problem = Encodings.checkDeclared(enc, null);
            if (problem != null) {
                throw fail(problem.code(), problem.message(), pos);
            }
        }
    }

    /** Parses {@code <?xml version=... encoding=... standalone=... ?>} at p. */
    private void xmlDeclaration(int p) {
        // find "?>" (the declaration is a single token; the window grows if necessary)
        int q = p + 5;
        for (;;) {
            q -= p;
            p = need(p, q + 1);
            q += p;
            if (buf[q] == '?' && buf[q + 1] == '>') {
                break;
            }
            byte c = buf[q];
            if (c < 0x20 && c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "invalid character in XML declaration", q);
            }
            if (c == '\n') {
                loc.lf(base + q, base + tok);
            } else if (c == '\r') {
                loc.cr(base + q, base + tok);
            }
            if (c < 0) {
                throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "non-ASCII character in XML declaration", q);
            }
            q++;
        }
        int end = q; // index of '?'
        int i = p + 5;
        // version (required)
        i = declSpace(i, end, true);
        i = declName(i, end, "version");
        int[] v = declValue(i, end);
        String version = ascii(v[0], v[1]);
        declVersion = version;
        i = v[2];
        if (!isVersionNum(version)) {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "invalid version number", v[0]);
        }
        // XML 1.1 is a distinct standard and is explicitly unsupported (project); any other 1.x is processed
        // as 1.0 as required by XML 1.0 Fifth Edition section 2.8.
        if (version.equals("1.1")) {
            throw fail(XmlErrorCode.UNSUPPORTED_XML_VERSION, "XML 1.1 is not supported", v[0]);
        }
        int j = declSpace(i, end, false);
        if (j > i && j < end && startsWithAscii(j, end, "encoding")) {
            i = declName(j, end, "encoding");
            int[] e = declValue(i, end);
            String enc = ascii(e[0], e[1]);
            declEncoding = enc;
            if (!isEncName(enc)) {
                throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "invalid encoding name", e[0]);
            }
            Encodings.Problem problem = Encodings.checkDeclared(this.enc, enc);
            if (problem != null) {
                throw fail(problem.code(), problem.message(), e[0]);
            }
            declarationSeen = true;
            i = e[2];
            j = declSpace(i, end, false);
        }
        if (j > i && j < end && startsWithAscii(j, end, "standalone")) {
            i = declName(j, end, "standalone");
            int[] s = declValue(i, end);
            String sd = ascii(s[0], s[1]);
            declStandalone = sd.equals("yes");
            if (!sd.equals("yes") && !sd.equals("no")) {
                throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "standalone must be yes or no", s[0]);
            }
            i = s[2];
            j = declSpace(i, end, false);
        }
        if (j != end) {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "unexpected content in XML declaration", j);
        }
        pos = end + 2;
    }

    private int declSpace(int i, int end, boolean required) {
        int s = i;
        while (i < end && (buf[i] == ' ' || buf[i] == '\t' || buf[i] == '\n' || buf[i] == '\r')) {
            i++;
        }
        if (required && i == s) {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "whitespace required in XML declaration", i);
        }
        return i;
    }

    private boolean startsWithAscii(int i, int end, String s) {
        if (end - i < s.length()) {
            return false;
        }
        for (int k = 0; k < s.length(); k++) {
            if (buf[i + k] != s.charAt(k)) {
                return false;
            }
        }
        return true;
    }

    private int declName(int i, int end, String name) {
        if (!startsWithAscii(i, end, name)) {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "expected '" + name + "' in XML declaration", i);
        }
        i += name.length();
        i = declSpace(i, end, false);
        if (i >= end || buf[i] != '=') {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "expected '=' in XML declaration", i);
        }
        return declSpace(i + 1, end, false);
    }

    /** Returns {valueStart, valueEnd, indexAfterClosingQuote}. */
    private int[] declValue(int i, int end) {
        if (i >= end || (buf[i] != '"' && buf[i] != '\'')) {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "expected quoted value in XML declaration", i);
        }
        byte q = buf[i];
        int s = i + 1;
        int k = s;
        while (k < end && buf[k] != q) {
            k++;
        }
        if (k >= end) {
            throw fail(XmlErrorCode.INVALID_XML_DECLARATION, "unterminated value in XML declaration", i);
        }
        return new int[]{s, k, k + 1};
    }

    private String ascii(int s, int e) {
        return new String(buf, s, e - s, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** VersionNum ::= '1.' [0-9]+ */
    private static boolean isVersionNum(String s) {
        if (s.length() < 3 || s.charAt(0) != '1' || s.charAt(1) != '.') {
            return false;
        }
        for (int i = 2; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isEncName(String s) {
        if (s.isEmpty() || !((s.charAt(0) >= 'A' && s.charAt(0) <= 'Z') || (s.charAt(0) >= 'a' && s.charAt(0) <= 'z'))) {
            return false;
        }
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_'
                    || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates the multi-byte UTF-8 sequence at p (b[p] < 0) and the decoded scalar against
     * the Char production. Returns {@code (codePoint << 32) | newP}; the window may shift.
     */
    private long utf8(int p) {
        long r = Utf8.decode(buf, p, limit);
        if (r == Utf8.TRUNCATED) {
            int len = Utf8.sequenceLength(buf[p]);
            p = ensure(p, len - 1);
            if (p + len - 1 >= limit) {
                throw fail(XmlErrorCode.INVALID_UTF8, "truncated UTF-8 sequence at end of input", p);
            }
            r = Utf8.decode(buf, p, limit);
        }
        if (r < 0) {
            throw fail(XmlErrorCode.INVALID_UTF8, "malformed UTF-8 sequence", p);
        }
        int cp = (int) (r >>> 8);
        int len = (int) (r & 0xFF);
        if (cp == 0xFFFE || cp == 0xFFFF) {
            throw fail(XmlErrorCode.INVALID_CHARACTER, "character not allowed by the XML Char production", p);
        }
        return ((long) cp << 32) | (p + len);
    }

    /**
     * Validates a run of multi-byte UTF-8 characters starting at p ({@code buf[p] < 0}); returns the index of the
     * first byte after the run. Common well-formed 2- and 3-byte sequences are checked inline; everything else
     * (E0/ED/EF-BF-BE..BF/4-byte/ill-formed/truncated) goes through the strict {@link #utf8(int)} path.
     */
    private int multibyte(int p) {
        byte[] b = buf;
        int lim = limit - 3;
        while (p < lim) {
            int b0 = b[p] & 0xFF;
            if (b0 < 0x80) {
                return p;
            }
            int b1 = b[p + 1];
            if (b0 >= 0xC2 && b0 <= 0xDF) {
                if ((b1 & 0xC0) == 0x80) {
                    p += 2;
                    continue;
                }
            } else if ((b0 >= 0xE1 && b0 <= 0xEC) || b0 == 0xEE || (b0 == 0xEF && (b1 & 0xFF) != 0xBF)) {
                if ((b1 & 0xC0) == 0x80 && (b[p + 2] & 0xC0) == 0x80) {
                    p += 3;
                    continue;
                }
            }
            break;
        }
        if (p < limit && buf[p] < 0) {
            return (int) utf8(p);
        }
        return p;
    }

    /**
     * Scans a reference at p ({@code buf[p] == '&'}); validates it, adds the raw-minus-decoded
     * length to {@link #savings}, returns the index after ';'.
     */
    private int reference(int p) {
        // fast paths: the five predefined entities by one word comparison, and character references
        // without per-byte refills, whenever 16 bytes are available; everything else takes the general path
        if (p + 16 <= limit) {
            long w = Swar.word(buf, p);
            if ((w & M5) == AMP_REF) {
                savings += 4;
                refCp = '&';
                return p + 5;
            }
            if ((w & M4) == LT_REF) {
                savings += 3;
                refCp = '<';
                return p + 4;
            }
            if ((w & M4) == GT_REF) {
                savings += 3;
                refCp = '>';
                return p + 4;
            }
            if ((w & M6) == QUOT_REF) {
                savings += 5;
                refCp = '"';
                return p + 6;
            }
            if ((w & M6) == APOS_REF) {
                savings += 5;
                refCp = '\'';
                return p + 6;
            }
            if (((w >>> 8) & 0xFF) == '#') {
                int r = charRefFast(p);
                if (r > 0) {
                    return r;
                }
            }
        }
        p = need(p, 1);
        int k = 1;
        if (buf[p + 1] == '#') {
            k = 2;
            p = need(p, k);
            boolean hex = buf[p + 2] == 'x';
            if (hex) {
                k = 3;
            }
            int digits = 0;
            int value = 0;
            for (;; k++) {
                p = need(p, k);
                int c = buf[p + k];
                int d;
                if (c >= '0' && c <= '9') {
                    d = c - '0';
                } else if (hex && c >= 'a' && c <= 'f') {
                    d = c - 'a' + 10;
                } else if (hex && c >= 'A' && c <= 'F') {
                    d = c - 'A' + 10;
                } else if (c == ';') {
                    break;
                } else {
                    throw fail(XmlErrorCode.MALFORMED_REFERENCE, "invalid character reference", p);
                }
                digits++;
                value = value * (hex ? 16 : 10) + d;
                if (value > 0x10FFFF) {
                    throw fail(XmlErrorCode.INVALID_CHARACTER_REFERENCE, "character reference out of range", p);
                }
            }
            if (digits == 0) {
                throw fail(XmlErrorCode.MALFORMED_REFERENCE, "empty character reference", p);
            }
            if (!XmlChars.isChar(value)) {
                throw fail(XmlErrorCode.INVALID_CHARACTER_REFERENCE, "character reference to a non-Char", p);
            }
            savings += (k + 1) - Utf8.encodedLength(value);
            refCp = value;
            return p + k + 1;
        }
        // entity reference: Name ';'
        int nameStart = 1;
        for (;; k++) {
            p = need(p, k);
            int c = buf[p + k];
            if (c == ';') {
                break;
            }
            if (c < 0) {
                // non-ASCII name characters: validate as a name for the error classification
                long r = utf8(p + k);
                int cp = (int) (r >>> 32);
                int np = (int) r;
                boolean ok = k == nameStart ? XmlChars.isNameStartNoColon(cp) : XmlChars.isNameCharNoColon(cp);
                if (!ok) {
                    throw fail(XmlErrorCode.MALFORMED_REFERENCE, "invalid entity reference", p);
                }
                // utf8() may have shifted the window; recompute p from np
                int len = Utf8.encodedLength(cp);
                p = np - len - k;
                k += len - 1;
                continue;
            }
            boolean ok = c == ':' || (k == nameStart ? XmlChars.ASCII_NAME_START[c] : XmlChars.ASCII_NAME_CHAR[c]);
            if (!ok) {
                throw fail(XmlErrorCode.MALFORMED_REFERENCE, "invalid entity reference", p);
            }
        }
        int len = k - 1;
        if (len == 0) {
            throw fail(XmlErrorCode.MALFORMED_REFERENCE, "empty entity reference", p);
        }
        if (!isPredefined(p + 1, len)) {
            throw fail(XmlErrorCode.UNDECLARED_ENTITY,
                    "entity reference to an undeclared entity (only predefined entities exist without a DTD)", p);
        }
        savings += len + 1; // "&name;" -> one byte
        byte e0 = buf[p + 1];
        refCp = e0 == 'l' ? '<' : e0 == 'g' ? '>' : e0 == 'q' ? '"' : buf[p + 2] == 'm' ? '&' : '\'';
        return p + k + 1;
    }

    private static final long M4 = 0xFFFFFFFFL;
    private static final long M5 = 0xFFFFFFFFFFL;
    private static final long M6 = 0xFFFFFFFFFFFFL;
    private static final long AMP_REF = le("&amp;");
    private static final long LT_REF = le("&lt;");
    private static final long GT_REF = le("&gt;");
    private static final long QUOT_REF = le("&quot;");
    private static final long APOS_REF = le("&apos;");

    private static long le(String s) {
        long v = 0;
        for (int i = s.length() - 1; i >= 0; i--) {
            v = (v << 8) | s.charAt(i);
        }
        return v;
    }

    /**
     * Character reference at p ({@code &#}) with at least 16 bytes available: same validation as the general
     * path. Returns the index after ';', or -1 to defer to the general path (which reports any error, so error
     * codes and locations are unchanged).
     */
    private int charRefFast(int p) {
        byte[] b = buf;
        int k = 2;
        boolean hex = b[p + 2] == 'x';
        if (hex) {
            k = 3;
        }
        int start = k;
        int value = 0;
        for (; k < 16; k++) {
            int c = b[p + k];
            int d;
            if (c >= '0' && c <= '9') {
                d = c - '0';
            } else if (hex && c >= 'a' && c <= 'f') {
                d = c - 'a' + 10;
            } else if (hex && c >= 'A' && c <= 'F') {
                d = c - 'A' + 10;
            } else if (c == ';' && k > start) {
                if (!XmlChars.isChar(value)) {
                    return -1;
                }
                savings += (k + 1) - Utf8.encodedLength(value);
                refCp = value;
                return p + k + 1;
            } else {
                return -1;
            }
            value = value * (hex ? 16 : 10) + d;
            if (value > 0x10FFFF) {
                return -1;
            }
        }
        return -1;
    }

    private boolean isPredefined(int s, int len) {
        byte[] b = buf;
        return switch (len) {
            case 2 -> (b[s] == 'l' || b[s] == 'g') && b[s + 1] == 't';
            case 3 -> b[s] == 'a' && b[s + 1] == 'm' && b[s + 2] == 'p';
            case 4 -> (b[s] == 'a' && b[s + 1] == 'p' && b[s + 2] == 'o' && b[s + 3] == 's')
                    || (b[s] == 'q' && b[s + 1] == 'u' && b[s + 2] == 'o' && b[s + 3] == 't');
            default -> false;
        };
    }

    private int nameCps;

    /**
     * Scans a Name starting at p into [{@link #mark}, return). The first character must be a
     * NameStartChar or ':'. Returns the end index (window may shift; {@code mark} is shifted).
     */
    private int name(int p) {
        mark = p;
        int cont = 0;
        boolean first = true;
        for (;;) {
            if (p >= limit) {
                p = need(p, 0);
            }
            byte[] b = buf;
            int lim = limit;
            while (p < lim) {
                int c = b[p];
                if (c < 0) {
                    break;
                }
                if (c == ':' || (first ? XmlChars.ASCII_NAME_START[c] : XmlChars.ASCII_NAME_CHAR[c])) {
                    p++;
                    first = false;
                } else {
                    int cps = p - mark - cont;
                    if (first) {
                        throw fail(XmlErrorCode.INVALID_NAME, "expected a name", p);
                    }
                    checkNameLength(cps, p);
                    nameCps = cps;
                    return p;
                }
            }
            if (p >= lim) {
                checkNameLength(p - mark - cont, p);
                continue;
            }
            long r = utf8(p);
            int cp = (int) (r >>> 32);
            int np = (int) r;
            boolean ok = first ? XmlChars.isNameStartNoColon(cp) : XmlChars.isNameCharNoColon(cp);
            if (!ok) {
                if (first) {
                    throw fail(XmlErrorCode.INVALID_NAME, "expected a name", np - Utf8.encodedLength(cp));
                }
                int end = np - Utf8.encodedLength(cp);
                int cps = end - mark - cont;
                checkNameLength(cps, end);
                nameCps = cps;
                return end;
            }
            cont += Utf8.encodedLength(cp) - 1;
            p = np;
            first = false;
        }
    }

    private void checkNameLength(int cps, int at) {
        if (cps > maxNameLen) {
            throw fail(XmlErrorCode.NAME_LENGTH_LIMIT, "name exceeds maxNameLength", at, maxNameLen);
        }
    }

    private int intern(int start, int end) {
        int id = syms.lookup(buf, start, end - start);
        if (id < 0) {
            throw internFailure(id, start);
        }
        if (syms.splitFailure != 0) {
            int f = syms.splitFailure;
            syms.splitFailure = 0;
            throw internFailure(f, start);
        }
        return id;
    }

    private XmlException internFailure(int code, int at) {
        if (code == InternTable.FULL) {
            return fail(XmlErrorCode.DISTINCT_NAMES_LIMIT, "too many distinct names", at, quota.max);
        }
        return fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "name table exceeds the working memory budget", at, budget.limit());
    }

    private int skipSpace(int p) {
        for (;;) {
            if (p >= limit) {
                p = need(p, 0);
            }
            byte c = buf[p];
            if (c == ' ' || c == '\t') {
                p++;
            } else if (c == '\n') {
                loc.lf(base + p++, base + tok);
            } else if (c == '\r') {
                loc.cr(base + p++, base + tok);
            } else {
                return p;
            }
        }
    }

    private XmlEvent startTag(int p) {
        // p at '<'
        nLen = 0;
        int[] pr = predict;
        if (pr.length == 0 && --predictCountdown == 0) {
            pr = allocatePrediction();
        }
        int key = lastTagKey & (PRED - 1);
        int sym = pr.length == 0 ? -1 : predicted(pr[key], p + 1);
        int end;
        if (sym >= 0) {
            mark = p + 1;
            end = mark + syms.length(sym);
        } else {
            end = name(p + 1);
            sym = intern(mark, end);
            if (pr.length != 0) {
                pr[key] = sym + 1;
            }
        }
        lastTagKey = sym << 1;
        int prev = sym;
        p = end;
        boolean empty;
        for (;;) {
            // positions relative to tok survive window compaction inside skipSpace
            int rel = p - tok;
            if (p >= limit || buf[p] <= ' ') {
                p = skipSpace(p);
            }
            boolean ws = p - tok > rel;
            byte c = buf[p];
            if (c == '>') {
                p++;
                empty = false;
                break;
            }
            if (c == '/') {
                p = need(p, 1);
                if (buf[p + 1] != '>') {
                    throw fail(XmlErrorCode.MALFORMED_START_TAG, "expected '>' after '/'", p);
                }
                p += 2;
                empty = true;
                break;
            }
            if (!ws) {
                throw fail(XmlErrorCode.MALFORMED_START_TAG, "whitespace required before attribute", p);
            }
            // attribute
            int[] pa = predictAttr;
            int akey = prev & (PRED - 1);
            int asym = pa.length == 0 ? -1 : predicted(pa[akey], p);
            int aEndName;
            if (asym >= 0) {
                mark = p;
                aEndName = p + syms.length(asym);
            } else {
                aEndName = name(p);
                asym = intern(mark, aEndName);
                if (pa.length != 0) {
                    pa[akey] = asym + 1;
                }
            }
            prev = asym;
            p = aEndName;
            if (buf[p] != '=') {
                p = skipSpace(aEndName);
            }
            if (buf[p] != '=') {
                throw fail(XmlErrorCode.MALFORMED_START_TAG, "expected '=' after attribute name", p);
            }
            p = skipSpace(p + 1);
            byte q = buf[p];
            if (q != '"' && q != '\'') {
                throw fail(XmlErrorCode.MALFORMED_ATTRIBUTE_VALUE, "attribute value must be quoted", p);
            }
            if (nAttr >= maxAttrs) {
                throw fail(XmlErrorCode.ATTRIBUTE_COUNT_LIMIT, "too many attributes", p, maxAttrs);
            }
            if (nAttr == aSym.length) {
                growAttributes(p);
            }
            int i = nAttr++;
            aSym[i] = asym;
            p = attrValue(p + 1, q, i);
        }
        pos = p;
        commitStartTag(sym, empty);
        return event;
    }

    /** Allocates the prediction tables if the budget allows (otherwise prediction stays off for this document). */
    private int[] allocatePrediction() {
        long bytes = 2 * MemoryBudget.bytesOf(PRED, 4);
        if (released || !budget.tryReserve(bytes)) {
            return NO_INTS;
        }
        arraysReserved += bytes;
        predict = new int[PRED];
        predictAttr = new int[PRED];
        return predict;
    }

    /**
     * Experiment A: returns {@code entry - 1} if that symbol's bytes are at {@code q} and the following byte cannot
     * continue a name (so {@link #name} would end exactly there), else -1. Names over 16 bytes, names at the window
     * end and stale IDs fall back to the generic scan.
     */
    private int predicted(int entry, int q) {
        int s = entry - 1;
        if (s < 0 || s >= syms.size()) {
            return -1;
        }
        int len = syms.length(s);
        if (len > 16 || q + 16 > buf.length || q + len >= limit) {
            return -1;
        }
        int c = buf[q + len];
        if (c < 0 || c == ':' || XmlChars.ASCII_NAME_CHAR[c]) {
            return -1;
        }
        return syms.matchWords(s, buf, q, len) ? s : -1;
    }

    /** Scans an attribute value after the opening quote; records span/flags into slot i. */
    private int attrValue(int p, byte quote, int i) {
        mark = p;
        aStart[i] = p;
        aEnd[i] = p;
        savings = 0;
        int flags = 0;
        boolean dirty = false;
        for (;;) {
            byte[] b = buf;
            int lim = limit;
            byte[] cls = XmlChars.ATTR;
            // word-at-a-time candidate scan; the class table decides every candidate
            for (;;) {
                if (p + 8 <= lim) {
                    long m = Swar.attr(Swar.word(b, p));
                    if (m == 0) {
                        p += 8;
                        continue;
                    }
                    p += Swar.firstIndex(m);
                    if (cls[b[p] & 0xFF] == 0) {
                        p++;
                        continue;
                    }
                    break;
                }
                while (p < lim && cls[b[p] & 0xFF] == 0) {
                    p++;
                }
                break;
            }
            if (p >= lim) {
                p = need(p, 0);
                if (p - mark - savings > maxAttrLen) {
                    throw fail(XmlErrorCode.ATTRIBUTE_VALUE_LIMIT, "attribute value exceeds maxAttributeValueLength", p, maxAttrLen);
                }
                continue;
            }
            int c = b[p] & 0xFF;
            switch (cls[c]) {
                case XmlChars.C_QUOTE -> {
                    if (c == quote) {
                        int start = mark;
                        int len = p - start - savings;
                        if (len > maxAttrLen) {
                            throw fail(XmlErrorCode.ATTRIBUTE_VALUE_LIMIT, "attribute value exceeds maxAttributeValueLength", p,
                                    maxAttrLen);
                        }
                        aStart[i] = start;
                        aEnd[i] = p;
                        if (dirty) {
                            appendRun(p);
                            flags |= F_NORMALIZED;
                        }
                        aFlags[i] = flags;
                        aLen[i] = len;
                        return p + 1;
                    }
                    p++;
                }
                case XmlChars.C_LT -> throw fail(XmlErrorCode.LT_IN_ATTRIBUTE_VALUE, "'<' not allowed in attribute value", p);
                case XmlChars.C_AMP -> {
                    if (!dirty) {
                        dirty = true;
                        aNorm[i] = nLen;
                        copied = mark;
                    }
                    appendRun(p);
                    p = reference(p);
                    appendCp(refCp, p);
                    copied = p;
                    flags |= F_REF;
                }
                case XmlChars.C_CR -> {
                    flags |= F_CR;
                    if (!dirty) {
                        dirty = true;
                        aNorm[i] = nLen;
                        copied = mark;
                    }
                    p = need(p, 1);
                    appendRun(p);
                    appendCp(' ', p);
                    loc.cr(base + p, base + tok);
                    if (buf[p + 1] == '\n') {
                        loc.lf(base + p + 1, base + tok);
                        savings++;
                        p += 2;
                    } else {
                        p++;
                    }
                    copied = p;
                }
                case XmlChars.C_WS -> {
                    if (buf[p] == '\n') {
                        loc.lf(base + p, base + tok);
                    }
                    flags |= F_WS;
                    if (!dirty) {
                        dirty = true;
                        aNorm[i] = nLen;
                        copied = mark;
                    }
                    appendRun(p);
                    appendCp(' ', p);
                    p++;
                    copied = p;
                }
                case XmlChars.C_HIGH -> {
                    p = multibyte(p);
                    flags |= F_NONASCII;
                }
                default -> throw fail(XmlErrorCode.INVALID_CHARACTER, "control character not allowed", p);
            }
        }
    }

    private void ensureN(int need, int at) {
        if (need <= nbuf.length) {
            return;
        }
        int cap = MemoryBudget.nextCapacity(nbuf.length, need, 256);
        long ob = MemoryBudget.bytesOf(nbuf.length, 1);
        long nb = MemoryBudget.bytesOf(cap, 1);
        if (cap < 0 || !budget.grow(ob, nb, () -> nbuf = Arrays.copyOf(nbuf, cap))) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "normalized values exceed the working memory budget", at, budget.limit());
        }
        nReserved += nb - ob;
    }

    /** Appends raw bytes [copied, to) of the current value. */
    private void appendRun(int to) {
        int n = to - copied;
        if (n > 0) {
            ensureN(nLen + n, to);
            System.arraycopy(buf, copied, nbuf, nLen, n);
            nLen += n;
        }
    }

    private void appendCp(int cp, int at) {
        ensureN(nLen + 4, at);
        nLen = Utf8.encode(cp, nbuf, nLen);
    }

    private void growAttributes(int at) {
        int cap = MemoryBudget.nextCapacity(aSym.length, aSym.length + 1L, 16);
        long ob = 7 * MemoryBudget.bytesOf(aSym.length, 4);
        long nb = 7 * MemoryBudget.bytesOf(cap, 4);
        if (cap < 0 || !budget.grow(ob, nb, () -> {
            aSym = Arrays.copyOf(aSym, cap);
            aUri = Arrays.copyOf(aUri, cap);
            aStart = Arrays.copyOf(aStart, cap);
            aEnd = Arrays.copyOf(aEnd, cap);
            aFlags = Arrays.copyOf(aFlags, cap);
            aLen = Arrays.copyOf(aLen, cap);
            aNorm = Arrays.copyOf(aNorm, cap);
        })) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "attribute table exceeds the working memory budget", at, budget.limit());
        }
        arraysReserved += nb - ob;
    }

    private void commitStartTag(int sym, boolean empty) {
        int nameAt = tok + 1;
        if (!syms.validQName(sym)) {
            throw qnameError(nameAt);
        }
        if (depth >= maxDepth) {
            throw fail(XmlErrorCode.DEPTH_LIMIT, "element nesting exceeds maxDepth", tok, maxDepth);
        }
        int n = nAttr;
        // lexical duplicates (same qualified name), including namespace declarations
        if (n > 1) {
            // lexical duplicates: O(n) with per-symbol stamps
            syms.newRound();
            for (int i = 0; i < n; i++) {
                if (!syms.markSeen(aSym[i])) {
                    throw duplicate(true, i);
                }
            }
        }
        int mark0 = scopes.mark();
        // namespace declarations
        int kept = 0;
        for (int i = 0; i < n; i++) {
            int a = aSym[i];
            if (!syms.validQName(a)) {
                throw qnameError(aStart[i]);
            }
            int pfx = syms.prefix(a);
            if (a == SymbolTable.XMLNS) {
                declare(SymbolTable.EMPTY, i);
            } else if (pfx == SymbolTable.XMLNS) {
                declare(syms.local(a), i);
            } else {
                // keep as attribute (compact in place)
                if (kept != i) {
                    aSym[kept] = a;
                    aStart[kept] = aStart[i];
                    aEnd[kept] = aEnd[i];
                    aFlags[kept] = aFlags[i];
                    aLen[kept] = aLen[i];
                    aNorm[kept] = aNorm[i];
                }
                kept++;
            }
        }
        nAttr = kept;
        // element name
        int pfx = syms.prefix(sym);
        if (pfx == SymbolTable.XMLNS) {
            throw fail(XmlErrorCode.RESERVED_NAMESPACE_BINDING, "element name uses the reserved prefix xmlns", nameAt);
        }
        int uri = scopes.uri(pfx < 0 ? SymbolTable.EMPTY : pfx);
        if (uri == NamespaceScopes.UNBOUND) {
            throw fail(XmlErrorCode.UNBOUND_PREFIX, "element prefix is not bound", nameAt);
        }
        // attribute names
        boolean anyPrefixed = false;
        for (int i = 0; i < kept; i++) {
            int ap = syms.prefix(aSym[i]);
            if (ap < 0) {
                aUri[i] = UriTable.NONE;
            } else {
                anyPrefixed = true;
                int u = scopes.uri(ap);
                if (u == NamespaceScopes.UNBOUND) {
                    throw fail(XmlErrorCode.UNBOUND_PREFIX, "attribute prefix is not bound", aStart[i]);
                }
                aUri[i] = u;
            }
        }
        if (kept > 1 && anyPrefixed) {
            // without prefixed attributes every attribute is in no namespace, so expanded == lexical (already checked)
            checkDuplicates(false);
        }
        // push
        if (depth == stSym.length) {
            growStack();
        }
        stSym[depth] = sym;
        stUri[depth] = uri;
        stMark[depth] = mark0;
        depth++;
        state = S_CONTENT;
        elemSym = sym;
        elemUri = uri;
        eventOffset = base + tok;
        event = XmlEvent.START_ELEMENT;
        pendingEnd = empty;
    }

    private XmlException qnameError(int at) {
        if (quota.count >= quota.max) {
            return fail(XmlErrorCode.DISTINCT_NAMES_LIMIT, "too many distinct names", at, quota.max);
        }
        return fail(XmlErrorCode.INVALID_QNAME, "name is not a valid namespace-qualified name", at);
    }

    /** Processes namespace declaration attribute i binding {@code prefixSym}. */
    private void declare(int prefixSym, int i) {
        int len = aLen[i];
        int uri;
        if ((aFlags[i] & F_NORMALIZED) == 0) {
            uri = uris.intern(buf, aStart[i], len);
        } else {
            uri = uris.intern(nbuf, aNorm[i], len);
        }
        if (uri < 0) {
            throw internFailure(uri, aStart[i]);
        }
        if (prefixSym == SymbolTable.EMPTY) {
            if (uri == UriTable.XML_NS || uri == UriTable.XMLNS_NS) {
                throw fail(XmlErrorCode.RESERVED_NAMESPACE_BINDING, "reserved namespace cannot be the default namespace", aStart[i]);
            }
        } else if (prefixSym == SymbolTable.XMLNS) {
            throw fail(XmlErrorCode.RESERVED_NAMESPACE_BINDING, "the xmlns prefix must not be declared", aStart[i]);
        } else if (prefixSym == SymbolTable.XML) {
            if (uri != UriTable.XML_NS) {
                throw fail(XmlErrorCode.RESERVED_NAMESPACE_BINDING, "the xml prefix must be bound to the XML namespace", aStart[i]);
            }
        } else {
            if (uri == UriTable.NONE) {
                throw fail(XmlErrorCode.EMPTY_PREFIX_BINDING, "a prefix cannot be bound to the empty namespace name", aStart[i]);
            }
            if (uri == UriTable.XML_NS || uri == UriTable.XMLNS_NS) {
                throw fail(XmlErrorCode.RESERVED_NAMESPACE_BINDING, "reserved namespace bound to another prefix", aStart[i]);
            }
        }
        if (!scopes.bind(prefixSym, uri)) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "namespace scopes exceed the working memory budget", aStart[i],
                    budget.limit());
        }
        if (nNs == nsPrefix.length) {
            int cap = MemoryBudget.nextCapacity(nNs, nNs + 1L, 8);
            long ob = 2 * MemoryBudget.bytesOf(nNs, 4);
            long nb = 2 * MemoryBudget.bytesOf(cap, 4);
            if (cap < 0 || !budget.grow(ob, nb, () -> {
                nsPrefix = Arrays.copyOf(nsPrefix, cap);
                nsUri = Arrays.copyOf(nsUri, cap);
            })) {
                throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "namespace declarations exceed the working memory budget",
                        aStart[i], budget.limit());
            }
            arraysReserved += nb - ob;
        }
        nsPrefix[nNs] = prefixSym;
        nsUri[nNs] = uri;
        nNs++;
    }

    void ensureScratch(int n, int at) {
        if (scratch.length >= n) {
            return;
        }
        int cap = MemoryBudget.nextCapacity(scratch.length, n, 256);
        long ob = MemoryBudget.bytesOf(scratch.length, 1);
        long nb = MemoryBudget.bytesOf(cap, 1);
        // the old scratch holds no live data: it is dropped before the new one is allocated
        if (cap < 0 || !budget.tryReserve(nb - Math.min(nb, ob))) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "value scratch exceeds the working memory budget", at, budget.limit());
        }
        scratch = NO_BYTES;
        scratchReserved += nb - ob;
        scratch = new byte[cap];
    }

    /**
     * Duplicate detection. Lexical: same qualified-name symbol. Expanded: same (namespace URI,
     * local name) among non-declaration attributes. Quadratic for small counts, hashed above.
     */
    private void checkDuplicates(boolean lexical) {
        int n = nAttr;
        if (n <= 12) {
            for (int i = 1; i < n; i++) {
                for (int j = 0; j < i; j++) {
                    if (lexical ? aSym[i] == aSym[j] : (aUri[i] == aUri[j] && syms.local(aSym[i]) == syms.local(aSym[j]))) {
                        throw duplicate(lexical, i);
                    }
                }
            }
            return;
        }
        int cap = Integer.highestOneBit(Math.max(n, 1) * 4 - 1) << 1; // n <= maxAttributes, bounded by the attribute arrays
        if (dupKey.length < cap) {
            long ob = MemoryBudget.bytesOf(dupKey.length, 8) + MemoryBudget.bytesOf(dupStamp.length, 4);
            long nb = MemoryBudget.bytesOf(cap, 8) + MemoryBudget.bytesOf(cap, 4);
            // old index contents are not needed: drop before allocating
            if (!budget.tryReserve(nb - Math.min(nb, ob))) {
                throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "attribute index exceeds the working memory budget", tok,
                        budget.limit());
            }
            arraysReserved += nb - ob;
            dupKey = NO_LONGS;
            dupStamp = NO_INTS;
            dupKey = new long[cap];
            dupStamp = new int[cap];
            dupGen = 0;
        }
        if (++dupGen == 0) {
            Arrays.fill(dupStamp, 0);
            dupGen = 1;
        }
        int mask = dupKey.length - 1;
        for (int i = 0; i < n; i++) {
            long key = lexical ? aSym[i] : ((long) aUri[i] << 32) | syms.local(aSym[i]);
            int h = (int) (key * 0x9E3779B97F4A7C15L >>> 40);
            for (int s = h & mask; ; s = (s + 1) & mask) {
                if (dupStamp[s] != dupGen) {
                    dupStamp[s] = dupGen;
                    dupKey[s] = key;
                    break;
                }
                if (dupKey[s] == key) {
                    throw duplicate(lexical, i);
                }
            }
        }
    }

    private XmlException duplicate(boolean lexical, int i) {
        return lexical
                ? fail(XmlErrorCode.DUPLICATE_ATTRIBUTE, "duplicate attribute", aStart[i])
                : fail(XmlErrorCode.DUPLICATE_EXPANDED_ATTRIBUTE, "attributes with the same expanded name", aStart[i]);
    }

    private void growStack() {
        int cap = MemoryBudget.nextCapacity(stSym.length, stSym.length + 1L, 32);
        long ob = 3 * MemoryBudget.bytesOf(stSym.length, 4);
        long nb = 3 * MemoryBudget.bytesOf(cap, 4);
        if (cap < 0 || !budget.grow(ob, nb, () -> {
            stSym = Arrays.copyOf(stSym, cap);
            stUri = Arrays.copyOf(stUri, cap);
            stMark = Arrays.copyOf(stMark, cap);
        })) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "element stack exceeds the working memory budget", tok, budget.limit());
        }
        arraysReserved += nb - ob;
    }

    private void pop() {
        depth--;
        scopes.unwind(stMark[depth]);
        if (depth == 0) {
            state = S_EPILOG;
        }
    }

    private XmlEvent endTag(int p) {
        // p at '<', buf[p+1] == '/'
        int sym = stSym[depth - 1];
        int len = syms.length(sym);
        int o = syms.offset(sym);
        byte[] pool = syms.pool();
        p = ensure(p, 2 + len);
        if (p + 2 + len >= limit) {
            // input ends inside the end tag: a mismatch in the available bytes is still a mismatch
            int have = Math.max(0, Math.min(len, limit - (p + 2)));
            if (!Arrays.equals(buf, p + 2, p + 2 + have, pool, o, o + have)) {
                throw fail(XmlErrorCode.MISMATCHED_END_TAG, "end tag does not match the open element", p);
            }
            throw fail(XmlErrorCode.UNEXPECTED_EOF, "unexpected end of input", limit);
        }
        boolean same = len <= 16 && p + 18 <= buf.length ? syms.matchWords(sym, buf, p + 2, len)
                : Arrays.equals(buf, p + 2, p + 2 + len, pool, o, o + len);
        if (!same) {
            throw fail(XmlErrorCode.MISMATCHED_END_TAG, "end tag does not match the open element", p);
        }
        int q = p + 2 + len;
        int c = buf[q];
        if (c < 0) {
            long r = utf8(q);
            int cp = (int) (r >>> 32);
            if (XmlChars.isNameCharNoColon(cp)) {
                throw fail(XmlErrorCode.MISMATCHED_END_TAG, "end tag does not match the open element", tok);
            }
            throw fail(XmlErrorCode.MALFORMED_END_TAG, "invalid character in end tag", tok);
        }
        if (c == ':' || XmlChars.ASCII_NAME_CHAR[c]) {
            throw fail(XmlErrorCode.MISMATCHED_END_TAG, "end tag does not match the open element", p);
        }
        if (c != '>') {
            q = skipSpace(q);
            if (buf[q] != '>') {
                throw fail(XmlErrorCode.MALFORMED_END_TAG, "expected '>' in end tag", q);
            }
        }
        pos = q + 1;
        lastTagKey = (sym << 1) | 1;
        elemSym = sym;
        elemUri = stUri[depth - 1];
        eventOffset = base + tok;
        popPending = true;
        return event = XmlEvent.END_ELEMENT;
    }

    private XmlEvent text(int p) {
        mark = p;
        savings = 0;
        // Experiment C: whole-token candidate check on the first words. A text whose only candidate in its
        // first word is the terminating '<' (short values), or an indentation run LF + spaces + '<', is complete
        // without the general loop: same validation (every byte checked by the candidate mask), same state.
        if (p + 9 <= limit) {
            byte[] b = buf;
            long m = Swar.text(Swar.word(b, p));
            if (m == 0) {
                p += 8; // the first word is clean: the general loop continues after it
            } else {
                int i = Swar.firstIndex(m);
                if (b[p + i] == '<') {
                    return shortText(p + i, i);
                }
                if (i == 0 && b[p] == '\n') {
                    long spaces = Swar.word(b, p + 1) ^ 0x2020202020202020L;
                    int k = Long.numberOfTrailingZeros(spaces) >>> 3; // leading spaces after the LF (8 = all)
                    if (k < 8 && b[p + 1 + k] == '<') {
                        loc.lf(base + p, base + tok);
                        return shortText(p + 1 + k, k + 1);
                    }
                }
                p += i; // bytes before the first candidate are clean: no rescan
            }
        }
        int flags = 0;
        boolean dirty = false;
        for (;;) {
            byte[] b = buf;
            int lim = limit;
            byte[] cls = XmlChars.TEXT;
            // word-at-a-time candidate scan; the class table decides every candidate
            for (;;) {
                if (p + 8 <= lim) {
                    long m = Swar.text(Swar.word(b, p));
                    if (m == 0) {
                        p += 8;
                        continue;
                    }
                    p += Swar.firstIndex(m);
                    if (cls[b[p] & 0xFF] == 0) {
                        p++;
                        continue;
                    }
                    break;
                }
                while (p < lim && cls[b[p] & 0xFF] == 0) {
                    p++;
                }
                break;
            }
            if (p >= lim) {
                p = ensure(p, 0);
                if (p >= limit) {
                    throw fail(XmlErrorCode.UNCLOSED_ELEMENT, "end of input inside an element", limit);
                }
                if (p - mark - savings > maxTextLen) {
                    throw fail(XmlErrorCode.TEXT_LENGTH_LIMIT, "text exceeds maxTextLength", p, maxTextLen);
                }
                continue;
            }
            switch (cls[b[p] & 0xFF]) {
                case XmlChars.C_LT -> {
                    int len = p - mark - savings;
                    if (len > maxTextLen) {
                        throw fail(XmlErrorCode.TEXT_LENGTH_LIMIT, "text exceeds maxTextLength", p, maxTextLen);
                    }
                    pos = p;
                    tStart = mark;
                    tEnd = p;
                    if (dirty) {
                        appendRun(p);
                        flags |= F_NORMALIZED;
                    }
                    tFlags = flags;
                    tLen = len;
                    tMode = MODE_TEXT;
                    eventOffset = base + mark;
                    return event = XmlEvent.TEXT;
                }
                case XmlChars.C_AMP -> {
                    if (!dirty) {
                        dirty = true;
                        nLen = 0;
                        tNorm = 0;
                        copied = mark;
                    }
                    appendRun(p);
                    p = reference(p);
                    appendCp(refCp, p);
                    copied = p;
                    flags |= F_REF;
                }
                case XmlChars.C_CR -> {
                    flags |= F_CR;
                    if (!dirty) {
                        dirty = true;
                        nLen = 0;
                        tNorm = 0;
                        copied = mark;
                    }
                    p = ensure(p, 1);
                    if (p + 1 >= limit) {
                        throw fail(XmlErrorCode.UNCLOSED_ELEMENT, "end of input inside an element", limit);
                    }
                    appendRun(p);
                    appendCp('\n', p);
                    loc.cr(base + p, base + tok);
                    if (buf[p + 1] == '\n') {
                        loc.lf(base + p + 1, base + tok);
                        savings++;
                        p += 2;
                    } else {
                        p++;
                    }
                    copied = p;
                }
                case XmlChars.C_GT -> {
                    if (p - 2 >= mark && b[p - 1] == ']' && b[p - 2] == ']') {
                        throw fail(XmlErrorCode.CDATA_END_IN_TEXT, "']]>' not allowed in character data", p - 2);
                    }
                    p++;
                }
                case XmlChars.C_LF -> {
                    loc.lf(base + p, base + tok);
                    p++;
                }
                case XmlChars.C_HIGH -> {
                    p = multibyte(p);
                    flags |= F_NONASCII;
                }
                default -> throw fail(XmlErrorCode.INVALID_CHARACTER, "control character not allowed", p);
            }
        }
    }

    /** Ends a clean (no reference, CR or non-ASCII) text at the '<' at {@code end} with {@code len} bytes. */
    private XmlEvent shortText(int end, int len) {
        if (len > maxTextLen) {
            throw fail(XmlErrorCode.TEXT_LENGTH_LIMIT, "text exceeds maxTextLength", end, maxTextLen);
        }
        pos = end;
        tStart = mark;
        tEnd = end;
        tFlags = 0;
        tLen = len;
        tMode = MODE_TEXT;
        eventOffset = base + mark;
        return event = XmlEvent.TEXT;
    }

    private XmlEvent cdata(int p) {
        // p at "<![CDATA["
        p += 9;
        mark = p;
        savings = 0;
        int flags = 0;
        for (;;) {
            byte[] b = buf;
            int lim = limit;
            byte[] cls = XmlChars.CDATA;
            // word-at-a-time candidate scan; the class table decides every candidate
            for (;;) {
                if (p + 8 <= lim) {
                    long m = Swar.raw(Swar.word(b, p), Swar.RB);
                    if (m == 0) {
                        p += 8;
                        continue;
                    }
                    p += Swar.firstIndex(m);
                    if (cls[b[p] & 0xFF] == 0) {
                        p++;
                        continue;
                    }
                    break;
                }
                while (p < lim && cls[b[p] & 0xFF] == 0) {
                    p++;
                }
                break;
            }
            if (p >= lim) {
                p = need(p, 0);
                if (p - mark - savings > maxTextLen) {
                    throw fail(XmlErrorCode.TEXT_LENGTH_LIMIT, "CDATA section exceeds maxTextLength", p, maxTextLen);
                }
                continue;
            }
            switch (cls[b[p] & 0xFF]) {
                case XmlChars.C_SPECIAL -> { // ']'
                    p = need(p, 2);
                    if (buf[p + 1] == ']' && buf[p + 2] == '>') {
                        return rawEvent(XmlEvent.CDATA, p, flags, p + 3, XmlErrorCode.TEXT_LENGTH_LIMIT);
                    }
                    p++;
                }
                case XmlChars.C_CR -> {
                    flags |= F_CR;
                    p = need(p, 1);
                    loc.cr(base + p, base + tok);
                    if (buf[p + 1] == '\n') {
                        loc.lf(base + p + 1, base + tok);
                        savings++;
                        p += 2;
                    } else {
                        p++;
                    }
                }
                case XmlChars.C_LF -> {
                    loc.lf(base + p, base + tok);
                    p++;
                }
                case XmlChars.C_HIGH -> {
                    p = multibyte(p);
                    flags |= F_NONASCII;
                }
                default -> throw fail(XmlErrorCode.INVALID_CHARACTER, "control character not allowed", p);
            }
        }
    }

    private XmlEvent comment(int p) {
        // p at "<!--"
        p += 4;
        mark = p;
        savings = 0;
        int flags = 0;
        for (;;) {
            byte[] b = buf;
            int lim = limit;
            byte[] cls = XmlChars.COMMENT;
            // word-at-a-time candidate scan; the class table decides every candidate
            for (;;) {
                if (p + 8 <= lim) {
                    long m = Swar.raw(Swar.word(b, p), Swar.DASH);
                    if (m == 0) {
                        p += 8;
                        continue;
                    }
                    p += Swar.firstIndex(m);
                    if (cls[b[p] & 0xFF] == 0) {
                        p++;
                        continue;
                    }
                    break;
                }
                while (p < lim && cls[b[p] & 0xFF] == 0) {
                    p++;
                }
                break;
            }
            if (p >= lim) {
                p = need(p, 0);
                if (p - mark - savings > maxTextLen) {
                    throw fail(XmlErrorCode.TEXT_LENGTH_LIMIT, "comment exceeds maxTextLength", p, maxTextLen);
                }
                continue;
            }
            switch (cls[b[p] & 0xFF]) {
                case XmlChars.C_SPECIAL -> { // '-'
                    p = need(p, 1);
                    if (buf[p + 1] == '-') {
                        p = need(p, 2);
                        if (buf[p + 2] != '>') {
                            throw fail(XmlErrorCode.MALFORMED_COMMENT, "'--' not allowed in a comment", p);
                        }
                        return rawEvent(XmlEvent.COMMENT, p, flags, p + 3, XmlErrorCode.TEXT_LENGTH_LIMIT);
                    }
                    p++;
                }
                case XmlChars.C_CR -> {
                    flags |= F_CR;
                    p = need(p, 1);
                    loc.cr(base + p, base + tok);
                    if (buf[p + 1] == '\n') {
                        loc.lf(base + p + 1, base + tok);
                        savings++;
                        p += 2;
                    } else {
                        p++;
                    }
                }
                case XmlChars.C_LF -> {
                    loc.lf(base + p, base + tok);
                    p++;
                }
                case XmlChars.C_HIGH -> {
                    p = multibyte(p);
                    flags |= F_NONASCII;
                }
                default -> throw fail(XmlErrorCode.INVALID_CHARACTER, "control character not allowed", p);
            }
        }
    }

    private XmlEvent pi(int p) {
        // p at "<?"
        int end = name(p + 2);
        int nameAt = tok + 2;
        int tlen = end - mark;
        // PITarget ::= Name - ([Xx][Mm][Ll]); Namespaces: no colon
        if (tlen == 3 && (buf[mark] | 0x20) == 'x' && (buf[mark + 1] | 0x20) == 'm' && (buf[mark + 2] | 0x20) == 'l') {
            if (buf[mark] == 'x' && buf[mark + 1] == 'm' && buf[mark + 2] == 'l') {
                throw fail(XmlErrorCode.MISPLACED_XML_DECLARATION, "XML declaration is only allowed at the document start",
                        p);
            }
            throw fail(XmlErrorCode.RESERVED_PI_TARGET, "processing instruction target is reserved", nameAt);
        }
        for (int i = mark; i < end; i++) {
            if (buf[i] == ':') {
                throw fail(XmlErrorCode.INVALID_QNAME, "processing instruction target must not contain ':'", nameAt);
            }
        }
        int target = intern(mark, end);
        p = end;
        p = need(p, 0);
        byte c = buf[p];
        if (c == '?') {
            p = need(p, 1);
            if (buf[p + 1] != '>') {
                throw fail(XmlErrorCode.MALFORMED_PI, "expected '?>'", p);
            }
            piTarget = target;
            mark = p;
            savings = 0;
            return rawEvent(XmlEvent.PROCESSING_INSTRUCTION, p, 0, p + 2, XmlErrorCode.TEXT_LENGTH_LIMIT);
        }
        if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
            throw fail(XmlErrorCode.MALFORMED_PI, "whitespace required after processing instruction target", p);
        }
        p = skipSpace(p);
        mark = p;
        savings = 0;
        int flags = 0;
        for (;;) {
            byte[] b = buf;
            int lim = limit;
            byte[] cls = XmlChars.PI;
            // word-at-a-time candidate scan; the class table decides every candidate
            for (;;) {
                if (p + 8 <= lim) {
                    long m = Swar.raw(Swar.word(b, p), Swar.QM);
                    if (m == 0) {
                        p += 8;
                        continue;
                    }
                    p += Swar.firstIndex(m);
                    if (cls[b[p] & 0xFF] == 0) {
                        p++;
                        continue;
                    }
                    break;
                }
                while (p < lim && cls[b[p] & 0xFF] == 0) {
                    p++;
                }
                break;
            }
            if (p >= lim) {
                p = need(p, 0);
                if (p - mark - savings > maxTextLen) {
                    throw fail(XmlErrorCode.TEXT_LENGTH_LIMIT, "processing instruction exceeds maxTextLength", p, maxTextLen);
                }
                continue;
            }
            switch (cls[b[p] & 0xFF]) {
                case XmlChars.C_SPECIAL -> { // '?'
                    p = need(p, 1);
                    if (buf[p + 1] == '>') {
                        piTarget = target;
                        return rawEvent(XmlEvent.PROCESSING_INSTRUCTION, p, flags, p + 2, XmlErrorCode.TEXT_LENGTH_LIMIT);
                    }
                    p++;
                }
                case XmlChars.C_CR -> {
                    flags |= F_CR;
                    p = need(p, 1);
                    loc.cr(base + p, base + tok);
                    if (buf[p + 1] == '\n') {
                        loc.lf(base + p + 1, base + tok);
                        savings++;
                        p += 2;
                    } else {
                        p++;
                    }
                }
                case XmlChars.C_LF -> {
                    loc.lf(base + p, base + tok);
                    p++;
                }
                case XmlChars.C_HIGH -> {
                    p = multibyte(p);
                    flags |= F_NONASCII;
                }
                default -> throw fail(XmlErrorCode.INVALID_CHARACTER, "control character not allowed", p);
            }
        }
    }

    private XmlEvent rawEvent(XmlEvent ev, int valueEnd, int flags, int next, XmlErrorCode limitCode) {
        int len = valueEnd - mark - savings;
        if (len > maxTextLen) {
            throw fail(limitCode, "value exceeds maxTextLength", valueEnd, maxTextLen);
        }
        tStart = mark;
        tEnd = valueEnd;
        tFlags = flags;
        tLen = len;
        tMode = MODE_RAW;
        pos = next;
        eventOffset = base + tok;
        return event = ev;
    }

    public int stackSymbol(int level) {
        return stSym[level];
    }

    public long bytesConsumed() {
        return base + pos;
    }

    /**
     * Releases every budget reservation exactly once and drops all document state (input window
     * or caller array, normalized values, scratch, attribute/namespace/stack arrays, name tables).
     * Only END_DOCUMENT location, depth and counters are kept. Idempotent.
     */
    public void releaseResources() {
        if (released) {
            return;
        }
        if (event == XmlEvent.END_DOCUMENT && state == S_DONE) {
            endLocation = eventLocation();
        }
        released = true;
        syms.release();
        uris.release();
        scopes.release();
        budget.release(windowReserved + scratchReserved + nReserved + arraysReserved);
        nReserved = 0;
        windowReserved = 0;
        scratchReserved = 0;
        arraysReserved = 0;
        buf = NO_BYTES;
        window = null;
        pos = limit = tok = mark = 0;
        nbuf = NO_BYTES;
        scratch = NO_BYTES;
        stSym = stUri = stMark = NO_INTS;
        aSym = aUri = aStart = aEnd = aFlags = aLen = aNorm = NO_INTS;
        nsPrefix = nsUri = NO_INTS;
        dupKey = NO_LONGS;
        dupStamp = NO_INTS;
        predict = predictAttr = NO_INTS;
        nAttr = 0;
        nNs = 0;
    }

    /** Detected input encoding name (UTF-8, UTF-16LE, UTF-16BE, the charset name, or null for character input). */
    public String inputEncoding() {
        return switch (enc.family()) {
            case UTF8 -> "UTF-8";
            case UTF16LE -> "UTF-16LE";
            case UTF16BE -> "UTF-16BE";
            case SINGLE_BYTE -> enc.charset().name();
            case CHARS -> null;
        };
    }

    public String declaredVersion() {
        return declVersion;
    }

    public String declaredEncoding() {
        return declEncoding;
    }

    public Boolean declaredStandalone() {
        return declStandalone;
    }

    public boolean isReleased() {
        return released;
    }

    /** Retention caps: capacities above these are discarded when a lease ends. */
    static final int KEEP_WINDOW = 64 * 1024;
    static final int KEEP_VALUES = 64 * 1024;
    static final int KEEP_STACK = 256;
    static final int KEEP_ATTRS = 64;
    static final int KEEP_DUP = 256;

    /**
     * Ends a session lease: releases every reservation exactly once, drops the caller's
     * source and array, END_DOCUMENT location is computed, and every array above its retention cap
     * is replaced by its default size. Retained arrays hold no data that a later document can
     * observe (all counts and tables are reset by {@link #reset}).
     */
    public void endLease() {
        if (released) {
            return;
        }
        if (event == XmlEvent.END_DOCUMENT && state == S_DONE) {
            endLocation = eventLocation();
        }
        released = true;
        budget.release(windowReserved + scratchReserved + nReserved + arraysReserved);
        windowReserved = scratchReserved = nReserved = arraysReserved = 0;
        if (keepNames) {
            syms.releaseKeep(); // fragments of one document share its name tables
            uris.releaseKeep();
        } else {
            syms.clearForReuse();
            uris.clearForReuse();
        }
        scopes.clearForReuse();
        // the window is ours only for streaming sources; an in-memory source's array is the caller's
        buf = window != null && window.length <= KEEP_WINDOW ? window : null;
        window = buf;
        pos = limit = tok = mark = 0;
        nbuf = nbuf.length <= KEEP_VALUES ? nbuf : NO_BYTES;
        scratch = scratch.length <= KEEP_VALUES ? scratch : NO_BYTES;
        if (stSym.length > KEEP_STACK) {
            stSym = new int[32];
            stUri = new int[32];
            stMark = new int[32];
        }
        if (aSym.length > KEEP_ATTRS) {
            aSym = new int[16];
            aUri = new int[16];
            aStart = new int[16];
            aEnd = new int[16];
            aFlags = new int[16];
            aLen = new int[16];
            aNorm = new int[16];
        }
        if (nsPrefix.length > KEEP_ATTRS) {
            nsPrefix = new int[8];
            nsUri = new int[8];
        }
        if (dupKey.length > KEEP_DUP) {
            dupKey = NO_LONGS;
            dupStamp = NO_INTS;
        }
        nAttr = 0;
        nNs = 0;
    }

    /** The parser's own streaming window (retained across session leases); null when none. */
    private byte[] window;

    /** Re-initializes all document state for a new in-memory document (session reuse). */
    public void reset(byte[] data, int off, int len) {
        resetCommon(null);
        if (window != null) {
            // retained streaming window stays reachable: keep it reserved, or drop it if it does not fit
            long w = MemoryBudget.bytesOf(window.length, 1);
            if (budget.tryReserve(w)) {
                windowReserved = w;
            } else {
                window = null;
            }
        }
        buf = data;
        pos = off;
        limit = off + len;
        base = -off;
        eof = true;
        totalRead = len;
    }

    /**
     * Re-initializes all document state for a new streaming document (session reuse).
     *
     * @throws XmlException WORKING_MEMORY_LIMIT if the retained state cannot be re-reserved
     */
    public void reset(ByteInput in) {
        reset(in, Encodings.Detected.UTF8);
    }

    /** Session reuse for a streaming document in a detected encoding. */
    public void reset(ByteInput in, Encodings.Detected detected) {
        resetCommon(in);
        enc = detected;
        maxInput = detected.transcoded() ? Long.MAX_VALUE / 4 : configuredMaxInput;
        if (in instanceof TranscodingInput) {
            if (!budget.tryReserve(TranscodingInput.BUFFER_BYTES)) {
                throw initialBudget();
            }
            arraysReserved += TranscodingInput.BUFFER_BYTES;
        }
        if (window == null) {
            int w = adaptiveWindow();
            if (!budget.tryReserve(MemoryBudget.bytesOf(w, 1))) {
                throw initialBudget();
            }
            budget.release(MemoryBudget.bytesOf(w, 1));
            window = new byte[w];
        }
        windowReserved = MemoryBudget.bytesOf(window.length, 1);
        if (!budget.tryReserve(windowReserved)) {
            windowReserved = 0;
            throw initialBudget();
        }
        buf = window;
    }

    private void resetCommon(ByteInput in) {
        if (!released) {
            throw new IllegalStateException("previous lease not ended");
        }
        budget.reset();
        if (!keepNames) {
            quota.count = 0;
        }
        arraysReserved = 3 * MemoryBudget.bytesOf(stSym.length, 4) + 6 * MemoryBudget.bytesOf(aSym.length, 4)
                + 2 * MemoryBudget.bytesOf(nsPrefix.length, 4) + sized(dupKey.length, 8) + sized(dupStamp.length, 4)
                + sized(predict.length, 4) + sized(predictAttr.length, 4);
        nReserved = MemoryBudget.bytesOf(nbuf.length, 1) + MemoryBudget.bytesOf(aNorm.length, 4);
        scratchReserved = MemoryBudget.bytesOf(scratch.length, 1);
        if (!budget.tryReserve(arraysReserved + nReserved + scratchReserved)) {
            arraysReserved = nReserved = scratchReserved = 0;
            throw initialBudget();
        }
        try {
            if (keepNames) {
                syms.reReserve();
                uris.reReserve();
            } else {
                syms.reset();
                uris.reset();
            }
            scopes.reset();
        } catch (MemoryBudget.Exhausted e) {
            throw initialBudget();
        }
        loc.reset();
        src = in;
        enc = Encodings.Detected.UTF8;
        maxInput = configuredMaxInput;
        declarationSeen = false;
        declVersion = null;
        declEncoding = null;
        declStandalone = null;
        released = false;
        endLocation = null;
        pos = limit = 0;
        base = 0;
        eof = false;
        totalRead = 0;
        tok = mark = savings = copied = refCp = 0;
        lastTagKey = 0;
        predictCountdown = 64;
        state = S_INIT;
        pendingEnd = popPending = false;
        depth = 0;
        event = null;
        eventOffset = 0;
        elemSym = elemUri = 0;
        nAttr = nNs = 0;
        tStart = tEnd = tFlags = tLen = tNorm = 0;
        nLen = 0;
        tMode = 0;
        piTarget = 0;
    }

    /** Closes the source exactly once (owned sources only; borrowed ones are left open) and drops the reference. */
    public void closeInput() throws IOException {
        ByteInput s0 = src;
        src = null;
        if (s0 != null) {
            s0.close();
        }
    }

    public MemoryBudget memoryBudget() {
        return budget;
    }

    /** Bytes of location resolution work so far. */
    public long locationWork() {
        return loc.work();
    }

    /** True if the parser still references {@code o} (identity), directly or through its tables. */
    public boolean retains(Object o) {
        return o != null && (o == buf || o == nbuf || o == scratch || o == src || syms.references(o) || uris.references(o));
    }

    /**
     * Accounting estimate of every engine-owned array the parser currently references (the
     * caller's array of an in-memory source excluded). Must never exceed the reserved budget.
     */
    public long retainedArrayBytes() {
        long n = syms.retainedBytes() + uris.retainedBytes() + scopes.retainedBytes();
        if (window != null) { // own streaming window (an in-memory source's array is the caller's)
            n += MemoryBudget.bytesOf(window.length, 1);
        }
        n += sized(nbuf.length, 1) + sized(scratch.length, 1);
        n += 3 * sized(stSym.length, 4) + 7 * sized(aSym.length, 4) + 2 * sized(nsPrefix.length, 4);
        n += sized(dupKey.length, 8) + sized(dupStamp.length, 4);
        n += sized(predict.length, 4) + sized(predictAttr.length, 4);
        return n;
    }

    private static long sized(int len, int el) {
        return len == 0 ? 0 : MemoryBudget.bytesOf(len, el);
    }

    /** Signal: the scan reached the end of the fed bytes before end of input (control flow only, no stack). */
    public static final class NeedInput extends RuntimeException {
        static final NeedInput INSTANCE = new NeedInput();

        private NeedInput() {
            super(null, null, false, false);
        }
    }

    private boolean async;
    private boolean asyncEnded;
    private boolean overLimit;
    // token-start snapshot (every field a partial scan can change)
    private int sPos;
    private int sTok;
    private int sMark;
    private int sSavings;
    private int sCopied;
    private int sRefCp;
    private int sNLen;
    private boolean sDeclSeen;
    private String sDeclVersion;
    private String sDeclEncoding;
    private Boolean sDeclStandalone;
    private Encodings.Detected sEnc;
    private int sLastTagKey;
    private int sPredictCountdown;
    /** Bytes scanned by attempts that ended in NeedInput (linearity evidence). */
    private long rescanned;

    /** A parser in feeder mode over an initially empty UTF-8 window (adapted to the budget). */
    public static Parser async(XmlLimits limits) {
        return async(limits, Encodings.Detected.UTF8, 0);
    }

    /**
     * Feeder mode for a detected encoding (transcoded inputs are fed as UTF-8 by the feeder; their raw input limit is
     * enforced by the transcoder). {@code extraReserve} bytes (the feeder's own buffers) are reserved in this budget.
     */
    public static Parser async(XmlLimits limits, Encodings.Detected detected, long extraReserve) {
        Parser p = new Parser(limits, (ByteInput) null, -1, detected);
        if (extraReserve > 0) {
            if (!p.budget.tryReserve(extraReserve)) {
                throw p.initialBudget();
            }
            p.arraysReserved += extraReserve;
        }

        int w = p.adaptiveWindow();
        long r = MemoryBudget.bytesOf(w, 1);
        if (!p.budget.tryReserve(r)) {
            throw p.initialBudget();
        }
        p.windowReserved = r;
        p.buf = new byte[w];
        p.window = p.buf;
        p.async = true;
        return p;
    }

    /*
     * Token-start snapshot, minimal by audit: scans write the event fields (event, eventOffset, element,
     * text and PI fields), depth, state, pendingEnd and popPending only after their token is complete (no input is
     * read after those writes), and the deferred END/pop of the previous event runs before the snapshot. A partial scan
     * can change only the scan cursor (pos, tok, mark), value scratch (savings, copied, refCp, nLen), prediction state
     * (lastTagKey, predictCountdown), the XML declaration fields (initial state only) and the location tracker's scan
     * position; positional arrays are rewritten by the rescan, interning is idempotent, dupGen must keep advancing.
     */
    private void save() {
        sPos = pos;
        sTok = tok;
        sMark = mark;
        sSavings = savings;
        sCopied = copied;
        sRefCp = refCp;
        sNLen = nLen;
        sLastTagKey = lastTagKey;
        sPredictCountdown = predictCountdown;
        if (state == S_INIT) {
            sDeclSeen = declarationSeen;
            sDeclVersion = declVersion;
            sDeclEncoding = declEncoding;
            sDeclStandalone = declStandalone;
            sEnc = enc;
        }
        loc.mark();
    }

    private void restore() {
        rescanned += limit - sPos;
        pos = sPos;
        tok = sTok;
        mark = sMark;
        savings = sSavings;
        copied = sCopied;
        refCp = sRefCp;
        nLen = sNLen;
        lastTagKey = sLastTagKey;
        predictCountdown = sPredictCountdown;
        if (state == S_INIT) {
            declarationSeen = sDeclSeen;
            declVersion = sDeclVersion;
            declEncoding = sDeclEncoding;
            declStandalone = sDeclStandalone;
            enc = sEnc;
        }
        nAttr = 0;
        nNs = 0;
        loc.rewind();
    }

    /** Unconsumed bytes from the start of the pending token (the next scan's input). */
    public int pendingBytes() {
        return limit - pos;
    }

    public long rescannedBytes() {
        return rescanned;
    }

    public long fedBytes() {
        return totalRead;
    }

    /**
     * Copies up to {@code len} bytes into the window between scans. The window is compacted down to the
     * start of the last event's token (that event stays readable) and grown under the budget only when the unconsumed
     * bytes fill it. Returns the number of bytes accepted (0 only when the input limit is reached: the next scan then
     * fails with INPUT_SIZE_LIMIT).
     */
    public int feed(byte[] b, int off, int len) {
        if (!async || asyncEnded || released) {
            throw new IllegalStateException("feed() after endOfInput() or close");
        }
        if (len == 0) {
            return 0;
        }
        if (tok > 0 && limit - tok < buf.length) {
            int shift = tok;
            loc.beforeDiscard(buf, base, base + shift);
            System.arraycopy(buf, shift, buf, 0, limit - shift);
            limit -= shift;
            pos -= shift;
            tok = 0;
            mark -= shift;
            copied -= shift;
            base += shift;
            tStart -= shift;
            for (int i = 0; i < nAttr; i++) {
                aStart[i] -= shift;
                aEnd[i] -= shift;
            }
        }
        if (limit == buf.length) {
            growWindow();
        }
        long allowed = maxInput - totalRead;
        if (allowed <= 0) {
            overLimit = true;
            return 0;
        }
        int n = (int) Math.min(Math.min(len, buf.length - limit), allowed);
        System.arraycopy(b, off, buf, limit, n);
        limit += n;
        totalRead += n;
        return n;
    }

    private void growWindow() {
        int newCap = MemoryBudget.nextCapacity(buf.length, buf.length + 1L, 8);
        if (newCap < 0) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "token exceeds the maximum window size", limit, budget.limit());
        }
        long ob = MemoryBudget.bytesOf(buf.length, 1);
        long nb = MemoryBudget.bytesOf(newCap, 1);
        if (!budget.grow(ob, nb, () -> buf = window = Arrays.copyOf(buf, newCap))) {
            throw fail(XmlErrorCode.WORKING_MEMORY_LIMIT, "token does not fit the working memory budget", limit, budget.limit());
        }
        windowReserved += nb - ob;
    }

    private InputFailure inputFailure;

    /** A transcoding failure of the feeder, raised when the scan needs the bytes after the delivered ones. */
    public void inputFailed(InputFailure f) {
        if (inputFailure == null) {
            inputFailure = f;
        }
    }

    /** No more input: the next scans run with end-of-input semantics. */
    public void endOfInput() {
        asyncEnded = true;
    }

    public boolean inputEnded() {
        return asyncEnded;
    }

    /** True if byte {@code c} occurs in the window from absolute offset {@code fromAbs} (scan of newly fed bytes). */
    public boolean containsSince(long fromAbs, byte c1, byte c2) {
        for (int i = (int) Math.max(0, fromAbs - base); i < limit; i++) {
            byte c = buf[i];
            if (c == c1 || c == c2) {
                return true;
            }
        }
        return false;
    }

    public long windowEndOffset() {
        return base + limit;
    }

    public long pendingStartOffset() {
        return base + pos;
    }

    /** Absolute offset below which window compaction must not discard (an open record), or -1. */
    private long pinAbs = -1;

    /** Keeps the bytes from absolute offset {@code abs} in the window until {@link #unpin()} (the window may grow). */
    public void pin(long abs) {
        pinAbs = abs;
    }

    public void unpin() {
        pinAbs = -1;
    }

    public boolean utf8Input() {
        return !enc.transcoded();
    }

    /** Absolute offset just after the last consumed token. */
    public long consumedOffset() {
        return base + pos;
    }

    /** Copies the window bytes [fromAbs, toAbs) (they must be in the window: pinned or in-memory). */
    public void copyWindow(long fromAbs, long toAbs, byte[] dst, int dstOff) {
        int from = (int) (fromAbs - base);
        int n = (int) (toAbs - fromAbs);
        if (from < 0 || from + n > limit) {
            throw new IllegalStateException("range not in the window");
        }
        System.arraycopy(buf, from, dst, dstOff, n);
    }

    public long scopeEpoch() {
        return scopes.epoch();
    }

    /** The namespace bindings in scope (declared by the document), as {prefix, uri} string pairs. */
    public String[] inScopeNamespaces() {
        int d = scopes.declarations();
        int[] ps = new int[d];
        int[] us = new int[d];
        int n = scopes.inScope(ps, us);
        String[] r = new String[2 * n];
        for (int i = 0; i < n; i++) {
            r[2 * i] = ps[i] == SymbolTable.EMPTY ? "" : syms.string(ps[i]);
            r[2 * i + 1] = uris.string(us[i]);
        }
        return r;
    }

    /**
     * Session reuse for an owned record fragment: parses {@code data[off, off+len)} as one element whose
     * first byte is at absolute offset {@code absBase}, line {@code line}, column {@code column} of the enclosing
     * document, with the enclosing document's in-scope namespace bindings ({prefix, uri} pairs) pre-declared.
     */
    public void resetFragment(byte[] data, int off, int len, long absBase, long line, long column, String[] namespaces) {
        reset(data, off, len);
        applyFragment(off, absBase, line, column, namespaces);
    }

    /**
     * Keep symbol and URI tables across the fragments of one document: the names of all fragments are names of that
     * document, so the distinct-name quota still bounds them as in the sequential parse, and names are not re-interned
     * per record.
     */
    private boolean keepNames;

    /** A new parser for a first record fragment (later fragments reuse it through {@link #resetFragment}). */
    public static Parser fragment(XmlLimits limits, byte[] data, int off, int len, long absBase, long line, long column,
            String[] namespaces) {
        Parser p = new Parser(limits, data, off, len);
        p.keepNames = true;
        p.applyFragment(off, absBase, line, column, namespaces);
        return p;
    }

    private void applyFragment(int off, long absBase, long line, long column, String[] namespaces) {
        base = absBase - off;
        loc.continueAt(absBase, line, column);
        for (int i = 0; i + 1 < namespaces.length; i += 2) {
            byte[] pb = namespaces[i].getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int ps = pb.length == 0 ? SymbolTable.EMPTY : syms.lookup(pb, 0, pb.length);
            int u = uris.intern(namespaces[i + 1].getBytes(java.nio.charset.StandardCharsets.UTF_8), 0,
                    namespaces[i + 1].getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            if (ps < 0 || u < 0 || !scopes.bind(ps, u)) {
                throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "inherited namespace context exceeds the worker budget",
                        new XmlLocation(absBase, line, column), budget.limit(), null);
            }
        }
    }
}
