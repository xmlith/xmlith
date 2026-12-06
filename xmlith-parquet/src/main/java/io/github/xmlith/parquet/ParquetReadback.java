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
package io.github.xmlith.parquet;

import dev.hardwood.HardwoodContext;
import dev.hardwood.InputFile;
import dev.hardwood.Validity;
import dev.hardwood.metadata.ColumnChunk;
import dev.hardwood.metadata.FileMetaData;
import dev.hardwood.metadata.LogicalType;
import dev.hardwood.metadata.RowGroup;
import dev.hardwood.reader.BinaryValues;
import dev.hardwood.reader.ColumnReader;
import dev.hardwood.reader.ColumnReaders;
import dev.hardwood.reader.ParquetFileReader;
import dev.hardwood.schema.ColumnProjection;
import dev.hardwood.schema.ColumnSchema;
import dev.hardwood.schema.FileSchema;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;
import io.github.xmlith.pipeline.typed.TypedDigest;

/**
 * Reads a flat Parquet file back as canonical typed lines ({@link TypedDigest} encoding) through Hardwood
 * (EXPERIMENTAL). The cell encoding is derived from the file's <em>own</em> schema, not from Xmlith's footer metadata:
 * INT32/INT64 (any annotation: DATE, TIMESTAMP, INT(8), INT64 DECIMAL) as decimal integers, DOUBLE as raw IEEE bits,
 * BOOLEAN as 1/0, binary DECIMAL as the big-endian two's-complement unscaled integer, other binary values as hex of their
 * bytes. Used by the sink's content reconciliation and by the tests; the readback of a file written by
 * {@link ParquetTypedSink} equals the canonical lines of the rows that were written.
 *
 * <p>Reads run on a zero-thread {@code HardwoodContext} (the calling thread only, no pool and no virtual threads:
 * local files are memory-mapped, so neither footer nor page fetches are dispatched to Hardwood's I/O executor). Memory
 * is <em>not</em> bounded by Xmlith: Hardwood maps the whole file (<= 2 GiB; region by region above) and releases the
 * mapping only when it is garbage-collected, and the heap holds Hardwood's decoded batches of {@value #BATCH_ROWS}
 * records per column (for strings: their bytes, not bounded by a row count) and its decompression buffers. Bounded
 * part sizes ({@link ParquetOptions#maxPartBytes()}) bound what one read maps.
 */
public final class ParquetReadback {
    static final int BATCH_ROWS = 4096;

    private ParquetReadback() {
    }

    /**
     * What a Parquet file holds, in Hardwood-free terms.
     *
     * @param rows rows read
     * @param typedSha256 SHA-256 of the canonical lines (equal to the engine's group digest for the same rows)
     * @param logicalBytes length of the canonical lines
     * @param footerRows the footer's row count
     * @param rowGroups number of row groups
     * @param codecs page compression codecs of the column chunks (sorted, distinct)
     * @param columns leaf columns as {@code name|PHYSICAL|REPETITION|typeLength|logicalType}
     * @param metadata the footer's key-value metadata
     * @param createdBy the footer's {@code created_by}
     */
    public record Result(long rows, String typedSha256, long logicalBytes, long footerRows, int rowGroups, List<String> codecs, List<String> columns,
            Map<String, String> metadata, String createdBy) {
    }

    /** Reads {@code file}, handing each canonical line (without terminator) to {@code lines} (may be null). */
    public static Result read(Path file, Consumer<String> lines) throws IOException {
        try (HardwoodContext ctx = HardwoodContext.create(0)) {
            return read(file, ctx, lines);
        }
    }

    /** The canonical lines of {@code file} (materialized; for tests and small files). */
    public static List<String> lines(Path file) throws IOException {
        List<String> out = new ArrayList<>();
        read(file, out::add);
        return out;
    }

    private enum Cell { INT32, INT64, DOUBLE, BOOLEAN, DECIMAL_BINARY, BINARY }

    static Result read(Path file, HardwoodContext ctx, Consumer<String> lines) throws IOException {
        try (ParquetFileReader r = ParquetFileReader.open(InputFile.of(file), ctx)) {
            FileSchema fs = r.getFileSchema();
            FileMetaData meta = r.getFileMetaData();
            if (!fs.isFlatSchema()) {
                throw new IOException(file + " is not a flat Parquet schema");
            }
            int n = fs.getColumnCount();
            Cell[] cells = new Cell[n];
            for (int c = 0; c < n; c++) {
                cells[c] = cell(fs.getColumn(c));
            }
            TreeSet<String> codecs = new TreeSet<>();
            for (RowGroup g : meta.rowGroups()) {
                for (ColumnChunk ch : g.columns()) {
                    codecs.add(ch.metaData().codec().name());
                }
            }
            // digest only: streaming (fixed scratch); lines wanted: line mode (diagnostics and tests)
            TypedDigest d = lines == null ? TypedDigest.streaming(null) : new TypedDigest();
            if (n > 0) {
                try (ColumnReaders cr = r.buildColumnReaders(ColumnProjection.all()).batchSize(BATCH_ROWS).build()) {
                    ColumnReader[] col = new ColumnReader[n];
                    Validity[] valid = new Validity[n];
                    Object[] values = new Object[n];
                    while (cr.nextBatch()) {
                        int rows = cr.getRecordCount();
                        for (int c = 0; c < n; c++) {
                            col[c] = cr.getColumnReader(c);
                            valid[c] = col[c].getLeafValidity();
                            values[c] = switch (cells[c]) {
                                case INT32 -> col[c].getInts();
                                case INT64 -> col[c].getLongs();
                                case DOUBLE -> col[c].getDoubles();
                                case BOOLEAN -> col[c].getBooleans();
                                case DECIMAL_BINARY, BINARY -> col[c].getBinaryValues();
                            };
                        }
                        for (int i = 0; i < rows; i++) {
                            d.beginRow();
                            for (int c = 0; c < n; c++) {
                                if (valid[c].isNull(i)) {
                                    d.nul();
                                    continue;
                                }
                                switch (cells[c]) {
                                    case INT32 -> d.integer(((int[]) values[c])[i]);
                                    case INT64 -> d.integer(((long[]) values[c])[i]);
                                    case DOUBLE -> d.float64(((double[]) values[c])[i]);
                                    case BOOLEAN -> d.bool(((boolean[]) values[c])[i]);
                                    case DECIMAL_BINARY -> {
                                        BinaryValues b = (BinaryValues) values[c];
                                        d.unscaled(new BigInteger(b.buffer(i), b.start(i), b.length(i)));
                                    }
                                    case BINARY -> {
                                        BinaryValues b = (BinaryValues) values[c];
                                        d.utf8(b.buffer(i), b.start(i), b.length(i));
                                    }
                                }
                            }
                            if (lines != null) {
                                lines.accept(d.pendingLine());
                            }
                            d.acceptRow();
                        }
                    }
                }
            }
            long rows = d.rows();
            long bytes = d.bytes();
            return new Result(rows, d.hex(), bytes, meta.numRows(), meta.rowGroups().size(), List.copyOf(codecs), ParquetMapping.describe(fs),
                    meta.keyValueMetadata() == null ? Map.of() : Map.copyOf(meta.keyValueMetadata()), meta.createdBy());
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            // Hardwood reports malformed content as unchecked exceptions (ParquetReadException and others)
            throw new IOException("cannot read " + file + " as Parquet: " + e, e);
        }
    }

    private static Cell cell(ColumnSchema c) throws IOException {
        boolean decimal = c.logicalType() instanceof LogicalType.DecimalType;
        return switch (c.type()) {
            case INT32 -> Cell.INT32;
            case INT64 -> Cell.INT64;
            case DOUBLE -> Cell.DOUBLE;
            case BOOLEAN -> Cell.BOOLEAN;
            case BYTE_ARRAY, FIXED_LEN_BYTE_ARRAY -> decimal ? Cell.DECIMAL_BINARY : Cell.BINARY;
            case FLOAT, INT96 -> throw new IOException("unsupported Parquet column type " + c.type() + " (" + c.name() + ")");
        };
    }
}
