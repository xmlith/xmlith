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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.ipc.ArrowFileReader;
import org.apache.arrow.vector.types.pojo.Schema;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/** Shared helpers of the Arrow adapter tests (the corpus and expectations come from the pipeline test-jar). */
final class ArrowSupport {
    static final XmlEngine E = XmlEngine.secure();
    /** Where tests leave independent-readback output for the evidence bundle. */
    static final Path EVIDENCE = Path.of("target", "arrow-evidence");

    private ArrowSupport() {
    }

    static String text(List<String> lines) {
        StringBuilder b = new StringBuilder();
        lines.forEach(l -> b.append(l).append('\n'));
        return b.toString();
    }

    /** The corpus through an Arrow IPC file (STAGED). */
    static TypedReport file(TypedBatchSink sink, byte[] xml, BatchSchema s, TypedOptions t) {
        return Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(xml), s, sink, PipelineOptions.staged(), t);
    }

    /** The corpus document through BATCH publication into an Arrow part directory ({@code batchRecords} per part). */
    static BatchReport batches(Path in, ArrowTypedSink sink, Path out, BatchSchema s, long batchRecords) {
        return Pipeline.runTypedBatches(E, TypedCorpus.plan(), XmlSource.path(in), s, sink, PipelineOptions.staged(),
                BatchOptions.of(batchRecords, BatchOptions.sidecar(out)), TypedOptions.defaults());
    }

    /** The failure code of a run, whether reported or thrown; null when it succeeded. */
    static XmlErrorCode code(Supplier<?> run) {
        try {
            Object r = run.get();
            if (r instanceof TypedReport t) {
                return t.committed() ? null : t.transform().failure().code();
            }
            if (r instanceof BatchReport b) {
                return b.complete() ? null : b.failure().code();
            }
            throw new IllegalArgumentException(String.valueOf(r));
        } catch (XmlException e) {
            return e.code();
        }
    }

    /** Canonical lines of every part, in order. */
    static String partsText(Path dir) throws IOException {
        StringBuilder b = new StringBuilder();
        for (Path p : parts(dir)) {
            b.append(text(ArrowTypedReader.fileLines(p)));
        }
        return b.toString();
    }

    static List<Path> parts(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().matches("part-\\d{8}\\.arrow")).sorted().toList();
        }
    }

    /** Hidden staging files left in {@code dir}. */
    static List<Path> staging(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".staging")).toList();
        }
    }

    /** pyarrow readback; the header and rows are also written to the evidence directory as {@code name}. */
    static PyArrowReadback.Result pyarrow(Path file, String name) throws Exception {
        PyArrowReadback.Result r = PyArrowReadback.read(file);
        Files.createDirectories(EVIDENCE);
        Files.writeString(EVIDENCE.resolve("pyarrow-" + name + ".txt"), r.header() + "\n" + r.text(), StandardCharsets.UTF_8);
        return r;
    }

    /** {@code n} rows: the corpus rows cycled with ids 1..n (record bodies unchanged). */
    static List<TypedCorpus.Row> cycledRows(int n) {
        List<TypedCorpus.Row> rows = new java.util.ArrayList<>();
        for (int i = 1; i <= n; i++) {
            TypedCorpus.Row base = TypedCorpus.ROWS.get((i * 7) % TypedCorpus.ROWS.size());
            rows.add(new TypedCorpus.Row(i, base.xml(), "V" + i + base.expected().substring(base.expected().indexOf(';'))));
        }
        return rows;
    }

    static String expected(List<TypedCorpus.Row> rows) {
        StringBuilder b = new StringBuilder();
        rows.forEach(r -> b.append(r.expected()).append('\n'));
        return b.toString();
    }

    /** The Arrow schema stored in an IPC file (read back from disk). */
    static Schema fileSchema(Path file) throws IOException {
        try (RootAllocator a = new RootAllocator(1 << 24); java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(file,
                java.nio.file.StandardOpenOption.READ); ArrowFileReader r = new ArrowFileReader(ch, a)) {
            return r.getVectorSchemaRoot().getSchema();
        }
    }

    /** A sink that forwards every call (tests override single steps). */
    static class Delegating implements TypedBatchSink {
        final TypedBatchSink d;

        Delegating(TypedBatchSink d) {
            this.d = d;
        }

        public java.util.Set<Capability> capabilities() {
            return d.capabilities();
        }

        public String identity() {
            return d.identity();
        }

        public void open(BatchSchema s, BatchSink.Run r) {
            d.open(s, r);
        }

        public void beginBatch(BatchSink.BatchId id) {
            d.beginBatch(id);
        }

        public void accept(TypedBatch b) {
            d.accept(b);
        }

        public void prepare(BatchSink.BatchId id) {
            d.prepare(id);
        }

        public void commit(BatchSink.BatchId id, long bytes, String sha) {
            d.commit(id, bytes, sha);
        }

        public void discard(BatchSink.BatchId id) {
            d.discard(id);
        }

        public BatchSink.Committed committed(BatchSink.BatchId id, String sha) {
            return d.committed(id, sha);
        }

        public void complete(long b, long r, String c) {
            d.complete(b, r, c);
        }

        public BatchSink.Committed completed(long b, long r, String c) {
            return d.completed(b, r, c);
        }

        public void abort(io.github.xmlith.XmlException e) {
            d.abort(e);
        }

        public void close() {
            d.close();
        }
    }
}
