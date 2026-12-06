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
package io.github.xmlith.testkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Command line: {@code generate} writes the frozen corpus to testdata/generated/&lt;version&gt;
 * and the manifest to testdata/manifests; {@code verify} re-hashes generated files against the
 * committed manifest.
 */
public final class CorpusTool {
    private CorpusTool() {
    }

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "generate";
        switch (cmd) {
            case "generate" -> generate(args.length > 1 && args[1].equals("--write-manifest"));
            case "verify" -> verify();
            default -> {
                System.err.println("usage: CorpusTool generate [--write-manifest] | verify");
                System.exit(2);
            }
        }
    }

    static void generate(boolean writeManifest) throws IOException {
        Path dir = Corpus.generatedDir();
        Files.createDirectories(dir);
        List<Corpus.Entry> entries = new ArrayList<>();
        for (Corpus.Def d : Corpus.VALID) {
            long t0 = System.nanoTime();
            FixtureGenerator.Generated g = FixtureGenerator.generate(d.shape(), d.seed(), d.targetBytes(), dir.resolve(d.fileName()));
            entries.add(new Corpus.Entry(d.id(), d.fileName(), d.shape().name(), d.seed(), d.targetBytes(), g.bytes(), g.sha256(),
                    g.elements(), g.attributes(), g.records(), g.canonicalDigest(), null));
            System.out.printf("%-26s %,13d bytes  sha256=%s  %d ms%n", d.id(), g.bytes(), g.sha256(), (System.nanoTime() - t0) / 1_000_000);
        }
        for (Corpus.InvalidDef d : Corpus.INVALID) {
            byte[] b = Corpus.invalidBytes(d);
            Files.write(dir.resolve(d.fileName()), b);
            String sha = sha256(b);
            entries.add(new Corpus.Entry(d.id(), d.fileName(), "C10_INVALID", Corpus.INVALID_BASE.seed(), Corpus.INVALID_BASE.targetBytes(),
                    b.length, sha, -1, -1, -1, null, d.expectedCategory()));
            System.out.printf("%-26s %,13d bytes  sha256=%s%n", d.id(), b.length, sha);
        }
        String json = Corpus.manifestJson(entries, "CorpusTool generate");
        Path manifest = Corpus.manifestPath();
        if (writeManifest) {
            Files.createDirectories(manifest.getParent());
            Files.writeString(manifest, json);
            System.out.println("manifest written: " + manifest);
        } else if (Files.exists(manifest)) {
            Map<String, Corpus.Entry> frozen = Corpus.readManifest(manifest);
            int bad = 0;
            for (Corpus.Entry e : entries) {
                Corpus.Entry f = frozen.get(e.id());
                if (f == null || !f.sha256().equals(e.sha256())) {
                    System.out.println("MISMATCH vs frozen manifest: " + e.id());
                    bad++;
                }
            }
            if (bad > 0) {
                throw new IllegalStateException(bad + " fixtures differ from the frozen manifest");
            }
            System.out.println("all fixtures match frozen manifest " + manifest);
        } else {
            System.out.println("no manifest present; rerun with --write-manifest to freeze");
        }
    }

    static void verify() throws Exception {
        Map<String, Corpus.Entry> frozen = Corpus.readManifest(Corpus.manifestPath());
        int bad = 0;
        for (Corpus.Entry e : frozen.values()) {
            Path f = Corpus.generatedDir().resolve(e.file());
            if (!Files.exists(f)) {
                System.out.println("MISSING " + e.id());
                bad++;
                continue;
            }
            String sha = sha256(f);
            boolean ok = sha.equals(e.sha256());
            System.out.printf("%-26s %s%n", e.id(), ok ? "OK" : "SHA MISMATCH");
            if (!ok) {
                bad++;
            }
        }
        if (bad > 0) {
            System.exit(1);
        }
    }

    public static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[1 << 20];
        try (var in = Files.newInputStream(p)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
