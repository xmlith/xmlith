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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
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

/** The usage example of docs/integrations/arrow.md, compiled and run (keep both in sync). */
class ArrowUsageExampleTest {
    static final String ORDERS = "<orders><order id='1'><amount>12.50</amount><placed>2024-05-01T10:15:00+02:00</placed>"
            + "<note>first</note></order><order id='2'><amount>0</amount><placed>2024-05-02T00:00:00Z</placed><note/></order></orders>";

    @Test
    void usageExample(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("orders.xml");
        Files.writeString(input, ORDERS);
        List<String> lines = writeOrders(input, dir);
        assertEquals(2, lines.size());
        assertEquals(lines, ArrowTypedReader.fileLines(dir.resolve("orders-parts").resolve("part-00000000.arrow")));
        try (InputStream in = Files.newInputStream(dir.resolve("orders.arrows"))) {
            assertEquals(lines, ArrowTypedReader.streamLines(in));
        }
        assertEquals("V1;V1250;V1714551300000000;V7200;V6669727374", lines.get(0));
        assertEquals("V2;V0;V1714608000000000;V0;V", lines.get(1), "the empty note is an empty string, not null");
        assertEquals(ORDERS, new String(Files.readAllBytes(input), StandardCharsets.UTF_8));
    }

    /** Writes the orders of {@code input} as Arrow into {@code dir} three ways; returns the file's canonical lines. */
    static List<String> writeOrders(Path input, Path dir) throws IOException {
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("amount", "amount", FieldType.DECIMAL)
                .field("placed", "placed", FieldType.OFFSET_DATE_TIME)
                .field(FieldSpec.of("note", "note", FieldType.STRING))
                .toSink();
        BatchSchema schema = TypedMapping.of(plan)
                .decimal("amount", 18, 2)                    // explicit precision/scale -> Arrow Decimal(18, 2, 128)
                .offsets(OffsetPolicy.INSTANT_WITH_OFFSET)   // Timestamp(us, "UTC") + placed__offset Int(32)
                .build();
        XmlEngine engine = XmlEngine.secure();

        // 1. one Arrow IPC file, published atomically (no-clobber) after the whole document is valid
        Path output = dir.resolve("orders.arrow");
        TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
                ArrowTypedSink.file(output, ArrowOptions.defaults()), PipelineOptions.staged(), TypedOptions.defaults());
        if (!report.committed()) {
            throw report.transform().failure();
        }

        // 2. durable, idempotent part files with checkpoints (resume after a crash with the same call)
        Path parts = dir.resolve("orders-parts");
        BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.path(input), schema,
                ArrowTypedSink.batches(parts, ArrowOptions.defaults().withAllocatorLimit(32L << 20)),
                PipelineOptions.staged(), BatchOptions.of(100_000, BatchOptions.sidecar(parts)), TypedOptions.defaults());
        if (!batches.complete()) {
            throw batches.failure();
        }

        // 3. a provisional Arrow IPC stream (not atomic: rows leave as they are written; the caller closes the stream)
        try (OutputStream stream = Files.newOutputStream(dir.resolve("orders.arrows"))) {
            TypedReport streamed = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
                    ArrowTypedSink.stream(stream, ArrowOptions.defaults()), PipelineOptions.provisional(), TypedOptions.defaults());
            if (!streamed.committed()) {
                throw streamed.transform().failure(); // the stream may hold a prefix of the rows
            }
        }

        // canonical typed lines of what was written (testing, reconciliation)
        return ArrowTypedReader.fileLines(output);
    }

    /** A document without records is a valid Arrow file with the schema and no rows. */
    @Test
    void emptyDocument(@TempDir Path dir) throws Exception {
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none()).required("id", "@id", FieldType.LONG).toSink();
        Path out = dir.resolve("empty.arrow");
        ArrowTypedSink sink = ArrowTypedSink.file(out, ArrowOptions.defaults());
        TypedReport r = Pipeline.runTyped(XmlEngine.secure(), plan, XmlSource.bytes("<orders/>".getBytes(StandardCharsets.UTF_8)),
                TypedMapping.of(plan).build(), sink, PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(List.of(), ArrowTypedReader.fileLines(out));
        assertEquals(0, sink.recordBatches());
        assertEquals(0, sink.leakedBytes());
    }
}
