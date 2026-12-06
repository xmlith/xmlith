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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.internal.Utf8XmlWriter;

/**
 * Behaviour pin for writer optimizations: 4,000 random API sequences - every option, encoding and output
 * limit, valid and invalid names, namespaces, prefixes, attributes (duplicates included), text with specials, non-ASCII,
 * supplementary and invalid characters, char[] text, simple-element fast paths, CDATA, comments, PIs - are written and
 * the exact bytes plus the outcome (completion, or error code and bytes delivered) are digested per block of 100 seeds.
 * The golden digests were recorded with the writer; an optimization must reproduce them exactly.
 * Record: {@code -Dxmlith.writerGolden.record=<path>}.
 */
class WriterGoldenTest {
    static final XmlEngine E = XmlEngine.secure();
    static final int SEEDS = 4_000;
    static final int BLOCK = 100;
    static final String[] URIS = {"", "", "urn:a", "urn:b", "urn:a", "http://www.w3.org/XML/1998/namespace", "urn:é😀"};
    static final String[] PREFIXES = {"", "", "", "p", "q", "a", "xml"};
    static final String[] NAMES = {"r", "item", "Id", "a", "b", "c", "x.y-z", "élément", "中", "n1", "Amount", "_u"};
    static final String[] BAD_NAMES = {"1a", "a b", "", "a:b", "-x", "ª"};
    static final String TEXT = "abcXYZ019 <>&\"'\t\r\n]\u007f\u0080é߿ࠀ中￯😀";

    static String text(Random r, boolean allowInvalid) {
        StringBuilder b = new StringBuilder();
        int n = r.nextInt(r.nextInt(8) == 0 ? 400 : 30);
        for (int i = 0; i < n; i++) {
            b.appendCodePoint(TEXT.codePointAt(TEXT.offsetByCodePoints(0, r.nextInt(TEXT.codePointCount(0, TEXT.length())))));
        }
        if (allowInvalid && !clean && r.nextInt(40) == 0) {
            String[] bad = {"\u0000", "\uD800", "\uDC00", "￾", "\u0001"};
            b.insert(r.nextInt(b.length() + 1), bad[r.nextInt(bad.length)]);
        }
        if (r.nextInt(10) == 0) {
            b.append("]]>--?>");
        }
        return b.toString();
    }

    static boolean clean; // even seeds: no injected invalid input, no output limit (long successful documents)

    static String name(Random r) {
        return !clean && r.nextInt(60) == 0 ? BAD_NAMES[r.nextInt(BAD_NAMES.length)] : NAMES[r.nextInt(NAMES.length)];
    }

    /** One random document; returns the bytes delivered and the outcome. */
    static String run(long seed, ByteArrayOutputStream out) {
        Random r = new Random(seed);
        clean = seed % 2 == 0;
        String[] enc = {"UTF-8", "UTF-8", "UTF-8", "UTF-16", "UTF-16BE", "UTF-16LE"};
        long[] limits = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 1, 17, 64, 200, 1000, 4096};
        XmlWriterOptions o = XmlWriterOptions.defaults().withRepairNamespaces(r.nextBoolean()).withSelfClosingEmpty(r.nextBoolean())
                .withSplitCData(r.nextBoolean()).withEncoding(enc[r.nextInt(enc.length)]).withMaxOutputBytes(clean ? Long.MAX_VALUE : limits[r.nextInt(limits.length)]);
        XmlWriter w = E.newWriter(out, o, false);
        int depth = 0;
        StringBuilder log = new StringBuilder();
        try {
            if (r.nextInt(3) == 0) {
                w.writeXmlDeclaration();
            }
            if (r.nextInt(4) == 0) {
                w.writeComment(r.nextInt(5) == 0 ? "a--b" : "c " + r.nextInt(9));
            }
            int ops = 5 + r.nextInt(r.nextInt(clean ? 2 : 6) == 0 ? 400 : 60);
            for (int i = 0; i < ops; i++) {
                int k = r.nextInt(100);
                if (depth == 0 && i > 0 && (clean || r.nextInt(3) != 0)) {
                    break;
                }
                if (k < 22 || depth == 0) {
                    int u = r.nextInt(URIS.length);
                    String prefix = PREFIXES[r.nextInt(PREFIXES.length)];
                    if (r.nextBoolean()) {
                        w.writeStartElement(name(r));
                    } else {
                        w.writeStartElement(URIS[u], name(r), prefix);
                        if (!o.repairNamespaces() && !URIS[u].isEmpty() && !prefix.equals("xml") && (clean || r.nextInt(6) != 0)) {
                            w.writeNamespace(prefix, URIS[u]); // mostly well-formed in the non-repairing mode
                        }
                    }
                    depth++;
                    int decls = !clean && r.nextInt(4) == 0 ? 1 + r.nextInt(2) : 0;
                    for (int d = 0; d < decls; d++) {
                        if (r.nextInt(3) == 0) {
                            w.writeNamespace(PREFIXES[r.nextInt(PREFIXES.length)], URIS[r.nextInt(URIS.length)]);
                        }
                    }
                    int atts = r.nextInt(5) == 0 ? r.nextInt(12) : r.nextInt(3);
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (int a = 0; a < atts; a++) {
                        if (clean) {
                            String an = NAMES[r.nextInt(NAMES.length)];
                            if (seen.add(an)) {
                                w.writeAttribute(an, text(r, true));
                            }
                            continue;
                        }
                        if (r.nextBoolean()) {
                            w.writeAttribute(name(r), text(r, true));
                        } else {
                            int au = r.nextInt(URIS.length);
                            w.writeAttribute(URIS[au], name(r), URIS[au].isEmpty() ? "" : PREFIXES[r.nextInt(PREFIXES.length)], text(r, true));
                        }
                    }
                } else if (k < 40) {
                    w.writeText(text(r, true));
                } else if (k < 48) {
                    char[] c = ("##" + text(r, true) + "##").toCharArray();
                    int off = r.nextInt(3);
                    w.writeText(c, off, Math.max(0, c.length - off - r.nextInt(3)));
                } else if (k < 62 && w instanceof Utf8XmlWriter u) {
                    String t = text(r, true);
                    boolean done = r.nextBoolean() ? u.writeSimpleElement(URIS[r.nextInt(3)], name(r), t)
                            : u.writeSimpleElement(URIS[r.nextInt(3)], name(r), t.toCharArray(), 0, t.length());
                    log.append(done ? 'S' : 's');
                } else if (k < 67) {
                    w.writeCData(text(r, true));
                } else if (k < 71) {
                    w.writeComment(!clean && r.nextInt(6) == 0 ? "x--" : text(r, false).replace("-", ""));
                } else if (k < 74) {
                    w.writeProcessingInstruction(!clean && r.nextInt(15) == 0 ? "xml" : name(r), !clean && r.nextInt(8) == 0 ? "a?>b" : "d " + i);
                } else if (k < 95) {
                    w.writeEndElement();
                    depth--;
                } else if (k < 97) {
                    w.flush();
                } else {
                    w.writeEndDocument();
                    depth = 0;
                    break;
                }
            }
            if (r.nextInt(4) != 0) {
                w.writeEndDocument();
            }
            w.close();
            return "OK " + log;
        } catch (XmlException e) {
            return "ERR " + e.code() + " " + log;
        } catch (IllegalStateException | IllegalArgumentException e) {
            return "STATE " + e.getClass().getSimpleName() + " " + log;
        } finally {
            try {
                w.close();
            } catch (RuntimeException ignored) {
                // closing a failed writer
            }
        }
    }

    static final java.util.Map<String, Integer> OUTCOMES = new java.util.TreeMap<>();
    static long totalBytes;

    static List<String> blocks() throws Exception {
        List<String> out = new ArrayList<>();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (long seed = 0; seed < SEEDS; seed++) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            String outcome = run(seed, b);
            OUTCOMES.merge(outcome.split(" ")[0] + (outcome.startsWith("ERR") ? " " + outcome.split(" ")[1] : ""), 1, Integer::sum);
            totalBytes += b.size();
            md.update(b.toByteArray());
            md.update(("|" + outcome + "|" + b.size() + "\n").getBytes(StandardCharsets.UTF_8));
            if ((seed + 1) % BLOCK == 0) {
                out.add((seed + 1 - BLOCK) + " " + HexFormat.of().formatHex(md.digest()));
            }
        }
        return out;
    }

    @Test
    void writerOutputAndOutcomesEqualTheRecordedGolden() throws Exception {
        List<String> now = blocks();
        System.out.println("writer golden outcomes " + OUTCOMES + ", bytes " + totalBytes);
        // the generator must exercise completions and every class of failure (not a vacuous pin)
        assertEquals(true, OUTCOMES.getOrDefault("OK", 0) > SEEDS / 4, OUTCOMES::toString);
        for (String code : new String[] {"ERR WRITER_INVALID_NAME", "ERR WRITER_INVALID_CHARACTER", "ERR WRITER_NAMESPACE",
                "ERR WRITER_DUPLICATE_ATTRIBUTE", "ERR OUTPUT_SIZE_LIMIT", "ERR WRITER_STATE", "ERR WRITER_INVALID_CONTENT"}) {
            assertEquals(true, OUTCOMES.getOrDefault(code, 0) > 10, () -> code + " " + OUTCOMES);
        }
        String record = System.getProperty("xmlith.writerGolden.record");
        if (record != null) {
            Files.write(Path.of(record), now);
            return;
        }
        List<String> golden;
        try (InputStream in = getClass().getResourceAsStream("/writer-golden-v1.txt")) {
            if (in == null) {
                throw new IOException("missing writer-golden-v1.txt");
            }
            golden = List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n"));
        }
        for (int i = 0; i < golden.size(); i++) {
            assertEquals(golden.get(i), now.get(i), "writer behaviour changed in seed block " + golden.get(i).split(" ")[0]);
        }
        assertEquals(golden.size(), now.size());
    }
}
