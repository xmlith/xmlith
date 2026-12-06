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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.BatchOptions;
import io.github.xmlith.pipeline.BatchReport;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedCorpus;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;
import io.github.xmlith.transform.TransformPlan;

/** Shared helpers of the Parquet adapter tests. */
final class Support {
    static final XmlEngine E = XmlEngine.secure();

    private Support() {
    }

    static TypedReport staged(Path out, byte[] xml, ParquetOptions po, TypedOptions t) {
        return staged(TypedCorpus.plan(), TypedCorpus.schema(), out, xml, po, t);
    }

    static TypedReport staged(TransformPlan plan, BatchSchema s, Path out, byte[] xml, ParquetOptions po, TypedOptions t) {
        return Pipeline.runTyped(E, plan, XmlSource.bytes(xml), s, ParquetTypedSink.file(out, po), PipelineOptions.staged(), t);
    }

    static BatchReport batches(Path in, Path out, BatchSchema s, ParquetOptions po) {
        return batches(in, out, s, po, PipelineOptions.staged());
    }

    static BatchReport batches(Path in, Path out, BatchSchema s, ParquetOptions po, PipelineOptions o) {
        return Pipeline.runTypedBatches(E, TypedCorpus.plan(), XmlSource.path(in), s, ParquetTypedSink.batches(out, po), o,
                BatchOptions.of(2, BatchOptions.sidecar(out)), TypedOptions.defaults());
    }

    /** Hardwood readback of every part of a BATCH directory, in part order, as one text. */
    static String partsText(Path out) throws IOException {
        StringBuilder b = new StringBuilder();
        for (Path p : parts(out)) {
            for (String l : ParquetReadback.lines(p)) {
                b.append(l).append('\n');
            }
        }
        return b.toString();
    }

    static List<Path> parts(Path out) throws IOException {
        try (Stream<Path> s = Files.list(out)) {
            return s.filter(p -> p.getFileName().toString().matches("part-\\d{8}\\.parquet")).sorted().toList();
        }
    }

    /** Hidden staging leftovers in a directory. */
    static List<String> staging(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".staging")).toList();
        }
    }

    static String text(List<String> lines) {
        StringBuilder b = new StringBuilder();
        lines.forEach(l -> b.append(l).append('\n'));
        return b.toString();
    }

    static String sha(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    static List<String> lines(String text) {
        return new ArrayList<>(text.lines().toList());
    }

    /** Evidence: copies a produced file to {@code -Dxmlith.parquet.evidence=<dir>} when set (no effect otherwise). */
    static void keep(Path file, String name) throws IOException {
        String d = System.getProperty("xmlith.parquet.evidence");
        if (d != null) {
            Path dir = Path.of(d);
            Files.createDirectories(dir);
            Files.copy(file, dir.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
