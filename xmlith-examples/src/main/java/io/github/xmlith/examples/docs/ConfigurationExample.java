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

import io.github.xmlith.GzipLimits;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.Publication;
import io.github.xmlith.transform.ParallelOptions;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

/**
 * Examples for the configuration, resource-limit and error-code reference pages. Every documented default that the
 * pages quote is checked here, so a changed default fails this program.
 */
public final class ConfigurationExample {
    private ConfigurationExample() {
    }

    public static void main(String[] args) throws Exception {
        checkDocumentedDefaults();

        // tag::limits[]
        XmlLimits limits = XmlLimits.secureDefaults().toBuilder()
                .maxDepth(64)                      // default 256
                .maxInputBytes(2L << 30)           // default 256 MiB; here 2 GiB
                .maxWorkingMemoryBytes(32L << 20)  // default 64 MiB
                .build();
        XmlEngine engine = XmlEngine.builder().limits(limits).build();  // immutable, share it
        // end::limits[]
        check(engine.limits().maxDepth() == 64, "custom depth limit");

        // tag::limit-error[]
        byte[] deep = ("<a>".repeat(65) + "</a>".repeat(65)).getBytes(StandardCharsets.UTF_8);
        try (XmlCursor cursor = engine.open(XmlSource.bytes(deep))) {
            while (cursor.next() != XmlEvent.END_DOCUMENT) {
                // consume events
            }
            throw new AssertionError("65 nested elements must exceed maxDepth 64");
        } catch (XmlException e) {
            // stable code, its category, and the configured limit that was exceeded
            check(e.code() == XmlErrorCode.DEPTH_LIMIT, "code " + e.code());
            check(e.category() == XmlErrorCategory.LIMIT_EXCEEDED, "category " + e.category());
            check(e.limit() == 64, "limit " + e.limit());
        }
        // end::limit-error[]

        // tag::gzip[]
        byte[] compressed = gzip("<orders><order id=\"1\"/></orders>");
        GzipLimits gzipLimits = GzipLimits.secureDefaults().withMaxExpansionRatio(100);
        int elements = 0;
        try (XmlCursor cursor = engine.open(XmlSource.gzip(XmlSource.bytes(compressed), gzipLimits))) {
            for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
                if (e == XmlEvent.START_ELEMENT) {
                    elements++;
                }
            }
        }
        // end::gzip[]
        check(elements == 2, "gzip elements " + elements);

        // tag::pipeline-options[]
        PipelineOptions options = PipelineOptions.staged()      // STAGED publication, sequential
                .withMaxOutputBytes(1L << 30)                    // default 4 GiB
                .parallel(ParallelOptions.workers(4));           // opt-in: 4 Xmlith-managed workers
        // end::pipeline-options[]
        check(options.publication() == Publication.STAGED, "publication");
        check(options.parallel().workers() == 4 && options.parallel().ordered(), "parallel options");

        System.out.println("ConfigurationExample OK");
    }

    /** The defaults quoted on the documentation pages. */
    private static void checkDocumentedDefaults() {
        XmlLimits d = XmlLimits.secureDefaults();
        check(d.maxInputBytes() == 256L << 20, "maxInputBytes");
        check(d.maxWorkingMemoryBytes() == 64L << 20, "maxWorkingMemoryBytes");
        check(d.maxDepth() == 256, "maxDepth");
        check(d.maxAttributes() == 1024, "maxAttributes");
        check(d.maxNameLength() == 1024, "maxNameLength");
        check(d.maxAttributeValueLength() == 1 << 20, "maxAttributeValueLength");
        check(d.maxTextLength() == 16 << 20, "maxTextLength");
        check(d.maxDistinctNames() == 65_536, "maxDistinctNames");
        check(d.maxOutputBytes() == 256L << 20, "maxOutputBytes");
        check(d.maxRecordBytes() == 16L << 20, "maxRecordBytes");
        XmlLimits large = XmlLimits.largeFeed();
        check(large.maxInputBytes() == 128L << 30 && large.maxWorkingMemoryBytes() == 256L << 20
                && large.maxOutputBytes() == 128L << 30 && large.maxDepth() == 256, "largeFeed");

        GzipLimits g = GzipLimits.secureDefaults();
        check(g.maxCompressedBytes() == 256L << 20 && g.maxDecompressedBytes() == 0 && g.maxExpansionRatio() == 200
                && g.maxMembers() == 1024 && g.maxHeaderFieldBytes() == 64 * 1024, "gzip defaults");

        PipelineOptions p = PipelineOptions.staged();
        check(p.maxStagedBytes() == 256L << 20 && p.maxOutputBytes() == 4L << 30 && p.maxSnapshotBytes() == 64L << 20
                && p.maxSourceSpoolBytes() == 1L << 30 && p.parallel().workers() == 1 && p.stagingDirectory() == null,
                "pipeline defaults");

        ParallelOptions w = ParallelOptions.workers(8);
        check(w.ordered() && w.batchRecords() == 256 && w.batchBytes() == 256 * 1024 && w.creditBytes() == 64L << 20
                && w.workerMemoryBytes() == 32L << 20 && w.executionBudgetBytes() == 1L << 30, "parallel defaults");
    }

    private static byte[] gzip(String xml) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError("check failed: " + what);
        }
    }
}
