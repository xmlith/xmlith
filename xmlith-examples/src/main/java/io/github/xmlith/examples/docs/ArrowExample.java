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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import io.github.xmlith.XmlSource;
import io.github.xmlith.arrow.ArrowOptions;
import io.github.xmlith.arrow.ArrowTypedReader;
import io.github.xmlith.arrow.ArrowTypedSink;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.OffsetPolicy;
import io.github.xmlith.pipeline.typed.TypedMapping;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Documentation example: typed rows as Apache Arrow IPC (file, durable parts, stream). Run with
 * {@code --add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED}.
 */
public final class ArrowExample {
    private ArrowExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = ("<orders xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'>"
            + "<order id='1'><amount>9.50</amount><placed>2026-12-05T10:15:00+01:00</placed><note>gift</note></order>"
            + "<order id='2'><amount>3.00</amount><placed>2026-12-06T08:00:00Z</placed><note xsi:nil='true'/></order>"
            + "<order id='3'><amount>12.75</amount><placed>2026-12-06T09:30:00-05:00</placed></order>"
            + "</orders>").getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("xmlith-docs-arrow");
        Path input = dir.resolve("orders.xml");
        Files.write(input, XML);
        // tag::mapping[]
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("amount", "amount", FieldType.DECIMAL)
                .field("placed", "placed", FieldType.OFFSET_DATE_TIME)
                .field(FieldSpec.of("note", "note", FieldType.STRING).nillable())
                .toSink();
        BatchSchema schema = TypedMapping.of(plan)
                .decimal("amount", 18, 2)                    // Arrow Decimal(18, 2, 128)
                .offsets(OffsetPolicy.INSTANT_WITH_OFFSET)   // Timestamp(MICROSECOND, "UTC") + placed__offset Int(32)
                .presenceColumn("note")                      // note__presence Int(8): MISSING, NIL, empty, value
                .build();
        // end::mapping[]
        XmlEngine engine = XmlEngine.secure();

        // tag::file[]
        Path output = dir.resolve("orders.arrow");
        ArrowTypedSink fileSink = ArrowTypedSink.file(output, ArrowOptions.defaults());
        TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
                fileSink, PipelineOptions.staged(), TypedOptions.defaults());
        if (!report.committed()) {
            throw report.transform().failure(); // nothing was published
        }
        // end::file[]
        check(report.rows() == 3 && Files.exists(output), "3 rows published");
        check(fileSink.leakedBytes() == 0 && fileSink.recordBatches() == 1, "no leak, one record batch");

        // tag::read-back[]
        List<String> rows = ArrowTypedReader.fileLines(output); // canonical typed lines, one per row
        // end::read-back[]
        check(rows.size() == 3, "3 lines: " + rows);

        // tag::batches[]
        Path parts = dir.resolve("orders-parts");
        BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.path(input), schema,
                ArrowTypedSink.batches(parts, ArrowOptions.defaults().withAllocatorLimit(32L << 20)),
                PipelineOptions.staged(), BatchOptions.of(2, BatchOptions.sidecar(parts)), TypedOptions.defaults());
        if (!batches.complete()) {
            throw batches.failure(); // committed parts stay; the same call resumes
        }
        // end::batches[]
        check(batches.batchesCommitted() == 2, "two parts: " + batches);
        check(Files.exists(parts.resolve("part-00000000.arrow")) && Files.exists(parts.resolve("part-00000001.arrow"))
                && Files.exists(parts.resolve(ArrowTypedSink.MANIFEST)), "parts and manifest");

        // tag::stream[]
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        TypedReport streamed = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
                ArrowTypedSink.stream(stream, ArrowOptions.defaults()), PipelineOptions.provisional(), TypedOptions.defaults());
        if (!streamed.committed()) {
            throw streamed.transform().failure(); // the stream may already hold some record batches
        }
        // end::stream[]
        check(ArrowTypedReader.streamLines(new ByteArrayInputStream(stream.toByteArray())).equals(rows), "stream equals file");

        // a STAGED file target is never replaced
        TypedReport again = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema, ArrowTypedSink.file(output, ArrowOptions.defaults()),
                PipelineOptions.staged(), TypedOptions.defaults());
        check(!again.committed() && again.transform().failure().code() == io.github.xmlith.XmlErrorCode.OUTPUT_EXISTS,
                "existing file refused: " + again.transform().failure());
        System.out.println("ArrowExample OK");
    }
}
