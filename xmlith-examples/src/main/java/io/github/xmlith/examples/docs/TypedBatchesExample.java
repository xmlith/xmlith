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
package io.github.xmlith.examples.docs;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ColumnKind;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: typed batches, explicit mappings, conversion errors and a minimal custom sink. */
public final class TypedBatchesExample {
    private TypedBatchesExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = ("<orders>"
            + "<o id='1'><amount>9.50</amount><day>2026-12-05</day></o>"
            + "<o id='2'><amount>3.00</amount><day>2026-12-06</day></o>"
            + "<o id='3'><amount>12345678901.00</amount><day>2026-12-06</day></o>"
            + "</orders>").getBytes(StandardCharsets.UTF_8);

    // tag::custom-sink[]
    /** Collects "id=amount" lines; publishes them only when the engine commits the whole document. */
    static final class CollectingSink implements TypedBatchSink {
        final List<String> published = new ArrayList<>();
        private final List<String> pending = new ArrayList<>();
        private int id;
        private int amount;

        @Override
        public Set<Capability> capabilities() {
            return EnumSet.of(Capability.STAGED_DOCUMENT);
        }

        @Override
        public String identity() {
            return "collecting-sink";
        }

        @Override
        public void open(BatchSchema schema, BatchSink.Run run) {
            id = schema.indexOf("id");
            amount = schema.indexOf("amount");
        }

        @Override
        public void beginBatch(BatchSink.BatchId batch) {
            pending.clear();
        }

        @Override
        public void accept(TypedBatch chunk) { // borrowed: copy what you keep before returning
            for (int r = 0; r < chunk.rows(); r++) {
                String value = chunk.isNull(amount, r) ? "null" : chunk.getDecimal(amount, r).toPlainString();
                pending.add(chunk.getLong(id, r) + "=" + value);
            }
        }

        @Override
        public void commit(BatchSink.BatchId batch, long logicalBytes, String sha256) {
            published.addAll(pending);
        }

        @Override
        public void discard(BatchSink.BatchId batch) {
            pending.clear();
        }

        @Override
        public BatchSink.Committed committed(BatchSink.BatchId batch, String sha256) {
            return BatchSink.Committed.UNKNOWN; // only needed for DURABLE_BATCHES
        }

        @Override
        public void abort(XmlException cause) {
            pending.clear();
        }

        @Override
        public void close() {
        }
    }
    // end::custom-sink[]

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("xmlith-docs-typed");
        XmlEngine engine = XmlEngine.secure();
        // tag::mapping[]
        TransformPlan plan = Transform.records("/orders/o", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("amount", "amount", FieldType.DECIMAL)
                .field("day", "day", FieldType.DATE)
                .toSink();                               // typed batches need a sink-format record transform
        BatchSchema schema = TypedMapping.of(plan)
                .decimal("amount", 10, 2)                // DECIMAL needs an explicit precision and scale (or text())
                .build();
        // end::mapping[]
        check(schema.column(schema.indexOf("amount")).kind() == ColumnKind.DECIMAL, "amount is DECIMAL(10,2)");
        check(schema.column(schema.indexOf("day")).kind() == ColumnKind.DATE, "day is DATE");

        // tag::undecided[]
        try {
            TypedMapping.of(plan).build();               // no decision for the DECIMAL column
        } catch (IllegalArgumentException e) {
            // rejected before any input is read
        }
        // end::undecided[]
        boolean refused = false;
        try {
            TypedMapping.of(plan).build();
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        check(refused, "undecided DECIMAL refused");

        // tag::fail[]
        CollectingSink sink = new CollectingSink();
        TypedReport failed = Pipeline.runTyped(engine, plan, XmlSource.bytes(XML), schema, sink,
                PipelineOptions.staged(), TypedOptions.defaults());
        // failed.committed() is false: 12345678901.00 does not fit DECIMAL(10,2); the sink published nothing
        // end::fail[]
        check(!failed.committed() && sink.published.isEmpty(), "conversion error fails the document");
        check(failed.transform().failure().code() == XmlErrorCode.TRANSFORM_CONVERSION, "code " + failed.transform().failure().code());

        // tag::reject[]
        CollectingSink lenient = new CollectingSink();
        TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.bytes(XML), schema, lenient,
                PipelineOptions.staged(), TypedOptions.defaults().rejectingRecords());
        // report.committed() is true; report.rows() == 2, report.rejected() == 1,
        // report.firstRejection() describes the overflow
        // end::reject[]
        check(report.committed() && report.rows() == 2 && report.rejected() == 1 && report.firstRejection() != null, "rejected: " + report);
        check(lenient.published.equals(List.of("1=9.50", "2=3.00")), "published " + lenient.published);

        // tag::reference-sink[]
        Path file = dir.resolve("orders.typed");
        TypedReport staged = Pipeline.runTyped(engine, plan, XmlSource.bytes(XML), schema,
                ReferenceTypedSink.file(file), PipelineOptions.staged(),
                TypedOptions.defaults().rejectingRecords().withChunk(1_024, 1L << 20).withMaxMemoryBytes(16L << 20));

        Path parts = dir.resolve("orders-parts");
        BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.bytes(XML), schema,
                ReferenceTypedSink.batches(parts), PipelineOptions.staged(),
                BatchOptions.of(2, BatchOptions.sidecar(parts)), TypedOptions.defaults().rejectingRecords());
        // end::reference-sink[]
        check(staged.committed() && Files.readAllLines(file).size() == 2, "reference file has 2 rows");
        check(batches.complete() && batches.committedRecords() == 2 && batches.typed().rejected() == 1, "typed batches: " + batches);
        check(batches.emitted() == 3 && batches.batchesCommitted() == 2, "3 candidates in 2 batches");

        // a sink without the needed capability is refused before any output
        boolean unsupported = false;
        try {
            Pipeline.runTypedBatches(engine, plan, XmlSource.bytes(XML), schema, new CollectingSink(), PipelineOptions.staged(),
                    BatchOptions.of(2, dir.resolve("ck")), TypedOptions.defaults());
        } catch (IllegalArgumentException | XmlException e) {
            unsupported = true;
        }
        check(unsupported, "STAGED_DOCUMENT-only sink refused for BATCH");
        System.out.println("TypedBatchesExample OK");
    }
}
