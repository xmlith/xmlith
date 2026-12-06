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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * One bounded chunk of typed rows in columnar form: per column a validity bitmap (bit set = non-null), a
 * nil bitmap (source {@code xsi:nil}) and one primitive buffer: {@code long[]} (INT64, TIMESTAMP_*), {@code int[]}
 * (INT32, DATE, OFFSET_SECONDS), {@code byte[]} (BOOLEAN 0/1, PRESENCE codes, DECIMAL fixed-width big-endian
 * two's-complement unscaled values), {@code double[]} (FLOAT64), or UTF-8 bytes plus {@code int[] offsets}
 * (STRING). No object per cell.
 *
 * <p><b>Ownership.</b> A batch handed to {@link TypedBatchSink#accept} is <em>borrowed</em>: it and every array
 * returned by its accessors are valid only until {@code accept} returns; the builder then resets and reuses the buffers.
 * A sink that needs data later must copy it. Sinks must not modify the batch. Buffers are accounted in the run's
 * {@link BatchMemory} and released by the builder when the run ends.
 */
public final class TypedBatch {
    private final BatchSchema schema;
    private final int capacity;
    final long[][] valid;
    final long[][] nil;
    final long[][] longs;
    final int[][] ints;
    final byte[][] bytes;
    final double[][] doubles;
    final byte[][] utf8;
    final int[][] offsets;
    int rows;
    private final BatchMemory memory;
    private long reserved;

    TypedBatch(BatchSchema schema, int capacity, BatchMemory memory) {
        this.schema = schema;
        this.capacity = capacity;
        this.memory = memory;
        int n = schema.size();
        valid = new long[n][];
        nil = new long[n][];
        longs = new long[n][];
        ints = new int[n][];
        bytes = new byte[n][];
        doubles = new double[n][];
        utf8 = new byte[n][];
        offsets = new int[n][];
        int words = (capacity + 63) >>> 6;
        long total = 0;
        for (int c = 0; c < n; c++) {
            total += 16L * words + fixedBytes(schema.column(c), capacity) + (schema.column(c).kind() == ColumnKind.STRING ? 4L * (capacity + 1)
                    + 256 : 0);
        }
        memory.reserve(total, "typed batch buffers (" + capacity + " rows)");
        reserved = total;
        for (int c = 0; c < n; c++) {
            BatchColumn col = schema.column(c);
            valid[c] = new long[words];
            nil[c] = new long[words];
            switch (col.kind()) {
                case INT64, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> longs[c] = new long[capacity];
                case INT32, DATE, OFFSET_SECONDS -> ints[c] = new int[capacity];
                case BOOLEAN, PRESENCE -> bytes[c] = new byte[capacity];
                case DECIMAL -> bytes[c] = new byte[capacity * col.decimalWidth()];
                case FLOAT64 -> doubles[c] = new double[capacity];
                case STRING -> {
                    utf8[c] = new byte[256];
                    offsets[c] = new int[capacity + 1];
                }
            }
        }
    }

    /** Fixed-width bytes of {@code rows} values of a column (excluding bitmaps and string data). */
    static long fixedBytes(BatchColumn c, long rows) {
        return switch (c.kind()) {
            case INT64, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT, FLOAT64 -> 8 * rows;
            case INT32, DATE, OFFSET_SECONDS, STRING -> 4 * rows;
            case BOOLEAN, PRESENCE -> rows;
            case DECIMAL -> (long) c.decimalWidth() * rows;
        };
    }

    /** Ensures room for {@code extra} more UTF-8 bytes in string column {@code c} (growth reserved before allocation). */
    void ensureUtf8(int c, int used, int extra) {
        byte[] b = utf8[c];
        long need = (long) used + extra;
        if (need <= b.length) {
            return;
        }
        if (need > Integer.MAX_VALUE - 16) {
            throw new IllegalStateException("string buffer above 2 GiB");
        }
        int cap = (int) Math.min(Integer.MAX_VALUE - 16, Math.max(need, 2L * b.length));
        memory.reserve(cap, "string buffer growth of column '" + schema.column(c).name() + "'");
        utf8[c] = Arrays.copyOf(b, cap);
        memory.release(b.length); // the old buffer is dropped after the copy
        reserved += cap - b.length;
    }

    void reset() {
        int words = (rows + 63) >>> 6;
        for (int c = 0; c < valid.length; c++) {
            Arrays.fill(valid[c], 0, words, 0L);
            Arrays.fill(nil[c], 0, words, 0L);
        }
        rows = 0;
    }

    /** Releases the buffers' reservation (the builder's close). */
    void release() {
        if (reserved > 0) {
            memory.release(reserved);
            reserved = 0;
        }
    }

    public BatchSchema schema() {
        return schema;
    }

    public int rows() {
        return rows;
    }

    public int capacity() {
        return capacity;
    }

    public boolean isNull(int c, int r) {
        return (valid[c][r >>> 6] & (1L << r)) == 0;
    }

    /** The source presence state of row {@code r} of value column {@code c} (companion columns: PRESENT_VALUE). */
    public Presence presence(int c, int r) {
        if (!isNull(c, r)) {
            return schema.column(c).kind() == ColumnKind.STRING && utf8Length(c, r) == 0 ? Presence.PRESENT_EMPTY : Presence.PRESENT_VALUE;
        }
        return (nil[c][r >>> 6] & (1L << r)) != 0 ? Presence.NIL : Presence.MISSING;
    }

    /** Validity bitmap of column {@code c} (bit {@code r} set = non-null); borrowed. */
    public long[] validity(int c) {
        return valid[c];
    }

    public long getLong(int c, int r) {
        return longs[c] != null ? longs[c][r] : ints[c] != null ? ints[c][r] : bytes[c][r];
    }

    public int getInt(int c, int r) {
        return ints[c][r];
    }

    public boolean getBoolean(int c, int r) {
        return bytes[c][r] != 0;
    }

    public byte getByte(int c, int r) {
        return bytes[c][r];
    }

    public double getDouble(int c, int r) {
        return doubles[c][r];
    }

    /** Raw value arrays (borrowed; only the first {@link #rows()} entries are meaningful). */
    public long[] longs(int c) {
        return longs[c];
    }

    public int[] ints(int c) {
        return ints[c];
    }

    public double[] doubles(int c) {
        return doubles[c];
    }

    public byte[] bytes(int c) {
        return bytes[c];
    }

    /** Big-endian two's-complement unscaled value of DECIMAL column {@code c}, row {@code r} (fixed width). */
    public BigInteger getUnscaled(int c, int r) {
        int w = schema.column(c).decimalWidth();
        return new BigInteger(bytes[c], r * w, w);
    }

    public BigDecimal getDecimal(int c, int r) {
        return new BigDecimal(getUnscaled(c, r), schema.column(c).scale());
    }

    public byte[] utf8Buffer(int c) {
        return utf8[c];
    }

    /** String offsets: value {@code r} is {@code utf8Buffer(c)[offsets(c)[r] .. offsets(c)[r+1])}. */
    public int[] offsets(int c) {
        return offsets[c];
    }

    public int utf8Start(int c, int r) {
        return offsets[c][r];
    }

    public int utf8Length(int c, int r) {
        return offsets[c][r + 1] - offsets[c][r];
    }

    public String getString(int c, int r) {
        return new String(utf8[c], offsets[c][r], utf8Length(c, r), StandardCharsets.UTF_8);
    }
}
