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
package io.github.xmlith.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.Variables;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Regression tests for batch runs: a mutated source never completes with poisoned output, resume verifies committed
 * batches by content, a completed checkpoint reconciles the destination, maxOutputBytes is honoured and ambiguous
 * bindings are distinct identities.
 */
class BatchRegressionTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.of("f", "urn:feed");

    @AfterEach
    void reset() {
        Checkpoint.crashHook = null;
    }

    static TransformPlan plan() {
        return Transform.records("/f:feed/f:item", NS).required("id", "@id", FieldType.LONG).field("v", "f:v", FieldType.STRING).toNdjson();
    }

    static String doc(String first) {
        return "<f:feed xmlns:f='urn:feed'><f:item id='1'><f:v>" + first + "</f:v></f:item><f:item id='2'><f:v>456</f:v></f:item></f:feed>";
    }

    static BatchReport run(Path in, Path out, PipelineOptions o) {
        return Pipeline.runBatches(E, plan(), XmlSource.path(in), new FileBatchSink(out, "ndjson"), o,
                BatchOptions.of(1, BatchOptions.sidecar(out)));
    }

    /** The run's error code (thrown or reported), or null when it completed. */
    static XmlErrorCode code(java.util.function.Supplier<BatchReport> run) {
        try {
            BatchReport r = run.get();
            return r.complete() ? null : r.failure().code();
        } catch (io.github.xmlith.XmlException e) {
            return e.code();
        }
    }

    static String parts(Path out) throws IOException {
        StringBuilder b = new StringBuilder();
        try (Stream<Path> s = Files.list(out)) {
            for (Path p : s.filter(p -> p.getFileName().toString().startsWith("part-")).sorted().toList()) {
                b.append(Files.readString(p, StandardCharsets.UTF_8));
            }
        }
        return b.toString();
    }

    /**
     * The source changes to {@code abc} after its identity was computed; whatever the run does, a COMPLETE report
     * must never stand beside committed output that holds {@code abc}, also after restoring the source and resuming.
     */
    @Test
    void mutatedSourceNeverYieldsCompleteWithPoisonedOutput(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Path out = dir.resolve("out");
        Files.writeString(in, doc("123"));
        Checkpoint.crashHook = p -> {
            if (p.equals("after-source-digest")) {
                try {
                    Files.writeString(in, doc("abc"));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        BatchReport first = run(in, out, PipelineOptions.staged());
        Checkpoint.crashHook = null;
        assertFalse(first.complete() && parts(out).contains("abc"), "first run: COMPLETE with poisoned output");
        Files.writeString(in, doc("123")); // restore and resume
        BatchReport second = run(in, out, PipelineOptions.staged());
        assertFalse(second.complete() && parts(out).contains("abc"), "resume: COMPLETE while committed output holds abc");
    }

    /** (defence in depth): committed batches are verified by replay, never skipped because of their ordinal alone. */
    @Test
    void resumeVerifiesCommittedBatchesByContent(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Path out = dir.resolve("out");
        Files.writeString(in, doc("123"));
        Checkpoint.crashHook = p -> {
            if (p.equals("after-checkpoint")) {
                throw new IllegalStateException("stop after the first batch");
            }
        };
        assertFalse(run(in, out, PipelineOptions.staged()).complete());
        Checkpoint.crashHook = null;
        // the committed part and the chain describe content that the replay will not produce
        Path part = out.resolve("part-00000000.ndjson");
        String poisoned = Files.readString(part).replace("123", "abc");
        Files.writeString(part, poisoned);
        Checkpoint cp = Checkpoint.read(BatchOptions.sidecar(out));
        cp.put("chain", FileBatchSink.chain("", BatchRunSha.sha(poisoned)));
        cp.write(BatchOptions.sidecar(out));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, code(() -> run(in, out, PipelineOptions.staged())),
                "resume trusted a committed batch by its ordinal");
    }

    /** A completed checkpoint is not proof that the destination still holds the output. */
    @Test
    void completedCheckpointReconcilesTheDestination(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Path out = dir.resolve("out");
        Files.writeString(in, doc("123"));
        assertTrue(run(in, out, PipelineOptions.staged()).complete());
        Files.delete(out.resolve("part-00000000.ndjson"));
        Files.delete(out.resolve(FileBatchSink.MANIFEST));
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, code(() -> run(in, out, PipelineOptions.staged())),
                "COMPLETE although a part and the manifest are gone");
    }

    /** MaxOutputBytes bounds BATCH output; no part larger than the limit is committed. */
    @Test
    void batchHonoursMaxOutputBytes(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Path out = dir.resolve("out");
        Files.writeString(in, doc("123"));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, code(() -> run(in, out, PipelineOptions.staged().withMaxOutputBytes(1))),
                "a 1-byte output limit admitted a batch");
        assertEquals("", Files.exists(out) ? parts(out) : "", "no part may be committed");
    }

    /** Distinct STRING binding sets must have distinct checkpoint identities. */
    @Test
    void ambiguousBindingsAreDistinctIdentities(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Path out = dir.resolve("out");
        Files.writeString(in, doc("123"));
        TransformPlan p = Transform.records("/f:feed/f:item", NS).variables(Variables.none().string("a").string("b"))
                .filter("f:v != $a and f:v != $b").required("id", "@id", FieldType.LONG).toNdjson();
        Bindings a = Bindings.none().with("a", "X\nb=String:Y").with("b", "Z");
        Bindings b = Bindings.none().with("a", "X").with("b", "Y\nb=String:Z");
        Checkpoint.crashHook = x -> {
            if (x.equals("after-checkpoint")) {
                throw new IllegalStateException("stop after the first batch");
            }
        };
        BatchReport first = Pipeline.runBatches(E, p, XmlSource.path(in), new FileBatchSink(out, "ndjson"),
                PipelineOptions.staged().withBindings(a), BatchOptions.of(1, BatchOptions.sidecar(out)));
        assertFalse(first.complete());
        Checkpoint.crashHook = null;
        assertEquals(XmlErrorCode.CHECKPOINT_MISMATCH, code(() -> Pipeline.runBatches(E, p, XmlSource.path(in), new FileBatchSink(out,
                "ndjson"), PipelineOptions.staged().withBindings(b), BatchOptions.of(1, BatchOptions.sidecar(out)))),
                "different bindings resumed the checkpoint of another run");
    }

    /** SHA-256 hex of UTF-8 text (test helper). */
    static final class BatchRunSha {
        static String sha(String s) throws Exception {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
