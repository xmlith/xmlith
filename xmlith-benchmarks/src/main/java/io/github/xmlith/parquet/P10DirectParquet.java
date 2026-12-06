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
import dev.hardwood.OutputFile;
import dev.hardwood.writer.ColumnWriter;
import dev.hardwood.writer.ParquetFileWriter;
import java.io.IOException;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransformPlan;

/**
 * P10 baselines Q1B/Q2B (benchmark code, not a product API): a hand-written direct integration RecordView -> Hardwood
 * column batches with the adapter's exact file schema and writer configuration (same package to reuse
 * {@code ParquetMapping}), chunks of 8,192 rows, durable publication (fsync, atomic rename).
 */
public final class P10DirectParquet {
    private P10DirectParquet() {
    }

    static final int CHUNK = 8192;

    public static long write(XmlEngine e, TransformPlan plan, BatchSchema bs, ParquetOptions o, Path in, Path target) throws IOException {
        Path tmp = target.resolveSibling("." + target.getFileName() + ".staging");
        Direct d;
        try (HardwoodContext ctx = HardwoodContext.create(o.writerThreads());
                ParquetFileWriter w = ParquetFileWriter.create(OutputFile.of(tmp), ParquetMapping.fileSchema(bs), ParquetMapping.config(o), ctx)) {
            d = new Direct(w.columnWriter());
            try (XmlCursor c = e.open(XmlSource.path(in))) {
                plan.execute(c, Bindings.none(), null, d);
            }
        }
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
            ch.force(true);
        }
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        return d.total;
    }

    static final class Direct implements RecordSink {
        final ColumnWriter w;
        int n;
        long total;
        final long[] id = new long[CHUNK], l = new long[CHUNK], dr = new long[CHUNK], ts = new long[CHUNK], ot = new long[CHUNK],
                df = new long[CHUNK];
        final int[] sp = new int[CHUNK], i = new int[CHUNK], dd = new int[CHUNK], off = new int[CHUNK];
        final double[] f = new double[CHUNK];
        final boolean[] b = new boolean[CHUNK];
        final byte[][] s = new byte[CHUNK][], s2 = new byte[CHUNK][], dt = new byte[CHUNK][], bi = new byte[CHUNK][], d = new byte[CHUNK][];
        final boolean[] nS = new boolean[CHUNK], nS2 = new boolean[CHUNK], nI = new boolean[CHUNK], nL = new boolean[CHUNK],
                nBi = new boolean[CHUNK], nD = new boolean[CHUNK], nDr = new boolean[CHUNK], nDt = new boolean[CHUNK], nF = new boolean[CHUNK],
                nB = new boolean[CHUNK], nDd = new boolean[CHUNK], nTs = new boolean[CHUNK], nOt = new boolean[CHUNK];

        Direct(ColumnWriter w) {
            this.w = w;
        }

        public void open(OutputShape shape) {
        }

        static boolean present(RecordView r, int f) {
            return r.count(f) > 0 && !r.isNullAt(f, 0);
        }

        static byte[] utf8(RecordView r, int f) {
            int o = r.utf8Offset(f, 0);
            return Arrays.copyOfRange(r.utf8Array(f, 0), o, o + r.utf8Length(f, 0));
        }

        static byte[] fixed16(BigInteger u) {
            byte[] a = u.toByteArray();
            byte[] out = new byte[16];
            Arrays.fill(out, 0, 16 - a.length, (byte) (a[0] < 0 ? 0xFF : 0));
            System.arraycopy(a, 0, out, 16 - a.length, a.length);
            return out;
        }

        static long micros(long sec, int nano) {
            return Math.addExact(Math.multiplyExact(sec, 1_000_000L), nano / 1000);
        }

        public void accept(RecordView r) {
            id[n] = r.getLong(0, 0);
            boolean ps = present(r, 1);
            s[n] = ps ? utf8(r, 1) : null;
            nS[n] = !ps;
            sp[n] = r.count(1) == 0 ? 0 : r.isNullAt(1, 0) ? 1 : r.utf8Length(1, 0) == 0 ? 2 : 3;
            s2[n] = (nS2[n] = !present(r, 2)) ? null : utf8(r, 2);
            i[n] = (nI[n] = !present(r, 3)) ? 0 : (int) r.getLong(3, 0);
            l[n] = (nL[n] = !present(r, 4)) ? 0 : r.getLong(4, 0);
            bi[n] = (nBi[n] = !present(r, 5)) ? null : fixed16(r.getBigInteger(5, 0));
            d[n] = (nD[n] = !present(r, 6)) ? null : fixed16(r.getDecimal(6, 0).setScale(4, RoundingMode.UNNECESSARY).unscaledValue());
            dr[n] = (nDr[n] = !present(r, 7)) ? 0 : r.getDecimal(7, 0).setScale(2, RoundingMode.HALF_EVEN).unscaledValue().longValueExact();
            dt[n] = (nDt[n] = !present(r, 8)) ? null : utf8(r, 8);
            f[n] = (nF[n] = !present(r, 9)) ? 0 : r.getDouble(9, 0);
            b[n] = !(nB[n] = !present(r, 10)) && r.getBoolean(10, 0);
            dd[n] = (nDd[n] = !present(r, 11)) ? 0 : (int) r.getDate(11, 0).toEpochDay();
            if (!(nTs[n] = !present(r, 12))) {
                LocalDateTime t = r.getDateTime(12, 0);
                ts[n] = micros(t.toEpochSecond(ZoneOffset.UTC), t.getNano());
            }
            if (!(nOt[n] = !present(r, 13))) {
                OffsetDateTime t = r.getOffsetDateTime(13, 0);
                ot[n] = micros(t.toEpochSecond(), t.getNano());
                off[n] = t.getOffset().getTotalSeconds();
            }
            df[n] = r.getLong(14, 0);
            if (++n == CHUNK) {
                flush();
            }
        }

        void flush() {
            if (n == 0) {
                return;
            }
            int k = n;
            try {
                write(k);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            total += n;
            n = 0;
        }

        void write(int k) throws IOException {
            w.writeBatch(x -> x.longs(0, Arrays.copyOf(id, k)).bytes(1, Arrays.copyOf(s, k), Arrays.copyOf(nS, k)).ints(2, Arrays.copyOf(sp, k))
                    .bytes(3, Arrays.copyOf(s2, k), Arrays.copyOf(nS2, k)).ints(4, Arrays.copyOf(i, k), Arrays.copyOf(nI, k))
                    .longs(5, Arrays.copyOf(l, k), Arrays.copyOf(nL, k)).fixed(6, Arrays.copyOf(bi, k), Arrays.copyOf(nBi, k))
                    .fixed(7, Arrays.copyOf(d, k), Arrays.copyOf(nD, k)).longs(8, Arrays.copyOf(dr, k), Arrays.copyOf(nDr, k))
                    .bytes(9, Arrays.copyOf(dt, k), Arrays.copyOf(nDt, k)).doubles(10, Arrays.copyOf(f, k), Arrays.copyOf(nF, k))
                    .booleans(11, Arrays.copyOf(b, k), Arrays.copyOf(nB, k)).ints(12, Arrays.copyOf(dd, k), Arrays.copyOf(nDd, k))
                    .longs(13, Arrays.copyOf(ts, k), Arrays.copyOf(nTs, k)).longs(14, Arrays.copyOf(ot, k), Arrays.copyOf(nOt, k))
                    .ints(15, Arrays.copyOf(off, k), Arrays.copyOf(nOt, k)).longs(16, Arrays.copyOf(df, k)));
        }

        public void finish() {
            flush();
        }

        public void abort(XmlException e) {
        }
    }
}
