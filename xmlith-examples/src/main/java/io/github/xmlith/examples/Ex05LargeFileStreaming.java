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
package io.github.xmlith.examples;

import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import io.github.xmlith.GzipLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;

/**
 * Large-file streaming: a gzip-compressed feed is decompressed with bounded ratio/size limits, streamed record by record
 * (constant memory) and published to a file only after the whole document parsed (STAGED, no-clobber).
 */
public final class Ex05LargeFileStreaming {
    public static String run(Path dir) throws Exception {
        Path gz = dir.resolve("feed.xml.gz");
        int n = 50_000;
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(gz)); Writer w = new java.io.OutputStreamWriter(o, StandardCharsets.UTF_8)) {
            w.write("<feed>");
            for (int i = 0; i < n; i++) {
                w.write("<r id='" + i + "'><v>value " + i + "</v></r>");
            }
            w.write("</feed>");
        }
        Path out = dir.resolve("feed.ndjson");
        TransformReport r = Pipeline.run(XmlEngine.secure(), Transform.records("/feed/r", Namespaces.none()).required("id", "@id", FieldType.LONG)
                .field("v", "v", FieldType.STRING).toNdjson(), XmlSource.gzip(XmlSource.path(gz), GzipLimits.secureDefaults()), OutputTarget.path(out),
                PipelineOptions.staged());
        long lines;
        try (var s = Files.lines(out)) {
            lines = s.count();
        }
        return "committed=" + r.committed() + " records=" + r.emitted() + " lines=" + lines;
    }

    public static void main(String[] args) throws Exception {
        System.out.println(run(Files.createTempDirectory("xmlith-ex05")));
    }
}
