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
package io.github.xmlith.bench.p10;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import io.github.xmlith.XmlSource;
import io.github.xmlith.parquet.P10DirectParquet;
import io.github.xmlith.parquet.ParquetOptions;
import io.github.xmlith.parquet.ParquetReadback;
import io.github.xmlith.parquet.ParquetTypedSink;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.typed.TypedOptions;
import io.github.xmlith.pipeline.typed.TypedReport;

/** P10 rows Q1/Q2 (Xmlith typed batches -> xmlith-parquet, UNCOMPRESSED/GZIP) and the direct baselines Q1B/Q2B. */
final class ParquetRows {
    private ParquetRows() {
    }

    static ParquetOptions options(ParquetOptions.Codec codec) {
        return ParquetOptions.defaults().withCodec(codec);
    }

    static Map<String, Object> xmlith(Path in, Path out, ParquetOptions.Codec codec) throws IOException {
        Files.createDirectories(out);
        Path f = out.resolve("q.parquet");
        try (ParquetTypedSink sink = ParquetTypedSink.file(f, options(codec))) {
            TypedReport r = Pipeline.runTyped(P10Run.E, P10Rows.plan(), XmlSource.path(in), P10Rows.schema(), sink, PipelineOptions.staged()
                    .withMaxOutputBytes(Long.MAX_VALUE), TypedOptions.defaults());
            if (!r.committed()) {
                throw new IllegalStateException(String.valueOf(r.transform().failure()));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", r.rows());
            m.put("outputBytes", Files.size(f));
            m.put("managedHighWater", r.memoryHighWater());
            m.put("scratchHighWater", sink.scratchHighWater());
            return m;
        }
    }

    static Map<String, Object> baseline(Path in, Path out, ParquetOptions.Codec codec) throws IOException {
        Files.createDirectories(out);
        Path f = out.resolve("q.parquet");
        long rows = P10DirectParquet.write(P10Run.E, P10Rows.plan(), P10Rows.schema(), options(codec), in, f);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows);
        m.put("outputBytes", Files.size(f));
        return m;
    }

    static String digest(Path out) throws IOException {
        return ParquetReadback.read(out.resolve("q.parquet"), l -> { }).typedSha256();
    }

    static P10Run.Row row(boolean xmlith, ParquetOptions.Codec codec) {
        return new P10Run.Row() {
            public Map<String, Object> run(Path in, Path out) throws Exception {
                return xmlith ? xmlith(in, out, codec) : baseline(in, out, codec);
            }

            public String digest(Path out) throws Exception {
                return ParquetRows.digest(out);
            }
        };
    }
}
