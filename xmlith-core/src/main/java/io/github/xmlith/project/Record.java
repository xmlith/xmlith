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
package io.github.xmlith.project;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.core.internal.ValueCodec;

/**
 * The current record of a {@link RecordReader}: typed field values by index or name. Reused for
 * every record - valid until the reader advances or closes. Getters for a missing or nil field throw
 * {@link NoSuchElementException}; check {@link #isPresent}/{@link #isNil} for optional fields.
 * Repeated fields are read with {@link #getList}.
 */
public final class Record {
    private final RecordPlan plan;
    final int[] count;
    final boolean[] nil;
    final long[] lv;      // LONG/INT value, DECIMAL unscaled, DOUBLE bits, BOOLEAN 0/1
    final int[] sc;       // DECIMAL scale
    final Object[] ov;    // big DECIMAL, BIG_INTEGER, dates
    final int[] sOff;     // STRING span in arena
    final int[] sLen;
    final List<Object>[] lists;
    private final int[] listCap;
    byte[] arena;
    int arenaLen;
    private final StringCache cache;
    private final ProjectionMemory mem;
    /** Reserved bytes of the arena (capacity estimate). */
    private long arenaReserved;
    /** Reserved bytes of this record's objects (list arrays and elements, big numbers, dates); released by reset. */
    private long perRecord;
    private boolean live = true;

    static final int INITIAL_ARENA = 1024;

    /** Fixed reservation for a plan with {@code n} fields: slot arrays, references and the initial arena. */
    static long fixedBytes(int n) {
        return ProjectionMemory.OBJECT * 2 // Record + StringCache objects
                + 7 * MemoryBudget.bytesOf(n, 4) + MemoryBudget.bytesOf(n, 8)
                + 2 * MemoryBudget.bytesOf(n, ProjectionMemory.REF) + 2 * MemoryBudget.bytesOf(n, 1)
                + MemoryBudget.bytesOf(INITIAL_ARENA, 1);
    }

    /** Allocates the record; the caller has already reserved {@link #fixedBytes} in {@code mem}. */
    @SuppressWarnings("unchecked")
    Record(RecordPlan plan, ProjectionMemory mem) {
        this.plan = plan;
        this.mem = mem;
        int n = plan.fields.size();
        count = new int[n];
        nil = new boolean[n];
        lv = new long[n];
        sc = new int[n];
        ov = new Object[n];
        sOff = new int[n];
        sLen = new int[n];
        lists = new List[n];
        listCap = new int[n];
        lookups = new int[n];
        hits = new int[n];
        uncached = new boolean[n];
        arena = new byte[INITIAL_ARENA];
        arenaReserved = MemoryBudget.bytesOf(INITIAL_ARENA, 1);
        this.cache = new StringCache(mem);
    }

    void reset() {
        Arrays.fill(count, 0);
        Arrays.fill(nil, false);
        Arrays.fill(ov, null);
        Arrays.fill(lists, null);
        if (perRecord != 0) {
            mem.release(perRecord);
            perRecord = 0;
        }
        arenaLen = 0;
    }

    /** The reader ended (completion, failure, close): storage is dropped; its reservation is released by the caller. */
    void drop() {
        live = false;
        arena = null;
        Arrays.fill(ov, null);
        Arrays.fill(lists, null);
        perRecord = 0;
        arenaReserved = 0;
        cache.drop();
    }

    private void checkLive() {
        if (!live) {
            throw new IllegalStateException("record no longer valid: the reader advanced past the end, failed or was closed");
        }
    }

    /** Charges {@code bytes} to this record (released at the next reset). */
    private void charge(long bytes) {
        mem.reserve(bytes);
        perRecord += bytes;
    }


    public int fieldIndex(String name) {
        return plan.fieldIndex(name);
    }

    public int fieldCount() {
        return count.length;
    }

    public boolean isPresent(int f) {
        checkLive();
        return count[f] > 0;
    }

    public boolean isNil(int f) {
        checkLive();
        return nil[f];
    }

    /** Occurrences of the field in this record (nil occurrences included). */
    public int count(int f) {
        return count[f];
    }

    private void single(int f, FieldType... types) {
        checkLive();
        Field fd = plan.fieldArr[f];
        if (fd.max != 1) {
            throw new IllegalStateException("field " + fd.name + " is repeated: use getList");
        }
        boolean ok = false;
        for (FieldType t : types) {
            ok |= fd.type == t;
        }
        if (!ok) {
            throw new IllegalStateException("field " + fd.name + " is " + fd.type);
        }
        if (count[f] == 0) {
            throw new NoSuchElementException("field " + fd.name + " is missing");
        }
        if (nil[f]) {
            throw new NoSuchElementException("field " + fd.name + " is nil");
        }
    }

    public long getLong(int f) {
        single(f, FieldType.LONG, FieldType.INT);
        return lv[f];
    }

    public int getInt(int f) {
        single(f, FieldType.INT);
        return (int) lv[f];
    }

    public BigDecimal getDecimal(int f) {
        single(f, FieldType.DECIMAL);
        return ov[f] != null ? (BigDecimal) ov[f] : BigDecimal.valueOf(lv[f], sc[f]);
    }

    public double getDouble(int f) {
        single(f, FieldType.DOUBLE);
        return Double.longBitsToDouble(lv[f]);
    }

    public boolean getBoolean(int f) {
        single(f, FieldType.BOOLEAN);
        return lv[f] != 0;
    }

    public String getString(int f) {
        single(f, FieldType.STRING);
        return string(f, arena, sOff[f], sLen[f]);
    }

    // per-field adaptive caching: fields whose values rarely repeat stop paying for cache lookups
    private final int[] lookups;
    private final int[] hits;
    private final boolean[] uncached;

    private String string(int f, byte[] b, int off, int len) {
        if (uncached[f]) {
            return new String(b, off, len, StandardCharsets.UTF_8);
        }
        int before = cache.hits;
        String s = cache.string(b, off, len);
        hits[f] += cache.hits - before;
        if (++lookups[f] == 512 && hits[f] < 256) {
            uncached[f] = true;
        }
        return s;
    }

    public BigInteger getBigInteger(int f) {
        single(f, FieldType.BIG_INTEGER);
        return (BigInteger) ov[f];
    }

    public LocalDate getDate(int f) {
        single(f, FieldType.DATE);
        return (LocalDate) ov[f];
    }

    public LocalDateTime getDateTime(int f) {
        single(f, FieldType.DATE_TIME);
        return (LocalDateTime) ov[f];
    }

    public OffsetDateTime getOffsetDateTime(int f) {
        single(f, FieldType.OFFSET_DATE_TIME);
        return (OffsetDateTime) ov[f];
    }

    /** Values of a repeated field in document order (Long, BigDecimal, String, ... by type; null for nil). */
    public List<Object> getList(int f) {
        checkLive();
        if (plan.fieldArr[f].max == 1) {
            throw new IllegalStateException("field " + plan.fieldArr[f].name + " is single-valued");
        }
        List<Object> l = lists[f];
        return l == null ? List.of() : Collections.unmodifiableList(l);
    }

    public long getLong(String name) {
        return getLong(fieldIndex(name));
    }

    public int getInt(String name) {
        return getInt(fieldIndex(name));
    }

    public BigDecimal getDecimal(String name) {
        return getDecimal(fieldIndex(name));
    }

    public double getDouble(String name) {
        return getDouble(fieldIndex(name));
    }

    public boolean getBoolean(String name) {
        return getBoolean(fieldIndex(name));
    }

    public String getString(String name) {
        return getString(fieldIndex(name));
    }

    public List<Object> getList(String name) {
        return getList(fieldIndex(name));
    }

    public boolean isPresent(String name) {
        return isPresent(fieldIndex(name));
    }

    public boolean isNil(String name) {
        return isNil(fieldIndex(name));
    }

    @Override
    public String toString() {
        if (!live) {
            return "Record{<ended>}";
        }
        StringBuilder sb = new StringBuilder("Record{");
        for (int f = 0; f < count.length; f++) {
            Field fd = plan.fieldArr[f];
            sb.append(f == 0 ? "" : ", ").append(fd.name).append('=');
            if (fd.max != 1) {
                sb.append(getList(f));
            } else if (count[f] == 0) {
                sb.append("<missing>");
            } else if (nil[f]) {
                sb.append("<nil>");
            } else {
                sb.append(boxed(f));
            }
        }
        return sb.append('}').toString();
    }

    private Object boxed(int f) {
        return switch (plan.fieldArr[f].type) {
            case STRING -> getString(f);
            case INT -> getInt(f);
            case LONG -> getLong(f);
            case DECIMAL -> getDecimal(f);
            case DOUBLE -> getDouble(f);
            case BOOLEAN -> getBoolean(f);
            default -> ov[f];
        };
    }


    /** Stores one occurrence of field {@code f} from normalized UTF-8 {@code b[s, e)} ({@code isNil}: xsi:nil). */
    void store(int f, byte[] b, int s, int e, boolean isNil) {
        Field fd = plan.fieldArr[f];
        boolean repeated = fd.max != 1;
        if (isNil) {
            if (repeated) {
                list(f, 0).add(null);
            } else {
                nil[f] = true;
            }
            count[f]++;
            return;
        }
        if (repeated) {
            List<Object> l = list(f, elementBytes(fd.type, e - s));
            l.add(convertObject(f, fd, b, s, e));
            count[f]++;
            return;
        }
        switch (fd.type) {
            case STRING -> {
                int len = e - s;
                if (b == arena && s == pendingStart) { // value assembled in the arena: keep the span, no copy
                    sOff[f] = s;
                    sLen[f] = len;
                    keepPending = true;
                    break;
                }
                if (arenaLen + len > arena.length) {
                    growArena((long) arenaLen + len);
                }
                System.arraycopy(b, s, arena, arenaLen, len);
                sOff[f] = arenaLen;
                sLen[f] = len;
                arenaLen += len;
            }
            case LONG -> lv[f] = ValueCodec.parseLong(b, s, e, Long.MIN_VALUE, Long.MAX_VALUE, "long");
            case INT -> lv[f] = ValueCodec.parseLong(b, s, e, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
            case DECIMAL -> decimal(f, b, s, e);
            case DOUBLE -> lv[f] = Double.doubleToRawLongBits(parseDouble(b, s, e));
            case BOOLEAN -> lv[f] = ValueCodec.parseBoolean(b, s, e) ? 1 : 0;
            default -> {
                charge(elementBytes(fd.type, e - s));
                ov[f] = convertObject(f, fd, b, s, e);
            }
        }
        count[f]++;
    }

    private int pendingStart = -1;
    private boolean keepPending;

    int beginValue() {
        pendingStart = arenaLen;
        keepPending = false;
        return arenaLen;
    }

    void appendValue(byte[] b, int off, int len) {
        if (arenaLen + len > arena.length) {
            growArena((long) arenaLen + len);
        }
        System.arraycopy(b, off, arena, arenaLen, len);
        arenaLen += len;
    }

    /** Ends value assembly; the bytes are dropped unless a STRING field kept the span. */
    void endValue() {
        if (!keepPending) {
            arenaLen = pendingStart;
        }
        pendingStart = -1;
    }

    /** Transactional arena growth: the new capacity is reserved while the old array is live, then the old is released. */
    private void growArena(long need) {
        int cap = MemoryBudget.nextCapacity(arena.length, need, INITIAL_ARENA);
        if (cap < 0) {
            mem.reserve(Long.MAX_VALUE / 4); // fails with WORKING_MEMORY_LIMIT
        }
        long newBytes = MemoryBudget.bytesOf(cap, 1);
        mem.reserve(newBytes);
        arena = Arrays.copyOf(arena, cap);
        mem.release(arenaReserved);
        arenaReserved = newBytes;
    }

    /**
     * The list of repeated field {@code f}, with room for one more element whose own estimate is
     * {@code elementBytes}. Backing-array growth is reserved before it happens (old and new arrays coexist).
     */
    private List<Object> list(int f, long elementBytes) {
        List<Object> l = lists[f];
        if (l == null) {
            charge(ProjectionMemory.LIST + MemoryBudget.bytesOf(4, ProjectionMemory.REF) + elementBytes);
            listCap[f] = 4;
            return lists[f] = new ArrayList<>(4);
        }
        int cap = listCap[f];
        if (l.size() == cap) {
            int next = MemoryBudget.nextCapacity(cap, (long) cap + 1, 4);
            long newBytes = MemoryBudget.bytesOf(next, ProjectionMemory.REF);
            charge(newBytes + elementBytes);
            ((ArrayList<Object>) l).ensureCapacity(next); // grows to exactly 'next' (2x >= ArrayList's 1.5x)
            mem.release(MemoryBudget.bytesOf(cap, ProjectionMemory.REF));
            perRecord -= MemoryBudget.bytesOf(cap, ProjectionMemory.REF);
            listCap[f] = next;
        } else {
            charge(elementBytes);
        }
        return l;
    }

    /** Estimated retained size of one converted value of {@code type} from {@code len} UTF-8 bytes. */
    static long elementBytes(FieldType type, int len) {
        return switch (type) {
            case STRING -> ProjectionMemory.string(len);
            case INT, LONG, DOUBLE, BOOLEAN -> ProjectionMemory.BOXED;
            case BIG_INTEGER, DECIMAL -> 96L + len;
            case DATE, DATE_TIME, OFFSET_DATE_TIME -> ProjectionMemory.TIME;
        };
    }

    private double parseDouble(byte[] b, int s, int e) {
        long scratch = ProjectionMemory.scratch(e - s);
        mem.reserve(scratch);
        try {
            return ValueCodec.parseDouble(b, s, e, false);
        } finally {
            mem.release(scratch);
        }
    }

    /** Converts to an object; conversion scratch (temporary strings/arrays of the codec) is reserved transiently. */
    private Object convertObject(int f, Field fd, byte[] b, int s, int e) {
        if (fd.type == FieldType.STRING) {
            return string(f, b, s, e - s);
        }
        long scratch = ProjectionMemory.scratch(e - s);
        mem.reserve(scratch);
        try {
            return convert(f, fd, b, s, e);
        } finally {
            mem.release(scratch);
        }
    }

    private Object convert(int f, Field fd, byte[] b, int s, int e) {
        return switch (fd.type) {
            case STRING -> string(f, b, s, e - s);
            case LONG -> ValueCodec.parseLong(b, s, e, Long.MIN_VALUE, Long.MAX_VALUE, "long");
            case INT -> (int) ValueCodec.parseLong(b, s, e, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
            case BIG_INTEGER -> ValueCodec.parseBigInteger(b, s, e);
            case DECIMAL -> ValueCodec.parseDecimal(b, s, e);
            case DOUBLE -> ValueCodec.parseDouble(b, s, e, false);
            case BOOLEAN -> ValueCodec.parseBoolean(b, s, e);
            case DATE -> ValueCodec.parseDate(b, s, e);
            case DATE_TIME -> ValueCodec.parseDateTime(b, s, e, false);
            case OFFSET_DATE_TIME -> ValueCodec.parseDateTime(b, s, e, true);
        };
    }

    /** xs:decimal into (unscaled long, scale) without allocation; falls back to BigDecimal beyond 18 digits. */
    private void decimal(int f, byte[] b, int s, int e) {
        int s0 = s;
        int e0 = e;
        while (s < e && ws(b[s])) {
            s++;
        }
        while (e > s && ws(b[e - 1])) {
            e--;
        }
        boolean neg = false;
        if (s < e && (b[s] == '-' || b[s] == '+')) {
            neg = b[s] == '-';
            s++;
        }
        long u = 0;
        int digits = 0;
        int frac = 0;
        boolean dot = false;
        for (int i = s; i < e; i++) {
            int c = b[i];
            if (c == '.' && !dot) {
                dot = true;
                continue;
            }
            int d = c - '0';
            if (d < 0 || d > 9 || digits >= 18) {
                decimalObject(f, b, s0, e0); // exact general path (and its errors)
                return;
            }
            u = u * 10 + d;
            digits++;
            if (dot) {
                frac++;
            }
        }
        if (digits == 0) {
            decimalObject(f, b, s0, e0); // reports the lexical error
            return;
        }
        lv[f] = neg ? -u : u;
        sc[f] = frac;
    }

    private void decimalObject(int f, byte[] b, int s, int e) {
        charge(elementBytes(FieldType.DECIMAL, e - s));
        long scratch = ProjectionMemory.scratch(e - s);
        mem.reserve(scratch);
        try {
            ov[f] = ValueCodec.parseDecimal(b, s, e);
        } finally {
            mem.release(scratch);
        }
    }

    private static boolean ws(byte c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }


    boolean eval(RecordPlan.FilterProgram p) {
        switch (p.kind) {
            case 0:
                return compare(p);
            case 1:
                return count[p.field] > 0;
            case 2:
                return nil[p.field] || (lists[p.field] != null && lists[p.field].contains(null));
            case 3:
                for (RecordPlan.FilterProgram k : p.kids) {
                    if (!eval(k)) {
                        return false;
                    }
                }
                return true;
            case 4:
                for (RecordPlan.FilterProgram k : p.kids) {
                    if (eval(k)) {
                        return true;
                    }
                }
                return false;
            default:
                return !eval(p.kids[0]);
        }
    }

    private boolean compare(RecordPlan.FilterProgram p) {
        int f = p.field;
        if (count[f] == 0 || nil[f]) {
            return false; // missing/nil: comparisons are false
        }
        int c;
        switch (plan.fieldArr[f].type) {
            case LONG, INT -> c = Long.compare(lv[f], (Long) p.constant);
            case DECIMAL -> c = compareDecimal(f, p);
            case DOUBLE -> {
                double v = Double.longBitsToDouble(lv[f]);
                double k = (Double) p.constant;
                if (Double.isNaN(v) || Double.isNaN(k)) {
                    return p.op == Filter.Op.NE;
                }
                c = Double.compare(v == 0.0 ? 0.0 : v, k == 0.0 ? 0.0 : k);
            }
            case BOOLEAN -> c = Boolean.compare(lv[f] != 0, (Boolean) p.constant);
            case STRING -> c = Arrays.compareUnsigned(arena, sOff[f], sOff[f] + sLen[f], p.cUtf8, 0, p.cUtf8.length);
            case OFFSET_DATE_TIME -> {
                OffsetDateTime v = (OffsetDateTime) ov[f];
                OffsetDateTime k = (OffsetDateTime) p.constant;
                c = v.isBefore(k) ? -1 : v.isAfter(k) ? 1 : 0; // instant order
            }
            default -> c = compareObjects(ov[f], p.constant);
        }
        return switch (p.op) {
            case EQ -> c == 0;
            case NE -> c != 0;
            case LT -> c < 0;
            case LE -> c <= 0;
            case GT -> c > 0;
            case GE -> c >= 0;
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareObjects(Object a, Object b) {
        return ((Comparable) a).compareTo(b);
    }

    private int compareDecimal(int f, RecordPlan.FilterProgram p) {
        if (ov[f] == null && p.cFits) {
            long a = lv[f];
            int as = sc[f];
            long b = p.cUnscaled;
            int bs = p.cScale;
            try {
                while (as < bs) {
                    a = Math.multiplyExact(a, 10);
                    as++;
                }
                while (bs < as) {
                    b = Math.multiplyExact(b, 10);
                    bs++;
                }
                return Long.compare(a, b);
            } catch (ArithmeticException overflow) {
                // fall through to exact BigDecimal comparison
            }
        }
        BigDecimal v = ov[f] != null ? (BigDecimal) ov[f] : BigDecimal.valueOf(lv[f], sc[f]);
        return v.compareTo((BigDecimal) p.constant);
    }


    /**
     * Reuses String instances for short repeated values (bounded; per reader; never exposes other values).
     * Slots are allocated on first use and every retained key and String is reserved in the projection
     * partition; when the budget has no room the value is simply not cached (results are identical).
     */
    static final class StringCache {
        static final int SLOTS = 4096;
        static final int MAX_LEN = 64;
        static final long SLOT_BYTES = 2 * MemoryBudget.bytesOf(SLOTS, ProjectionMemory.REF);
        private final ProjectionMemory mem;
        private byte[][] keys;
        private String[] vals;
        private boolean unavailable;
        int hits;

        StringCache(ProjectionMemory mem) {
            this.mem = mem;
        }

        void drop() {
            keys = null;
            vals = null;
            unavailable = true;
        }

        String string(byte[] b, int off, int len) {
            if (len > MAX_LEN || unavailable) {
                return new String(b, off, len, StandardCharsets.UTF_8);
            }
            if (keys == null) {
                if (!mem.tryReserve(SLOT_BYTES)) {
                    unavailable = true;
                    return new String(b, off, len, StandardCharsets.UTF_8);
                }
                keys = new byte[SLOTS][];
                vals = new String[SLOTS];
            }
            int h = 0x811C9DC5;
            for (int i = off, e = off + len; i < e; i++) {
                h = (h ^ b[i]) * 0x01000193;
            }
            int slot = (h ^ (h >>> 16)) & (SLOTS - 1);
            byte[] k = keys[slot];
            if (k != null && k.length == len && Arrays.equals(k, 0, len, b, off, off + len)) {
                hits++;
                return vals[slot];
            }
            String v = new String(b, off, len, StandardCharsets.UTF_8);
            // first come: never evict, so unique values cannot cause churn
            if (k == null && mem.tryReserve(MemoryBudget.bytesOf(len, 1) + ProjectionMemory.string(len))) {
                keys[slot] = Arrays.copyOfRange(b, off, off + len);
                vals[slot] = v;
            }
            return v;
        }
    }
}
