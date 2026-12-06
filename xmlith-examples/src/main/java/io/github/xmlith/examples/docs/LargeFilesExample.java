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
package io.github.xmlith.examples.docs;

import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import io.github.xmlith.GzipLimits;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;

/** Documentation example: a large gzip feed streamed record by record and published once (STAGED). */
public final class LargeFilesExample {
    private LargeFilesExample() {
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static long lines(Path p) throws Exception {
        try (Stream<String> s = Files.lines(p)) {
            return s.count();
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("xmlith-docs-large");
        Path feed = dir.resolve("feed.xml.gz");
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(feed)); Writer w = new OutputStreamWriter(o, StandardCharsets.UTF_8)) {
            w.write("<feed>");
            for (int i = 0; i < 50_000; i++) {
                w.write("<r id='" + i + "'><v>value " + i + "</v></r>");
            }
            w.write("</feed>");
        }
        // tag::after[]
        XmlEngine engine = XmlEngine.secure();
        TransformPlan plan = Transform.records("/feed/r", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("v", "v", FieldType.STRING)
                .toNdjson();
        Path output = dir.resolve("feed.ndjson");
        TransformReport report = Pipeline.run(engine, plan,
                XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()), // bounded size and expansion ratio
                OutputTarget.path(output),                                          // staged beside the target
                PipelineOptions.staged());                                          // published once, after success
        if (!report.committed()) {
            throw report.failure();                                                 // output.ndjson does not exist
        }
        // end::after[]
        check(report.emitted() == 50_000 && lines(output) == 50_000, "50,000 lines");

        // tag::no-clobber[]
        try {
            Pipeline.run(engine, plan, XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()),
                    OutputTarget.path(output), PipelineOptions.staged());
        } catch (XmlException e) {
            // e.code() == XmlErrorCode.OUTPUT_EXISTS: refused before any input is read;
            // OutputTarget.path(output).replaceExisting() opts in to an atomic replacement
        }
        // end::no-clobber[]
        XmlErrorCode code = null;
        try {
            Pipeline.run(engine, plan, XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()), OutputTarget.path(output),
                    PipelineOptions.staged());
        } catch (XmlException e) {
            code = e.code();
        }
        check(code == XmlErrorCode.OUTPUT_EXISTS, "no-clobber: " + code);
        TransformReport replaced = Pipeline.run(engine, plan, XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()),
                OutputTarget.path(output).replaceExisting(), PipelineOptions.staged());
        check(replaced.committed() && lines(output) == 50_000, "replaced atomically");

        // tag::limits[]
        XmlEngine largeFeeds = XmlEngine.builder()
                .limits(XmlLimits.largeFeed())   // much larger input, output and working-memory bounds
                .build();
        // end::limits[]
        TransformReport big = Pipeline.run(largeFeeds, plan, XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()),
                OutputTarget.path(dir.resolve("feed2.ndjson")), PipelineOptions.staged());
        check(big.committed() && big.emitted() == 50_000, "large-feed limits");
        System.out.println("LargeFilesExample OK");
    }
}
