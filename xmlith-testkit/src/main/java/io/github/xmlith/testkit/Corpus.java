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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.testkit.FixtureGenerator.Shape;

/**
 * The frozen benchmark/correctness corpus (docs/performance/methodology.md). Changing any
 * entry requires a new corpus version and ADR (No rewriting historical baselines).
 */
public final class Corpus {
    public static final String VERSION = "m0-v1";
    private static final long KIB = 1024;
    private static final long MIB = 1024 * KIB;

    /** Valid fixture definition. */
    public record Def(String id, Shape shape, long seed, long targetBytes) {
        public String fileName() {
            return id + ".xml";
        }
    }

    /** Deliberately malformed fixture derived from a valid base. */
    public record InvalidDef(String id, String mutation, String expectedCategory) {
        public String fileName() {
            return id + ".xml";
        }
    }

    public static final List<Def> VALID = List.of(
            new Def("C01-1K", Shape.C01_MESSAGE, 101, KIB),
            new Def("C01-10K", Shape.C01_MESSAGE, 102, 10 * KIB),
            new Def("C02-100K", Shape.C02_MIXED, 201, 100 * KIB),
            new Def("C02-1M", Shape.C02_MIXED, 202, MIB),
            new Def("C03-1M", Shape.C03_RECORDS, 301, MIB),
            new Def("C03-10M", Shape.C03_RECORDS, 302, 10 * MIB),
            new Def("C03-100M", Shape.C03_RECORDS, 303, 100 * MIB),
            new Def("C04-100M", Shape.C04_ATTRIBUTES, 401, 100 * MIB),
            new Def("C05-100M", Shape.C05_NAMESPACES, 501, 100 * MIB),
            new Def("C06-100M", Shape.C06_UNICODE_MIXED, 601, 100 * MIB));

    /** Base for invalid fixtures: C03 records, seed 1001, 100 KiB. */
    public static final Def INVALID_BASE = new Def("C10-base", Shape.C03_RECORDS, 1001, 100 * KIB);

    public static final List<InvalidDef> INVALID = List.of(
            new InvalidDef("C10-begin-bad-utf8", "invalid UTF-8 sequence C3 28 inside the first Description text", "INVALID_ENCODING"),
            new InvalidDef("C10-middle-mismatched-end", "end tag t:Amount renamed to t:Amoumt in the middle record", "MALFORMED_XML"),
            new InvalidDef("C10-end-trailing-element", "second root element appended after the document element", "MALFORMED_XML"),
            new InvalidDef("C10-truncated", "document truncated at two thirds of its length", "MALFORMED_XML"));

    private Corpus() {
    }

    public static Def valid(String id) {
        return VALID.stream().filter(d -> d.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown fixture " + id));
    }

    /** Builds the bytes of an invalid fixture deterministically. */
    public static byte[] invalidBytes(InvalidDef def) {
        byte[] base = FixtureGenerator.generateBytes(INVALID_BASE.shape(), INVALID_BASE.seed(), INVALID_BASE.targetBytes());
        String s = new String(base, StandardCharsets.ISO_8859_1); // byte-preserving view
        switch (def.id()) {
            case "C10-begin-bad-utf8" -> {
                int p = s.indexOf("<t:Description>") + "<t:Description>".length();
                byte[] out = new byte[base.length + 2];
                System.arraycopy(base, 0, out, 0, p);
                out[p] = (byte) 0xC3;
                out[p + 1] = (byte) 0x28;
                System.arraycopy(base, p, out, p + 2, base.length - p);
                return out;
            }
            case "C10-middle-mismatched-end" -> {
                int p = s.indexOf("</t:Amount>", base.length / 2);
                byte[] out = base.clone();
                byte[] repl = "</t:Amoumt>".getBytes(StandardCharsets.US_ASCII);
                System.arraycopy(repl, 0, out, p, repl.length);
                return out;
            }
            case "C10-end-trailing-element" -> {
                byte[] tail = "<t:Extra xmlns:t=\"urn:example:tx\"/>\n".getBytes(StandardCharsets.US_ASCII);
                byte[] out = new byte[base.length + tail.length];
                System.arraycopy(base, 0, out, 0, base.length);
                System.arraycopy(tail, 0, out, base.length, tail.length);
                return out;
            }
            case "C10-truncated" -> {
                byte[] out = new byte[base.length * 2 / 3];
                System.arraycopy(base, 0, out, 0, out.length);
                return out;
            }
            default -> throw new IllegalArgumentException(def.id());
        }
    }


    public record Entry(String id, String file, String shape, long seed, long targetBytes, long bytes, String sha256,
                        long elements, long attributes, long records, String canonicalDigest, String expectedCategory) {
    }

    public static String manifestJson(List<Entry> entries, String createdBy) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"corpusVersion\": ").append(MiniJson.quote(VERSION))
                .append(",\n  \"generatorVersion\": ").append(MiniJson.quote(FixtureGenerator.GENERATOR_VERSION))
                .append(",\n  \"digestContract\": \"canonical-event-digest-v1/FULL\"")
                .append(",\n  \"createdBy\": ").append(MiniJson.quote(createdBy))
                .append(",\n  \"fixtures\": [\n");
        for (int k = 0; k < entries.size(); k++) {
            Entry e = entries.get(k);
            sb.append("    {\"id\": ").append(MiniJson.quote(e.id()))
                    .append(", \"file\": ").append(MiniJson.quote(e.file()))
                    .append(", \"shape\": ").append(MiniJson.quote(e.shape()))
                    .append(", \"seed\": ").append(e.seed())
                    .append(", \"targetBytes\": ").append(e.targetBytes())
                    .append(", \"bytes\": ").append(e.bytes())
                    .append(", \"sha256\": ").append(MiniJson.quote(e.sha256()))
                    .append(", \"elements\": ").append(e.elements())
                    .append(", \"attributes\": ").append(e.attributes())
                    .append(", \"records\": ").append(e.records())
                    .append(", \"canonicalDigest\": ").append(MiniJson.quote(e.canonicalDigest()))
                    .append(", \"expectedCategory\": ").append(MiniJson.quote(e.expectedCategory()))
                    .append('}').append(k + 1 < entries.size() ? ",\n" : "\n");
        }
        return sb.append("  ]\n}\n").toString();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Entry> readManifest(Path manifest) throws IOException {
        Map<String, Object> root = (Map<String, Object>) MiniJson.parse(Files.readString(manifest));
        if (!VERSION.equals(root.get("corpusVersion"))) {
            throw new IllegalStateException("manifest corpus version " + root.get("corpusVersion") + " != " + VERSION);
        }
        Map<String, Entry> out = new LinkedHashMap<>();
        for (Object o : (List<Object>) root.get("fixtures")) {
            Map<String, Object> m = (Map<String, Object>) o;
            Entry e = new Entry((String) m.get("id"), (String) m.get("file"), (String) m.get("shape"),
                    (Long) m.get("seed"), (Long) m.get("targetBytes"), (Long) m.get("bytes"), (String) m.get("sha256"),
                    (Long) m.get("elements"), (Long) m.get("attributes"), (Long) m.get("records"),
                    (String) m.get("canonicalDigest"), (String) m.get("expectedCategory"));
            out.put(e.id(), e);
        }
        return out;
    }

    /** Locates the repository root (directory containing testdata/manifests) from the cwd upwards. */
    public static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        String prop = System.getProperty("xmlith.repoRoot");
        if (prop != null) {
            return Path.of(prop).toAbsolutePath();
        }
        while (p != null) {
            if (Files.isDirectory(p.resolve("testdata/manifests"))) {
                return p;
            }
            p = p.getParent();
        }
        throw new IllegalStateException("repository root not found (set -Dxmlith.repoRoot)");
    }

    public static Path manifestPath() {
        return repoRoot().resolve("testdata/manifests/" + VERSION + ".json");
    }

    public static Path generatedDir() {
        return repoRoot().resolve("testdata/generated/" + VERSION);
    }

    static List<Entry> newList() {
        return new ArrayList<>();
    }
}
