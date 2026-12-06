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

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlSource;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RunControl;
import io.github.xmlith.transform.TransformPlan;

/**
 * (Closure stress): a cancellation requested before a run returns must fail it with CANCELLED and publish
 * nothing (RunControl contract), whatever phase the run is in: sequential runs, parallel workers draining after the
 * coordinator finished parsing, and the commit point.
 */
class CancellationTest {
    static final String XML = ParallelTest.feed(4000, 21);
    static final byte[] BYTES = XML.getBytes(StandardCharsets.UTF_8);

    /** Counts written bytes and cancels once {@code at} bytes have been written. */
    static final class CancelAt extends OutputStream {
        final RunControl rc;
        final long at;
        long n;

        CancelAt(RunControl rc, long at) {
            this.rc = rc;
            this.at = at;
        }

        @Override
        public void write(int b) {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int o, int l) {
            n += l;
            if (n >= at) {
                rc.cancel();
            }
        }
    }

    static long total(TransformPlan p) {
        return ParallelTest.run(p, XML, PipelineOptions.provisional()).out().length;
    }

    @Test
    void sequentialRunHonoursCancellation() {
        for (TransformPlan p : new TransformPlan[] {ParallelTest.ND, ParallelTest.CSV, ParallelTest.JS}) {
            RunControl rc = new RunControl();
            TransformReport r = Pipeline.run(BatchCheckpointTest.E, p, XmlSource.bytes(BYTES), OutputTarget.stream(new CancelAt(rc, 1)),
                    PipelineOptions.provisional().withControl(rc));
            assertFalse(r.committed(), p.format() + ": " + r.status());
            assertEquals(XmlErrorCode.CANCELLED, r.failure().code());
            assertTrue(r.recordsSeen() < 4000, "stopped early: " + r.recordsSeen());
        }
    }

    /** An input that requests cancellation when the parser reads its end: every record has been read, nothing published. */
    static java.io.InputStream cancelAtEof(RunControl rc) {
        return new java.io.ByteArrayInputStream(BYTES) {
            @Override
            public synchronized int read(byte[] b, int o, int l) {
                int n = super.read(b, o, l);
                if (n < 0) {
                    rc.cancel();
                }
                return n;
            }
        };
    }

    @Test
    void cancellationAfterTheParseEndsIsStillHonoured() {
        long all = total(ParallelTest.ND);
        for (int workers : new int[] {1, 2, 4, 8}) {
            // PROVISIONAL: requested while the last bytes are delivered (workers draining after the parse)
            RunControl rc = new RunControl();
            TransformReport r = Pipeline.run(BatchCheckpointTest.E, ParallelTest.ND, XmlSource.bytes(BYTES), OutputTarget.stream(
                    new CancelAt(rc, all)), PipelineOptions.provisional().withControl(rc).parallel(ParallelOptions.workers(workers)
                            .withBatch(16, 4096)));
            assertFalse(r.committed(), workers + " workers PROVISIONAL: " + r.status());
            assertEquals(XmlErrorCode.CANCELLED, r.failure().code());
            // both modes: requested at the input's end (after every record was read, before publication)
            for (PipelineOptions base : new PipelineOptions[] {PipelineOptions.provisional(), PipelineOptions.staged()}) {
                RunControl rc2 = new RunControl();
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                TransformReport r2 = Pipeline.run(BatchCheckpointTest.E, ParallelTest.ND, XmlSource.inputStream(cancelAtEof(rc2), true),
                        OutputTarget.stream(bo), base.withControl(rc2).parallel(ParallelOptions.workers(workers).withBatch(16, 4096)));
                assertFalse(r2.committed(), workers + " workers " + base.publication() + " at EOF: " + r2.status());
                assertEquals(XmlErrorCode.CANCELLED, r2.failure().code());
                if (base.publication() == Publication.STAGED) {
                    assertEquals(0, bo.size(), "STAGED: nothing published");
                }
            }
        }
    }

    @Test
    void cancelledStagedFileRunPublishesNothing(@TempDir Path dir) throws Exception {
        for (int workers : new int[] {1, 4}) {
            RunControl rc = new RunControl();
            rc.cancel(); // requested before the run starts
            Path out = dir.resolve("o" + workers + ".ndjson");
            TransformReport r = Pipeline.run(BatchCheckpointTest.E, ParallelTest.ND, XmlSource.bytes(BYTES), OutputTarget.path(out),
                    PipelineOptions.staged().withControl(rc).parallel(ParallelOptions.workers(workers)));
            assertEquals(XmlErrorCode.CANCELLED, r.failure().code());
            assertFalse(Files.exists(out));
            try (var s = Files.list(dir)) {
                assertEquals(0, s.count(), "no staging leftovers");
            }
        }
    }
}
