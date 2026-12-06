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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.TypedCorpus.Rejection;
import io.github.xmlith.pipeline.typed.TypedOptions;

/** Through Arrow parts: conversion rejections, a zero-row part, manifest/readback row counts, crash and resume. */
class ArrowRejectionTest {
    @AfterEach
    void reset() {
        Checkpoint.crashHook = null;
    }

    static BatchReport run(Path in, Path out) {
        return Pipeline.runTypedBatches(ArrowSupport.E, Rejection.plan(), XmlSource.path(in), Rejection.schema(),
                ArrowTypedSink.batches(out, ArrowOptions.defaults()), PipelineOptions.staged(),
                BatchOptions.of(Rejection.BATCH_RECORDS, BatchOptions.sidecar(out)), TypedOptions.defaults().rejectingRecords());
    }

    static void checkOutput(Path out) throws Exception {
        assertEquals(Rejection.EXPECTED, ArrowSupport.partsText(out));
        List<Path> parts = ArrowSupport.parts(out);
        assertEquals(Rejection.BATCHES, parts.size());
        for (int i = 0; i < parts.size(); i++) {
            assertEquals(Rejection.ROWS_PER_BATCH[i], ArrowTypedReader.fileLines(parts.get(i)).size(), "rows of part " + i);
        }
        String manifest = Files.readString(out.resolve("_MANIFEST.json"));
        assertTrue(manifest.contains("\"records\":" + Rejection.ROWS + ","), manifest);
        assertTrue(manifest.contains("],\"rows\":" + Rejection.ROWS + ","), manifest);
        assertEquals(Rejection.ROWS, Checkpoint.read(BatchOptions.sidecar(out)).getLong("committedRecords"));
    }

    @Test
    void rejectionsAndZeroRowPart(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, Rejection.bytes());
        Path out = dir.resolve("out");
        BatchReport r = run(in, out);
        Rejection.check(r);
        checkOutput(out);
        BatchReport again = run(in, out);
        Rejection.check(again);
        assertEquals(0, again.batchesCommitted());
        assertEquals(Rejection.BATCHES, again.batchesSkipped(), "every part, the zero-row one included, reconciled by content and rows");
        PyArrowReadback.Result empty = ArrowSupport.pyarrow(ArrowSupport.parts(out).get(1), "r032-zero-row-part");
        assertEquals(List.of(), empty.rows(), "independent reader: the all-rejected batch is a valid zero-row file");
    }

    @Test
    void crashAfterDurableCommitThenResume(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.write(in, Rejection.bytes());
        for (String point : List.of("after-sink-commit", "after-checkpoint")) {
            for (int nth = 1; nth <= 3; nth++) {
                Path out = dir.resolve(point + nth);
                AtomicInteger seen = new AtomicInteger();
                int n = nth;
                Checkpoint.crashHook = p -> {
                    if (p.equals(point) && seen.incrementAndGet() == n) {
                        throw new IllegalStateException("injected crash at " + p);
                    }
                };
                try {
                    run(in, out);
                } catch (IllegalStateException e) {
                    // crash
                }
                Checkpoint.crashHook = null;
                BatchReport second = run(in, out);
                Rejection.check(second);
                checkOutput(out);
            }
        }
    }

    /** Randomized accounting through the adapter (Focused randomized verification): rejections anywhere, any segmentation. */
    @Test
    void randomizedRejectionAccounting(@TempDir Path dir) throws Exception {
        java.util.Random rnd = new java.util.Random(32);
        for (int it = 0; it < 40; it++) {
            int n = rnd.nextInt(20);
            StringBuilder xml = new StringBuilder("<r>");
            StringBuilder expected = new StringBuilder();
            long rows = 0;
            double bad = rnd.nextDouble();
            for (int i = 0; i < n; i++) {
                int x = rnd.nextDouble() < bad ? 100 + rnd.nextInt(900) : rnd.nextInt(100);
                xml.append("<i><x>").append(x).append("</x></i>");
                if (x < 100) {
                    expected.append('V').append(x).append('\n');
                    rows++;
                }
            }
            Path in = dir.resolve("in" + it + ".xml");
            Files.writeString(in, xml.append("</r>"));
            Path out = dir.resolve("out" + it);
            long batch = 1 + rnd.nextInt(4);
            TypedOptions t = TypedOptions.defaults().rejectingRecords().withChunk(1 + rnd.nextInt(3), 1 << 20);
            for (int pass = 0; pass < 2; pass++) {
                BatchReport r = Pipeline.runTypedBatches(ArrowSupport.E, Rejection.plan(), XmlSource.path(in), Rejection.schema(), ArrowTypedSink.batches(out, ArrowOptions.defaults()),
                        PipelineOptions.staged(), BatchOptions.of(batch, BatchOptions.sidecar(out)), t);
                assertTrue(r.complete(), String.valueOf(r.failure()));
                assertEquals(rows, r.committedRecords(), "committed rows, pass " + pass);
                assertEquals(n, r.emitted());
                assertEquals(n - rows, r.typed().rejected());
                assertEquals(pass == 0 ? (n + batch - 1) / batch : 0, r.batchesCommitted());
            }
            assertEquals(expected.toString(), ArrowSupport.partsText(out), "iteration " + it);
            assertEquals((n + batch - 1) / batch, ArrowSupport.parts(out).size());
            assertTrue(Files.readString(out.resolve("_MANIFEST.json")).contains("\"records\":" + rows), "manifest rows");
        }
    }

    /** Audit: readback copies STRING values through a fixed 4 KiB scratch; values longer than it digest identically. */
    @Test
    void longStringsDigestIdenticallyThroughTheFixedReadbackScratch(@TempDir Path dir) throws Exception {
        String big = "ab\u00e9".repeat(5000); // 15,000 UTF-8 bytes: several scratch pieces, a 2-byte char across piece boundaries
        byte[] xml = ("<r><i><s>" + big + "</s></i><i><s>x</s></i></r>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        io.github.xmlith.transform.TransformPlan p = io.github.xmlith.transform.Transform.records("/r/i", io.github.xmlith.project.Namespaces.none())
                .field("s", "s", io.github.xmlith.project.FieldType.STRING).toSink();
        Path file = dir.resolve("big.arrow");
        io.github.xmlith.pipeline.typed.TypedReport r = Pipeline.runTyped(ArrowSupport.E, p, XmlSource.bytes(xml),
                io.github.xmlith.pipeline.typed.TypedMapping.of(p).build(), ArrowTypedSink.file(file, ArrowOptions.defaults()), PipelineOptions.staged(),
                TypedOptions.defaults().withDigest(true));
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        try (org.apache.arrow.memory.RootAllocator a = new org.apache.arrow.memory.RootAllocator()) {
            ArrowTypedReader.Summary streamed = ArrowTypedReader.readFile(file, a, null); // digest only: chunked scratch
            assertEquals(r.sha256(), streamed.typedSha256());
            assertEquals(r.logicalBytes(), streamed.logicalBytes());
        }
        assertEquals(2, ArrowTypedReader.fileLines(file).size());
    }
}
