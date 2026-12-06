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

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Canonical typed-value encoding and digest: the destination-visible content of typed rows, independent
 * of chunking and of the output format, so that native batches, Arrow, Parquet and JDBC readback can be compared and
 * committed batches reconciled. One ASCII line per row; cells in schema order separated by {@code ;}:
 * <ul>
 * <li>{@code N} - null;</li>
 * <li>{@code V<decimal integer>} - INT32, INT64, DATE (epoch day), TIMESTAMP_* (count of the column unit since the
 * epoch), OFFSET_SECONDS, PRESENCE (code), DECIMAL (unscaled value at the column scale);</li>
 * <li>{@code V1}/{@code V0} - BOOLEAN;</li>
 * <li>{@code V<16 lowercase hex digits>} - FLOAT64 raw IEEE-754 bits (NaN payload and -0.0 preserved);</li>
 * <li>{@code V<lowercase hex of the UTF-8 bytes>} - STRING (empty string: {@code V}).</li>
 * </ul>
 * The logical byte size of rows (used for typed byte limits) is the length of this encoding; it can be computed
 * without encoding ({@link #integerLength}, {@link #utf8Length}, ...). The digest is SHA-256 over all lines.
 * <p>
 * Two modes:
 * <ul>
 * <li><b>streaming</b> ({@link #streaming(BatchMemory)}): the encoding passes through a fixed scratch of
 * {@link #SCRATCH_BYTES} bytes (reserved in the run's {@link BatchMemory} before it is allocated, released by
 * {@link #close()}) into the digest and, for {@link #beginRow(OutputStream)}, an output stream. Memory is constant
 * whatever the row size; a started row cannot be discarded, so the engine checks every limit on the row's computed
 * length <em>before</em> encoding it. Used by the engine and the reference sink.</li>
 * <li><b>line</b> ({@link #TypedDigest()}): the whole pending row is buffered ({@link #pendingLine()},
 * {@link #pendingLength()}, discard by {@link #beginRow()}); the buffer grows with the row (two bytes per string byte)
 * and is not accounted in any {@code BatchMemory}. For readback diagnostics and tests only.</li>
 * </ul>
 * Not thread-safe.
 */
public final class TypedDigest implements AutoCloseable {
    /** Scratch size of a streaming digest (constant; the largest atomic cell needs 22 bytes). */
    public static final int SCRATCH_BYTES = 4096;
    /** Logical length of a FLOAT64 cell. */
    public static final int FLOAT64_LENGTH = 17;
    private static final byte[] HEX = "0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] MIN_LONG = "-9223372036854775808".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private final MessageDigest md;
    private final boolean streaming;
    private BatchMemory memory;
    private long reserved;
    private byte[] buf;
    private int len;
    private boolean firstCell = true;
    private boolean rowOpen;
    private OutputStream out;
    private long rowBytes;
    private long lastRowBytes;
    private long bytes;
    private long rows;

    /** A line-mode digest (whole-row buffer that grows with the row; not accounted). */
    public TypedDigest() {
        this.md = sha256();
        this.streaming = false;
        this.buf = new byte[256];
    }

    private TypedDigest(BatchMemory memory, boolean digest) {
        if (memory != null) {
            memory.reserve(SCRATCH_BYTES, "typed digest scratch");
            this.memory = memory;
            this.reserved = SCRATCH_BYTES;
        }
        this.md = digest ? sha256() : null;
        this.streaming = true;
        this.buf = new byte[SCRATCH_BYTES];
    }

    /**
     * A streaming digest whose fixed scratch is reserved in {@code memory} (null: not accounted, for standalone use and
     * adapter readback, which is bounded by the scratch).
     */
    public static TypedDigest streaming(BatchMemory memory) {
        return new TypedDigest(memory, true);
    }

    /** A streaming encoder without a digest (writes rows; {@link #hex()} is unavailable). */
    public static TypedDigest encoder(BatchMemory memory) {
        return new TypedDigest(memory, false);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }


    /** Logical length of an integer cell ({@code V} and the decimal digits, sign included). */
    public static int integerLength(long v) {
        if (v == Long.MIN_VALUE) {
            return 1 + MIN_LONG.length;
        }
        long a = v < 0 ? -v : v;
        // constant time: t = floor(bits * log10(2)) is the digit count or one more than needed (t <= 18 for a <= Long.MAX_VALUE)
        int t = ((64 - Long.numberOfLeadingZeros(a | 1)) * 1233) >>> 12;
        int digits = a == 0 ? 1 : t + (a < POW10[t] ? 0 : 1);
        return (v < 0 ? 2 : 1) + digits;
    }

    private static final long[] POW10 = new long[19];

    static {
        POW10[0] = 1;
        for (int i = 1; i < POW10.length; i++) {
            POW10[i] = POW10[i - 1] * 10;
        }
    }

    /** Logical length of a STRING cell of {@code utf8Bytes} bytes. */
    public static long utf8Length(long utf8Bytes) {
        return 1 + 2 * utf8Bytes;
    }

    /** Logical length of a DECIMAL cell whose unscaled value prints as {@code digits} ({@code BigInteger.toString()}). */
    public static int unscaledLength(String digits) {
        return 1 + digits.length();
    }

    /** Logical length of a row of {@code cells} cells whose lengths sum to {@code cellLengths} (separators and newline). */
    public static long rowLength(int cells, long cellLengths) {
        return cellLengths + Math.max(0, cells - 1) + 1;
    }


    /** Starts a row: line mode discards any unaccepted pending row; streaming mode digests only (no output). */
    public TypedDigest beginRow() {
        return start(null);
    }

    /** Streaming mode: starts a row whose encoding is also written to {@code out}. */
    public TypedDigest beginRow(OutputStream out) {
        if (!streaming) {
            throw new IllegalStateException("beginRow(OutputStream) needs a streaming digest");
        }
        return start(out);
    }

    private TypedDigest start(OutputStream o) {
        if (streaming && rowOpen) {
            throw new IllegalStateException("a streaming row was started and not accepted (it cannot be discarded)");
        }
        len = 0;
        firstCell = true;
        rowOpen = streaming;
        rowBytes = 0;
        out = o;
        return this;
    }

    /** Makes room for {@code need} contiguous bytes (streaming: drains the scratch; line: grows the buffer). */
    private void room(int need) {
        if (len + need <= buf.length) {
            return;
        }
        if (streaming) {
            drain();
        } else {
            buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, len + need));
        }
    }

    private void drain() {
        if (len == 0) {
            return;
        }
        if (md != null) {
            md.update(buf, 0, len);
        }
        if (out != null) {
            try {
                out.write(buf, 0, len);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        rowBytes += len;
        bytes += len;
        len = 0;
    }

    private void cell(int need) {
        room(need + 1);
        if (!firstCell) {
            buf[len++] = ';';
        }
        firstCell = false;
    }

    public TypedDigest nul() {
        cell(1);
        buf[len++] = 'N';
        return this;
    }

    public TypedDigest integer(long v) {
        cell(21);
        buf[len++] = 'V';
        if (v == Long.MIN_VALUE) {
            System.arraycopy(MIN_LONG, 0, buf, len, MIN_LONG.length);
            len += MIN_LONG.length;
            return this;
        }
        if (v < 0) {
            buf[len++] = '-';
            v = -v;
        }
        int start = len;
        do {
            buf[len++] = (byte) ('0' + v % 10);
            v /= 10;
        } while (v != 0);
        for (int i = start, j = len - 1; i < j; i++, j--) {
            byte t = buf[i];
            buf[i] = buf[j];
            buf[j] = t;
        }
        return this;
    }

    public TypedDigest bool(boolean v) {
        cell(2);
        buf[len++] = 'V';
        buf[len++] = (byte) (v ? '1' : '0');
        return this;
    }

    public TypedDigest float64(double v) {
        cell(FLOAT64_LENGTH);
        buf[len++] = 'V';
        long bits = Double.doubleToRawLongBits(v);
        for (int s = 60; s >= 0; s -= 4) {
            buf[len++] = HEX[(int) (bits >>> s) & 15];
        }
        return this;
    }

    public TypedDigest unscaled(BigInteger v) {
        return unscaled(v.toString());
    }

    /** A DECIMAL cell from the unscaled value's {@code BigInteger.toString()} (at most a few dozen digits). */
    TypedDigest unscaled(String s) {
        cell(1);
        buf[len++] = 'V';
        for (int i = 0; i < s.length(); i++) {
            room(1);
            buf[len++] = (byte) s.charAt(i);
        }
        return this;
    }

    public TypedDigest utf8(byte[] a, int off, int l) {
        return utf8Begin().utf8Append(a, off, l);
    }

    /** Starts a STRING cell whose UTF-8 bytes follow in pieces ({@link #utf8Append}); lets a reader copy through a fixed scratch. */
    public TypedDigest utf8Begin() {
        cell(1);
        buf[len++] = 'V';
        return this;
    }

    /** Appends UTF-8 bytes to the STRING cell started by {@link #utf8Begin}. */
    public TypedDigest utf8Append(byte[] a, int off, int l) {
        if (!streaming) {
            room(2 * l);
        }
        int i = off;
        int end = off + l;
        while (i < end) {
            int fit = (buf.length - len) >>> 1; // whole hex pairs that fit before the scratch must drain
            if (fit == 0) {
                drain();
                continue;
            }
            int stop = Math.min(end, i + fit);
            byte[] b = buf;
            int k = len;
            for (; i < stop; i++) {
                byte x = a[i];
                b[k++] = HEX[(x >>> 4) & 15];
                b[k++] = HEX[x & 15];
            }
            len = k;
        }
        return this;
    }

    /** Line mode: length of the pending row line including its terminator. */
    public int pendingLength() {
        requireLine("pendingLength");
        return len + 1;
    }

    /** Digests (and, for {@link #beginRow(OutputStream)}, writes) the row with its terminator. */
    public void acceptRow() {
        room(1);
        buf[len++] = '\n';
        if (streaming) {
            drain();
            rowOpen = false;
            out = null;
        } else {
            md.update(buf, 0, len);
            bytes += len;
            rowBytes = len;
            len = 0;
        }
        lastRowBytes = rowBytes;
        rowBytes = 0;
        rows++;
        firstCell = true;
    }

    /** Line mode: writes the pending row line with its terminator to {@code out} and digests it. */
    public void writeRow(OutputStream out) throws IOException {
        requireLine("writeRow(OutputStream)");
        room(1);
        buf[len++] = '\n';
        out.write(buf, 0, len);
        md.update(buf, 0, len);
        bytes += len;
        lastRowBytes = len;
        rows++;
        len = 0;
        firstCell = true;
    }

    /** Streaming mode: encodes row {@code r} of {@code b} into {@code out} (and the digest, if any). */
    public void writeRow(TypedBatch b, int r, OutputStream out) throws IOException {
        beginRow(out);
        try {
            cells(b, r);
            acceptRow();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /** Line mode: the pending row line (without terminator), for diagnostics and tests. */
    public String pendingLine() {
        requireLine("pendingLine");
        return new String(buf, 0, len, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private void requireLine(String what) {
        if (streaming) {
            throw new IllegalStateException(what + " needs a line-mode digest (a streaming digest does not buffer rows)");
        }
    }

    /** Logical bytes of all accepted rows since construction or {@link #reset()}. */
    public long bytes() {
        return bytes;
    }

    /** Logical bytes of the last accepted row (terminator included). */
    public long lastRowBytes() {
        return lastRowBytes;
    }

    public long rows() {
        return rows;
    }

    /** SHA-256 hex of all accepted rows; afterwards the digest restarts empty (call {@link #reset()} before reuse). */
    public String hex() {
        if (md == null) {
            throw new IllegalStateException("an encoder has no digest");
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /** Restarts the digest and its counters (a new group); the scratch reservation is kept. */
    public void reset() {
        if (md != null) {
            md.reset();
        }
        len = 0;
        firstCell = true;
        rowOpen = false;
        out = null;
        rowBytes = 0;
        lastRowBytes = 0;
        bytes = 0;
        rows = 0;
    }

    /** Releases the scratch reservation (idempotent; the digest must not be used afterwards). */
    @Override
    public void close() {
        BatchMemory m = memory;
        if (m != null && reserved > 0) {
            memory = null;
            buf = new byte[0];
            m.release(reserved);
            reserved = 0;
        }
    }

    /** Encodes row {@code r} of a native batch (the reference encoding of {@link TypedBatchBuilder}). */
    public TypedDigest row(TypedBatch b, int r) {
        beginRow();
        cells(b, r);
        return this;
    }

    private void cells(TypedBatch b, int r) {
        for (int c = 0; c < b.schema().size(); c++) {
            if (b.isNull(c, r)) {
                nul();
                continue;
            }
            switch (b.schema().column(c).kind()) {
                case INT64, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT, INT32, DATE, OFFSET_SECONDS, PRESENCE -> integer(b.getLong(c, r));
                case BOOLEAN -> bool(b.getBoolean(c, r));
                case FLOAT64 -> float64(b.getDouble(c, r));
                case DECIMAL -> unscaled(b.getUnscaled(c, r));
                case STRING -> utf8(b.utf8Buffer(c), b.utf8Start(c, r), b.utf8Length(c, r));
            }
        }
    }
}
