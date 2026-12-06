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

import java.util.Arrays;

/**
 * Interned element/attribute qualified names with their Namespaces 1.0 decomposition. Every
 * qualified name is split once on first sight into a prefix symbol and a local-name symbol;
 * {@link #validQName(int)} records whether the name matches the QName production.
 *
 * <p>Fixed IDs: {@link #EMPTY} (the empty string, used as the default-namespace prefix),
 * {@link #XML} and {@link #XMLNS}.
 */
public final class SymbolTable extends InternTable {
    public static final int EMPTY = 0;
    public static final int XML = 1;
    public static final int XMLNS = 2;

    // Per-session direct-mapped name cache (bounded, 64 entries, indexed by the top 6 hash bits): resolves repeated
    // names without hashing. (A 256-entry variant was evaluated, the index uses 6 bits, so it added only allocation - reverted in experiment D.)
    private static final int CACHE = 64;
    private long[] cacheWord = new long[CACHE];
    private int[] cacheLen = new int[CACHE];
    private int[] cacheSym = new int[CACHE];
    private int stampGen;
    /** {@link #FULL} or {@link #NO_MEMORY} if splitting the last new QName failed; cleared by the reader. */
    int splitFailure;

    // per-entry arrays, sized with the entry capacity (accounted in entryBytes)
    private int[] stamp;
    private int[] prefix;
    private int[] local;
    private boolean[] valid;
    /** First and second 8 bytes of each name (little-endian, zero-padded): word comparison for names <= 16 bytes. */
    private long[] w0;
    private long[] w1;

    private static final long CACHE_BYTES = MemoryBudget.bytesOf(CACHE, 8) + 2 * MemoryBudget.bytesOf(CACHE, 4);

    public SymbolTable(Quota quota, MemoryBudget budget) {
        super(quota, budget, 32, 512);
        stamp = new int[32];
        prefix = new int[32];
        local = new int[32];
        valid = new boolean[32];
        w0 = new long[32];
        w1 = new long[32];
        reserve(CACHE_BYTES);
        predefine();
    }

    private static final byte[] NO_NAME = new byte[0];
    private static final byte[] XML_BYTES = {'x', 'm', 'l'};
    private static final byte[] XMLNS_BYTES = {'x', 'm', 'l', 'n', 's'};

    private void predefine() {
        if (internConstant("", NO_NAME) != EMPTY || internConstant("xml", XML_BYTES) != XML
                || internConstant("xmlns", XMLNS_BYTES) != XMLNS) {
            throw new MemoryBudget.Exhausted();
        }
    }

    @Override
    public void reset() {
        super.reset();
        reserve(CACHE_BYTES);
        predefine();
    }

    @Override
    protected void onClear() {
        Arrays.fill(cacheLen, 0); // cached IDs belong to the previous document; length 0 never matches a name
        splitFailure = 0;
    }

    @Override
    long entryBytes(int cap) {
        return super.entryBytes(cap) + 3 * MemoryBudget.bytesOf(cap, 4) + MemoryBudget.bytesOf(cap, 1)
                + 2 * MemoryBudget.bytesOf(cap, 8);
    }

    @Override
    public long retainedBytes() {
        long n = super.retainedBytes();
        return cacheWord.length == 0 ? n : n + CACHE_BYTES;
    }

    @Override
    public void release() {
        super.release();
        cacheWord = new long[0];
        cacheLen = new int[0];
        cacheSym = new int[0];
        stamp = prefix = local = new int[0];
        valid = new boolean[0];
        w0 = w1 = new long[0];
    }

    @Override
    protected void onGrow(int newCapacity) {
        prefix = Arrays.copyOf(prefix, newCapacity);
        stamp = Arrays.copyOf(stamp, newCapacity);
        local = Arrays.copyOf(local, newCapacity);
        valid = Arrays.copyOf(valid, newCapacity);
        w0 = Arrays.copyOf(w0, newCapacity);
        w1 = Arrays.copyOf(w1, newCapacity);
        // stamps of earlier rounds (or documents) never equal a later round's stampGen, so copied or fresh stamps are safe
    }

    @Override
    protected void onAdd(int id, byte[] b, int off, int len) {
        w0[id] = head(b, off, Math.min(len, 8));
        w1[id] = len > 8 ? head(b, off + 8, Math.min(len - 8, 8)) : 0;
        int colon = -1;
        int colons = 0;
        for (int i = off; i < off + len; i++) {
            if (b[i] == ':') {
                colons++;
                if (colon < 0) {
                    colon = i;
                }
            }
        }
        if (colons == 0) {
            prefix[id] = -1;
            local[id] = id;
            valid[id] = len > 0;
            return;
        }
        // Mark provisional values first: recursive interning below may grow the arrays.
        prefix[id] = -1;
        local[id] = id;
        valid[id] = false;
        if (colons > 1 || colon == off || colon == off + len - 1 || !startsWithNameStart(b, colon + 1, off + len)) {
            return;
        }
        int p = intern(b, off, colon - off);
        int l = intern(b, colon + 1, off + len - colon - 1);
        if (p < 0 || l < 0) {
            splitFailure = p < 0 ? p : l; // quota/memory exhausted: reported by the parser as the limit, not as a bad name
            return;
        }
        prefix[id] = p;
        local[id] = l;
        valid[id] = true;
    }

    private static boolean startsWithNameStart(byte[] b, int p, int end) {
        int c = b[p];
        if (c >= 0) {
            return XmlChars.ASCII_NAME_START[c];
        }
        long r = Utf8.decode(b, p, end);
        return r >= 0 && XmlChars.isNameStartNoColon((int) (r >>> 8));
    }

    /**
     * True if the {@code len} (<= 16) bytes at {@code b[off]} equal name {@code id}, whose length must be
     * {@code len}; requires {@code off + 16 <= b.length} (two unaligned word loads, masked).
     */
    public boolean matchWords(int id, byte[] b, int off, int len) {
        if (len <= 8) {
            return (Swar.word(b, off) & mask(len)) == w0[id];
        }
        return Swar.word(b, off) == w0[id] && (Swar.word(b, off + 8) & mask(len - 8)) == w1[id];
    }

    private static long mask(int n) {
        return n >= 8 ? -1L : (1L << (n << 3)) - 1;
    }

    /** First up to 8 bytes of a name as a little-endian word (zero-padded). */
    private static long head(byte[] b, int off, int len) {
        if (len >= 8) {
            return Swar.word(b, off);
        }
        if (off + 8 <= b.length) {
            return Swar.word(b, off) & ((1L << (len << 3)) - 1);
        }
        long w = 0;
        for (int i = len - 1; i >= 0; i--) {
            w = (w << 8) | (b[off + i] & 0xFF);
        }
        return w;
    }

    /**
     * Interns a name through the cache. Names of at most 8 bytes are matched by one word comparison; longer names
     * compare the remaining bytes. Misses fall back to {@link #intern(byte[], int, int)}; failures are returned as is.
     */
    public int lookup(byte[] b, int off, int len) {
        long w = head(b, off, len);
        int idx = (int) ((w * 0x9E3779B97F4A7C15L + len) >>> 58);
        if (cacheLen[idx] == len && cacheWord[idx] == w) {
            int sym = cacheSym[idx];
            if (len <= 8 || bytesEqual(sym, b, off, len)) {
                return sym;
            }
        }
        int sym = intern(b, off, len);
        if (sym >= 0) {
            cacheWord[idx] = w;
            cacheLen[idx] = len;
            cacheSym[idx] = sym;
        }
        return sym;
    }

    /** Starts a new duplicate-detection round; see {@link #markSeen(int)}. */
    public void newRound() {
        if (++stampGen == 0) {
            Arrays.fill(stamp, 0);
            stampGen = 1;
        }
    }

    /** Marks a symbol seen in the current round; returns false if it was already seen. */
    public boolean markSeen(int sym) {
        if (stamp[sym] == stampGen) {
            return false;
        }
        stamp[sym] = stampGen;
        return true;
    }

    /** Prefix symbol, or -1 when the name has no prefix. */
    public int prefix(int id) {
        return prefix[id];
    }

    /** Local-part symbol (the name itself when unprefixed). */
    public int local(int id) {
        return local[id];
    }

    public boolean validQName(int id) {
        return valid[id];
    }

    /** True if {@code b[off..off+len)} equals the bytes of symbol {@code id}. */
    public boolean bytesEqual(int id, byte[] b, int off, int len) {
        if (len <= 16 && off + 16 <= b.length) {
            return length(id) == len && matchWords(id, b, off, len);
        }
        int o = offset(id);
        return length(id) == len && Arrays.equals(pool, o, o + len, b, off, off + len);
    }
}
