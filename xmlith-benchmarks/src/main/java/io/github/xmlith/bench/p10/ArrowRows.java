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
package io.github.xmlith.bench.p10;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.BitVector;
import org.apache.arrow.vector.DateDayVector;
import org.apache.arrow.vector.DecimalVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.Float8Vector;
import org.apache.arrow.vector.IntVector;
import org.apache.arrow.vector.TimeStampMicroTZVector;
import org.apache.arrow.vector.TimeStampMicroVector;
import org.apache.arrow.vector.TinyIntVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.ipc.ArrowFileWriter;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.arrow.ArrowOptions;
import io.github.xmlith.arrow.ArrowSchemas;
import io.github.xmlith.arrow.ArrowTypedReader;
import io.github.xmlith.arrow.ArrowTypedSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.TransformPlan;

/** P10 row A1 (Xmlith typed batches -> xmlith-arrow IPC file) and its direct baseline A1B (RecordView -> Arrow vectors). */
final class ArrowRows {
    private ArrowRows() {
    }

    static final int CHUNK = 8192;

    /** A1: the Xmlith path, STAGED publication of one IPC file. */
    static Map<String, Object> xmlith(Path in, Path out) throws IOException {
        Files.createDirectories(out);
        Path f = out.resolve("a1.arrow");
        try (ArrowTypedSink sink = ArrowTypedSink.file(f, ArrowOptions.defaults().withAllocatorLimit(256L << 20))) {
            TypedReport r = Pipeline.runTyped(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), sink, PipelineOptions.staged()
                    .withMaxOutputBytes(Long.MAX_VALUE), TypedOptions.defaults());
            if (!r.committed()) {
                throw new IllegalStateException(String.valueOf(r.transform().failure()));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", r.rows());
            m.put("outputBytes", Files.size(f));
            m.put("managedHighWater", r.memoryHighWater());
            m.put("offHeapPeak", sink.peakAllocatedBytes());
            return m;
        }
    }

    /** A1B: a hand-written direct integration with the same schema, chunk size, IPC writer and durable publication. */
    static Map<String, Object> baseline(Path in, Path out) throws IOException {
        Files.createDirectories(out);
        Path f = out.resolve("a1b.arrow");
        Path tmp = out.resolve(".a1b.arrow.staging");
        BatchSchema bs = P10Rows.schema();
        TransformPlan plan = P10Rows.plan();
        long[] rows = {0};
        long peak;
        try (RootAllocator alloc = new RootAllocator(256L << 20); VectorSchemaRoot root = VectorSchemaRoot.create(ArrowSchemas.toArrow(bs), alloc);
                FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                ArrowFileWriter w = new ArrowFileWriter(root, null, ch)) {
            w.start();
            Direct d = new Direct(root, w);
            try (XmlCursor c = P10Run.E.open(XmlSource.path(in))) {
                plan.execute(c, Bindings.none(), null, d);
            }
            w.end();
            ch.force(true);
            rows[0] = d.total;
            peak = alloc.getPeakMemoryAllocation();
        }
        Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows[0]);
        m.put("outputBytes", Files.size(f));
        m.put("offHeapPeak", peak);
        return m;
    }

    /** Canonical typed digest of the row's output (equivalence preflight; not timed). */
    static String digest(Path out) throws IOException {
        Path f = Files.exists(out.resolve("a1.arrow")) ? out.resolve("a1.arrow") : out.resolve("a1b.arrow");
        try (RootAllocator a = new RootAllocator(512L << 20)) {
            return ArrowTypedReader.readFile(f, a, l -> { }).typedSha256();
        }
    }

    /** RecordView -> Arrow vectors, written every CHUNK rows. */
    static final class Direct implements RecordSink {
        final VectorSchemaRoot root;
        final ArrowFileWriter w;
        int n;
        long total;

        Direct(VectorSchemaRoot root, ArrowFileWriter w) {
            this.root = root;
            this.w = w;
            alloc();
        }

        void alloc() {
            for (FieldVector v : root.getFieldVectors()) {
                v.setInitialCapacity(CHUNK);
                v.allocateNew();
            }
        }

        public void open(OutputShape s) {
        }

        <T extends FieldVector> T v(int i) {
            @SuppressWarnings("unchecked")
            T t = (T) root.getVector(i);
            return t;
        }

        static boolean present(RecordView r, int f) {
            return r.count(f) > 0 && !r.isNullAt(f, 0);
        }

        static int state(RecordView r, int f) {
            return r.count(f) == 0 ? 0 : r.isNullAt(f, 0) ? 1 : r.utf8Length(f, 0) == 0 ? 2 : 3;
        }

        void str(int col, RecordView r, int f) {
            VarCharVector v = v(col);
            if (present(r, f)) {
                v.setSafe(n, r.utf8Array(f, 0), r.utf8Offset(f, 0), r.utf8Length(f, 0));
            } else {
                v.setNull(n);
            }
        }

        void dec(int col, RecordView r, int f, BigDecimal x) {
            DecimalVector v = v(col);
            v.setSafe(n, x);
        }

        static long micros(long sec, int nano) {
            return Math.addExact(Math.multiplyExact(sec, 1_000_000L), nano / 1000);
        }

        public void accept(RecordView r) {
            // columns: id s s__presence s2 i l bi d dr dt f b dd ts ot ot__offset df ; fields: id s s2 i l bi d dr dt f b dd ts ot df
            ((BigIntVector) v(0)).setSafe(n, r.getLong(0, 0));
            str(1, r, 1);
            ((TinyIntVector) v(2)).setSafe(n, state(r, 1));
            str(3, r, 2);
            if (present(r, 3)) ((IntVector) v(4)).setSafe(n, (int) r.getLong(3, 0)); else ((IntVector) v(4)).setNull(n);
            if (present(r, 4)) ((BigIntVector) v(5)).setSafe(n, r.getLong(4, 0)); else ((BigIntVector) v(5)).setNull(n);
            if (present(r, 5)) dec(6, r, 5, new BigDecimal(r.getBigInteger(5, 0))); else ((DecimalVector) v(6)).setNull(n);
            if (present(r, 6)) dec(7, r, 6, r.getDecimal(6, 0).setScale(4, RoundingMode.UNNECESSARY)); else ((DecimalVector) v(7)).setNull(n);
            if (present(r, 7)) dec(8, r, 7, r.getDecimal(7, 0).setScale(2, RoundingMode.HALF_EVEN)); else ((DecimalVector) v(8)).setNull(n);
            str(9, r, 8);
            if (present(r, 9)) ((Float8Vector) v(10)).setSafe(n, r.getDouble(9, 0)); else ((Float8Vector) v(10)).setNull(n);
            if (present(r, 10)) ((BitVector) v(11)).setSafe(n, r.getBoolean(10, 0) ? 1 : 0); else ((BitVector) v(11)).setNull(n);
            if (present(r, 11)) ((DateDayVector) v(12)).setSafe(n, (int) r.getDate(11, 0).toEpochDay()); else ((DateDayVector) v(12)).setNull(n);
            if (present(r, 12)) {
                LocalDateTime t = r.getDateTime(12, 0);
                ((TimeStampMicroVector) v(13)).setSafe(n, micros(t.toEpochSecond(ZoneOffset.UTC), t.getNano()));
            } else {
                ((TimeStampMicroVector) v(13)).setNull(n);
            }
            if (present(r, 13)) {
                OffsetDateTime t = r.getOffsetDateTime(13, 0);
                ((TimeStampMicroTZVector) v(14)).setSafe(n, micros(t.toEpochSecond(), t.getNano()));
                ((IntVector) v(15)).setSafe(n, t.getOffset().getTotalSeconds());
            } else {
                ((TimeStampMicroTZVector) v(14)).setNull(n);
                ((IntVector) v(15)).setNull(n);
            }
            ((BigIntVector) v(16)).setSafe(n, r.getLong(14, 0));
            n++;
            if (n == CHUNK) {
                flush();
            }
        }

        void flush() {
            if (n == 0) {
                return;
            }
            root.setRowCount(n);
            try {
                w.writeBatch();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            total += n;
            n = 0;
            root.clear();
            alloc();
        }

        public void finish() {
            flush();
        }

        public void abort(XmlException e) {
        }
    }
}
