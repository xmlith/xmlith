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
package io.github.xmlith.parquet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/**
 * Threading under JDK-8369227 (virtual thread stuck PARKED; JDK 25 GA–25.0.2, fixed in 25.0.3/26/27; introduced by
 * JDK-8351927, so JDK 21 is unaffected): Hardwood's encoding pool uses platform threads and only its read-ahead I/O uses
 * virtual threads. JFR proves (1) with {@code writerThreads = 0} no {@code hardwood*} thread and no virtual thread
 * starts while files are written and read back; (2) with the default pooled writer, platform {@code hardwood-N} threads
 * start but no virtual thread does; (3) the pooled output is byte-identical to the single-threaded output.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ParquetThreadsTest {
    @Test
    @Order(1)
    void writesAndReadsStartNoHardwoodOrVirtualThreads(@TempDir Path dir) throws Exception {
        Path jfr = dir.resolve("threads.jfr");
        try (Recording rec = new Recording()) {
            rec.enable("jdk.ThreadStart");
            rec.enable("jdk.VirtualThreadStart");
            rec.start();
            ParquetOptions po = ParquetOptions.defaults().withCodec(ParquetOptions.Codec.GZIP).withRowGroupTarget(1L << 20, 2).withWriterThreads(0);
            Path file = dir.resolve("t.parquet");
            TypedReport r = Support.staged(file, TypedCorpus.feedBytes(), po, TypedOptions.defaults().withChunk(2, 1L << 20));
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            assertEquals(TypedCorpus.expected(), Support.text(ParquetReadback.lines(file)));
            Path in = dir.resolve("in.xml");
            Files.write(in, TypedCorpus.feedBytes());
            BatchReport b = Support.batches(in, dir.resolve("parts"), TypedCorpus.schema(), po);
            assertTrue(b.complete(), String.valueOf(b.failure()));
            assertEquals(TypedCorpus.expected(), Support.partsText(dir.resolve("parts")));
            rec.stop();
            rec.dump(jfr);
        }
        List<String> starts = new ArrayList<>();
        long virtual = 0;
        for (RecordedEvent e : RecordingFile.readAllEvents(jfr)) {
            String type = e.getEventType().getName();
            if (type.equals("jdk.VirtualThreadStart")) {
                virtual++;
                starts.add(type + ":" + name(e.getThread()));
            } else if (type.equals("jdk.ThreadStart")) {
                starts.add(type + ":" + name(e.getThread("thread")));
            }
        }
        assertTrue(starts.stream().noneMatch(s -> s.toLowerCase(java.util.Locale.ROOT).contains("hardwood")), String.valueOf(starts));
        assertEquals(0, virtual, "virtual threads started: " + starts);
        // no live hardwood thread (polled: a pooled context of another test class may still be shutting down)
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().startsWith("hardwood")) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().startsWith("hardwood")), "no live hardwood thread");
    }

    /** The default pooled writer starts platform hardwood threads but never a virtual thread; its bytes equal the single-threaded file. */
    @Test
    @Order(3)
    void pooledWriterStartsNoVirtualThreadAndWritesIdenticalBytes(@TempDir Path dir) throws Exception {
        Path single = dir.resolve("single.parquet");
        Path pooled = dir.resolve("pooled.parquet");
        ParquetOptions po = ParquetOptions.defaults().withCodec(ParquetOptions.Codec.GZIP).withRowGroupTarget(1L << 20, 2);
        assertTrue(Support.staged(single, TypedCorpus.feedBytes(), po.withWriterThreads(0), TypedOptions.defaults().withChunk(2, 1L << 20))
                .committed());
        Path jfr = dir.resolve("pooled-writer.jfr");
        try (Recording rec = new Recording()) {
            rec.enable("jdk.ThreadStart");
            rec.enable("jdk.VirtualThreadStart");
            rec.start();
            assertTrue(Support.staged(pooled, TypedCorpus.feedBytes(), po.withWriterThreads(4), TypedOptions.defaults().withChunk(2, 1L << 20))
                    .committed());
            assertEquals(TypedCorpus.expected(), Support.text(ParquetReadback.lines(pooled)));
            rec.stop();
            rec.dump(jfr);
        }
        long virtual = 0;
        List<String> starts = new ArrayList<>();
        for (RecordedEvent e : RecordingFile.readAllEvents(jfr)) {
            if (e.getEventType().getName().equals("jdk.VirtualThreadStart")) {
                virtual++;
            } else if (e.getEventType().getName().equals("jdk.ThreadStart")) {
                starts.add(name(e.getThread("thread")));
            }
        }
        assertEquals(0, virtual, "a pooled writer and the readback start no virtual thread");
        assertTrue(starts.stream().anyMatch(n -> n.startsWith("hardwood-")), "the pool ran on platform threads: " + starts);
        org.junit.jupiter.api.Assertions.assertArrayEquals(Files.readAllBytes(single), Files.readAllBytes(pooled),
                "pooled encoding writes the same bytes");
    }

    /** Negative control: the same JFR check does see the threads of a pooled Hardwood context. */
    @Test
    @Order(2)
    void theDetectorSeesAPooledContext(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("c.parquet");
        assertTrue(Support.staged(file, TypedCorpus.feedBytes(), ParquetOptions.defaults(), TypedOptions.defaults()).committed());
        Path jfr = dir.resolve("pooled.jfr");
        try (Recording rec = new Recording()) {
            rec.enable("jdk.ThreadStart");
            rec.start();
            try (dev.hardwood.HardwoodContext pooled = dev.hardwood.HardwoodContext.create(2)) {
                assertEquals(TypedCorpus.expected(), Support.text(readWith(file, pooled)));
            }
            rec.stop();
            rec.dump(jfr);
        }
        List<String> starts = new ArrayList<>();
        for (RecordedEvent e : RecordingFile.readAllEvents(jfr)) {
            if (e.getEventType().getName().equals("jdk.ThreadStart")) {
                starts.add(name(e.getThread("thread")));
            }
        }
        assertTrue(starts.stream().anyMatch(s -> s.startsWith("hardwood")), String.valueOf(starts));
    }

    static List<String> readWith(Path file, dev.hardwood.HardwoodContext ctx) throws Exception {
        List<String> out = new ArrayList<>();
        ParquetReadback.read(file, ctx, out::add);
        return out;
    }

    static String name(RecordedThread t) {
        return t == null ? "?" : String.valueOf(t.getJavaName());
    }
}
