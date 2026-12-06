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
import static io.github.xmlith.parquet.Support.E;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.PyArrowReadback;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/**
 * 100,000 varied rows of the corpus mapping with the default options (full 8,192-row chunks, page cuts at 20,000 rows
 * and 1 MiB, dictionary kept for a low-cardinality column and abandoned for a high-cardinality one) and with a small
 * row-group buffer target (byte-driven row-group cuts). Oracle: the JDK-only reference sink on the same input; the
 * Hardwood readback digest and the pinned pyarrow readback must equal its canonical lines.
 */
class ParquetVolumeTest {
    static final int ROWS = 100_000;

    @Test
    void volumeEqualsTheReferenceSink(@TempDir Path dir) throws Exception {
        byte[] xml = feed(ROWS, new Random(7));
        TypedOptions t = TypedOptions.defaults();
        Path ref = dir.resolve("ref.typed");
        TypedReport rr = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(xml), TypedCorpus.schema(), ReferenceTypedSink.file(ref),
                PipelineOptions.staged(), t);
        assertTrue(rr.committed(), String.valueOf(rr.transform().failure()));
        assertEquals(ROWS, rr.rows());
        String refSha = ParquetTypedSink.fileDigest(ref);
        ParquetTypedSink.testObserveWriter = true;
        try {
            run(dir, xml, t, refSha);
        } finally {
            ParquetTypedSink.testObserveWriter = false;
        }
    }

    static void run(Path dir, byte[] xml, TypedOptions t, String refSha) throws Exception {
        for (ParquetOptions po : new ParquetOptions[] {ParquetOptions.defaults(), ParquetOptions.defaults().withCodec(ParquetOptions.Codec.GZIP),
                ParquetOptions.defaults().withRowGroupTarget(1L << 20, ParquetOptions.DEFAULT_ROW_GROUP_TARGET_ROWS)}) {
            Path out = dir.resolve("v-" + po.codec() + "-" + po.rowGroupBufferTargetBytes() + ".parquet");
            ParquetTypedSink sink = ParquetTypedSink.file(out, po);
            TypedReport r = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(xml), TypedCorpus.schema(), sink, PipelineOptions.staged(), t);
            assertTrue(r.committed(), String.valueOf(r.transform().failure()));
            ParquetReadback.Result rb = ParquetReadback.read(out, null);
            assertEquals(ROWS, rb.rows());
            assertEquals(refSha, rb.typedSha256(), "Hardwood readback equals the reference sink's canonical lines: " + po.identity());
            if (po.rowGroupBufferTargetBytes() == 1L << 20) {
                assertTrue(rb.rowGroups() > 1, "byte-driven row-group cuts: " + rb.rowGroups());
            }
            System.out.printf("volume: rows=%d codec=%s rowGroupTarget=%d fileBytes=%d rowGroups=%d scratchHighWater=%d runMemoryHighWater=%d"
                    + " writerPeakRetainedBytes=%d xmlBytes=%d%n", ROWS, po.codec(), po.rowGroupBufferTargetBytes(), Files.size(out), rb.rowGroups(),
                    sink.scratchHighWater(), r.memoryHighWater(), sink.writerPeakRetainedBytes(), xml.length);
            assertTrue(sink.writerPeakRetainedBytes() > 0, "the writer's retained bytes were observed");
            assertTrue(sink.scratchHighWater() <= po.maxScratchBytes());
            if (po.codec() == ParquetOptions.Codec.UNCOMPRESSED && po.rowGroupBufferTargetBytes() != 1L << 20) {
                Support.keep(out, "volume-100k-UNCOMPRESSED.parquet");
                PyArrowReadback.Result py = PyArrowReadback.read(out);
                assertEquals("# rows=" + ROWS + " schema=" + ParquetCorpusTest.PYARROW_SCHEMA, py.header());
                assertEquals(refSha, Support.sha(py.text()), "pyarrow readback equals the reference sink's canonical lines");
            }
        }
    }

    /** A deterministic feed of the corpus record shape with every presence state and varied magnitudes. */
    static byte[] feed(int n, Random rnd) {
        StringBuilder b = new StringBuilder(n * 420).append("<feed xmlns:xsi='").append(TypedCorpus.XSI).append("'>\n");
        String[] alphabet = {"a", "b", "c", "x", "y", "z", "é", "中", "😀", " ", "0", "9"};
        ZoneOffset[] offsets = {ZoneOffset.UTC, ZoneOffset.ofHours(-14), ZoneOffset.ofHoursMinutes(5, 45), ZoneOffset.ofHours(14)};
        for (int i = 0; i < n; i++) {
            b.append("<r id='").append(i).append("'>");
            int k = rnd.nextInt(10);
            if (k == 0) {
                b.append("<s xsi:nil='true'/>");
            } else if (k == 1) {
                b.append("<s></s>");
            } else if (k != 2) {
                b.append("<s>");
                int len = rnd.nextInt(40);
                for (int j = 0; j < len; j++) {
                    b.append(alphabet[rnd.nextInt(alphabet.length)]);
                }
                b.append("</s>");
            }
            if (rnd.nextBoolean()) {
                b.append("<s2>v").append(rnd.nextInt(50)).append("</s2>"); // low cardinality: dictionary-encoded
            }
            if (rnd.nextInt(8) != 0) {
                b.append("<i>").append(rnd.nextInt()).append("</i>");
            }
            b.append("<l>").append(rnd.nextLong()).append("</l>");
            b.append("<bi>").append(new BigInteger(120, rnd).subtract(BigInteger.ONE.shiftLeft(119))).append("</bi>");
            b.append("<d>").append(rnd.nextLong() % 1_000_000_000_000_000L).append('.').append(String.format("%04d", rnd.nextInt(10_000)))
                    .append("</d>");
            b.append("<dr>").append(rnd.nextBoolean() ? "-" : "").append(rnd.nextInt(99_999_999)).append('.').append(String.format("%03d", rnd
                    .nextInt(1000))).append("</dr>");
            b.append("<dt>").append(rnd.nextInt(1000) - 500).append(".").append(rnd.nextInt(100)).append("</dt>");
            int f = rnd.nextInt(50);
            b.append("<f>").append(f == 0 ? "NaN" : f == 1 ? "-0" : f == 2 ? "INF" : Double.toString(rnd.nextGaussian() * 1e6)).append("</f>");
            b.append("<b>").append(rnd.nextBoolean()).append("</b>");
            b.append("<dd>").append(LocalDate.ofEpochDay(rnd.nextInt(2_000_000) - 700_000)).append("</dd>");
            LocalDateTime ts = LocalDateTime.ofEpochSecond(rnd.nextLong() % 30_000_000_000L, rnd.nextInt(1_000_000) * 1000, ZoneOffset.UTC);
            b.append("<ts>").append(ts.toLocalDate()).append('T').append(String.format("%02d:%02d:%02d.%06d", ts.getHour(), ts.getMinute(), ts
                    .getSecond(), ts.getNano() / 1000)).append("</ts>");
            OffsetDateTime ot = OffsetDateTime.of(LocalDateTime.ofEpochSecond(rnd.nextInt(2_000_000_000), 0, ZoneOffset.UTC), offsets[rnd.nextInt(
                    offsets.length)]);
            b.append("<ot>").append(ot.toLocalDateTime().toLocalDate()).append('T').append(String.format("%02d:%02d:%02d", ot.getHour(), ot
                    .getMinute(), ot.getSecond())).append(ot.getOffset().getId().equals("Z") ? "Z" : ot.getOffset().getId()).append("</ot>");
            if (rnd.nextInt(4) == 0) {
                b.append("<df>").append(rnd.nextInt(1000)).append("</df>");
            }
            b.append("</r>\n");
        }
        return b.append("</feed>\n").toString().getBytes(StandardCharsets.UTF_8);
    }
}
