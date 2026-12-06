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
package io.github.xmlith.binding.spi;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.core.internal.ValueCodec;

/**
 * The only object generated codecs read: a single-threaded, per-document view over the kernel cursor.
 * Every byte is parsed by the kernel (same grammar, validation, limits and error locations); this class only
 * dispatches on kernel events by per-document symbol ids, accumulates simple content in bounded engine scratch and
 * converts it with the kernel converter profile. Not thread-safe; owned by one binding call.
 *
 * <p>Generated-code protocol: a codec's {@code read} is entered with the reader positioned on the element's
 * START_ELEMENT and must return with it on the matching END_ELEMENT. {@link #nextChild()} moves from a START_ELEMENT
 * (or a child's END_ELEMENT) to the next child START_ELEMENT or to the parent's END_ELEMENT. The {@code read*}
 * methods consume a simple-content element through its END_ELEMENT.
 */
public final class BindingReader {
    /** SPI version generated codecs are compiled against (checked in their static initializer). */
    public static final int ABI = 1;

    /** Called from each generated codec's static initializer with the ABI it was generated for. */
    public static void checkAbi(int generatedFor) {
        if (generatedFor != abi()) {
            throw new IllegalStateException("generated codec ABI " + generatedFor + " is not supported by this runtime (ABI " + abi()
                    + "); regenerate the codecs");
        }
    }

    private static int abi() {
        return ABI;
    }

    static final byte[] XSI = "http://www.w3.org/2001/XMLSchema-instance".getBytes(StandardCharsets.UTF_8);
    static final byte[] NIL = "nil".getBytes(StandardCharsets.UTF_8);
    static final byte[] TYPE = "type".getBytes(StandardCharsets.UTF_8);
    static final byte[] SCHEMA_LOCATION = "schemaLocation".getBytes(StandardCharsets.UTF_8);
    static final byte[] NO_NS_SCHEMA_LOCATION = "noNamespaceSchemaLocation".getBytes(StandardCharsets.UTF_8);
    /** Bytes charged per cached name-table resolution (object + two int arrays headers). */
    static final long NAMES_OVERHEAD = 64;
    static final int MAX_CACHED_TABLES = 4096;

    final CursorImpl c;
    private final int maxDepth;
    private final int maxListSize;
    private final int maxTextLength;
    private MemoryBudget budget;
    private long reserved;
    /** Internal offset beyond which the current record exceeds maxRecordBytes (Long.MAX_VALUE: no record). */
    private long limit = Long.MAX_VALUE;
    private long maxRecordBytes;
    private int depth;
    private byte[] scratch;
    private int len;
    private Names[] cache = new Names[8];
    private int cached;
    private Names last;
    private int xsiUri = -1;
    private int nilSym = -1;
    private int typeSym = -1;
    private int slSym = -1;
    private int nnslSym = -1;
    private boolean closed;
    /** Fusion observer; null on the default path. */
    private final EventTap tap;

    /**
     * Per-document resolution of one {@link NameTable}: symbol and URI ids, re-resolved for entries the document had
     * not used yet when its symbol or URI count grows.
     */
    public static final class Names {
        final NameTable table;
        final int[] sym;
        final int[] uri;
        int unresolved;
        int symCount = -1;
        int uriCount = -1;

        Names(NameTable t) {
            table = t;
            sym = new int[t.size()];
            uri = new int[t.size()];
            java.util.Arrays.fill(sym, -1);
            java.util.Arrays.fill(uri, -1);
            unresolved = t.size() * 2;
        }
    }

    /**
     * Wraps an open cursor of this engine positioned before its first event. Reserves the binding scratch in the
     * cursor's working-memory budget (projection partition) and releases it at lease end.
     */
    public BindingReader(XmlCursor cursor, int maxDepth, int maxListSize, int maxTextLength) {
        this(cursor, maxDepth, maxListSize, maxTextLength, null);
    }

    /** As the four-argument constructor, with a fusion {@link EventTap} that observes every consumed event. */
    public BindingReader(XmlCursor cursor, int maxDepth, int maxListSize, int maxTextLength, EventTap tap) {
        this.tap = tap;
        if (!(cursor instanceof CursorImpl ci)) {
            throw new IllegalArgumentException("binding requires a cursor of this engine");
        }
        this.c = ci;
        this.maxDepth = maxDepth;
        this.maxListSize = maxListSize;
        this.maxTextLength = maxTextLength;
        this.maxRecordBytes = ci.maxRecordBytes();
        try {
            this.budget = ci.budget();
            ci.onLeaseEnd(this::releaseMemory);
            reserve(256 + NAMES_OVERHEAD * 8);
        } catch (RuntimeException | Error x) {
            ci.close();
            throw x;
        }
        this.scratch = new byte[256];
    }


    private void reserve(long bytes) {
        if (budget == null) {
            throw new IllegalStateException("binding memory already released");
        }
        if (!budget.tryReserveProjection(bytes)) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "binding needs " + bytes + " more bytes of working memory (in use: "
                    + budget.used() + ")", location(), budget.limit(), null);
        }
        reserved += bytes;
    }

    private void releaseMemory() {
        if (tap != null) {
            tap.leaseEnded();
        }
        if (budget != null) {
            budget.releaseProjection(reserved);
            reserved = 0;
            budget = null;
        }
        scratch = null;
        cache = null;
        last = null;
    }

    /** Bytes of working memory the reader currently holds (tests). */
    public long reservedBytes() {
        return reserved;
    }


    /** Advances from the start of the document to the document element (prolog validated). */
    public void startDocument() {
        for (;;) {
            XmlEvent e = c.next();
            if (tap != null) {
                tap.event(e);
            }
            if (e == XmlEvent.START_ELEMENT) {
                return;
            }
            if (e == XmlEvent.END_DOCUMENT) {
                throw new IllegalStateException("document without element"); // the kernel rejects this first
            }
        }
    }

    /** After the document element's END_ELEMENT: validates the epilog through END_DOCUMENT. */
    public void endDocument() {
        for (;;) {
            XmlEvent e = c.next();
            if (tap != null) {
                tap.event(e);
            }
            if (e == XmlEvent.END_DOCUMENT) {
                return; // before: comments, PIs and whitespace only; anything else is a kernel error
            }
        }
    }

    /** Starts a streamed record at the current START_ELEMENT: the record-size limit applies from here. */
    public void beginRecord() {
        depth = 0; // a record always starts at binding depth 0; resets state left by a quarantined record
        long start = c.eventStartOffset();
        limit = maxRecordBytes >= Long.MAX_VALUE - start ? Long.MAX_VALUE : start + maxRecordBytes;
        sizeCheck();
    }

    public void endRecord() {
        limit = Long.MAX_VALUE;
    }

    private void sizeCheck() {
        if (c.consumedOffset() > limit) {
            throw new XmlException(XmlErrorCode.RECORD_SIZE_LIMIT, "record exceeds maxRecordBytes " + maxRecordBytes, c.location(),
                    maxRecordBytes, null);
        }
    }

    /** The kernel cursor (runtime framing only; generated code must not use it). */
    public XmlCursor cursor() {
        return c;
    }

    /** True if the current START_ELEMENT is the expanded name (runtime root matching; not on the hot path). */
    public boolean isElement(String namespaceUri, String localName) {
        return c.localName().equals(localName) && c.namespaceUri().equals(namespaceUri);
    }


    /** Called by a codec when it starts reading an element (bounded nesting). */
    public void enter() {
        if (++depth > maxDepth) {
            throw new XmlException(XmlErrorCode.BIND_DEPTH_LIMIT, "bound nesting deeper than maxDepth " + maxDepth, c.location(), maxDepth,
                    null);
        }
    }

    public void exit() {
        depth--;
    }


    /** Resolves {@code t} for this document (cached; no allocation after the first call per table). */
    public Names resolve(NameTable t) {
        Names n = last;
        if (n == null || n.table != t) {
            n = lookup(t);
            last = n;
        }
        if (n.unresolved > 0 && (n.symCount != c.symbolCount() || n.uriCount != c.uriCount())) {
            refresh(n);
        }
        return n;
    }

    private Names lookup(NameTable t) {
        for (int i = 0; i < cached; i++) {
            if (cache[i].table == t) {
                return cache[i];
            }
        }
        if (cached == MAX_CACHED_TABLES) {
            throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "more than " + MAX_CACHED_TABLES + " name tables in one document",
                    location(), MAX_CACHED_TABLES, null);
        }
        reserve(NAMES_OVERHEAD + MemoryBudget.bytesOf(t.size(), 8));
        if (cached == cache.length) {
            reserve(MemoryBudget.bytesOf(cache.length, 8));
            cache = java.util.Arrays.copyOf(cache, cache.length * 2);
        }
        Names n = new Names(t);
        cache[cached++] = n;
        return n;
    }

    private void refresh(Names n) {
        int left = 0;
        NameTable t = n.table;
        for (int i = 0; i < n.sym.length; i++) {
            if (n.sym[i] < 0) {
                n.sym[i] = c.findSymbol(t.localUtf8[i]);
            }
            if (n.uri[i] < 0) {
                n.uri[i] = c.findUri(t.uriUtf8[i]);
            }
            left += (n.sym[i] < 0 ? 1 : 0) + (n.uri[i] < 0 ? 1 : 0);
        }
        n.unresolved = left;
        n.symCount = c.symbolCount();
        n.uriCount = c.uriCount();
    }

    /** Index of the entry matching the current START_ELEMENT (tries {@code hint} first), or -1. */
    public int element(Names n, int hint) {
        int s = c.elementLocalSymbol();
        int u = c.elementUriId();
        int[] sym = n.sym;
        if (hint >= 0 && hint < sym.length && sym[hint] == s && n.uri[hint] == u) {
            return hint;
        }
        for (int i = 0; i < sym.length; i++) {
            if (sym[i] == s && n.uri[i] == u) {
                return i;
            }
        }
        if (n.unresolved > 0 && (n.symCount != c.symbolCount() || n.uriCount != c.uriCount())) {
            refresh(n);
            return element(n, hint);
        }
        return -1;
    }

    public int attributeCount() {
        return c.attributeCount();
    }

    /** Index of the entry matching attribute {@code i} of the current START_ELEMENT, or -1. */
    public int attribute(Names n, int i) {
        int s = c.attributeLocalSymbol(i);
        int u = c.attributeUriId(i);
        int[] sym = n.sym;
        for (int k = 0; k < sym.length; k++) {
            if (sym[k] == s && n.uri[k] == u) {
                return k;
            }
        }
        if (n.unresolved > 0 && (n.symCount != c.symbolCount() || n.uriCount != c.uriCount())) {
            refresh(n);
            return attribute(n, i);
        }
        return -1;
    }

    private void resolveXsi() {
        if (xsiUri < 0) {
            xsiUri = c.findUri(XSI);
        }
        if (xsiUri >= 0) {
            if (nilSym < 0) {
                nilSym = c.findSymbol(NIL);
            }
            if (typeSym < 0) {
                typeSym = c.findSymbol(TYPE);
            }
            if (slSym < 0) {
                slSym = c.findSymbol(SCHEMA_LOCATION);
            }
            if (nnslSym < 0) {
                nnslSym = c.findSymbol(NO_NS_SCHEMA_LOCATION);
            }
        }
    }

    /**
     * An attribute that is not mapped: xsi:nil (validated; {@code true} is BIND_NIL here because nillable mappings
     * check {@link #nil()} first), xsi:type (BIND_UNSUPPORTED), xsi:schemaLocation hints (ignored), otherwise the
     * unknown-attribute policy.
     */
    public void otherAttribute(int i, boolean skipUnknown) {
        resolveXsi();
        if (xsiUri >= 0 && c.attributeUriId(i) == xsiUri) {
            int s = c.attributeLocalSymbol(i);
            if (s == nilSym) {
                if (nilValue(i)) {
                    throw error(XmlErrorCode.BIND_NIL, "xsi:nil=\"true\" on <" + c.localName() + ">, which is not nillable");
                }
                return;
            }
            if (s == typeSym) {
                throw error(XmlErrorCode.BIND_UNSUPPORTED, "xsi:type is not supported (no polymorphic binding) on <" + c.localName() + ">");
            }
            if (s == slSym || s == nnslSym) {
                return; // hints only, never resolved
            }
        }
        if (!skipUnknown) {
            throw error(XmlErrorCode.BIND_UNKNOWN_ATTRIBUTE, "unknown attribute '" + c.attributeName(i).qualifiedName() + "' on <"
                    + c.localName() + ">");
        }
    }

    /** Attributes of a simple-content element without attribute mappings. */
    public void simpleAttributes(boolean skipUnknown) {
        for (int i = 0, n = c.attributeCount(); i < n; i++) {
            otherAttribute(i, skipUnknown);
        }
    }

    private boolean nilValue(int i) {
        try {
            return ValueCodec.parseBoolean(c.valueArray(i), c.valueOffset(i), c.valueOffset(i) + c.valueLength(i));
        } catch (XmlException x) {
            throw error(XmlErrorCode.BIND_NIL, "invalid xsi:nil value on <" + c.localName() + ">");
        }
    }

    /** True if the current START_ELEMENT carries xsi:nil="true" (validates the attribute's lexical form). */
    public boolean nil() {
        int n = c.attributeCount();
        if (n == 0) {
            return false;
        }
        resolveXsi();
        if (xsiUri < 0) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (c.attributeLocalSymbol(i) == nilSym && c.attributeUriId(i) == xsiUri) {
                return nilValue(i);
            }
        }
        return false;
    }

    /** Consumes a nil element: attributes per policy, no content at all (BIND_NIL otherwise). */
    public void nilContent(boolean skipUnknownAttributes) {
        String name = c.localName();
        for (int i = 0, n = c.attributeCount(); i < n; i++) {
            resolveXsi();
            if (!(c.attributeUriId(i) == xsiUri && c.attributeLocalSymbol(i) == nilSym)) {
                otherAttribute(i, skipUnknownAttributes);
            }
        }
        for (;;) {
            XmlEvent e = c.next();
            if (tap != null) {
                tap.event(e);
            }
            sizeCheck();
            if (e == XmlEvent.END_ELEMENT) {
                return;
            }
            if (e == XmlEvent.TEXT || e == XmlEvent.CDATA || e == XmlEvent.START_ELEMENT) {
                throw error(XmlErrorCode.BIND_NIL, "nil element <" + name + "> has content");
            }
        }
    }


    /**
     * Moves to the next child START_ELEMENT (true) or to the END_ELEMENT of the current parent (false). Whitespace,
     * comments and processing instructions are skipped; other text is BIND_UNEXPECTED_TEXT (element-only content).
     */
    public boolean nextChild() {
        for (;;) {
            XmlEvent e = c.next();
            if (tap != null) {
                tap.event(e);
            }
            if (c.consumedOffset() > limit) {
                sizeCheck();
            }
            switch (e) {
                case START_ELEMENT:
                    return true;
                case END_ELEMENT:
                    return false;
                case TEXT:
                case CDATA:
                    if (!whitespace()) {
                        throw error(XmlErrorCode.BIND_UNEXPECTED_TEXT, "non-whitespace text in element-only content");
                    }
                    break;
                default:
                    break; // comments, PIs
            }
        }
    }

    private boolean whitespace() {
        byte[] b = c.valueArray(-1);
        int o = c.valueOffset(-1);
        int e = o + c.valueLength(-1);
        for (int i = o; i < e; i++) {
            byte x = b[i];
            if (x != ' ' && x != '\n' && x != '\t' && x != '\r') {
                return false;
            }
        }
        return true;
    }

    /** Consumes the current element's subtree (fully validated by the kernel) through its END_ELEMENT. */
    public void skipElement() {
        if (tap != null) {
            tappedSkip();
            return;
        }
        if (!c.skipSubtree(limit)) {
            sizeCheck();
        }
    }

    /** With a tap: the skipped subtree is delivered event by event (ignored content is still validated). */
    private void tappedSkip() {
        int d = 1;
        while (d > 0) {
            XmlEvent e = c.next();
            tap.event(e);
            if (c.consumedOffset() > limit) {
                sizeCheck();
            }
            if (e == XmlEvent.START_ELEMENT) {
                d++;
            } else if (e == XmlEvent.END_ELEMENT) {
                d--;
            }
        }
    }

    /** Unmapped child element: SKIP consumes it, REJECT fails. */
    public void unknownElement(boolean skip) {
        if (!skip) {
            throw error(XmlErrorCode.BIND_UNKNOWN_ELEMENT, "unknown element <" + c.name().qualifiedName() + ">");
        }
        skipElement();
    }


    /** Accumulates the simple content of the current START_ELEMENT through its END_ELEMENT. */
    private void content() {
        len = 0;
        for (;;) {
            XmlEvent e = c.next();
            if (tap != null) {
                tap.event(e);
            }
            if (c.consumedOffset() > limit) {
                sizeCheck();
            }
            if (e == XmlEvent.TEXT || e == XmlEvent.CDATA) {
                append(c.valueArray(-1), c.valueOffset(-1), c.valueLength(-1));
            } else if (e == XmlEvent.END_ELEMENT) {
                return;
            } else if (e == XmlEvent.START_ELEMENT) {
                throw error(XmlErrorCode.BIND_UNEXPECTED_CHILD, "child element <" + c.localName() + "> in simple content");
            }
        }
    }

    private void append(byte[] b, int off, int n) {
        int need = len + n;
        if (need < 0 || need > maxTextLength) {
            throw new XmlException(XmlErrorCode.TEXT_LENGTH_LIMIT, "bound value too long", c.location(), maxTextLength, null);
        }
        if (need > scratch.length) {
            int cap = MemoryBudget.nextCapacity(scratch.length, need, 256);
            reserve(cap - scratch.length);
            scratch = java.util.Arrays.copyOf(scratch, cap);
        }
        System.arraycopy(b, off, scratch, len, n);
        len = need;
    }

    private XmlException conversion(XmlException x, String what) {
        return new XmlException(x.code(), x.getMessage() + " (" + what + ")", c.location(), x.limit(), x);
    }

    /** Simple content as an exact String (no trimming). */
    public String readString() {
        content();
        return new String(scratch, 0, len, StandardCharsets.UTF_8);
    }

    public long readLong() {
        content();
        try {
            return ValueCodec.parseLong(scratch, 0, len, Long.MIN_VALUE, Long.MAX_VALUE, "long");
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public int readInt() {
        content();
        try {
            return (int) ValueCodec.parseLong(scratch, 0, len, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public short readShort() {
        content();
        try {
            return (short) ValueCodec.parseLong(scratch, 0, len, Short.MIN_VALUE, Short.MAX_VALUE, "short");
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public byte readByte() {
        content();
        try {
            return (byte) ValueCodec.parseLong(scratch, 0, len, Byte.MIN_VALUE, Byte.MAX_VALUE, "byte");
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public boolean readBoolean() {
        content();
        try {
            return ValueCodec.parseBoolean(scratch, 0, len);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public double readDouble() {
        content();
        try {
            return ValueCodec.parseDouble(scratch, 0, len, false);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public float readFloat() {
        content();
        try {
            return (float) ValueCodec.parseDouble(scratch, 0, len, true);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public BigDecimal readDecimal() {
        content();
        try {
            return ValueCodec.parseDecimal(scratch, 0, len);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public BigInteger readBigInteger() {
        content();
        try {
            return ValueCodec.parseBigInteger(scratch, 0, len);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public LocalDate readDate() {
        content();
        try {
            return ValueCodec.parseDate(scratch, 0, len);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public LocalDateTime readDateTime() {
        content();
        try {
            return (LocalDateTime) ValueCodec.parseDateTime(scratch, 0, len, false);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public OffsetDateTime readOffsetDateTime() {
        content();
        try {
            return (OffsetDateTime) ValueCodec.parseDateTime(scratch, 0, len, true);
        } catch (XmlException x) {
            throw conversion(x, "element value");
        }
    }

    public <E extends Enum<E>> E readEnum(EnumTable<E> t) {
        content();
        E v = t.find(scratch, 0, len);
        if (v == null) {
            throw error(XmlErrorCode.BIND_INVALID_ENUM, "'" + new String(scratch, 0, len, StandardCharsets.UTF_8) + "' is not a lexical form of "
                    + t.typeName);
        }
        return v;
    }


    private byte[] ab(int i) {
        return c.valueArray(i);
    }

    private int as(int i) {
        return c.valueOffset(i);
    }

    private int ae(int i) {
        return c.valueOffset(i) + c.valueLength(i);
    }

    public String attributeString(int i) {
        return new String(ab(i), as(i), c.valueLength(i), StandardCharsets.UTF_8);
    }

    public long attributeLong(int i) {
        try {
            return ValueCodec.parseLong(ab(i), as(i), ae(i), Long.MIN_VALUE, Long.MAX_VALUE, "long");
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public int attributeInt(int i) {
        try {
            return (int) ValueCodec.parseLong(ab(i), as(i), ae(i), Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public short attributeShort(int i) {
        try {
            return (short) ValueCodec.parseLong(ab(i), as(i), ae(i), Short.MIN_VALUE, Short.MAX_VALUE, "short");
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public byte attributeByte(int i) {
        try {
            return (byte) ValueCodec.parseLong(ab(i), as(i), ae(i), Byte.MIN_VALUE, Byte.MAX_VALUE, "byte");
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public boolean attributeBoolean(int i) {
        try {
            return ValueCodec.parseBoolean(ab(i), as(i), ae(i));
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public double attributeDouble(int i) {
        try {
            return ValueCodec.parseDouble(ab(i), as(i), ae(i), false);
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public float attributeFloat(int i) {
        try {
            return (float) ValueCodec.parseDouble(ab(i), as(i), ae(i), true);
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public BigDecimal attributeDecimal(int i) {
        try {
            return ValueCodec.parseDecimal(ab(i), as(i), ae(i));
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public BigInteger attributeBigInteger(int i) {
        try {
            return ValueCodec.parseBigInteger(ab(i), as(i), ae(i));
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public LocalDate attributeDate(int i) {
        try {
            return ValueCodec.parseDate(ab(i), as(i), ae(i));
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public LocalDateTime attributeDateTime(int i) {
        try {
            return (LocalDateTime) ValueCodec.parseDateTime(ab(i), as(i), ae(i), false);
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public OffsetDateTime attributeOffsetDateTime(int i) {
        try {
            return (OffsetDateTime) ValueCodec.parseDateTime(ab(i), as(i), ae(i), true);
        } catch (XmlException x) {
            throw conversion(x, "attribute " + c.attributeLocalName(i));
        }
    }

    public <E extends Enum<E>> E attributeEnum(int i, EnumTable<E> t) {
        E v = t.find(ab(i), as(i), c.valueLength(i));
        if (v == null) {
            throw error(XmlErrorCode.BIND_INVALID_ENUM, "'" + attributeString(i) + "' is not a lexical form of " + t.typeName);
        }
        return v;
    }


    public XmlException error(XmlErrorCode code, String message) {
        return new XmlException(code, message, location(), -1, null);
    }

    public XmlException required(String what, String type) {
        return error(XmlErrorCode.BIND_REQUIRED, "required " + what + " of " + type + " is absent");
    }

    public XmlException duplicate(String what) {
        return error(XmlErrorCode.BIND_DUPLICATE, what + " occurs more than once");
    }

    public XmlException order(String what) {
        return error(XmlErrorCode.BIND_ORDER, what + " is out of the declared sequence order");
    }

    /** Checks one more item may be added to a list of {@code size} items with the declared {@code maxOccurs}. */
    public void listItem(int size, int maxOccurs, String what) {
        if (maxOccurs >= 0 && size >= maxOccurs) {
            throw error(XmlErrorCode.BIND_CARDINALITY, what + " occurs more than " + maxOccurs + " time(s)");
        }
        if (size >= maxListSize) {
            throw new XmlException(XmlErrorCode.BIND_LIST_LIMIT, what + ": more than maxListSize " + maxListSize + " items", location(),
                    maxListSize, null);
        }
    }

    public XmlException tooFew(String what, int minOccurs, int size) {
        return error(XmlErrorCode.BIND_CARDINALITY, what + " occurs " + size + " time(s), at least " + minOccurs + " required");
    }

    public XmlLocation location() {
        try {
            return c.location();
        } catch (IllegalStateException notReadable) {
            return XmlLocation.UNKNOWN;
        }
    }

    /** Ends the binding: closes the cursor (idempotent); releases all engine memory through the lease hook. */
    public void close() {
        if (!closed) {
            closed = true;
            c.close();
        }
    }
}
