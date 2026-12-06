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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * Bounded per-session intern table mapping UTF-8 byte sequences to dense int IDs and Strings.
 * Uses open addressing with a randomly seeded hash (protects against precomputed collision
 * floods), load factor at most 1/2, byte-exact equality. No {@code String.intern()} and no
 * process-wide state.
 */
public class InternTable {
    /** Shared distinct-entry counter across a session's tables. */
    public static final class Quota {
        final int max;
        int count;

        public Quota(int max) {
            this.max = max;
        }
    }

    public static final int FULL = -1;
    public static final int NO_MEMORY = -2;

    private static final SplittableRandom SEEDS = new SplittableRandom();
    private static final int[] NO_INTS = new int[0];
    private static final String[] NO_STRINGS = new String[0];
    private static final byte[] NO_BYTES = new byte[0];

    private final int seed;
    private final Quota quota;
    final MemoryBudget budget;
    private int[] slots;      // id + 1, 0 = empty
    private int[] hashes;     // per id
    private int[] offsets;    // per id, into pool
    private int[] lengths;    // per id
    private String[] strings; // per id
    byte[] pool;
    private int poolUsed;
    private int size;
    /** Bytes this table holds in the session budget (released exactly once by {@link #release()}). */
    long reserved;
    private final int initCap;
    private final int initPool;
    /** Session reuse retention caps. */
    static final int KEEP_ENTRIES = 1024;
    static final int KEEP_POOL = 16 * 1024;

    public InternTable(Quota quota, MemoryBudget budget) {
        this(quota, budget, 64, 1024);
    }

    /**
     * @param cap initial entry capacity (power of two); @param poolBytes initial byte pool size
     * @throws MemoryBudget.Exhausted if the initial tables do not fit the budget (nothing stays reserved)
     */
    public InternTable(Quota quota, MemoryBudget budget, int cap, int poolBytes) {
        int s;
        synchronized (SEEDS) {
            s = SEEDS.nextInt();
        }
        this.seed = s;
        this.quota = quota;
        this.budget = budget;
        this.initCap = cap;
        this.initPool = poolBytes;
        reserve(MemoryBudget.bytesOf(cap * 2, 4) + entryBytes(cap) + MemoryBudget.bytesOf(poolBytes, 1));
        slots = new int[cap * 2];
        hashes = new int[cap];
        offsets = new int[cap];
        lengths = new int[cap];
        strings = new String[cap];
        pool = new byte[poolBytes];
    }

    /** Reserves {@code n} bytes for this table or throws {@link MemoryBudget.Exhausted}. */
    final void reserve(long n) {
        if (!budget.tryReserve(n)) {
            throw new MemoryBudget.Exhausted();
        }
        reserved += n;
    }

    /** Accounting estimate of the per-entry arrays at capacity {@code cap} (references counted as 8 bytes). */
    long entryBytes(int cap) {
        return 3 * MemoryBudget.bytesOf(cap, 4) + MemoryBudget.bytesOf(cap, 8);
    }

    /** Accounting estimate of one retained String of {@code len} UTF-8 bytes (object + worst-case UTF-16 payload). */
    static long stringBytes(int len) {
        return 40 + 2L * len;
    }

    /** Releases every reservation held by this table and drops its arrays. Idempotent. */
    public void release() {
        budget.release(reserved);
        reserved = 0;
        slots = NO_INTS;
        hashes = NO_INTS;
        offsets = NO_INTS;
        lengths = NO_INTS;
        strings = NO_STRINGS;
        pool = NO_BYTES;
        size = 0;
        poolUsed = 0;
        scSlots = null;
        scHash = scOff = scLen = null;
        scStr = null;
        scPool = null;
        scSize = scPoolUsed = 0;
        scStringBytes = 0;
    }

    /**
     * Ends a session lease: releases the reservation and forgets every entry (IDs, Strings), keeping
     * only array capacity. The table must be {@link #reset()} before the next use.
     */
    public void clearForReuse() {
        budget.release(reserved);
        reserved = 0;
        Arrays.fill(slots, 0);
        Arrays.fill(strings, 0, size, null);
        size = 0;
        poolUsed = 0;
        onClear();
    }

    /**
     * Ends a lease but keeps the entries (parallel record fragments of one document): the reservation is
     * released; {@link #reReserve()} reserves the retained capacity again for the next fragment.
     */
    public void releaseKeep() {
        budget.release(reserved);
        reserved = 0;
    }

    /** Re-reserves the retained capacity after {@link #releaseKeep()} (entries unchanged). */
    public void reReserve() {
        reserve(MemoryBudget.bytesOf(slots.length, 4) + entryBytes(hashes.length) + MemoryBudget.bytesOf(pool.length, 1));
    }

    /** Subclass hook for {@link #clearForReuse()}. */
    protected void onClear() {
    }

    /**
     * Starts a new document after {@link #clearForReuse()}: capacities above the retention caps are
     * replaced by the initial ones, the retained capacity is reserved again, predefined entries are
     * re-added by the subclass.
     *
     * @throws MemoryBudget.Exhausted if the retained capacity does not fit (nothing stays reserved)
     */
    public void reset() {
        if (hashes.length > KEEP_ENTRIES || pool.length > KEEP_POOL) {
            slots = new int[initCap * 2];
            hashes = new int[initCap];
            offsets = new int[initCap];
            lengths = new int[initCap];
            strings = new String[initCap];
            pool = new byte[initPool];
            onGrow(initCap);
        }
        reserve(MemoryBudget.bytesOf(slots.length, 4) + entryBytes(hashes.length) + MemoryBudget.bytesOf(pool.length, 1));
        prepareSessionCache();
    }

    // Maps name bytes to an equal String across the documents of one session, so names are not re-created (and
    // their hash codes not recomputed) per document. Holds no IDs, offsets or values; bounded; reserved in the
    // budget like every other retained array. Created only by the first reset(), i.e. only in sessions.
    static final int SC_MAX_ENTRIES = 1024;
    static final int SC_MAX_POOL = 16 * 1024;
    private int[] scSlots;
    private int[] scHash;
    private int[] scOff;
    private int[] scLen;
    private String[] scStr;
    private byte[] scPool;
    private int scSize;
    private int scPoolUsed;
    private long scStringBytes;

    private String sessionString(int h, byte[] b, int off, int len) {
        if (scSlots == null) {
            return new String(b, off, len, StandardCharsets.UTF_8);
        }
        int mask = scSlots.length - 1;
        int i = h & mask;
        for (int s; (s = scSlots[i]) != 0; i = (i + 1) & mask) {
            int id = s - 1;
            if (scHash[id] == h && scLen[id] == len
                    && Arrays.equals(scPool, scOff[id], scOff[id] + len, b, off, off + len)) {
                return scStr[id];
            }
        }
        String str = new String(b, off, len, StandardCharsets.UTF_8);
        // insert if the cache has room within its current capacity and the budget allows the String's cost
        if (scSize < scHash.length && scPoolUsed + len <= scPool.length && budget.tryReserve(stringBytes(len))) {
            reserved += stringBytes(len);
            scStringBytes += stringBytes(len);
            int id = scSize++;
            System.arraycopy(b, off, scPool, scPoolUsed, len);
            scOff[id] = scPoolUsed;
            scLen[id] = len;
            scHash[id] = h;
            scStr[id] = str;
            scPoolUsed += len;
            scSlots[i] = id + 1;
        }
        return str;
    }

    /**
     * Creates or (when at least 3/4 full and below the caps) grows the session cache, then reserves
     * its arrays and cached Strings. New arrays are reserved before allocation; during a rebuild the
     * old arrays stay reserved until they are dropped.
     */
    private void prepareSessionCache() {
        if (scSlots == null) {
            long nb = cacheArrayBytes(64, 1024);
            reserve(nb);
            allocCache(64, 1024);
            return;
        }
        long old = cacheArrayBytes(scHash.length, scPool.length);
        reserve(old + scStringBytes);
        if (scSize * 4 < scHash.length * 3 || scHash.length >= SC_MAX_ENTRIES) {
            return;
        }
        int entries = Math.min(SC_MAX_ENTRIES, scHash.length * 2);
        int poolCap = Math.min(SC_MAX_POOL, scPool.length * 2);
        long nb = cacheArrayBytes(entries, poolCap);
        if (!budget.tryReserve(nb)) {
            return; // keep the current cache
        }
        reserved += nb;
        int[] oh = scHash;
        int[] oo = scOff;
        int[] ol = scLen;
        String[] os = scStr;
        byte[] op = scPool;
        int n = scSize;
        allocCache(entries, poolCap);
        for (int id = 0; id < n; id++) {
            int mask = scSlots.length - 1;
            int i = oh[id] & mask;
            while (scSlots[i] != 0) {
                i = (i + 1) & mask;
            }
            System.arraycopy(op, oo[id], scPool, scPoolUsed, ol[id]);
            scOff[id] = scPoolUsed;
            scLen[id] = ol[id];
            scHash[id] = oh[id];
            scStr[id] = os[id];
            scPoolUsed += ol[id];
            scSlots[i] = id + 1;
        }
        scSize = n;
        budget.release(old);
        reserved -= old;
    }

    private void allocCache(int entries, int pool) {
        scSlots = new int[entries * 2];
        scHash = new int[entries];
        scOff = new int[entries];
        scLen = new int[entries];
        scStr = new String[entries];
        scPool = new byte[pool];
        scSize = 0;
        scPoolUsed = 0;
    }

    private long cacheArrayBytes() {
        return scSlots == null ? 0 : cacheArrayBytes(scHash.length, scPool.length);
    }

    private static long cacheArrayBytes(int entries, int pool) {
        return MemoryBudget.bytesOf(entries * 2, 4) + 3 * MemoryBudget.bytesOf(entries, 4)
                + MemoryBudget.bytesOf(entries, 8) + MemoryBudget.bytesOf(pool, 1);
    }

    /** Accounting estimate of everything this table currently references (for reservation audits). */
    public long retainedBytes() {
        if (slots.length == 0) {
            return 0;
        }
        long n = MemoryBudget.bytesOf(slots.length, 4) + entryBytes(hashes.length) + MemoryBudget.bytesOf(pool.length, 1);
        for (int id = 0; id < size; id++) {
            n += stringBytes(lengths[id]);
        }
        return n + cacheArrayBytes() + scStringBytes;
    }

    final boolean references(Object o) {
        return o == pool || o == slots || o == hashes || o == offsets || o == lengths || o == strings;
    }

    public final int size() {
        return size;
    }

    final int hash(byte[] b, int off, int len) {
        int h = seed ^ (len * 0x9E3779B9);
        for (int i = off, e = off + len; i < e; i++) {
            h = (h ^ b[i]) * 0x01000193;
        }
        h ^= h >>> 15;
        h *= 0x2C1B3C6D;
        h ^= h >>> 13;
        return h;
    }

    /** Finds the ID of the byte sequence, or -1 if absent. */
    public final int find(byte[] b, int off, int len) {
        return slots.length == 0 ? -1 : find(hash(b, off, len), b, off, len);
    }

    private int find(int h, byte[] b, int off, int len) {
        int mask = slots.length - 1;
        for (int i = h & mask; ; i = (i + 1) & mask) {
            int s = slots[i];
            if (s == 0) {
                return -1;
            }
            int id = s - 1;
            if (hashes[id] == h && lengths[id] == len && Arrays.equals(pool, offsets[id], offsets[id] + len, b, off, off + len)) {
                return id;
            }
        }
    }

    /**
     * Returns the ID of the byte sequence, adding it if absent. Returns {@link #FULL} when the
     * distinct-entry quota is exhausted and {@link #NO_MEMORY} when the memory budget is; in both
     * cases the table is unchanged. Predefined constants ({@link #internString}) do not count
     * against the quota. The bytes must be valid UTF-8.
     */
    public final int intern(byte[] b, int off, int len) {
        int h = hash(b, off, len);
        int found = find(h, b, off, len);
        if (found >= 0) {
            return found;
        }
        boolean predefined = pendingConstant != null;
        if (!predefined && quota.count >= quota.max) {
            return FULL;
        }
        int id = size;
        if (id == hashes.length && !growEntries()) {
            return NO_MEMORY;
        }
        if ((long) poolUsed + len > pool.length && !growPool(len)) {
            return NO_MEMORY;
        }
        if ((size + 1) * 2L > slots.length && !rehash()) {
            return NO_MEMORY;
        }
        long cost = stringBytes(len);
        if (!budget.tryReserve(cost)) {
            return NO_MEMORY;
        }
        reserved += cost;
        System.arraycopy(b, off, pool, poolUsed, len);
        offsets[id] = poolUsed;
        lengths[id] = len;
        hashes[id] = h;
        poolUsed += len;
        strings[id] = predefined ? pendingConstant : sessionString(h, b, off, len);
        size++;
        if (!predefined) {
            quota.count++;
        }
        int mask = slots.length - 1;
        int i = h & mask;
        while (slots[i] != 0) {
            i = (i + 1) & mask;
        }
        slots[i] = id + 1;
        onAdd(id, b, off, len);
        return id;
    }

    /** Hook for subclasses; called once per new entry. Must not fail. */
    protected void onAdd(int id, byte[] b, int off, int len) {
    }

    /**
     * Called (inside the budgeted copy) when entry arrays grow to {@code newCapacity}, or are
     * replaced on {@link #reset()}; subclasses resize their per-entry arrays to that capacity.
     */
    protected void onGrow(int newCapacity) {
    }

    private boolean growEntries() {
        int old = hashes.length;
        int cap = MemoryBudget.nextCapacity(old, old + 1L, 8);
        if (cap < 0) {
            return false;
        }
        long oldBytes = entryBytes(old);
        long newBytes = entryBytes(cap);
        if (!budget.grow(oldBytes, newBytes, () -> {
            hashes = Arrays.copyOf(hashes, cap);
            offsets = Arrays.copyOf(offsets, cap);
            lengths = Arrays.copyOf(lengths, cap);
            strings = Arrays.copyOf(strings, cap);
            onGrow(cap);
        })) {
            return false;
        }
        reserved += newBytes - oldBytes;
        return true;
    }

    private boolean growPool(int need) {
        int old = pool.length;
        int cap = MemoryBudget.nextCapacity(old, (long) poolUsed + need, 64);
        if (cap < 0) {
            return false;
        }
        long oldBytes = MemoryBudget.bytesOf(old, 1);
        long newBytes = MemoryBudget.bytesOf(cap, 1);
        if (!budget.grow(oldBytes, newBytes, () -> pool = Arrays.copyOf(pool, cap))) {
            return false;
        }
        reserved += newBytes - oldBytes;
        return true;
    }

    private boolean rehash() {
        int old = slots.length;
        if (old > (1 << 29)) {
            return false;
        }
        int cap = old * 2;
        long oldBytes = MemoryBudget.bytesOf(old, 4);
        long newBytes = MemoryBudget.bytesOf(cap, 4);
        if (!budget.grow(oldBytes, newBytes, () -> {
            int[] n = new int[cap];
            int mask = cap - 1;
            for (int id = 0; id < size; id++) {
                int i = hashes[id] & mask;
                while (n[i] != 0) {
                    i = (i + 1) & mask;
                }
                n[i] = id + 1;
            }
            slots = n;
        })) {
            return false;
        }
        reserved += newBytes - oldBytes;
        return true;
    }

    public final String string(int id) {
        return strings[id];
    }

    public final int offset(int id) {
        return offsets[id];
    }

    public final int length(int id) {
        return lengths[id];
    }

    public final byte[] pool() {
        return pool;
    }

    private String pendingConstant;

    /** Interns a predefined constant (the constant String instance is reused, not copied). */
    public final int internString(String s) {
        return internConstant(s, s.getBytes(StandardCharsets.UTF_8));
    }

    /** As {@link #internString} with the constant's UTF-8 bytes precomputed (no allocation). */
    public final int internConstant(String s, byte[] b) {
        pendingConstant = s;
        try {
            return intern(b, 0, b.length);
        } finally {
            pendingConstant = null;
        }
    }
}
