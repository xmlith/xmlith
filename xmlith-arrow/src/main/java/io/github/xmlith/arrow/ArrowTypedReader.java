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
package io.github.xmlith.arrow;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.apache.arrow.memory.ArrowBuf;
import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BaseIntVector;
import org.apache.arrow.vector.BitVector;
import org.apache.arrow.vector.DateDayVector;
import org.apache.arrow.vector.Decimal256Vector;
import org.apache.arrow.vector.DecimalVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.Float8Vector;
import org.apache.arrow.vector.TimeStampVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.ipc.ArrowFileReader;
import org.apache.arrow.vector.ipc.ArrowReader;
import org.apache.arrow.vector.ipc.ArrowStreamReader;
import org.apache.arrow.vector.types.pojo.ArrowType;
import org.apache.arrow.vector.types.pojo.Field;
import org.apache.arrow.vector.types.pojo.Schema;
import io.github.xmlith.pipeline.typed.TypedDigest;

/**
 * Reads Arrow IPC files and streams back as canonical typed lines ({@link TypedDigest} encoding), so that
 * Arrow output can be compared with the native batches, other destinations and independent readers, and committed
 * parts can be reconciled by content. Supported Arrow types are exactly those the adapter writes: signed Int(8/16/32/64),
 * Bool, FloatingPoint(DOUBLE) (raw bits), Decimal(128/256) (unscaled at the column scale), Utf8, Date(DAY) and
 * Timestamp (any unit and time zone: the stored epoch count). Anything else is rejected
 * ({@link IllegalArgumentException}). Reading is one record batch at a time: memory is bounded by the largest record
 * batch (Arrow buffers, charged to the given allocator) plus one row line.
 */
public final class ArrowTypedReader {
    private ArrowTypedReader() {
    }

    /**
     * What was read.
     *
     * @param schema the Arrow schema of the file or stream
     * @param rows number of rows
     * @param batches number of record batches
     * @param typedSha256 canonical typed-value digest of all rows (SHA-256 hex)
     * @param logicalBytes length of the canonical encoding of all rows
     */
    public record Summary(Schema schema, long rows, long batches, String typedSha256, long logicalBytes) {
    }

    /** Canonical lines of an Arrow IPC file (own allocator limited to {@link ArrowOptions#DEFAULT_ALLOCATOR_LIMIT}). */
    public static List<String> fileLines(Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        try (RootAllocator a = new RootAllocator(ArrowOptions.DEFAULT_ALLOCATOR_LIMIT)) {
            readFile(file, a, lines::add);
        }
        return lines;
    }

    /** Canonical lines of an Arrow IPC stream (own allocator limited to {@link ArrowOptions#DEFAULT_ALLOCATOR_LIMIT}). */
    public static List<String> streamLines(InputStream in) throws IOException {
        List<String> lines = new ArrayList<>();
        try (RootAllocator a = new RootAllocator(ArrowOptions.DEFAULT_ALLOCATOR_LIMIT)) {
            readStream(in, a, lines::add);
        }
        return lines;
    }

    /** Reads an IPC file; {@code lines} (may be null) receives each canonical row line without terminator. */
    public static Summary readFile(Path file, BufferAllocator allocator, Consumer<String> lines) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ); ArrowFileReader r = new ArrowFileReader(ch, allocator)) {
            return read(r, lines);
        }
    }

    /** Reads an IPC stream (not closed); {@code lines} (may be null) receives each canonical row line. */
    public static Summary readStream(InputStream in, BufferAllocator allocator, Consumer<String> lines) throws IOException {
        try (ArrowStreamReader r = new ArrowStreamReader(new NonClosingInput(in), allocator)) {
            return read(r, lines);
        }
    }

    /** Reads every record batch of {@code reader} (not closed). */
    public static Summary read(ArrowReader reader, Consumer<String> lines) throws IOException {
        VectorSchemaRoot root = reader.getVectorSchemaRoot();
        Schema schema = root.getSchema();
        List<Field> fields = schema.getFields();
        Cell[] cells = new Cell[fields.size()];
        for (int c = 0; c < cells.length; c++) {
            cells[c] = cell(fields.get(c));
        }
        // digest only: streaming (fixed scratch); lines wanted: line mode (diagnostics and tests)
        TypedDigest d = lines == null ? TypedDigest.streaming(null) : new TypedDigest();
        long batches = 0;
        while (reader.loadNextBatch()) {
            batches++;
            int rows = root.getRowCount();
            FieldVector[] vectors = new FieldVector[cells.length];
            for (int c = 0; c < cells.length; c++) {
                vectors[c] = root.getVector(c);
            }
            for (int r = 0; r < rows; r++) {
                d.beginRow();
                for (int c = 0; c < cells.length; c++) {
                    if (vectors[c].isNull(r)) {
                        d.nul();
                    } else {
                        cells[c].encode(vectors[c], r, d);
                    }
                }
                if (lines != null) {
                    lines.accept(d.pendingLine());
                }
                d.acceptRow();
            }
        }
        long rows = d.rows();
        long bytes = d.bytes();
        return new Summary(schema, rows, batches, d.hex(), bytes);
    }

    /** Encodes one non-null cell. */
    private interface Cell {
        void encode(FieldVector v, int r, TypedDigest d);
    }

    private static Cell cell(Field f) {
        ArrowType t = f.getType();
        return switch (t.getTypeID()) {
            case Int -> {
                ArrowType.Int i = (ArrowType.Int) t;
                if (!i.getIsSigned()) {
                    throw unsupported(f);
                }
                yield (v, r, d) -> d.integer(((BaseIntVector) v).getValueAsLong(r));
            }
            case Bool -> (v, r, d) -> d.bool(((BitVector) v).get(r) != 0);
            case FloatingPoint -> {
                if (((ArrowType.FloatingPoint) t).getPrecision() != org.apache.arrow.vector.types.FloatingPointPrecision.DOUBLE) {
                    throw unsupported(f);
                }
                // raw IEEE-754 bits from the buffer (NaN payload and -0.0 preserved)
                yield (v, r, d) -> d.float64(Double.longBitsToDouble(((Float8Vector) v).getDataBuffer().getLong((long) r * 8)));
            }
            case Decimal -> {
                int width = ((ArrowType.Decimal) t).getBitWidth() / 8;
                byte[] be = new byte[width];
                yield (v, r, d) -> {
                    if (!(v instanceof DecimalVector) && !(v instanceof Decimal256Vector)) {
                        throw unsupported(f);
                    }
                    ArrowBuf b = v.getDataBuffer();
                    long base = (long) r * width;
                    for (int k = 0; k < width; k++) {
                        be[k] = b.getByte(base + width - 1 - k); // little-endian two's complement in Arrow
                    }
                    d.unscaled(new BigInteger(be));
                };
            }
            case Utf8 -> {
                // fixed scratch whatever the value size (Audit): the bytes are copied out in pieces
                byte[] scratch = new byte[4096];
                yield (v, r, d) -> {
                    VarCharVector s = (VarCharVector) v;
                    int start = s.getStartOffset(r);
                    int len = s.getEndOffset(r) - start;
                    d.utf8Begin();
                    for (int done = 0; done < len; ) {
                        int n = Math.min(scratch.length, len - done);
                        s.getDataBuffer().getBytes(start + done, scratch, 0, n);
                        d.utf8Append(scratch, 0, n);
                        done += n;
                    }
                };
            }
            case Date -> {
                if (((ArrowType.Date) t).getUnit() != org.apache.arrow.vector.types.DateUnit.DAY) {
                    throw unsupported(f);
                }
                yield (v, r, d) -> d.integer(((DateDayVector) v).get(r));
            }
            case Timestamp -> (v, r, d) -> d.integer(((TimeStampVector) v).get(r));
            default -> throw unsupported(f);
        };
    }

    private static IllegalArgumentException unsupported(Field f) {
        return new IllegalArgumentException("unsupported Arrow type " + f.getType() + " of field '" + f.getName() + "'");
    }

    /** Leaves the caller's stream open when the reader closes. */
    private static final class NonClosingInput extends java.io.FilterInputStream {
        NonClosingInput(InputStream in) {
            super(in);
        }

        @Override
        public void close() {
            // the caller owns the stream
        }
    }
}
