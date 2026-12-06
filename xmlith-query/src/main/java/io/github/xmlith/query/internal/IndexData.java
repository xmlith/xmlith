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
package io.github.xmlith.query.internal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.query.IndexMemory;
import io.github.xmlith.query.IndexOptions;

/**
 * Columns of a structural index: chunked primitive arrays, one entry per element/text node in preorder,
 * built from one complete authoritative parse of an engine-owned snapshot. Immutable after {@link #build};
 * safe for concurrent readers (postings are built at most once under a lock).
 */
public final class IndexData {
    static final int SHIFT = 16;
    static final int CHUNK = 1 << SHIFT;
    static final int MASK = CHUNK - 1;

    public static final int ELEMENT = 1;
    public static final int TEXT = 2;
    public static final int COMMENT = 3;
    public static final int PI = 4;
    public static final int KIND_MASK = 7;
    public static final int F_CDATA = 8;
    public static final int F_NIL = 16;
    public static final int F_ELEMENT_CHILD = 32;

    static final long ARENA = 1L << 62;
    static final int ARENA_CHUNK_SHIFT = 20;
    static final int ARENA_CHUNK = 1 << ARENA_CHUNK_SHIFT;

    final byte[] src;
    final boolean utf8Spans;
    /** False when some element's internal offset does not point at its '<' in the snapshot (transcoded source). */
    boolean originalOffsets = true;
    int nodes;
    byte[][] kind = new byte[0][];
    int[][] parent = new int[0][];
    int[][] end = new int[0][];
    int[][] name = new int[0][];
    int[][] a1 = new int[0][]; // element: attribute start; text: value length
    byte[][] a2 = new byte[0][]; // element: attribute count, 255 = see wideAttrCounts (C1)
    /** Attribute counts of 255 and more (rare), by element id. */
    private final Map<Integer, Integer> wideAttrCounts = new HashMap<>();
    /** C1: chunks start at this many entries and double up to {@link #CHUNK}; the last ones are trimmed after the build. */
    static final int FIRST_CHUNK = 1024;
    /** Bytes per node entry over the seven node columns (kind 1, parent/end/name/a1 4 each, a2 1, aux 4; +8 when wide). */
    static final int NODE_BYTES = 1 + 4 * 4 + 1 + 4;

    private int nodeBytes(int ch) {
        return NODE_BYTES + (auxWide[ch] != null ? 8 : 0);
    }

    /** Stores {@code v} (an offset or {@link #ref} result) for node {@code id}, widening its chunk if needed. */
    private void setAux(int id, long v) {
        int ch = id >>> SHIFT;
        int i = id & MASK;
        long[] w = auxWide[ch];
        if (w != null) {
            w[i] = v;
            return;
        }
        if ((v & ARENA) == 0) {
            if (v >= 0 && v <= Integer.MAX_VALUE) {
                aux[ch][i] = (int) v;
                return;
            }
        } else {
            long chunk = (v & ~ARENA) >>> 32;
            long pos = v & 0xFFFFFFFFL;
            if (chunk < (1 << 11) && pos < ARENA_CHUNK) {
                aux[ch][i] = -(1 + (int) (chunk << ARENA_CHUNK_SHIFT | pos));
                return;
            }
        }
        int len = aux[ch].length;
        reserve((long) len * 8, XmlLocation.UNKNOWN);
        structureBytes += (long) len * 8;
        w = new long[len];
        for (int k = 0; k < len; k++) {
            w[k] = decode(aux[ch][k]); // every entry of the chunk (builds write in order, the test seam does not)
        }
        w[i] = v;
        auxWide[ch] = w;
    }

    /** Test seam: overwrites the aux value of node {@code id} (offsets and arena references; widening included). */
    void setAuxForTest(int id, long v) {
        setAux(id, v);
    }

    private static long decode(int v) {
        if (v >= 0) {
            return v;
        }
        int r = -(v + 1);
        return ARENA | ((long) (r >>> ARENA_CHUNK_SHIFT) << 32) | (r & (ARENA_CHUNK - 1));
    }

    private long auxOf(int n) {
        int ch = n >>> SHIFT;
        long[] w = auxWide[ch];
        return w != null ? w[n & MASK] : decode(aux[ch][n & MASK]);
    }
    static final int ATTR_BYTES = 4 + 8 + 4;
    /**
     * Element: source offset; text: value reference (C2): an int per node - a non-negative value is the offset, a
     * negative one an arena reference {@code -(1 + (arenaChunk << 20 | pos))}; a chunk holding a value that does not fit
     * (an offset above 2^31 - 1, e.g. of a transcoded stream, or an arena chunk index >= 2^11) keeps the exact longs in
     * {@code auxWide[chunk]} instead.
     */
    int[][] aux = new int[0][];
    long[][] auxWide = new long[0][];
    int attrs;
    int[][] attrName = new int[0][];
    long[][] attrRef = new long[0][];
    int[][] attrLen = new int[0][];
    byte[][] arena = new byte[0][];
    int arenaChunks;
    int arenaPos;
    long arenaBytes;
    final List<String> nameUri = new ArrayList<>();
    final List<String> nameLocal = new ArrayList<>();
    private final Map<Long, Integer> nameIds = new HashMap<>();
    // namespace declarations: element id (ascending), prefix, uri
    final List<int[]> nsDecl = new ArrayList<>();
    final List<String> nsStrings = new ArrayList<>();
    final MemoryBudget budget;
    final IndexOptions opt;
    long structureBytes;
    volatile int[][] postings;
    long postingsBytes;
    final long stamp;
    private static final java.util.concurrent.atomic.AtomicLong STAMPS = new java.util.concurrent.atomic.AtomicLong(1);

    private IndexData(byte[] src, boolean utf8Spans, MemoryBudget budget, IndexOptions opt) {
        this.src = src;
        this.utf8Spans = utf8Spans;
        this.budget = budget;
        this.opt = opt;
        this.stamp = STAMPS.getAndIncrement();
    }


    /**
     * Builds the index over {@code snapshot} (engine-owned; already reserved in {@code budget}). Any failure releases
     * every reservation and returns nothing.
     */
    public static IndexData build(XmlEngine engine, byte[] snapshot, MemoryBudget budget, IndexOptions opt) {
        IndexData d = new IndexData(snapshot, true, budget, opt);
        try (XmlCursor cur = engine.open(XmlSource.bytes(snapshot))) {
            d.load(cur);
        } catch (RuntimeException e) {
            releaseAll(budget);
            throw e;
        }
        return d;
    }

    /** Releases every reservation of an index budget (failed build or close). */
    public static void releaseAll(MemoryBudget b) {
        long p = b.projectionUsed();
        if (p > 0) {
            b.releaseProjection(p);
        }
        long k = b.used();
        if (k > 0) {
            b.release(k);
        }
    }

    private void reserve(long bytes, XmlLocation at) {
        if (!budget.tryReserve(bytes)) {
            throw new XmlException(XmlErrorCode.INDEX_MEMORY_LIMIT, "index needs " + bytes + " more bytes (budget " + budget.limit()
                    + ", in use " + budget.used() + ")", at, budget.limit(), null);
        }
    }

    private void load(XmlCursor cur) {
        CursorImpl ci = cur instanceof CursorImpl x ? x : null;
        int[] stack = new int[64];
        reserve(64 * 4L, XmlLocation.UNKNOWN);
        int sp = 0;
        XmlEvent e;
        while ((e = cur.next()) != XmlEvent.END_DOCUMENT) {
            switch (e) {
                case START_ELEMENT -> {
                    int id = addNode(cur);
                    int par = sp == 0 ? -1 : stack[sp - 1];
                    set(parent, id, par);
                    set(name, id, nameId(ci, cur, -1));
                    int na = cur.attributeCount();
                    set(a1, id, attrs);
                    setAttrCount(id, na);
                    long off = ci != null ? ci.eventStartOffset() : cur.location().byteOffset();
                    if (originalOffsets && (off < 0 || off >= src.length || src[(int) off] != '<')) {
                        originalOffsets = false; // A: offsets are of the transcoded UTF-8 stream
                    }
                    setAux(id, off);
                    int flags = ELEMENT;
                    for (int a = 0; a < na; a++) {
                        int nid = nameId(ci, cur, a);
                        addAttr(cur, ci, a, nid);
                        if ("nil".equals(nameLocal.get(nid)) && StreamRun.XSI.equals(nameUri.get(nid)) && nilTrue(cur, a)) {
                            flags |= F_NIL;
                        }
                    }
                    for (int k = 0, nd = cur.namespaceDeclarationCount(); k < nd; k++) {
                        nsDecl.add(new int[] {id, str(cur.namespaceDeclarationPrefix(k)), str(cur.namespaceDeclarationUri(k))});
                        reserve(48, XmlLocation.UNKNOWN);
                    }
                    setB(kind, id, flags);
                    if (par >= 0) {
                        setB(kind, par, kind[par >>> SHIFT][par & MASK] | F_ELEMENT_CHILD);
                    }
                    if (sp == stack.length) {
                        reserve(stack.length * 8L, cur.location()); // new capacity while the old is live
                        stack = Arrays.copyOf(stack, stack.length * 2);
                        budget.release(stack.length * 2L);
                    }
                    stack[sp++] = id;
                }
                case END_ELEMENT -> {
                    int id = stack[--sp];
                    set(end, id, nodes);
                }
                case TEXT, CDATA -> {
                    int id = addNode(cur);
                    set(parent, id, stack[sp - 1]);
                    set(name, id, -1);
                    set(end, id, id + 1);
                    setAttrCount(id, 0);
                    byte[] b = ci != null ? ci.valueArray(-1) : cur.text().copyUtf8();
                    int o = ci != null ? ci.valueOffset(-1) : 0;
                    int l = ci != null ? ci.valueLength(-1) : b.length;
                    set(a1, id, l);
                    setAux(id, ref(b, o, l, cur));
                    setB(kind, id, TEXT | (e == XmlEvent.CDATA ? F_CDATA : 0));
                }
                default -> {
                }
            }
        }
        trim();
    }

    private void setAttrCount(int id, int na) {
        if (na >= 255) {
            reserve(64, XmlLocation.UNKNOWN);
            wideAttrCounts.put(id, na);
            setB(a2, id, 255);
        } else {
            setB(a2, id, na);
        }
    }

    /** Shrinks the last node and attribute chunks to their used length (C1): retained memory = what is used. */
    private void trim() {
        if (nodes > 0) {
            int ch = (nodes - 1) >>> SHIFT;
            int used = ((nodes - 1) & MASK) + 1;
            int had = kind[ch].length;
            if (used < had) {
                int nb = nodeBytes(ch);
                reserve((long) used * nb, XmlLocation.UNKNOWN); // both copies live during the copy
                resizeNodeChunk(ch, used);
                budget.release((long) had * nb);
                structureBytes -= (long) (had - used) * nb;
            }
        }
        if (attrs > 0) {
            int ch = (attrs - 1) >>> SHIFT;
            int used = ((attrs - 1) & MASK) + 1;
            int had = attrName[ch].length;
            if (used < had) {
                reserve((long) used * ATTR_BYTES, XmlLocation.UNKNOWN);
                resizeAttrChunk(ch, used);
                budget.release((long) had * ATTR_BYTES);
                structureBytes -= (long) (had - used) * ATTR_BYTES;
            }
        }
    }

    private void resizeNodeChunk(int ch, int len) {
        kind[ch] = Arrays.copyOf(kind[ch], len);
        parent[ch] = Arrays.copyOf(parent[ch], len);
        end[ch] = Arrays.copyOf(end[ch], len);
        name[ch] = Arrays.copyOf(name[ch], len);
        a1[ch] = Arrays.copyOf(a1[ch], len);
        a2[ch] = Arrays.copyOf(a2[ch], len);
        aux[ch] = Arrays.copyOf(aux[ch], len);
        if (auxWide[ch] != null) {
            auxWide[ch] = Arrays.copyOf(auxWide[ch], len);
        }
    }

    private void resizeAttrChunk(int ch, int len) {
        attrName[ch] = Arrays.copyOf(attrName[ch], len);
        attrRef[ch] = Arrays.copyOf(attrRef[ch], len);
        attrLen[ch] = Arrays.copyOf(attrLen[ch], len);
    }

    private static boolean nilTrue(XmlCursor cur, int a) {
        String v = cur.attributeValue(a).asString().strip();
        return v.equals("true") || v.equals("1");
    }

    private int str(String s) {
        int k = nsStrings.indexOf(s);
        if (k < 0) {
            nsStrings.add(s);
            k = nsStrings.size() - 1;
        }
        return k;
    }

    private int nameId(CursorImpl ci, XmlCursor cur, int attr) {
        long key;
        if (ci != null) {
            int sym = attr < 0 ? ci.elementLocalSymbol() : ci.attributeLocalSymbol(attr);
            int uri = attr < 0 ? ci.elementUriId() : ci.attributeUriId(attr);
            key = ((long) uri << 32) | (sym & 0xFFFFFFFFL);
        } else {
            String u = attr < 0 ? cur.namespaceUri() : cur.attributeNamespaceUri(attr);
            String l = attr < 0 ? cur.localName() : cur.attributeLocalName(attr);
            key = ((long) u.hashCode() << 32) ^ l.hashCode(); // fallback path (non-engine cursors are not produced here)
        }
        Integer id = nameIds.get(key);
        if (id != null) {
            return id;
        }
        reserve(96, XmlLocation.UNKNOWN);
        nameUri.add(attr < 0 ? cur.namespaceUri() : cur.attributeNamespaceUri(attr));
        nameLocal.add(attr < 0 ? cur.localName() : cur.attributeLocalName(attr));
        int nid = nameUri.size() - 1;
        nameIds.put(key, nid);
        return nid;
    }

    private int addNode(XmlCursor cur) {
        if (nodes >= opt.maxNodes()) {
            throw new XmlException(XmlErrorCode.INDEX_MEMORY_LIMIT, "more than " + opt.maxNodes() + " index nodes", cur.location(),
                    opt.maxNodes(), null);
        }
        int id = nodes;
        int ch = id >>> SHIFT;
        int o = id & MASK;
        if (o == 0) {
            // a new chunk of FIRST_CHUNK entries + headers + chunk-directory slots (7 refs, x3 for the doubling transient)
            long bytes = (long) FIRST_CHUNK * NODE_BYTES + 7 * 16 + 7 * 8 * 3;
            reserve(bytes, cur.location());
            structureBytes += bytes;
            kind = grow(kind, ch);
            kind[ch] = new byte[FIRST_CHUNK];
            parent = grow(parent, ch);
            parent[ch] = new int[FIRST_CHUNK];
            end = grow(end, ch);
            end[ch] = new int[FIRST_CHUNK];
            name = grow(name, ch);
            name[ch] = new int[FIRST_CHUNK];
            a1 = grow(a1, ch);
            a1[ch] = new int[FIRST_CHUNK];
            a2 = grow(a2, ch);
            a2[ch] = new byte[FIRST_CHUNK];
            aux = grow(aux, ch);
            aux[ch] = new int[FIRST_CHUNK];
            auxWide = grow(auxWide, ch);
        } else if (o == kind[ch].length) {
            // C1: double the chunk (up to CHUNK); the new arrays are reserved while the old ones are live
            int len = Math.min(CHUNK, o * 2);
            int nb = nodeBytes(ch);
            reserve((long) len * nb, cur.location());
            resizeNodeChunk(ch, len);
            budget.release((long) o * nb);
            structureBytes += (long) (len - o) * nb;
        }
        nodes++;
        return id;
    }

    private void addAttr(XmlCursor cur, CursorImpl ci, int a, int nid) {
        if (attrs >= opt.maxAttributes()) {
            throw new XmlException(XmlErrorCode.INDEX_MEMORY_LIMIT, "more than " + opt.maxAttributes() + " attributes", cur.location(),
                    opt.maxAttributes(), null);
        }
        int id = attrs;
        int ch = id >>> SHIFT;
        int pos = id & MASK;
        if (pos == 0) {
            long bytes = (long) FIRST_CHUNK * ATTR_BYTES + 3 * 16 + 3 * 8 * 3;
            reserve(bytes, cur.location());
            structureBytes += bytes;
            attrName = grow(attrName, ch);
            attrName[ch] = new int[FIRST_CHUNK];
            attrRef = grow(attrRef, ch);
            attrRef[ch] = new long[FIRST_CHUNK];
            attrLen = grow(attrLen, ch);
            attrLen[ch] = new int[FIRST_CHUNK];
        } else if (pos == attrName[ch].length) {
            int len = Math.min(CHUNK, pos * 2);
            reserve((long) len * ATTR_BYTES, cur.location());
            resizeAttrChunk(ch, len);
            budget.release((long) pos * ATTR_BYTES);
            structureBytes += (long) (len - pos) * ATTR_BYTES;
        }
        attrs++;
        byte[] b = ci != null ? ci.valueArray(a) : cur.attributeValue(a).copyUtf8();
        int o = ci != null ? ci.valueOffset(a) : 0;
        int l = ci != null ? ci.valueLength(a) : b.length;
        attrName[id >>> SHIFT][id & MASK] = nid;
        attrRef[id >>> SHIFT][id & MASK] = ref(b, o, l, cur);
        attrLen[id >>> SHIFT][id & MASK] = l;
    }

    /** A span into the snapshot when the normalized value is the snapshot's own bytes, else a copy in the arena. */
    private long ref(byte[] b, int o, int l, XmlCursor cur) {
        if (b == src && utf8Spans) {
            return o;
        }
        if (arenaBytes + l > opt.maxArenaBytes()) {
            throw new XmlException(XmlErrorCode.INDEX_MEMORY_LIMIT, "index value arena above " + opt.maxArenaBytes() + " bytes",
                    cur.location(), opt.maxArenaBytes(), null);
        }
        if (arenaChunks == 0 || arenaPos + l > arena[arenaChunks - 1].length) {
            int size = Math.max(ARENA_CHUNK, l);
            reserve(size + 16 + 8 * 3, cur.location());
            if (arenaChunks == arena.length) {
                arena = Arrays.copyOf(arena, Math.max(4, arena.length * 2));
            }
            arena[arenaChunks++] = new byte[size];
            arenaPos = 0;
        }
        System.arraycopy(b, o, arena[arenaChunks - 1], arenaPos, l);
        long r = ARENA | ((long) (arenaChunks - 1) << 32) | arenaPos;
        arenaPos += l;
        arenaBytes += l;
        return r;
    }

    private static byte[][] grow(byte[][] a, int ch) {
        return ch < a.length ? a : Arrays.copyOf(a, Math.max(4, a.length * 2));
    }

    private static int[][] grow(int[][] a, int ch) {
        return ch < a.length ? a : Arrays.copyOf(a, Math.max(4, a.length * 2));
    }

    private static long[][] grow(long[][] a, int ch) {
        return ch < a.length ? a : Arrays.copyOf(a, Math.max(4, a.length * 2));
    }

    private static void set(int[][] col, int id, int v) {
        col[id >>> SHIFT][id & MASK] = v;
    }

    private static void setL(long[][] col, int id, long v) {
        col[id >>> SHIFT][id & MASK] = v;
    }

    private static void setB(byte[][] col, int id, int v) {
        col[id >>> SHIFT][id & MASK] = (byte) v;
    }


    public int nodes() {
        return nodes;
    }

    /**
     * Appends to {@code out[m..]} the element children of {@code n} whose name id is set in {@code test}, in document
     * order, and returns the new count. {@code out} must have room for {@code endOf(n) - n - 1} more entries. The
     * column chunks are resolved once per chunk, not per node (Profiling experiment 1).
     */
    int elementChildren(int n, boolean[] test, int[] out, int m) {
        int e = end[n >>> SHIFT][n & MASK];
        int c = n + 1;
        while (c < e) {
            int ch = c >>> SHIFT;
            int[] ec = end[ch];
            byte[] kc = kind[ch];
            int[] nc = name[ch];
            int lim = (int) Math.min(e, ((long) ch + 1) << SHIFT);
            do {
                int o = c & MASK;
                if ((kc[o] & KIND_MASK) == ELEMENT && test[nc[o]]) {
                    out[m++] = c;
                }
                c = ec[o];
            } while (c < lim);
        }
        return m;
    }

    /** Subtrees larger than this use postings for exact-name child steps (Profiling experiment 2). */
    static final int POSTINGS_CHILD_THRESHOLD = 32;
    static final int[] NO_POSTINGS = new int[0];

    /**
     * The postings list of exact name test {@code t} (an empty list when the name does not occur), or null when the
     * test is not exact or postings are unavailable within the budget.
     */
    int[] postingsOf(NameTest t) {
        if (t.uri == null || t.local == null) {
            return null;
        }
        int nid = exactName(t.uri, t.local);
        if (nid < 0) {
            return NO_POSTINGS;
        }
        int[][] p = postings();
        return p == null ? null : p[nid];
    }

    /**
     * Appends to {@code out[m..]} the children of {@code n} listed in {@code list} (one name's postings), in document
     * order, and returns the new count; {@code hint[0]} is a forward search position kept between calls (candidates
     * arrive in document order; any order stays correct).
     */
    int namedChildren(int n, int[] list, int[] out, int m, int[] hint) {
        int from = n + 1;
        int e = end[n >>> SHIFT][n & MASK];
        int len = list.length;
        int k = Math.min(hint[0], len);
        if (k > 0 && list[k - 1] >= from) {
            k = lowerBound(list, 0, k, from);
        } else if (k < len && list[k] < from) {
            int lo = k;
            int step = 1;
            while (lo + step < len && list[lo + step] < from) {
                lo += step;
                step <<= 1;
            }
            k = lowerBound(list, lo + 1, Math.min(len, lo + step + 1), from);
        }
        while (k < len) {
            int c = list[k];
            if (c >= e) {
                break;
            }
            if (parent[c >>> SHIFT][c & MASK] == n) {
                out[m++] = c;
            }
            k++;
        }
        hint[0] = k;
        return m;
    }

    /** First index in {@code [lo, hi)} with {@code list[i] >= key}, else {@code hi}. */
    private static int lowerBound(int[] list, int lo, int hi, int key) {
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (list[mid] < key) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** As {@link #elementChildren} for every element in {@code [from, to)} (descendant scan); room for {@code to - from}. */
    int elementsIn(int from, int to, boolean[] test, int[] out, int m) {
        int c = from;
        while (c < to) {
            int ch = c >>> SHIFT;
            byte[] kc = kind[ch];
            int[] nc = name[ch];
            int lim = (int) Math.min(to, ((long) ch + 1) << SHIFT);
            for (int o = c & MASK, oe = o + (lim - c); o < oe; o++) {
                if ((kc[o] & KIND_MASK) == ELEMENT && test[nc[o]]) {
                    out[m++] = (ch << SHIFT) | o;
                }
            }
            c = lim;
        }
        return m;
    }

    public int kindOf(int n) {
        return kind[n >>> SHIFT][n & MASK] & KIND_MASK;
    }

    public int flagsOf(int n) {
        return kind[n >>> SHIFT][n & MASK];
    }

    public int parentOf(int n) {
        return parent[n >>> SHIFT][n & MASK];
    }

    public int endOf(int n) {
        return end[n >>> SHIFT][n & MASK];
    }

    public int nameOf(int n) {
        return name[n >>> SHIFT][n & MASK];
    }

    public int attrStart(int n) {
        return a1[n >>> SHIFT][n & MASK];
    }

    public int attrCount(int n) {
        int c = a2[n >>> SHIFT][n & MASK] & 0xFF;
        return c == 255 ? wideAttrCounts.get(n) : c;
    }

    public long offsetOf(int n) {
        return auxOf(n);
    }

    public int attrNameOf(int a) {
        return attrName[a >>> SHIFT][a & MASK];
    }

    /** Value of text node {@code n}: array / offset / length through the out parameters. */
    public byte[] textArray(int n) {
        return array(auxOf(n));
    }

    public int textOffset(int n) {
        return (int) (auxOf(n) & 0xFFFFFFFFL);
    }

    public int textLength(int n) {
        return a1[n >>> SHIFT][n & MASK];
    }

    public byte[] attrArray(int a) {
        return array(attrRef[a >>> SHIFT][a & MASK]);
    }

    public int attrOffset(int a) {
        return (int) (attrRef[a >>> SHIFT][a & MASK] & 0xFFFFFFFFL);
    }

    public int attrLength(int a) {
        return attrLen[a >>> SHIFT][a & MASK];
    }

    private byte[] array(long ref) {
        if ((ref & ARENA) == 0) {
            return src;
        }
        return arena[(int) ((ref & ~ARENA) >>> 32)];
    }

    public String uriOf(int nameId) {
        return nameUri.get(nameId);
    }

    public String localOf(int nameId) {
        return nameLocal.get(nameId);
    }

    public int names() {
        return nameUri.size();
    }

    /** Name ids matching a test (exact: at most one). */
    public boolean[] nameSet(NameTest t) {
        boolean[] r = new boolean[nameUri.size()];
        for (int k = 0; k < r.length; k++) {
            r[k] = t.matches(nameUri.get(k), nameLocal.get(k));
        }
        return r;
    }

    public int exactName(String uri, String local) {
        for (int k = 0; k < nameUri.size(); k++) {
            if (nameUri.get(k).equals(uri) && nameLocal.get(k).equals(local)) {
                return k;
            }
        }
        return -1;
    }

    /** Element ids per name id, ascending; built once on first use under the index budget. */
    public int[][] postings() {
        int[][] p = postings;
        if (p != null) {
            return p;
        }
        synchronized (this) {
            if (postings != null) {
                return postings;
            }
            long scratch = 2 * (16L + 4L * nameUri.size()); // counts and fill arrays (transient)
            if (!budget.tryReserve(scratch)) {
                return null;
            }
            int[] counts = new int[nameUri.size()];
            for (int i = 0; i < nodes; i++) {
                if (kindOf(i) == ELEMENT) {
                    counts[nameOf(i)]++;
                }
            }
            long bytes = 0;
            for (int c : counts) {
                bytes += 16L + 4L * c;
            }
            if (!budget.tryReserve(bytes)) {
                budget.release(scratch);
                return null; // no postings: scans are used instead (the index stays correct and within budget)
            }
            int[][] r = new int[counts.length][];
            for (int k = 0; k < r.length; k++) {
                r[k] = new int[counts[k]];
            }
            int[] fill = new int[counts.length];
            for (int i = 0; i < nodes; i++) {
                if (kindOf(i) == ELEMENT) {
                    int k = nameOf(i);
                    r[k][fill[k]++] = i;
                }
            }
            budget.release(scratch);
            postingsBytes = bytes;
            postings = r;
            return r;
        }
    }

    public IndexMemory memory() {
        long ns = nsDecl.size() * 48L + names() * 96L;
        return new IndexMemory(src.length, structureBytes + ns, arenaBytes, postingsBytes);
    }

    public IndexOptions opt() {
        return opt;
    }

    public boolean originalOffsets() {
        return originalOffsets;
    }

    public long stamp() {
        return stamp;
    }

    public byte[] source() {
        return src;
    }

    /** Line and column of node {@code n} computed from the snapshot (diagnostics only). */
    public XmlLocation location(int n) {
        long off = offsetOf(n);
        if (kindOf(n) != ELEMENT) {
            int p = parentOf(n);
            off = p < 0 ? 0 : offsetOf(p);
        }
        long line = 1;
        long col = 1;
        for (long i = 0; i < off && i < src.length; i++) {
            if (src[(int) i] == '\n') {
                line++;
                col = 1;
            } else if ((src[(int) i] & 0xC0) != 0x80) {
                col++;
            }
        }
        return new XmlLocation(off, line, col);
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
