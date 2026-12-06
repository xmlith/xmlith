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
import java.util.stream.Stream;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: checkpointed BATCH publication, resume after an interruption, incompatible checkpoints. */
public final class CheckpointRecoveryExample {
    private CheckpointRecoveryExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static Path feed(Path dir, int records) throws Exception {
        StringBuilder b = new StringBuilder("<feed>");
        for (int i = 0; i < records; i++) {
            b.append("<r id='").append(i).append("'><v>value ").append(i).append("</v></r>");
        }
        Path in = dir.resolve("feed.xml");
        Files.writeString(in, b.append("</feed>"), StandardCharsets.UTF_8);
        return in;
    }

    static long lines(Path out) throws Exception {
        long n = 0;
        try (Stream<Path> parts = Files.list(out)) {
            for (Path p : parts.filter(p -> p.getFileName().toString().endsWith(".ndjson")).toList()) {
                try (Stream<String> s = Files.lines(p)) {
                    n += s.count();
                }
            }
        }
        return n;
    }

    static void completeRun(Path dir) throws Exception {
        Path input = feed(dir, 1000);
        // tag::batch-run[]
        XmlEngine engine = XmlEngine.secure();
        TransformPlan plan = Transform.records("/feed/r", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("v", "v", FieldType.STRING)
                .toNdjson();
        Path out = dir.resolve("parts");
        BatchOptions options = BatchOptions.of(100, BatchOptions.sidecar(out)); // 100 records per batch

        BatchReport report = Pipeline.runBatches(engine, plan, XmlSource.path(input),
                new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), options);
        if (!report.complete()) {
            // batches 0..lastCommittedBatch() are durable; run the same call again to resume
            throw report.failure();
        }
        // end::batch-run[]
        check(report.batchesCommitted() == 10 && report.committedRecords() == 1000, "10 batches, 1000 records: " + report);
        check(report.guarantee() == BatchSink.Guarantee.IDEMPOTENT, "FileBatchSink is idempotent");
        check(Files.exists(out.resolve(FileBatchSink.MANIFEST)), "manifest published");
        check(lines(out) == 1000, "1000 lines in the parts");

        // tag::rerun[]
        BatchReport again = Pipeline.runBatches(engine, plan, XmlSource.path(input),
                new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), options);
        // again.complete() is true, again.batchesCommitted() == 0, again.batchesSkipped() == 10
        // end::rerun[]
        check(again.complete() && again.batchesCommitted() == 0 && again.batchesSkipped() == 10, "rerun verifies, writes nothing: " + again);
        check(lines(out) == 1000, "still 1000 lines");
    }

    static void interruptedRun(Path dir) throws Exception {
        Path input = feed(dir, 1000);
        XmlEngine engine = XmlEngine.secure();
        TransformPlan plan = Transform.records("/feed/r", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("v", "v", FieldType.STRING)
                .toNdjson();
        Path out = dir.resolve("parts");
        BatchOptions options = BatchOptions.of(100, BatchOptions.sidecar(out));
        // tag::interrupted[]
        // The first attempt stops part-way. Here an output limit stops it; in production it may be
        // a crash, a cancellation, a full disk or a lost connection.
        BatchReport first = Pipeline.runBatches(engine, plan, XmlSource.path(input),
                new FileBatchSink(out, "ndjson"), PipelineOptions.staged().withMaxOutputBytes(8_000), options);
        // first.status() == FAILED; batches 0..first.lastCommittedBatch() stay committed

        // Resuming is the same call with the same source, plan, sink and batch size.
        BatchReport resumed = Pipeline.runBatches(engine, plan, XmlSource.path(input),
                new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), options);
        // resumed.resumed() is true; resumed.batchesSkipped() == first.batchesCommitted()
        // end::interrupted[]
        check(first.status() == BatchReport.Status.FAILED, "first attempt failed: " + first);
        check(first.failure().code() == XmlErrorCode.OUTPUT_SIZE_LIMIT, "stopped by the output limit: " + first.failure().code());
        check(first.batchesCommitted() > 0 && first.lastCommittedBatch() == first.batchesCommitted() - 1, "a committed prefix: " + first);
        check(first.committedRecords() == first.batchesCommitted() * 100, "prefix records");
        check(resumed.complete() && resumed.resumed(), "resumed and complete: " + resumed);
        check(resumed.batchesSkipped() == first.batchesCommitted(), "committed batches verified, not rewritten");
        check(resumed.batchesSkipped() + resumed.batchesCommitted() == 10, "every batch exactly once");
        check(lines(out) == 1000, "no lost and no duplicated record: " + lines(out));
    }

    static void incompatible(Path dir) throws Exception {
        Path input = feed(dir, 1000);
        XmlEngine engine = XmlEngine.secure();
        TransformPlan plan = Transform.records("/feed/r", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("v", "v", FieldType.STRING)
                .toNdjson();
        Path out = dir.resolve("parts");
        BatchReport first = Pipeline.runBatches(engine, plan, XmlSource.path(input), new FileBatchSink(out, "ndjson"),
                PipelineOptions.staged().withMaxOutputBytes(8_000), BatchOptions.of(100, BatchOptions.sidecar(out)));
        check(!first.complete() && first.batchesCommitted() > 0, "interrupted first attempt");
        long before = lines(out);
        // tag::mismatch[]
        // Another batch size (or another source, plan, mapping, schema or sink) against the same checkpoint:
        try {
            Pipeline.runBatches(engine, plan, XmlSource.path(input), new FileBatchSink(out, "ndjson"),
                    PipelineOptions.staged(), BatchOptions.of(50, BatchOptions.sidecar(out)));
        } catch (XmlException e) {
            // e.code() == XmlErrorCode.CHECKPOINT_MISMATCH: refused before anything was written;
            // the committed batches stay as they are
        }
        // end::mismatch[]
        XmlErrorCode code = null;
        try {
            Pipeline.runBatches(engine, plan, XmlSource.path(input), new FileBatchSink(out, "ndjson"),
                    PipelineOptions.staged(), BatchOptions.of(50, BatchOptions.sidecar(out)));
        } catch (XmlException e) {
            code = e.code();
        }
        check(code == XmlErrorCode.CHECKPOINT_MISMATCH, "CHECKPOINT_MISMATCH: " + code);
        check(lines(out) == before, "nothing written");

        // a changed source is refused the same way
        Files.writeString(input, Files.readString(input).replace("value 999", "value 1000"), StandardCharsets.UTF_8);
        code = null;
        try {
            Pipeline.runBatches(engine, plan, XmlSource.path(input), new FileBatchSink(out, "ndjson"),
                    PipelineOptions.staged(), BatchOptions.of(100, BatchOptions.sidecar(out)));
        } catch (XmlException e) {
            code = e.code();
        }
        check(code == XmlErrorCode.CHECKPOINT_MISMATCH, "changed source refused: " + code);
        check(lines(out) == before, "nothing written for a changed source");
    }

    public static void main(String[] args) throws Exception {
        completeRun(Files.createTempDirectory("xmlith-docs-ckpt-a"));
        interruptedRun(Files.createTempDirectory("xmlith-docs-ckpt-b"));
        incompatible(Files.createTempDirectory("xmlith-docs-ckpt-c"));
        System.out.println("CheckpointRecoveryExample OK");
    }
}
