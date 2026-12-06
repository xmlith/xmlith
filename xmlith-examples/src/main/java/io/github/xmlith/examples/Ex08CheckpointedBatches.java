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
package io.github.xmlith.examples;

import java.nio.file.Files;
import java.nio.file.Path;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.FileBatchSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;

/** Durable batches with checkpoints: an interrupted run resumes and the result has no lost or duplicated record. */
public final class Ex08CheckpointedBatches {
    public static String run(Path dir) throws Exception {
        StringBuilder b = new StringBuilder("<feed>");
        for (int i = 0; i < 1000; i++) {
            b.append("<r id='").append(i).append("'/>");
        }
        Path in = dir.resolve("feed.xml");
        Files.writeString(in, b.append("</feed>"));
        Path out = dir.resolve("parts");
        var plan = Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG).toNdjson();
        BatchReport first = Pipeline.runBatches(XmlEngine.secure(), plan, XmlSource.path(in), new FileBatchSink(out, "ndjson"),
                PipelineOptions.staged(), BatchOptions.of(100, BatchOptions.sidecar(out)));
        BatchReport again = Pipeline.runBatches(XmlEngine.secure(), plan, XmlSource.path(in), new FileBatchSink(out, "ndjson"),
                PipelineOptions.staged(), BatchOptions.of(100, BatchOptions.sidecar(out)));
        return "first=" + first.status() + " batches=" + first.batchesCommitted() + " rows=" + first.committedRecords() + " rerun-committed="
                + again.batchesCommitted() + " rerun-verified=" + again.batchesSkipped();
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run(Files.createTempDirectory("xmlith-ex08")));
    }
}
