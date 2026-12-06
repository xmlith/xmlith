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
package io.github.xmlith.bench;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import io.github.xmlith.testkit.Corpus;
import io.github.xmlith.testkit.CorpusTool;

/** Loads frozen corpus fixtures (outside timed sections) and verifies their SHA-256. */
public final class Fixtures {
    private static Map<String, Corpus.Entry> manifest;

    private Fixtures() {
    }

    public static synchronized Map<String, Corpus.Entry> manifest() {
        if (manifest == null) {
            try {
                manifest = Corpus.readManifest(Corpus.manifestPath());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return manifest;
    }

    public static Corpus.Entry entry(String id) {
        Corpus.Entry e = manifest().get(id);
        if (e == null) {
            throw new IllegalArgumentException("fixture not in manifest: " + id);
        }
        return e;
    }

    public static Path path(String id) {
        return Corpus.generatedDir().resolve(entry(id).file());
    }

    /** Generates the fixture deterministically if absent (fresh checkout). */
    public static synchronized void ensure(String id) {
        Path p = path(id);
        if (Files.exists(p)) {
            return;
        }
        try {
            Files.createDirectories(p.getParent());
            Corpus.Def valid = Corpus.VALID.stream().filter(d -> d.id().equals(id)).findFirst().orElse(null);
            if (valid != null) {
                io.github.xmlith.testkit.FixtureGenerator.generate(valid.shape(), valid.seed(), valid.targetBytes(), p);
            } else {
                Corpus.InvalidDef inv = Corpus.INVALID.stream().filter(d -> d.id().equals(id)).findFirst().orElseThrow();
                Files.write(p, Corpus.invalidBytes(inv));
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Reads the fixture (generating it if absent) and checks it against the frozen manifest hash. */
    public static byte[] load(String id) {
        Corpus.Entry e = entry(id);
        ensure(id);
        try {
            byte[] b = Files.readAllBytes(path(id));
            String sha = CorpusTool.sha256(b);
            if (!sha.equals(e.sha256())) {
                throw new IllegalStateException("fixture " + id + " does not match frozen manifest (regenerate with CorpusTool)");
            }
            return b;
        } catch (IOException ex) {
            throw new UncheckedIOException("fixture missing; run tools/generate-fixtures.sh: " + id, ex);
        }
    }
}
