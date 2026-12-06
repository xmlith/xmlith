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

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;

/** The C10 generator is deterministic (manifest checksum) and every record maps with the corpus mapping. */
class TypedFeedTest {
    @Test
    void c10IsDeterministicAndMapsCompletely(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("c10-10k.xml");
        String sha = TypedFeedGenerator.generate(f, 10_000);
        assertEquals(manifest("C10-10K"), sha, "generator v1 output changed: P10-v1 requires a new dataset version");
        TypedReport r = Pipeline.runTyped(XmlEngine.secure(), TypedCorpus.plan(), XmlSource.path(f), TypedCorpus.schema(),
                ReferenceTypedSink.file(dir.resolve("out")), PipelineOptions.staged(), TypedOptions.defaults());
        assertTrue(r.committed(), String.valueOf(r.transform().failure()));
        assertEquals(10_000, r.rows());
        assertEquals(0, r.rejected());
    }

    static String manifest(String name) throws Exception {
        Path m = Path.of(System.getProperty("user.dir")).getParent().resolve("testdata/manifests/c10-v1.sha256");
        for (String l : Files.readAllLines(m)) {
            if (l.endsWith("  " + name)) {
                return l.substring(0, 64);
            }
        }
        throw new IllegalStateException(name + " not in " + m);
    }
}
