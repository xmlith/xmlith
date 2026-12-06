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
package io.github.xmlith.pipeline.typed;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.RecordView;

/**
 * Converts record-transform output rows directly into reusable native {@link TypedBatch} chunks: one
 * conversion per cell from the record's typed values (no intermediate POJO, map, JSON or repeated lexical parsing),
 * presence derived from the record (count 0 -> MISSING, {@code xsi:nil} -> NIL, empty string -> PRESENT_EMPTY), every
 * row converted completely into scratch and its canonical length ({@link TypedDigest}) computed <em>before</em>
 * anything is written or encoded, so a rejected or oversized row leaves no trace and is never materialized. Chunks are
 * flushed to the consumer at {@code maxChunkRows} or before {@code maxChunkBytes} would be exceeded; the group byte
 * bound (logical canonical bytes) is checked before a row is accepted; an accepted row is then streamed into the
 * digest's fixed scratch.
 * <p>
 * Memory: the chunk buffers ({@link TypedBatch}) and the per-column conversion scratch are reserved in the run's
 * {@link BatchMemory} and released by {@link #close()}. Not covered (outside the accounting contract): the record's own
 * values (parser and transform memory), and transient objects of the general DECIMAL path (a {@code BigDecimal} of the
 * lexical value, bounded by the parser's {@code maxTextLength}; the unscaled value of at most 76 digits). Not
 * thread-safe.
 */
public final class TypedBatchBuilder implements AutoCloseable {
    /** Receives a full chunk; the batch is borrowed for the duration of the call. */
    public interface ChunkConsumer {
        void accept(TypedBatch batch);
    }

    private final BatchSchema schema;
    private final TypedOptions options;
    private final TypedBatch batch;
    private final int n;
    private final int[] valueOf;
    private final long fixedRowBytes;
    /** Upper bound of a row's canonical length without its STRING bytes (each STRING byte adds 2 hex characters). */
    private final long fixedLogicalUpper;
    // per-row scratch (value columns)
    private final byte[] st;
    private final long[] lv;
    private final double[] dv;
    private final int[] off;
    private final BigInteger[] du;
    private final long[] dl;
    private final boolean[] dLong;
    private final byte[][] sa;
    private final int[] so;
    private final int[] sl;
    private final int[] used;
    private final String[] ds;
    private final long scratchReserved;
    private final BatchMemory memory;
    // group state
    private TypedDigest digest;
    private ChunkConsumer consumer;
    private long groupLimit;
    private String limitMessage;
    private long chunkBytes;
    private long groupBytes;
    private long rows;
    private long groupRows;
    private long delivered;
    private long rejected;
    private XmlException firstRejection;
    private boolean closed;

    public TypedBatchBuilder(BatchSchema schema, TypedOptions options, BatchMemory memory) {
        this.schema = schema;
        this.options = options;
        this.n = schema.size();
        this.valueOf = new int[n];
        long fixed = 0;
        for (int c = 0; c < n; c++) {
            BatchColumn col = schema.column(c);
            valueOf[c] = c;
            if (col.companion()) {
                int v = c - 1;
                while (schema.column(v).companion()) {
                    v--;
                }
                valueOf[c] = v;
            }
            fixed += TypedBatch.fixedBytes(col, 1);
        }
        this.fixedRowBytes = fixed;
        long upper = n; // n - 1 separators and the newline
        for (int c = 0; c < n; c++) {
            upper += switch (schema.column(c).kind()) {
                case PRESENCE, BOOLEAN -> 2;
                case FLOAT64 -> TypedDigest.FLOAT64_LENGTH;
                case DECIMAL -> 1 + 1 + 77; // V, sign, at most 77 unscaled digits (precision <= 76)
                case STRING -> 1;
                default -> 1 + 20; // V and a long (sign included)
            };
        }
        this.fixedLogicalUpper = upper;
        this.memory = memory;
        // per-column conversion scratch (primitive slots and references of the arrays below), reserved before allocation
        this.scratchReserved = SCRATCH_PER_COLUMN * n + SCRATCH_FIXED;
        memory.reserve(scratchReserved, "typed conversion scratch");
        int cap = (int) Math.max(1, Math.min(options.maxChunkRows(), options.maxChunkBytes() / Math.max(1, fixed)));
        try {
            this.batch = new TypedBatch(schema, cap, memory);
        } catch (RuntimeException e) {
            memory.release(scratchReserved);
            throw e;
        }
        ds = new String[n];
        st = new byte[n];
        lv = new long[n];
        dv = new double[n];
        off = new int[n];
        du = new BigInteger[n];
        dl = new long[n];
        dLong = new boolean[n];
        sa = new byte[n][];
        so = new int[n];
        sl = new int[n];
        used = new int[n];
    }

    /** Accounted bytes of the per-column conversion scratch (slots of the 14 per-column arrays) and array headers. */
    static final long SCRATCH_PER_COLUMN = 96;
    static final long SCRATCH_FIXED = 16 * 16;

    public BatchSchema schema() {
        return schema;
    }

    /**
     * Starts a group (a durable commit group or a whole document): rows are digested into {@code d} (null: no digest)
     * and chunks handed to {@code c} (null: digest only, e.g. replay verification). {@code byteLimit} bounds the group's
     * canonical logical bytes when digesting, else its native typed bytes ({@link #groupBytes()}).
     */
    public void start(TypedDigest d, long byteLimit, String limitMessage, ChunkConsumer c) {
        this.digest = d;
        this.groupBytes = 0;
        this.groupRows = 0;
        this.groupLimit = byteLimit;
        this.limitMessage = limitMessage;
        this.consumer = c;
        resetChunk();
    }

    /** Converts and appends one record (or rejects it under REJECT_RECORD); may flush a chunk first. */
    public void append(RecordView r) {
        try {
            convert(r);
        } catch (XmlException x) {
            if (options.onConversionError() == OnError.REJECT_RECORD && x.code() == XmlErrorCode.TRANSFORM_CONVERSION) {
                rejected++;
                if (firstRejection == null) {
                    firstRejection = x;
                }
                return;
            }
            throw x;
        }
        long rowBytes = fixedRowBytes;
        for (int c = 0; c < n; c++) {
            if (st[c] >= Presence.PRESENT_EMPTY.code() && sa[c] != null) {
                rowBytes += sl[c];
            }
        }
        long logical = -1;
        if (digest != null) {
            // the bound is checked before anything is encoded: a cheap upper bound first (STRING bytes are already summed in
            // rowBytes), the exact length only when the bound does not fit
            long upper = fixedLogicalUpper + 2 * (rowBytes - fixedRowBytes);
            if (upper > groupLimit - digest.bytes()) {
                logical = logicalLength();
                if (logical > groupLimit - digest.bytes()) {
                    throw new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, limitMessage, XmlLocation.UNKNOWN, groupLimit, null);
                }
            }
        } else if (rowBytes > groupLimit - groupBytes) {
            throw new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, limitMessage, XmlLocation.UNKNOWN, groupLimit, null);
        }
        if (rowBytes > options.maxChunkBytes()) {
            throw new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, "record " + r.ordinal() + " needs " + rowBytes + " typed bytes, more than "
                    + "maxChunkBytes " + options.maxChunkBytes(), XmlLocation.UNKNOWN, options.maxChunkBytes(), null);
        }
        if (batch.rows == batch.capacity() || chunkBytes + rowBytes > options.maxChunkBytes()) {
            flush();
        }
        if (digest != null) {
            encode();
            digest.acceptRow();
            if (logical >= 0 && digest.lastRowBytes() != logical) {
                throw new IllegalStateException("canonical row length " + digest.lastRowBytes() + " differs from the computed " + logical);
            }
        }
        write();
        chunkBytes += rowBytes;
        groupBytes += rowBytes;
        groupRows++;
        rows++;
    }

    /** Flushes the last partial chunk of the group. */
    public void endGroup() {
        if (batch.rows > 0) {
            flush();
        }
    }

    private void flush() {
        if (consumer != null && batch.rows > 0) {
            consumer.accept(batch);
            delivered += batch.rows;
        }
        resetChunk();
    }

    private void resetChunk() {
        batch.reset();
        java.util.Arrays.fill(used, 0);
        chunkBytes = 0;
    }


    private XmlException error(RecordView r, BatchColumn c, String what) {
        long o = r.sourceOffset();
        // redacted: the value itself is never part of the diagnostic
        return new XmlException(XmlErrorCode.TRANSFORM_CONVERSION, "record " + r.ordinal() + ": column '" + c.name() + "' (" + c.sourceType()
                + " → " + describe(c) + "): " + what, o >= 0 ? new XmlLocation(o, -1, -1) : XmlLocation.UNKNOWN);
    }

    static String describe(BatchColumn c) {
        return switch (c.kind()) {
            case DECIMAL -> "DECIMAL(" + c.precision() + "," + c.scale() + ")";
            case TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> c.kind() + "[" + c.unit() + "]";
            default -> c.kind().name();
        };
    }

    private void convert(RecordView r) {
        for (int c = 0; c < n; c++) {
            BatchColumn col = schema.column(c);
            if (col.companion()) {
                continue;
            }
            int f = col.source();
            sa[c] = null;
            du[c] = null;
            ds[c] = null;
            int count = r.count(f);
            if (count == 0) {
                st[c] = (byte) Presence.MISSING.code();
            } else if (r.isNullAt(f, 0)) {
                st[c] = (byte) Presence.NIL.code();
            } else {
                st[c] = (byte) Presence.PRESENT_VALUE.code();
                value(r, f, c, col);
            }
            if (st[c] < Presence.PRESENT_EMPTY.code() && !col.nullable()) {
                throw new XmlException(XmlErrorCode.TRANSFORM_INTERNAL, "record " + r.ordinal() + ": non-nullable column '" + col.name()
                        + "' has no value", XmlLocation.UNKNOWN);
            }
        }
    }

    private void value(RecordView r, int f, int c, BatchColumn col) {
        switch (col.kind()) {
            case INT32, INT64 -> lv[c] = r.getLong(f, 0);
            case BOOLEAN -> lv[c] = r.getBoolean(f, 0) ? 1 : 0;
            case FLOAT64 -> {
                double d = r.getDouble(f, 0);
                if (col.rejectNonFinite() && !Double.isFinite(d)) {
                    throw error(r, col, "non-finite value rejected by the mapping");
                }
                dv[c] = d;
            }
            case STRING -> {
                sa[c] = r.utf8Array(f, 0);
                so[c] = r.utf8Offset(f, 0);
                sl[c] = r.utf8Length(f, 0);
                if (sl[c] == 0) {
                    st[c] = (byte) Presence.PRESENT_EMPTY.code();
                }
            }
            case DECIMAL -> {
                dLong[c] = fastDecimal(r, f, c, col);
                if (!dLong[c]) {
                    du[c] = decimal(r, f, col);
                }
            }
            case DATE -> {
                LocalDate d = r.getDate(f, 0);
                lv[c] = d.toEpochDay(); // converter profile: years 0001-9999, always within INT32 days
            }
            case TIMESTAMP_LOCAL -> {
                LocalDateTime t = r.getDateTime(f, 0);
                lv[c] = toUnit(r, col, t.toEpochSecond(ZoneOffset.UTC), t.getNano());
            }
            case TIMESTAMP_INSTANT -> {
                OffsetDateTime t = r.getOffsetDateTime(f, 0);
                lv[c] = toUnit(r, col, t.toEpochSecond(), t.getNano());
                off[c] = t.getOffset().getTotalSeconds();
            }
            default -> throw new IllegalStateException(col.kind().name());
        }
    }

    private long toUnit(RecordView r, BatchColumn col, long seconds, int nanos) {
        TimestampUnit u = col.unit();
        if (nanos % u.nanosPerUnit() != 0 && !col.truncate()) {
            throw error(r, col, "sub-" + u.name().toLowerCase(java.util.Locale.ROOT) + " fraction would be lost (allowTemporalTruncation() to floor)");
        }
        try {
            long frac = nanos / u.nanosPerUnit(); // nanos >= 0: floor
            if (seconds < 0 && frac > 0) {
                // (s + 1) * unit - (unit - frac): exact down to Long.MIN_VALUE units without an intermediate overflow
                return Math.addExact(Math.multiplyExact(seconds + 1, u.perSecond()), frac - u.perSecond());
            }
            return Math.addExact(Math.multiplyExact(seconds, u.perSecond()), frac);
        } catch (ArithmeticException e) {
            throw error(r, col, "outside the range of " + u + " timestamps");
        }
    }

    static final long[] POW10 = new long[19];

    static {
        POW10[0] = 1;
        for (int i = 1; i < 19; i++) {
            POW10[i] = POW10[i - 1] * 10;
        }
    }

    /**
     * Allocation-free path for the common case: the canonical lexical form ({@code [-]digits[.digits]}, at most 18
     * digits) parsed into a long and rescaled exactly. Returns false (nothing decided) whenever the value needs the general
     * path: more digits, a rescale that does not fit a long, or an inexact rescale with a declared rounding mode. Exactly
     * the same results as {@link #decimal} (overflow and inexact-rescale errors included).
     */
    private boolean fastDecimal(RecordView r, int f, int c, BatchColumn col) {
        byte[] a = r.utf8Array(f, 0);
        int o = r.utf8Offset(f, 0);
        int end = o + r.utf8Length(f, 0);
        boolean neg = o < end && a[o] == '-';
        int i = neg ? o + 1 : o;
        long u = 0;
        int digits = 0;
        int frac = -1;
        for (; i < end; i++) {
            byte b = a[i];
            if (b == '.' && frac < 0) {
                frac = 0;
                continue;
            }
            if (b < '0' || b > '9' || ++digits > 18) {
                return false;
            }
            u = u * 10 + (b - '0');
            if (frac >= 0) {
                frac++;
            }
        }
        if (digits == 0) {
            return false;
        }
        int sc = Math.max(frac, 0);
        int s = col.scale();
        long x;
        if (sc <= s) {
            if (s - sc > 18) {
                return false;
            }
            long hi = Math.multiplyHigh(u, POW10[s - sc]);
            x = u * POW10[s - sc];
            if (hi != 0 || x < 0) {
                return false;
            }
        } else {
            long div = POW10[sc - s];
            if (u % div != 0) {
                if (col.rounding() != null) {
                    return false; // rounding: the general path applies the declared mode
                }
                throw error(r, col, "inexact rescale to scale " + s + " (declare a RoundingMode to allow rounding)");
            }
            x = u / div;
        }
        if (col.precision() <= 18 && x >= POW10[col.precision()]) {
            throw error(r, col, "value needs more than precision " + col.precision() + " at scale " + s + " (overflow)");
        }
        dl[c] = neg ? -x : x;
        return true;
    }

    private BigInteger decimal(RecordView r, int f, BatchColumn col) {
        BigDecimal v = col.sourceType() == FieldType.BIG_INTEGER ? new BigDecimal(r.getBigInteger(f, 0)) : r.getDecimal(f, 0);
        int p = col.precision();
        int s = col.scale();
        // integer digits are checked before any rescaling (bounded work whatever the input)
        long intDigits = (long) v.precision() - v.scale();
        if (v.signum() != 0 && intDigits > p - s) {
            throw error(r, col, "value has " + intDigits + " integer digits, the column allows " + (p - s) + " (overflow)");
        }
        BigDecimal x;
        if (v.scale() == s) {
            x = v;
        } else if (v.scale() < s) {
            x = v.setScale(s);
        } else if (col.rounding() == null) {
            try {
                x = v.setScale(s, java.math.RoundingMode.UNNECESSARY);
            } catch (ArithmeticException e) {
                throw error(r, col, "inexact rescale to scale " + s + " (declare a RoundingMode to allow rounding)");
            }
        } else {
            x = v.setScale(s, col.rounding());
        }
        if (x.signum() != 0 && x.precision() > p) {
            throw error(r, col, "value needs precision " + x.precision() + " after rescaling, the column allows " + p + " (overflow)");
        }
        return x.unscaledValue();
    }


    private boolean isNull(int c) {
        return st[valueOf[c]] < Presence.PRESENT_EMPTY.code();
    }

    /** Canonical logical length of the converted row, computed without encoding it. */
    private long logicalLength() {
        long sum = 0;
        for (int c = 0; c < n; c++) {
            BatchColumn col = schema.column(c);
            int v = valueOf[c];
            if (col.kind() == ColumnKind.PRESENCE) {
                sum += TypedDigest.integerLength(st[v]);
                continue;
            }
            if (isNull(c)) {
                sum += 1;
                continue;
            }
            sum += switch (col.kind()) {
                case INT32, INT64, DATE, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> TypedDigest.integerLength(lv[c]);
                case OFFSET_SECONDS -> TypedDigest.integerLength(off[v]);
                case BOOLEAN -> 2;
                case FLOAT64 -> TypedDigest.FLOAT64_LENGTH;
                case DECIMAL -> dLong[c] ? TypedDigest.integerLength(dl[c]) : TypedDigest.unscaledLength(ds[c] = du[c].toString());
                case STRING -> TypedDigest.utf8Length(sl[c]);
                default -> throw new IllegalStateException();
            };
        }
        return TypedDigest.rowLength(n, sum);
    }

    private void encode() {
        TypedDigest d = digest.beginRow();
        for (int c = 0; c < n; c++) {
            BatchColumn col = schema.column(c);
            int v = valueOf[c];
            if (col.kind() == ColumnKind.PRESENCE) {
                d.integer(st[v]);
                continue;
            }
            if (isNull(c)) {
                d.nul();
                continue;
            }
            switch (col.kind()) {
                case INT32, INT64, DATE, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> d.integer(lv[c]);
                case OFFSET_SECONDS -> d.integer(off[v]);
                case BOOLEAN -> d.bool(lv[c] != 0);
                case FLOAT64 -> d.float64(dv[c]);
                case DECIMAL -> {
                    if (dLong[c]) {
                        d.integer(dl[c]);
                    } else {
                        d.unscaled(ds[c] != null ? ds[c] : du[c].toString()); // cached only when the exact length was computed
                    }
                }
                case STRING -> d.utf8(sa[c], so[c], sl[c]);
                default -> throw new IllegalStateException();
            }
        }
    }

    private void write() {
        TypedBatch b = batch;
        int r = b.rows;
        int w = r >>> 6;
        long bit = 1L << r;
        for (int c = 0; c < n; c++) {
            BatchColumn col = schema.column(c);
            int v = valueOf[c];
            boolean isNull = col.kind() != ColumnKind.PRESENCE && isNull(c);
            if (!isNull) {
                b.valid[c][w] |= bit;
            } else if (st[v] == Presence.NIL.code()) {
                b.nil[c][w] |= bit;
            }
            switch (col.kind()) {
                case PRESENCE -> b.bytes[c][r] = st[v];
                case OFFSET_SECONDS -> b.ints[c][r] = isNull ? 0 : off[v];
                case INT32, DATE -> b.ints[c][r] = isNull ? 0 : (int) lv[c];
                case INT64, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> b.longs[c][r] = isNull ? 0 : lv[c];
                case BOOLEAN -> b.bytes[c][r] = isNull ? 0 : (byte) lv[c];
                case FLOAT64 -> b.doubles[c][r] = isNull ? 0 : dv[c];
                case DECIMAL -> {
                    int width = col.decimalWidth();
                    int base = r * width;
                    if (isNull) {
                        java.util.Arrays.fill(b.bytes[c], base, base + width, (byte) 0);
                    } else if (dLong[c]) {
                        long u = dl[c];
                        java.util.Arrays.fill(b.bytes[c], base, base + width - 8, (byte) (u < 0 ? 0xFF : 0));
                        for (int k = 0; k < 8; k++) {
                            b.bytes[c][base + width - 1 - k] = (byte) (u >>> (8 * k));
                        }
                    } else {
                        byte[] u = du[c].toByteArray();
                        byte pad = (byte) (u[0] < 0 ? 0xFF : 0);
                        java.util.Arrays.fill(b.bytes[c], base, base + width - u.length, pad);
                        System.arraycopy(u, 0, b.bytes[c], base + width - u.length, u.length);
                    }
                }
                case STRING -> {
                    int len = isNull ? 0 : sl[c];
                    b.ensureUtf8(c, used[c], len);
                    if (len > 0) {
                        System.arraycopy(sa[c], so[c], b.utf8[c], used[c], len);
                    }
                    b.offsets[c][r] = used[c];
                    used[c] += len;
                    b.offsets[c][r + 1] = used[c];
                }
            }
        }
        b.rows = r + 1;
    }


    /** Native typed bytes (fixed-width values plus UTF-8) of the current group. */
    public long groupBytes() {
        return groupBytes;
    }

    /** Rows accepted into the current group. */
    public long groupRows() {
        return groupRows;
    }

    /** Rows accepted by this builder (all groups). */
    public long rows() {
        return rows;
    }

    /** Rows handed to the chunk consumer (a failed run may leave a partial chunk undelivered). */
    public long delivered() {
        return delivered;
    }

    /** Records rejected under {@code REJECT_RECORD}. */
    public long rejected() {
        return rejected;
    }

    public XmlException firstRejection() {
        return firstRejection;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try {
                batch.release();
            } finally {
                memory.release(scratchReserved);
            }
        }
    }
}
