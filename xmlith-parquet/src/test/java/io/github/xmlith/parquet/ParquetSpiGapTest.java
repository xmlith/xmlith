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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.parquet.Support.E;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/**
 * SPI gap G-1 (reported, RESOLVED by the lead with {@code TypedBatchSink.attach(BatchMemory)}, the reservations are now mirrored into the run's budget, this test runs by default).
 * Original statement: says the run's {@code BatchMemory} is "shared with
 * adapters", but {@code TypedBatchSink.open(BatchSchema, Run)} gives the sink no handle to it, so an adapter's accounted
 * buffers cannot draw from {@code TypedOptions.maxMemoryBytes} and the run's {@code memoryHighWater} omits them. This
 * test states the contract and <b>fails</b> on the current SPI; it is tagged {@code spi-gap} and runs only when
 * {@code -Dxmlith.spiGap=true} is given ({@code ./mvnw -B -pl xmlith-parquet -am test -Dtest=ParquetSpiGapTest
 * -Dsurefire.failIfNoSpecifiedTests=false -Dxmlith.spiGap=true}); its red output is in {@code }.
 */
class ParquetSpiGapTest {
    @Test
    void adapterBuffersDrawFromTheRunMemoryBudget(@TempDir Path dir) {
        TypedOptions t = TypedOptions.defaults().withChunk(4, 1L << 20);
        TypedReport ref = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("ref.typed")), PipelineOptions.staged(), t);
        ParquetTypedSink sink = ParquetTypedSink.file(dir.resolve("p.parquet"), ParquetOptions.defaults());
        TypedReport pq = Pipeline.runTyped(E, TypedCorpus.plan(), XmlSource.bytes(TypedCorpus.feedBytes()), TypedCorpus.schema(), sink,
                PipelineOptions.staged(), t);
        assertTrue(ref.committed() && pq.committed());
        assertTrue(sink.scratchHighWater() > 0, "the adapter reserved conversion buffers");
        // the reference run's high-water also holds the reference sink's own encoder scratch (reserved since)
        long builder = ref.memoryHighWater() - io.github.xmlith.pipeline.typed.TypedDigest.SCRATCH_BYTES;
        assertTrue(pq.memoryHighWater() >= builder + sink.scratchHighWater(), "G-1: the run's memoryHighWater ("
                + pq.memoryHighWater() + ") should include the adapter's accounted buffers (" + sink.scratchHighWater()
                + ") on top of the builder's (" + builder + "); the sink SPI has no access to the run's BatchMemory");
    }
}
