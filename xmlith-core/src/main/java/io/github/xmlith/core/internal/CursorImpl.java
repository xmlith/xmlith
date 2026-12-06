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
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import io.github.xmlith.StaleViewException;
import io.github.xmlith.Utf8Sink;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlName;

/**
 * Public cursor over {@link Parser}: lifecycle (OPEN, COMPLETED, FAILED, CLOSED), accessor
 * preconditions, value views with generation-stamped staleness detection, and resource
 * release. Single-threaded.
 */
public final class CursorImpl implements XmlCursor {
    private static final int OPEN = 0;
    private static final int COMPLETED = 1;
    private static final int FAILED = 2;
    private static final int CLOSED = 3;

    private static final int KIND_TEXT = -1;

    /** The parser workspace while the lease is active; null once completed, failed or closed. */
    private Parser p;
    /**
     * Receives the workspace when the lease ends (session reuse); null for a fresh cursor, and
     * cleared when the lease ends so a completed cursor or a stale view never keeps the session (and through it
     * a later document's workspace) reachable.
     */
    private LeaseOwner owner;
    private int state = OPEN;
    // minimal state kept after the lease ends
    private XmlEvent finalEvent;
    private int finalDepth;
    private XmlLocation finalLocation;
    private long finalHighWater;
    private long finalKernelHighWater;
    private long finalProjectionHighWater;
    /** Projection hook run first when the lease ends (releases projection reservations before hand-back). */
    private Runnable leaseListener;
    private Parser auditParser;
    /** True if the lease ended through an unexpected exception: the workspace must not be reused. */
    private boolean poisoned;

    /** Receives a parser workspace whose lease ended. */
    public interface LeaseOwner {
        void leaseEnded(Parser parser, boolean poisoned);
    }
    /**
     * View generation: strictly increasing 64-bit counter, advanced on every advance,
     * failure and close. Invariant: a value is never assigned twice, so an expired view can
     * never become valid again; exhausting the space fails the cursor instead of wrapping.
     * Views also hold this cursor's identity, so views of another cursor (another document or
     * session lease) can never match.
     */
    private long gen;
    private XmlException failure;
    private boolean released;
    /** Depth of borrowed-buffer callbacks in progress (reentrancy guard). */
    private int inCallback;
    // cache of the last normalized value: (gen, kind)
    private long cacheGen = -1;
    private int cacheKind;
    private int cacheLen;

    public CursorImpl(Parser parser) {
        this(parser, null);
    }

    public CursorImpl(Parser parser, LeaseOwner owner) {
        this.p = parser;
        this.auditParser = parser;
        this.owner = owner;
    }

    public boolean isReleased() {
        return released;
    }


    @Override
    public XmlEvent next() {
        if (state != OPEN) {
            throw stateError("next()");
        }
        noCallback("next()");
        bump();
        try {
            XmlEvent e = p.next();
            if (e == XmlEvent.END_DOCUMENT) {
                state = COMPLETED;
                releaseQuietly();
            }
            return e;
        } catch (XmlException e) {
            state = FAILED;
            failure = e;
            expire();
            releaseQuietly();
            throw e;
        } catch (RuntimeException | Error e) {
            state = FAILED;
            poisoned = true;
            expire();
            releaseQuietly();
            throw e;
        }
    }

    /** Advances the generation; never wraps. */
    private void bump() {
        if (gen == Long.MAX_VALUE) {
            state = FAILED;
            releaseQuietly();
            throw new IllegalStateException("view generation space exhausted; cursor failed");
        }
        gen++;
    }

    /** Advances the generation on terminal transitions (state already terminal, so views are stale regardless). */
    private void expire() {
        if (gen < Long.MAX_VALUE) {
            gen++;
        }
    }

    /** Feeder cursor: advanced only by {@link #pollAsync()}. */
    private boolean asyncMode;

    public void asyncMode() {
        asyncMode = true;
    }

    /**
     * Feeder advance: as {@link #next()}, but a scan that runs out of fed bytes returns null (the parser restored its
     * token-start state) instead of failing.
     */
    public XmlEvent pollAsync() {
        if (state != OPEN) {
            throw stateError("poll()");
        }
        if (inCallback > 0) {
            throw new IllegalStateException("poll() called inside a borrowed-buffer callback");
        }
        bump();
        try {
            XmlEvent e = p.next();
            if (e == XmlEvent.END_DOCUMENT) {
                state = COMPLETED;
                releaseQuietly();
            }
            return e;
        } catch (Parser.NeedInput n) {
            return null;
        } catch (XmlException e) {
            state = FAILED;
            failure = e;
            expire();
            releaseQuietly();
            throw e;
        } catch (RuntimeException | Error e) {
            state = FAILED;
            poisoned = true;
            expire();
            releaseQuietly();
            throw e;
        }
    }

    /** Terminal failure of a feeder cursor that is not a parse error (cancellation). */
    public void failAsync(XmlException e) {
        if (state == OPEN) {
            state = FAILED;
            failure = e;
            expire();
            releaseQuietly();
        }
    }

    private void noCallback(String op) {
        if (asyncMode && (op.startsWith("next") || op.startsWith("skip"))) {
            throw new IllegalStateException(op + " is not available on a feeder cursor: use AsyncXmlFeeder.poll()");
        }
        if (inCallback > 0) {
            throw new IllegalStateException(op + " called inside a borrowed-buffer callback (Utf8Sink); "
                    + "copy the bytes and advance after the callback returns");
        }
    }

    private void releaseQuietly() {
        if (released) {
            return;
        }
        released = true;
        try {
            p.closeInput();
        } catch (IOException ignored) {
            // close failures after completion/failure are not document errors; the first error is preserved
        } finally {
            endLease();
        }
    }

    /** Keeps the minimal completed-cursor state, hands the workspace back (or releases it) and drops the reference. */
    private void endLease() {
        Runnable cap = captureHook;
        captureHook = null;
        if (cap != null) {
            try {
                cap.run(); // the parallel coordinator copies an open record's pinned bytes before the window is released
            } catch (RuntimeException ignored) {
                // capture is best effort; the failure itself is reported by the caller
            }
        }
        Runnable l = leaseListener;
        leaseListener = null;
        if (l != null) {
            l.run(); // must not throw: releases projection reservations while the budget is still this lease's
        }
        Parser q = p;
        finalEvent = q.event;
        finalDepth = q.depth;
        finalLocation = q.event == XmlEvent.END_DOCUMENT ? q.eventLocation() : null;
        p = null;
        try {
            LeaseOwner o = owner;
            owner = null;
            if (o != null) {
                auditParser = null; // the workspace belongs to the session again
                o.leaseEnded(q, poisoned);
            } else {
                q.releaseResources();
            }
        } finally {
            finalHighWater = q.memoryBudget().highWater();
            finalKernelHighWater = q.memoryBudget().kernelHighWater();
            finalProjectionHighWater = q.memoryBudget().projectionHighWater();
        }
    }

    @Override
    public void close() {
        if (state == CLOSED) {
            return;
        }
        noCallback("close()");
        state = CLOSED;
        expire();
        if (!released) {
            released = true;
            try {
                p.closeInput();
            } catch (IOException e) {
                throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "closing the source failed", XmlLocation.UNKNOWN, -1, e);
            } finally {
                endLease();
            }
        }
    }

    // Symbol-level access for compiled matching. Valid only while the lease is active and for the event types
    // noted; callers (io.github.xmlith.project) check the event first. IDs are per document.

    /** Local-name symbol of the current START_ELEMENT/END_ELEMENT. */
    public int elementLocalSymbol() {
        return p.syms.local(p.elemSym);
    }

    /** Namespace URI id of the current START_ELEMENT/END_ELEMENT. */
    public int elementUriId() {
        return p.elemUri;
    }

    public int attributeLocalSymbol(int i) {
        return p.syms.local(p.aSym[i]);
    }

    public int attributeUriId(int i) {
        return p.aUri[i];
    }

    /** Distinct symbols so far (grows monotonically within a document; lets callers skip re-resolution). */
    public int symbolCount() {
        return p.syms.size();
    }

    public int uriCount() {
        return p.uris.size();
    }

    /** Symbol id of {@code utf8} in this document, or -1 if the document has not used it yet. */
    public int findSymbol(byte[] utf8) {
        return p.syms.find(utf8, 0, utf8.length);
    }

    /** URI id of {@code utf8} in this document, or -1 if not declared yet. */
    public int findUri(byte[] utf8) {
        return p.uris.find(utf8, 0, utf8.length);
    }

    /**
     * Registers the projection's lease-end hook (at most one). It runs before the workspace is handed back or
     * released, on completion, failure and close, and must release every projection reservation.
     */
    private Runnable captureHook;

    /** Runs {@code hook} at lease end before anything is released (window still readable). */
    public void onLeaseEndCapture(Runnable hook) {
        captureHook = hook;
    }

    public void onLeaseEnd(Runnable listener) {
        if (p == null || leaseListener != null) {
            throw new IllegalStateException("lease not active or listener already registered");
        }
        leaseListener = listener;
    }

    /** The working-memory budget of the active lease (projection partition users only). */
    public MemoryBudget budget() {
        if (p == null) {
            throw new IllegalStateException("lease not active");
        }
        return p.memoryBudget();
    }

    /** Internal (UTF-8) stream offset of the start of the current event. */
    public long eventStartOffset() {
        return p.eventOffset;
    }

    /** Internal (UTF-8) stream offset just after the bytes consumed for the current event. */
    public long consumedOffset() {
        return p.base + p.pos;
    }

    // The projection does not need TEXT/COMMENT/PI events between elements, nor any event of a skipped subtree.
    // These loops drive the same parser (same grammar, validation, limits and error locations) without returning
    // those events through the public cursor; they stop early at the first event that ends beyond
    // {@code maxConsumed} so the caller raises the record-size error exactly where per-event checking would.
    // The view generation is advanced once per call: no view of a swallowed event can exist.

    /**
     * Advances to the next START_ELEMENT, END_ELEMENT or END_DOCUMENT, or to the first event that ends beyond
     * {@code maxConsumed} (internal offset).
     */
    public XmlEvent nextTag(long maxConsumed) {
        if (state != OPEN) {
            throw stateError("next()");
        }
        noCallback("next()");
        bump();
        try {
            for (;;) {
                XmlEvent e = p.next();
                if (e == XmlEvent.START_ELEMENT || e == XmlEvent.END_ELEMENT) {
                    return e;
                }
                if (e == XmlEvent.END_DOCUMENT) {
                    state = COMPLETED;
                    releaseQuietly();
                    return e;
                }
                if (p.base + p.pos > maxConsumed) {
                    return e;
                }
            }
        } catch (XmlException e) {
            state = FAILED;
            failure = e;
            expire();
            releaseQuietly();
            throw e;
        } catch (RuntimeException | Error e) {
            state = FAILED;
            poisoned = true;
            expire();
            releaseQuietly();
            throw e;
        }
    }

    /**
     * From a START_ELEMENT, consumes (fully validating) its subtree through the matching END_ELEMENT; returns true
     * there, or false at the first event that ends beyond {@code maxConsumed}.
     */
    public boolean skipSubtree(long maxConsumed) {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "skipSubtree");
        noCallback("skipSubtree()");
        bump();
        int target = p.depth;
        try {
            for (;;) {
                XmlEvent e = p.next();
                if (e == XmlEvent.END_ELEMENT && p.depth == target) {
                    return true;
                }
                if (p.base + p.pos > maxConsumed) {
                    return false;
                }
            }
        } catch (XmlException e) {
            state = FAILED;
            failure = e;
            expire();
            releaseQuietly();
            throw e;
        } catch (RuntimeException | Error e) {
            state = FAILED;
            poisoned = true;
            expire();
            releaseQuietly();
            throw e;
        }
    }

    /** Configured record-size limit (XmlLimits.maxRecordBytes). */
    /** True when the input is UTF-8 (window offsets are byte offsets; parallel records are copied from the window). */
    public boolean utf8Input() {
        return p != null && p.utf8Input();
    }

    public long maxRecordBytes() {
        return p.maxRecordBytes;
    }

    /** Normalized UTF-8 bytes of value {@code kind} (-1 = current text/CDATA, i = attribute i): array, offset, length. */
    public byte[] valueArray(int kind) {
        return bytes(kind);
    }

    public int valueOffset(int kind) {
        return offset(kind);
    }

    public int valueLength(int kind) {
        return length(kind);
    }


    /** The parser while the lease is active; for a fresh cursor, the released parser after completion (audit only). */
    public Parser parser() {
        return p != null ? p : auditParser;
    }

    /** True if the cursor still references a parser workspace through its lease (it must not once released). */
    public boolean holdsWorkspace() {
        return p != null;
    }

    public long generation() {
        return gen;
    }

    /** Peak managed working-memory reservation of this document (kernel + projection). */
    public long managedHighWater() {
        return p != null ? p.memoryBudget().highWater() : finalHighWater;
    }

    /** Peak kernel-partition reservation of this document. */
    public long kernelHighWater() {
        return p != null ? p.memoryBudget().kernelHighWater() : finalKernelHighWater;
    }

    /** Peak projection-partition reservation of this document. */
    public long projectionHighWater() {
        return p != null ? p.memoryBudget().projectionHighWater() : finalProjectionHighWater;
    }

    /** Test seam: moves the generation counter forward only (never backward), to exercise rollover without billions of events. */
    public void advanceGenerationForTest(long delta) {
        if (delta < 0 || gen + delta < gen) {
            throw new IllegalArgumentException("generations only move forward");
        }
        gen += delta;
    }

    private IllegalStateException stateError(String op) {
        String s = switch (state) {
            case COMPLETED -> "cursor completed (END_DOCUMENT reached)";
            case FAILED -> "cursor failed; only close() is allowed";
            case CLOSED -> "cursor closed";
            default -> "cursor not ready";
        };
        IllegalStateException ex = new IllegalStateException(op + ": " + s);
        if (failure != null) {
            ex.initCause(failure);
        }
        return ex;
    }

    private void readable() {
        if (state == FAILED || state == CLOSED) {
            throw stateError("accessor");
        }
        if (ev() == null) {
            throw new IllegalStateException("next() has not been called");
        }
    }

    private XmlEvent ev() {
        return p != null ? p.event : finalEvent;
    }

    private void require(XmlEvent a, XmlEvent b, String what) {
        XmlEvent e = ev();
        if ((e != a && e != b) || state >= FAILED) {
            readable();
            throw new IllegalStateException(what + " is not available for event " + e);
        }
    }


    @Override
    public XmlEvent event() {
        if (state == FAILED || state == CLOSED) {
            throw stateError("event()");
        }
        return ev();
    }

    @Override
    public int depth() {
        readable();
        return p != null ? p.depth : finalDepth;
    }

    @Override
    public XmlLocation location() {
        readable();
        if (p == null) {
            return finalLocation != null ? finalLocation : XmlLocation.UNKNOWN;
        }
        return p.eventLocation();
    }


    private void requireName() {
        require(XmlEvent.START_ELEMENT, XmlEvent.END_ELEMENT, "name");
    }

    @Override
    public XmlName name() {
        requireName();
        return new XmlName(p.uris.string(p.elemUri), localName0(p.elemSym), prefix0(p.elemSym));
    }

    @Override
    public String localName() {
        requireName();
        return localName0(p.elemSym);
    }

    @Override
    public String namespaceUri() {
        requireName();
        return p.uris.string(p.elemUri);
    }

    @Override
    public String prefix() {
        requireName();
        return prefix0(p.elemSym);
    }

    private String localName0(int sym) {
        return p.syms.string(p.syms.local(sym));
    }

    private String prefix0(int sym) {
        int pf = p.syms.prefix(sym);
        return pf < 0 ? "" : p.syms.string(pf);
    }


    private int attr(int i) {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "attribute");
        if (i < 0 || i >= p.nAttr) {
            throw new IndexOutOfBoundsException("attribute index " + i + " of " + p.nAttr);
        }
        return i;
    }

    @Override
    public int attributeCount() {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "attributeCount");
        return p.nAttr;
    }

    @Override
    public XmlName attributeName(int index) {
        int i = attr(index);
        return new XmlName(p.uris.string(p.aUri[i]), localName0(p.aSym[i]), prefix0(p.aSym[i]));
    }

    @Override
    public String attributeLocalName(int index) {
        return localName0(p.aSym[attr(index)]);
    }

    @Override
    public String attributeNamespaceUri(int index) {
        return p.uris.string(p.aUri[attr(index)]);
    }

    @Override
    public String attributePrefix(int index) {
        return prefix0(p.aSym[attr(index)]);
    }

    @Override
    public ValueView attributeValue(int index) {
        return new View(this, gen, attr(index));
    }

    @Override
    public int attributeIndex(String namespaceUri, String localName) {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "attributeIndex");
        for (int i = 0; i < p.nAttr; i++) {
            if (localName0(p.aSym[i]).equals(localName) && p.uris.string(p.aUri[i]).equals(namespaceUri)) {
                return i;
            }
        }
        return -1;
    }


    @Override
    public int namespaceDeclarationCount() {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "namespaceDeclarationCount");
        return p.nNs;
    }

    private int ns(int i) {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "namespace declaration");
        if (i < 0 || i >= p.nNs) {
            throw new IndexOutOfBoundsException("namespace declaration index " + i + " of " + p.nNs);
        }
        return i;
    }

    @Override
    public String namespaceDeclarationPrefix(int index) {
        return p.syms.string(p.nsPrefix[ns(index)]);
    }

    @Override
    public String namespaceDeclarationUri(int index) {
        return p.uris.string(p.nsUri[ns(index)]);
    }

    @Override
    public String namespaceUriForPrefix(String prefix) {
        readable();
        if (prefix.equals("xmlns")) {
            return UriTable.XMLNS_NS_URI;
        }
        if (p == null) {
            // completed: no element is open, only the predefined bindings are in scope
            return prefix.equals("xml") ? UriTable.XML_NS_URI : prefix.isEmpty() ? "" : null;
        }
        if (Utf8.firstUnpairedSurrogate(prefix) >= 0) {
            return null; // Not well-formed Unicode, so never an XML prefix; must not be looked up as '?'
        }
        byte[] b = prefix.getBytes(StandardCharsets.UTF_8);
        int sym = p.syms.find(b, 0, b.length);
        if (sym < 0) {
            return null;
        }
        int u = p.scopes.uri(sym);
        if (u == NamespaceScopes.UNBOUND) {
            return null;
        }
        return p.uris.string(u);
    }


    @Override
    public ValueView text() {
        readable();
        XmlEvent e = ev();
        if (e != XmlEvent.TEXT && e != XmlEvent.CDATA && e != XmlEvent.COMMENT && e != XmlEvent.PROCESSING_INSTRUCTION) {
            throw new IllegalStateException("text is not available for event " + e);
        }
        return new View(this, gen, KIND_TEXT);
    }

    @Override
    public String piTarget() {
        require(XmlEvent.PROCESSING_INSTRUCTION, XmlEvent.PROCESSING_INSTRUCTION, "piTarget");
        return p.syms.string(p.piTarget);
    }

    @Override
    public void skipSubtree() {
        require(XmlEvent.START_ELEMENT, XmlEvent.START_ELEMENT, "skipSubtree");
        noCallback("skipSubtree()");
        int target = p.depth;
        for (;;) {
            XmlEvent e = next();
            if (e == XmlEvent.END_ELEMENT && p.depth == target) {
                return;
            }
        }
    }


    private void checkView(long viewGen) {
        if (viewGen != gen || state == CLOSED || state == FAILED || p == null) {
            throw new StaleViewException();
        }
    }

    private int start(int kind) {
        return kind == KIND_TEXT ? p.tStart : p.aStart[kind];
    }

    private int end(int kind) {
        return kind == KIND_TEXT ? p.tEnd : p.aEnd[kind];
    }

    private int flags(int kind) {
        return kind == KIND_TEXT ? p.tFlags : p.aFlags[kind];
    }

    private int length(int kind) {
        return kind == KIND_TEXT ? p.tLen : p.aLen[kind];
    }

    /** Normalizes value {@code kind} into the scratch buffer (cached per generation). */
    private byte[] normalized(int kind) {
        if (cacheGen != gen || cacheKind != kind) {
            int s = start(kind);
            int e = end(kind);
            p.ensureScratch(e - s, s);
            int mode = kind == KIND_TEXT ? p.tMode : Parser.MODE_ATTR;
            cacheLen = ValueCodec.normalize(p.buf, s, e, mode, p.scratch, 0);
            cacheGen = gen;
            cacheKind = kind;
        }
        return p.scratch;
    }

    /** Borrowed (array, offset, length) of the normalized value; valid until the next call. */
    private byte[] bytes(int kind) {
        int f = flags(kind);
        if ((f & Parser.F_NORMALIZED) != 0) {
            return p.nbuf;          // normalized eagerly during scanning (text, attributes)
        }
        if ((f & Parser.F_NEEDS_NORMALIZATION) == 0) {
            return p.buf;           // raw span is the logical value (borrowed, no copy)
        }
        return normalized(kind);    // lazy (CDATA, comments, PIs containing CR)
    }

    private int offset(int kind) {
        int f = flags(kind);
        if ((f & Parser.F_NORMALIZED) != 0) {
            return kind == KIND_TEXT ? p.tNorm : p.aNorm[kind];
        }
        return (f & Parser.F_NEEDS_NORMALIZATION) == 0 ? start(kind) : 0;
    }

    private static final class View implements ValueView {
        private final CursorImpl c;
        private final long gen;
        private final int kind;

        View(CursorImpl c, long gen, int kind) {
            this.c = c;
            this.gen = gen;
            this.kind = kind;
        }

        @Override
        public int utf8Length() {
            c.checkView(gen);
            return c.length(kind);
        }

        @Override
        public void readUtf8(Utf8Sink sink) {
            c.checkView(gen);
            byte[] b = c.bytes(kind);
            int off = c.offset(kind);
            c.inCallback++;
            try {
                sink.accept(b, off, c.length(kind));
            } finally {
                c.inCallback--;
            }
            c.checkView(gen);
        }

        @Override
        public byte[] copyUtf8() {
            c.checkView(gen);
            byte[] b = c.bytes(kind);
            int off = c.offset(kind);
            byte[] out = new byte[c.length(kind)];
            System.arraycopy(b, off, out, 0, out.length);
            return out;
        }

        @Override
        public String asString() {
            c.checkView(gen);
            byte[] b = c.bytes(kind);
            int off = c.offset(kind);
            int len = c.length(kind);
            if ((c.flags(kind) & (Parser.F_NONASCII | Parser.F_REF)) == 0) {
                return new String(b, off, len, StandardCharsets.ISO_8859_1);
            }
            return new String(b, off, len, StandardCharsets.UTF_8);
        }

        @Override
        public boolean contentEquals(CharSequence s) {
            c.checkView(gen);
            byte[] b = c.bytes(kind);
            int i = c.offset(kind);
            int end = i + c.length(kind);
            int k = 0;
            int n = s.length();
            while (i < end) {
                int cp;
                byte x = b[i];
                if (x >= 0) {
                    cp = x;
                    i++;
                } else {
                    long r = Utf8.decode(b, i, end);
                    cp = (int) (r >>> 8);
                    i += (int) (r & 0xFF);
                }
                if (k >= n) {
                    return false;
                }
                int sc = Character.codePointAt(s, k);
                if (sc != cp) {
                    return false;
                }
                k += Character.charCount(sc);
            }
            return k == n;
        }

        @Override
        public long asLong() {
            c.checkView(gen);
            int off = c.offset(kind);
            return ValueCodec.parseLong(c.bytes(kind), off, off + c.length(kind), Long.MIN_VALUE, Long.MAX_VALUE, "long");
        }

        @Override
        public int asInt() {
            c.checkView(gen);
            int off = c.offset(kind);
            return (int) ValueCodec.parseLong(c.bytes(kind), off, off + c.length(kind), Integer.MIN_VALUE, Integer.MAX_VALUE,
                    "int");
        }

        @Override
        public boolean asBoolean() {
            c.checkView(gen);
            int off = c.offset(kind);
            return ValueCodec.parseBoolean(c.bytes(kind), off, off + c.length(kind));
        }

        @Override
        public BigDecimal asDecimal() {
            c.checkView(gen);
            int off = c.offset(kind);
            return ValueCodec.parseDecimal(c.bytes(kind), off, off + c.length(kind));
        }

        @Override
        public double asDouble() {
            c.checkView(gen);
            int off = c.offset(kind);
            return ValueCodec.parseDouble(c.bytes(kind), off, off + c.length(kind), false);
        }

        @Override
        public float asFloat() {
            c.checkView(gen);
            int off = c.offset(kind);
            return (float) ValueCodec.parseDouble(c.bytes(kind), off, off + c.length(kind), true);
        }

        @Override
        public java.math.BigInteger asBigInteger() {
            c.checkView(gen);
            int off = c.offset(kind);
            return ValueCodec.parseBigInteger(c.bytes(kind), off, off + c.length(kind));
        }

        @Override
        public java.time.LocalDate asLocalDate() {
            c.checkView(gen);
            int off = c.offset(kind);
            return ValueCodec.parseDate(c.bytes(kind), off, off + c.length(kind));
        }

        @Override
        public java.time.LocalDateTime asLocalDateTime() {
            c.checkView(gen);
            int off = c.offset(kind);
            return (java.time.LocalDateTime) ValueCodec.parseDateTime(c.bytes(kind), off, off + c.length(kind), false);
        }

        @Override
        public java.time.OffsetDateTime asOffsetDateTime() {
            c.checkView(gen);
            int off = c.offset(kind);
            return (java.time.OffsetDateTime) ValueCodec.parseDateTime(c.bytes(kind), off, off + c.length(kind), true);
        }

        @Override
        public String toString() {
            return "ValueView[" + (gen == c.gen && c.state != CLOSED && c.state != FAILED ? "live" : "stale") + "]";
        }
    }
}
