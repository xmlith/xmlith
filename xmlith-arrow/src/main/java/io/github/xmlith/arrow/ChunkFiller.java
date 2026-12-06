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

import org.apache.arrow.memory.ArrowBuf;
import org.apache.arrow.vector.BaseFixedWidthVector;
import org.apache.arrow.vector.Decimal256Vector;
import org.apache.arrow.vector.DecimalVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.pipeline.typed.BatchColumn;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatch;

/**
 * Copies one borrowed {@link TypedBatch} chunk into the reused {@link VectorSchemaRoot} (one Arrow record batch per
 * chunk). Buffers are allocated for exactly the chunk's rows (the caller clears the root after writing). Values are
 * written from the batch's primitive arrays without an object per cell: fixed-width values directly into the data
 * buffers, decimals through {@code setBigEndian} from the batch's fixed-width big-endian bytes (one reused scratch array
 * per column), strings through {@code setSafe(i, buffer, start, length)}. Validity is copied from the batch's validity
 * bitmap words; null slots hold zero.
 */
final class ChunkFiller {
    private final BatchSchema schema;
    private final VectorSchemaRoot root;
    private final byte[][] decimalScratch;

    ChunkFiller(BatchSchema schema, VectorSchemaRoot root) {
        this.schema = schema;
        this.root = root;
        decimalScratch = new byte[schema.size()][];
        for (int c = 0; c < schema.size(); c++) {
            if (schema.column(c).kind() == io.github.xmlith.pipeline.typed.ColumnKind.DECIMAL) {
                decimalScratch[c] = new byte[schema.column(c).decimalWidth()];
            }
        }
    }

    /** Fills the root with the chunk's rows (allocation failures propagate as Arrow {@code OutOfMemoryException}). */
    void fill(TypedBatch b) {
        int rows = b.rows();
        for (int c = 0; c < schema.size(); c++) {
            BatchColumn col = schema.column(c);
            FieldVector v = root.getVector(c);
            long[] valid = b.validity(c);
            if (!col.nullable()) {
                requireAllValid(col, valid, rows);
            }
            switch (col.kind()) {
                case STRING -> strings((VarCharVector) v, b, c, rows, valid);
                case DECIMAL -> decimals(v, b, c, rows, valid);
                default -> fixed((BaseFixedWidthVector) v, col, b, c, rows, valid);
            }
            copyValidity(v.getValidityBuffer(), valid, rows);
            v.setValueCount(rows);
        }
        root.setRowCount(rows);
    }

    private static boolean valid(long[] words, int r) {
        return (words[r >>> 6] & (1L << r)) != 0;
    }

    private static void fixed(BaseFixedWidthVector v, BatchColumn col, TypedBatch b, int c, int rows, long[] valid) {
        v.allocateNew(rows);
        ArrowBuf d = v.getDataBuffer();
        switch (col.kind()) {
            case INT32, DATE, OFFSET_SECONDS -> {
                int[] a = b.ints(c);
                for (int r = 0; r < rows; r++) {
                    d.setInt(4L * r, valid(valid, r) ? a[r] : 0);
                }
            }
            case INT64, TIMESTAMP_LOCAL, TIMESTAMP_INSTANT -> {
                long[] a = b.longs(c);
                for (int r = 0; r < rows; r++) {
                    d.setLong(8L * r, valid(valid, r) ? a[r] : 0L);
                }
            }
            case FLOAT64 -> {
                double[] a = b.doubles(c);
                for (int r = 0; r < rows; r++) {
                    // raw bits: NaN payloads, infinities and -0.0 are stored exactly
                    d.setLong(8L * r, valid(valid, r) ? Double.doubleToRawLongBits(a[r]) : 0L);
                }
            }
            case PRESENCE -> {
                byte[] a = b.bytes(c);
                for (int r = 0; r < rows; r++) {
                    d.setByte(r, valid(valid, r) ? a[r] : 0);
                }
            }
            case BOOLEAN -> {
                byte[] a = b.bytes(c);
                int n = (rows + 7) >>> 3;
                for (int k = 0; k < n; k++) {
                    int bits = 0;
                    for (int j = 0; j < 8; j++) {
                        int r = (k << 3) + j;
                        if (r < rows && valid(valid, r) && a[r] != 0) {
                            bits |= 1 << j;
                        }
                    }
                    d.setByte(k, bits);
                }
            }
            default -> throw new IllegalStateException("not a fixed-width kind: " + col.kind());
        }
    }

    private void decimals(FieldVector v, TypedBatch b, int c, int rows, long[] valid) {
        BaseFixedWidthVector fv = (BaseFixedWidthVector) v;
        fv.allocateNew(rows);
        byte[] src = b.bytes(c);
        byte[] be = decimalScratch[c];
        int w = be.length;
        if (v instanceof DecimalVector d) {
            for (int r = 0; r < rows; r++) {
                if (valid(valid, r)) {
                    System.arraycopy(src, r * w, be, 0, w);
                    d.setBigEndian(r, be);
                }
            }
        } else {
            Decimal256Vector d = (Decimal256Vector) v;
            for (int r = 0; r < rows; r++) {
                if (valid(valid, r)) {
                    System.arraycopy(src, r * w, be, 0, w);
                    d.setBigEndian(r, be);
                }
            }
        }
    }

    private static void strings(VarCharVector v, TypedBatch b, int c, int rows, long[] valid) {
        int[] off = b.offsets(c);
        byte[] buf = b.utf8Buffer(c);
        long total = (long) off[rows] - off[0];
        v.allocateNew(Math.max(total, 1L), rows);
        for (int r = 0; r < rows; r++) {
            if (valid(valid, r)) {
                v.setSafe(r, buf, off[r], off[r + 1] - off[r]);
            }
        }
    }

    /** Copies the batch's validity words (bit r set = non-null) into the Arrow validity bitmap (LSB-first bytes). */
    private static void copyValidity(ArrowBuf vb, long[] words, int rows) {
        int n = (rows + 7) >>> 3;
        for (int k = 0; k < n; k++) {
            int bits = (int) (words[k >>> 3] >>> ((k & 7) << 3)) & 0xFF;
            int left = rows - (k << 3);
            if (left < 8) {
                bits &= (1 << left) - 1;
            }
            vb.setByte(k, bits);
        }
    }

    private static void requireAllValid(BatchColumn col, long[] words, int rows) {
        int full = rows >>> 6;
        for (int k = 0; k < full; k++) {
            if (words[k] != -1L) {
                throw nonNull(col);
            }
        }
        int rest = rows & 63;
        if (rest != 0 && (words[full] | -(1L << rest)) != -1L) {
            throw nonNull(col);
        }
    }

    private static XmlException nonNull(BatchColumn col) {
        return new XmlException(XmlErrorCode.TRANSFORM_INTERNAL, "typed batch holds a null in non-nullable column '" + col.name()
                + "' (engine invariant violated)", XmlLocation.UNKNOWN);
    }
}
