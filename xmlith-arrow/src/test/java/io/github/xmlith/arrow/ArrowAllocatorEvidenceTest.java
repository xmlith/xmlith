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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/** Records the Arrow allocator's peak and leak figures of representative runs ({@code target/arrow-evidence/allocator.txt}). */
class ArrowAllocatorEvidenceTest {
    private final List<String> table = new ArrayList<>();

    private void record(String scenario, ArrowTypedSink s, String outcome) {
        assertEquals(0, s.leakedBytes(), scenario);
        assertEquals(0, s.allocatedBytes(), scenario + ": nothing held after close");
        assertTrue(s.peakAllocatedBytes() <= s.options().allocatorLimit(), scenario);
        table.add(String.format(Locale.ROOT, "%-48s %12d %10d %6d %8d  %s", scenario, s.options().allocatorLimit(), s.peakAllocatedBytes(),
                s.leakedBytes(), s.recordBatches(), outcome));
    }

    @Test
    void allocatorPeaksAndLeaksOfRepresentativeRuns(@TempDir Path dir) throws Exception {
        for (int rows : new int[] {1, 4, 8192}) {
            ArrowTypedSink s = ArrowTypedSink.file(dir.resolve("c" + rows + ".arrow"), ArrowOptions.defaults());
            TypedReport r = ArrowSupport.file(s, TypedCorpus.feedBytes(), TypedCorpus.schema(), TypedOptions.defaults().withChunk(rows, 1L << 20));
            assertTrue(r.committed());
            record("file: corpus 6 rows, chunk " + rows, s, "committed");
        }
        byte[] many = TypedCorpus.feed(ArrowSupport.cycledRows(10_000)).getBytes(StandardCharsets.UTF_8);
        for (int rows : new int[] {100, 1000, 8192}) {
            ArrowTypedSink s = ArrowTypedSink.file(dir.resolve("m" + rows + ".arrow"), ArrowOptions.defaults());
            assertTrue(ArrowSupport.file(s, many, TypedCorpus.schema(), TypedOptions.defaults().withChunk(rows, 8L << 20)).committed());
            record("file: 10,000 rows, chunk " + rows, s, "committed");
        }
        Path in = dir.resolve("many.xml");
        Files.write(in, many);
        Path parts = dir.resolve("parts");
        ArrowTypedSink first = ArrowTypedSink.batches(parts, ArrowOptions.defaults());
        BatchReport b = ArrowSupport.batches(in, first, parts, TypedCorpus.schema(), 2500);
        assertTrue(b.complete(), String.valueOf(b.failure()));
        record("batches: 10,000 rows, 4 parts (write + complete readback)", first, "complete");
        ArrowTypedSink again = ArrowTypedSink.batches(parts, ArrowOptions.defaults());
        assertTrue(ArrowSupport.batches(in, again, parts, TypedCorpus.schema(), 2500).complete());
        record("batches: rerun (replay readback + completed)", again, "complete, 0 committed");
        ArrowTypedSink tiny = ArrowTypedSink.file(dir.resolve("tiny.arrow"), ArrowOptions.defaults().withAllocatorLimit(4096));
        XmlErrorCode code = ArrowSupport.code(() -> ArrowSupport.file(tiny, many, TypedCorpus.schema(), TypedOptions.defaults()));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, code);
        record("file: 10,000 rows, chunk 8192, limit 4 KiB", tiny, String.valueOf(code));

        Files.createDirectories(ArrowSupport.EVIDENCE);
        List<String> out = new ArrayList<>();
        out.add("# Arrow allocator accounting (ArrowTypedSink.peakAllocatedBytes / leakedBytes / recordBatches), JDK "
                + Runtime.version().feature() + "; every run closed its allocator with 0 bytes held.");
        out.add(String.format(Locale.ROOT, "%-48s %12s %10s %6s %8s  %s", "# scenario", "limit", "peak", "leaked", "batches", "outcome"));
        out.addAll(table);
        Files.write(ArrowSupport.EVIDENCE.resolve("allocator.txt"), out, StandardCharsets.UTF_8);
    }
}
