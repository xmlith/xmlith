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
import java.util.List;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.parquet.ParquetOptions;
import io.github.xmlith.parquet.ParquetReadback;
import io.github.xmlith.parquet.ParquetTypedSink;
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
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: typed rows as Parquet through the Hadoop-free, experimental adapter. */
public final class ParquetExample {
    private ParquetExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static final byte[] XML = ("<orders>"
            + "<order id='1'><amount>9.50</amount><placed>2026-12-05T10:15:00+01:00</placed></order>"
            + "<order id='2'><amount>3.00</amount><placed>2026-12-06T08:00:00Z</placed></order>"
            + "<order id='3'><amount>12.75</amount><placed>2026-12-06T09:30:00-05:00</placed></order>"
            + "</orders>").getBytes(StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("xmlith-docs-parquet");
        Path input = dir.resolve("orders.xml");
        Files.write(input, XML);
        XmlEngine engine = XmlEngine.secure();
        TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("amount", "amount", FieldType.DECIMAL)
                .field("placed", "placed", FieldType.OFFSET_DATE_TIME)
                .toSink();
        BatchSchema schema = TypedMapping.of(plan)
                .decimal("amount", 18, 2)
                .offsets(OffsetPolicy.INSTANT_WITH_OFFSET)
                .build();

        // tag::file[]
        Path output = dir.resolve("orders.parquet");
        TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
                ParquetTypedSink.file(output, ParquetOptions.defaults().withCodec(ParquetOptions.Codec.GZIP)),
                PipelineOptions.staged(), TypedOptions.defaults());
        if (!report.committed()) {
            throw report.transform().failure(); // nothing was published
        }
        // end::file[]
        check(report.rows() == 3, "3 rows");

        // tag::read-back[]
        List<String> rows = ParquetReadback.lines(output);              // canonical typed lines
        ParquetReadback.Result facts = ParquetReadback.read(output, null); // footer facts without the lines
        // facts.rows() == 3, facts.codecs() == [GZIP]
        // end::read-back[]
        check(rows.size() == 3 && facts.rows() == 3 && facts.footerRows() == 3, "3 rows read back: " + facts);
        check(facts.codecs().equals(List.of("GZIP")), "codec " + facts.codecs());
        check(facts.metadata().containsKey("xmlith.typed.schema"), "footer metadata " + facts.metadata().keySet());
        check(facts.columns().size() == 4, "id, amount, placed, placed__offset: " + facts.columns());

        // tag::batches[]
        Path parts = dir.resolve("orders-parts");
        BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.path(input), schema,
                ParquetTypedSink.batches(parts, ParquetOptions.defaults()),
                PipelineOptions.staged(), BatchOptions.of(2, BatchOptions.sidecar(parts)), TypedOptions.defaults());
        if (!batches.complete()) {
            throw batches.failure(); // committed parts stay; the same call resumes
        }
        // end::batches[]
        check(batches.batchesCommitted() == 2, "two parts");
        check(Files.exists(parts.resolve("part-00000000.parquet")) && Files.exists(parts.resolve(ParquetTypedSink.MANIFEST)), "parts and manifest");
        check(ParquetReadback.lines(parts.resolve("part-00000000.parquet")).size() + ParquetReadback.lines(parts.resolve("part-00000001.parquet")).size() == 3,
                "every row in exactly one part");

        // tag::options[]
        ParquetOptions tuned = ParquetOptions.defaults()
                .withCodec(ParquetOptions.Codec.GZIP)
                .withRowGroupTarget(16L << 20, 1L << 20)   // retained bytes / rows per row group
                .withPageTarget(1 << 20, 20_000)           // bytes / rows per data page
                .withMaxPart(64L << 20, 1L << 30)          // hard limits per Parquet file
                .withWriterThreads(0);                     // encode on the calling thread only
        // end::options[]
        Path single = dir.resolve("single.parquet");
        check(Pipeline.runTyped(engine, plan, XmlSource.path(input), schema, ParquetTypedSink.file(single, tuned), PipelineOptions.staged(),
                TypedOptions.defaults()).committed(), "tuned options");
        check(ParquetReadback.lines(single).equals(rows), "same rows");
        System.out.println("ParquetExample OK");
    }
}
