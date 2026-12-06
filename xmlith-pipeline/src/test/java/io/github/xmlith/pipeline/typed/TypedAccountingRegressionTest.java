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
package io.github.xmlith.pipeline.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.pipeline.internal.Checkpoint;
import io.github.xmlith.pipeline.internal.TypedRecordSink;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/**
 * Regression tests: committed rows exclude conversion rejections, and every digest buffer is accounted.
 */
class TypedAccountingRegressionTest {
    static final XmlEngine E = XmlEngine.secure();

    /** A record rejected by typed conversion must not be counted as a committed row anywhere. */
    @Test
    void committedRowsExcludeConversionRejections(@TempDir Path dir) throws Exception {
        Path in = dir.resolve("in.xml");
        Files.writeString(in, "<r><i><x>1</x></i><i><x>999</x></i><i><x>2</x></i></r>");
        TransformPlan p = Transform.records("/r/i", Namespaces.none()).field("x", "x", FieldType.DECIMAL).toSink();
        BatchSchema s = TypedMapping.of(p).decimal("x", 2, 0).build();
        Path out = dir.resolve("out");
        BatchReport r = Pipeline.runTypedBatches(E, p, XmlSource.path(in), s, ReferenceTypedSink.batches(out), PipelineOptions.staged(),
                BatchOptions.of(2, BatchOptions.sidecar(out)), TypedOptions.defaults().rejectingRecords());
        assertTrue(r.complete(), String.valueOf(r.failure()));
        long actualRows;
        try (Stream<Path> parts = Files.list(out)) {
            actualRows = parts.filter(f -> f.getFileName().toString().endsWith(".typed")).mapToLong(f -> {
                try {
                    return Files.readAllLines(f).size();
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).sum();
        }
        Matcher m = Pattern.compile("\"records\":(\\d+)").matcher(Files.readString(out.resolve("_MANIFEST.json")));
        assertTrue(m.find(), "manifest records field");
        long ckRecords = Checkpoint.read(BatchOptions.sidecar(out)).getLong("committedRecords");
        System.out.println("observed: status=" + r.status() + " recordsSeen=" + r.recordsSeen() + " emitted=" + r.emitted() + " rejected="
                + r.rejected() + " typed.rows=" + r.typed().rows() + " typed.rejected=" + r.typed().rejected() + " committedRecords="
                + r.committedRecords() + " checkpoint.committedRecords=" + ckRecords + " manifest.records=" + m.group(1) + " actualRows="
                + actualRows);
        assertEquals(2, actualRows, "rows in the published parts");
        assertEquals(3, r.recordsSeen(), "input records examined");
        assertEquals(3, r.emitted(), "transform output candidates");
        assertEquals(2, r.typed().rows(), "typed rows");
        assertEquals(1, r.typed().rejected(), "conversion-rejected records");
        assertEquals(actualRows, r.committedRecords(), "BatchReport.committedRecords must count committed rows");
        assertEquals(actualRows, ckRecords, "checkpoint committedRecords");
        assertEquals(actualRows, Long.parseLong(m.group(1)), "manifest records");
        assertEquals(1, r.rejected(), "the outer report counts every rejected record (typed().rejected() is the conversion subset)");
        assertEquals(r.emitted(), r.committedRecords() + r.typed().rejected(), "emitted = committed rows + conversion rejections");
    }

    /**
     * Every Xmlith-owned buffer that holds a typed row's canonical encoding (the engine's digest and the reference
     * sink's encoder) must be reserved in the run's BatchMemory: the bytes they hold may not exceed what the run accounted
     * beyond the column buffers. The canonical digest itself is unchanged.
     */
    @Test
    void digestBuffersAreAccounted(@TempDir Path dir) throws Exception {
        int len = 200_000;
        String v = "a".repeat(len);
        byte[] xml = ("<r><i><s>" + v + "</s></i></r>").getBytes(StandardCharsets.US_ASCII);
        TransformPlan p = Transform.records("/r/i", Namespaces.none()).field("s", "s", FieldType.STRING).toSink();
        BatchSchema s = TypedMapping.of(p).build();
        TypedOptions t = TypedOptions.defaults().withChunk(1, 1048576).withMaxMemoryBytes(300000).withDigest(true);
        Path target = dir.resolve("o.typed");
        ReferenceTypedSink sink = ReferenceTypedSink.file(target);
        try (TypedRecordSink a = new TypedRecordSink(s, sink, t, true, PipelineOptions.staged().maxOutputBytes())) {
            TransformReport r = Pipeline.run(E, p, XmlSource.bytes(xml), OutputTarget.sink(a), PipelineOptions.staged());
            assertTrue(r.committed(), String.valueOf(r.failure()));
            String line = "V" + "61".repeat(len) + "\n";
            assertEquals(line.length(), a.logicalBytes(), "canonical logical bytes unchanged");
            assertEquals(sha(line), a.sha256(), "canonical digest unchanged");
            assertEquals(line, Files.readString(target), "reference file content unchanged");
            long columnBuffers = 200_284; // the column buffers' reservation (baseline memoryHighWater)
            long held = bufferBytes(field(a, "digest")) + bufferBytes(field(sink, "encoder"));
            long accountedBeyondColumns = a.memoryHighWater() - columnBuffers;
            assertTrue(held <= accountedBeyondColumns, "digest/encoder buffers hold " + held + " bytes but only " + accountedBeyondColumns
                    + " bytes beyond the column buffers were reserved (high-water " + a.memoryHighWater() + ", limit 300000)");
        }
    }

    static Object field(Object o, String name) throws ReflectiveOperationException {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    /** Total length of the byte arrays a digest/encoder holds. */
    static long bufferBytes(Object digest) throws ReflectiveOperationException {
        long n = 0;
        for (Field f : TypedDigest.class.getDeclaredFields()) {
            if (f.getType() == byte[].class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                byte[] b = (byte[]) f.get(digest);
                n += b == null ? 0 : b.length;
            }
        }
        return n;
    }

    static String sha(String s) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII)));
    }
}
