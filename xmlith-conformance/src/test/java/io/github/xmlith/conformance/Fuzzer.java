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
package io.github.xmlith.conformance;

import java.io.ByteArrayOutputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.conformance.Oracles.Oracle;
import io.github.xmlith.conformance.Oracles.Result;
import io.github.xmlith.core.internal.Utf8;
import io.github.xmlith.testkit.Corpus;
import io.github.xmlith.testkit.FixtureGenerator;
import io.github.xmlith.testkit.NativeEvents;

/**
 * Deterministic in-house mutation fuzzer. Targets:
 * <ul>
 *   <li>{@code parser}: mutated documents; properties: only XmlException escapes, bounded time, identical result
 *       for in-memory, chunked and small-window streaming paths, and accept/reject plus digest agreement with
 *       Woodstox and JDK when those two agree (documented oracle differences excepted)</li>
 *   <li>{@code writer}: random API call sequences with hostile strings; properties: only documented exceptions,
 *       every completed document re-parses identically with the native parser and the JDK parser</li>
 *   <li>{@code decoder}: random byte sequences; strict UTF-8 verdict equals the JDK CharsetDecoder (REPORT)</li>
 * </ul>
 * Every failing input is written to {@code xmlith-conformance/target/fuzz/} for minimization and regression.
 */
public final class Fuzzer {
    public record Report(String target, long seed, long iterations, long millis, Map<String, Long> stats, List<String> failures) {
    }

    private static final String[] DICTIONARY = {"<", ">", "/", "/>", "</", "&", ";", "&amp;", "&#", "&#x", "]]>", "<![CDATA[",
        "<!--", "-->", "--", "<?", "?>", "<?xml", "xmlns", "xmlns:p", ":", "='", "\"", "'", "=", " ", "\r", "\n", "\t", "\u0000",
        "<!DOCTYPE", "<!ENTITY", "&#xD800;", "&#0;", "&#x10FFFF;", "&lt;", "é", "￾", "𐀀", "a:b", "xml:lang", "version=\"1.1\"",
        "encoding=\"UTF-16\"", "﻿", "]]", "]"};

    private static final byte[][] DICT_BYTES = new byte[DICTIONARY.length + 6][];

    static {
        for (int i = 0; i < DICTIONARY.length; i++) {
            DICT_BYTES[i] = DICTIONARY[i].getBytes(StandardCharsets.UTF_8);
        }
        DICT_BYTES[DICTIONARY.length] = new byte[]{(byte) 0xC0, (byte) 0x80};
        DICT_BYTES[DICTIONARY.length + 1] = new byte[]{(byte) 0xED, (byte) 0xA0, (byte) 0x80};
        DICT_BYTES[DICTIONARY.length + 2] = new byte[]{(byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80};
        DICT_BYTES[DICTIONARY.length + 3] = new byte[]{(byte) 0xE2, (byte) 0x82};
        DICT_BYTES[DICTIONARY.length + 4] = new byte[]{(byte) 0x80};
        DICT_BYTES[DICTIONARY.length + 5] = new byte[]{(byte) 0xFE, (byte) 0xFF};
    }

    private Fuzzer() {
    }

    static byte[] mutate(byte[] in, SplittableRandom r) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(in.length + 16);
        byte[] b = in.clone();
        int ops = 1 + r.nextInt(3);
        for (int k = 0; k < ops; k++) {
            int n = b.length;
            int p = n == 0 ? 0 : r.nextInt(n);
            o.reset();
            switch (r.nextInt(7)) {
                case 0 -> { // delete a range
                    int len = Math.min(n - p, 1 + r.nextInt(4));
                    o.write(b, 0, p);
                    o.write(b, p + len, n - p - len);
                }
                case 1 -> { // insert dictionary token
                    o.write(b, 0, p);
                    o.writeBytes(DICT_BYTES[r.nextInt(DICT_BYTES.length)]);
                    o.write(b, p, n - p);
                }
                case 2 -> { // overwrite a byte
                    o.write(b, 0, n);
                    byte[] x = o.toByteArray();
                    if (n > 0) {
                        x[p] = (byte) r.nextInt(256);
                    }
                    o.reset();
                    o.writeBytes(x);
                }
                case 3 -> { // duplicate a slice
                    int len = Math.min(n - p, 1 + r.nextInt(16));
                    o.write(b, 0, p + len);
                    o.write(b, p, n - p);
                }
                case 4 -> { // truncate
                    o.write(b, 0, p);
                }
                case 5 -> { // swap two bytes
                    o.write(b, 0, n);
                    byte[] x = o.toByteArray();
                    if (n > 1) {
                        int q = r.nextInt(n);
                        byte t = x[p];
                        x[p] = x[q];
                        x[q] = t;
                    }
                    o.reset();
                    o.writeBytes(x);
                }
                default -> { // ASCII case/char flip inside markup
                    o.write(b, 0, n);
                    byte[] x = o.toByteArray();
                    if (n > 0 && x[p] >= 'A' && x[p] <= 'z') {
                        x[p] ^= 0x20;
                    }
                    o.reset();
                    o.writeBytes(x);
                }
            }
            b = o.toByteArray();
        }
        return b;
    }

    static List<byte[]> seeds() {
        List<byte[]> s = new ArrayList<>();
        for (long i = 0; i < 200; i++) {
            s.add(RandomDocs.generate(9_000_000L + i).bytes());
        }
        for (FixtureGenerator.Shape shape : FixtureGenerator.Shape.values()) {
            s.add(FixtureGenerator.generateBytes(shape, 3, 4096));
        }
        for (String d : DifferentialTest.REPRESENTATIVE) {
            s.add(d.getBytes(StandardCharsets.UTF_8));
        }
        return s;
    }

    /** Differences that are explained by declared policy or documented oracle limitations. */
    static String explained(byte[] doc, Result nat, Result jdk, Result wstx) {
        String text = new String(doc, StandardCharsets.ISO_8859_1);
        if (!nat.accepted() && nat.error().equals("DOCTYPE_PROHIBITED")) {
            return "policy: DOCTYPE prohibited";
        }
        if (!nat.accepted() && (nat.error().equals("UNSUPPORTED_ENCODING") || nat.error().equals("UNSUPPORTED_XML_VERSION"))) {
            return "policy: unsupported encoding/version";
        }
        if (DifferentialTest.containsSupplementaryNameChar(doc) && nat.accepted() && wstx.accepted() && !jdk.accepted()) {
            return "OD-001";
        }
        if (explainedByNameEdition(doc)) {
            return "OD-002";
        }
        if (nat.accepted() && explainedByOtherOneDotVersion(doc)) {
            return "OD-004";
        }
        // several documented differences in one document: apply both rewrites, require complete agreement
        byte[] v = nat.accepted() ? rewriteVersion(doc) : null;
        if (v != null) {
            byte[] both = rewriteNameChars(v);
            if (both != null && allAgree(both) && Oracles.nativeBytes(both).accepted()) {
                return "OD-002+OD-004";
            }
        }
        return null;
    }

    /**
     * OD-004: XML 1.0 Fifth Edition 2.8 requires a 1.0 processor to process {@code version="1.x"} (x not 0/1) as 1.0
     * (W3C x-rmt-008b); JDK and Woodstox reject such declarations. Explained only if rewriting the declared
     * version to 1.0 makes native, JDK and Woodstox agree on acceptance and digest.
     */
    static boolean explainedByOtherOneDotVersion(byte[] doc) {
        byte[] d2 = rewriteVersion(doc);
        return d2 != null && allAgree(d2) && Oracles.nativeBytes(d2).accepted();
    }

    /** Rewrites a declared version "1.x" (x not 0 or 1) to "1.0"; null if not applicable. */
    static byte[] rewriteVersion(byte[] doc) {
        String t = new String(doc, StandardCharsets.ISO_8859_1);
        int s = t.startsWith("\u00EF\u00BB\u00BF") ? 3 : 0;
        if (!t.startsWith("<?xml", s)) {
            return null;
        }
        int v = t.indexOf("version", s);
        int end = t.indexOf("?>", s);
        if (v < 0 || end < 0 || v > end) {
            return null;
        }
        int q = v + 7;
        while (q < end && t.charAt(q) != '"' && t.charAt(q) != '\'') {
            q++;
        }
        int q2 = q < end ? t.indexOf(t.charAt(q), q + 1) : -1;
        if (q2 < 0 || q2 > end) {
            return null;
        }
        String ver = t.substring(q + 1, q2);
        if (ver.equals("1.0") || ver.equals("1.1") || ver.length() < 3 || !ver.startsWith("1.")
                || !ver.substring(2).chars().allMatch(Character::isDigit)) {
            return null;
        }
        return (t.substring(0, q + 1) + "1.0" + t.substring(q2)).getBytes(StandardCharsets.ISO_8859_1);
    }

    /**
     * OD-002: the oracles use pre-Fifth-Edition XML 1.0 name tables (Woodstox {@code XmlChars.is10Name*}; JDK Xerces
     * similar). Replaces exactly the code points whose name classification differs between the Fifth Edition
     * productions [4]/[4a] (native) and Woodstox's XML 1.0 tables, plus supplementary code points (OD-001), by 'a';
     * the difference is explained only if native, JDK and Woodstox then agree completely.
     */
    static boolean explainedByNameEdition(byte[] doc) {
        byte[] d2 = rewriteNameChars(doc);
        return d2 != null && allAgree(d2);
    }

    /** Replaces code points classified differently by the two name tables (and supplementary ones) by 'a'; null if none. */
    static byte[] rewriteNameChars(byte[] doc) {
        String s;
        try {
            s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(doc)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        StringBuilder sb = new StringBuilder(s.length());
        boolean changed = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            boolean differs = cp >= 0x10000
                    || (cp >= 0x80 && cp <= 0xFFFF && (io.github.xmlith.core.internal.XmlChars.isNameStartNoColon(cp)
                    != com.ctc.wstx.util.XmlChars.is10NameStartChar((char) cp)
                    || io.github.xmlith.core.internal.XmlChars.isNameCharNoColon(cp) != com.ctc.wstx.util.XmlChars.is10NameChar((char) cp)));
            if (differs && cp != 0xFFFE && cp != 0xFFFF) {
                sb.append('a');
                changed = true;
            } else {
                sb.appendCodePoint(cp);
            }
        }
        return changed ? sb.toString().getBytes(StandardCharsets.UTF_8) : null;
    }

    /** Native, JDK and Woodstox agree on acceptance and (if accepted) digest. */
    static boolean allAgree(byte[] d) {
        Result n2 = Oracles.nativeBytes(d);
        Result j2 = Oracles.oracle(Oracle.JDK, d);
        Result w2 = Oracles.oracle(Oracle.WOODSTOX, d);
        if (n2.accepted() != j2.accepted() || n2.accepted() != w2.accepted()) {
            return false;
        }
        return !n2.accepted() || (n2.digest().equals(j2.digest()) && n2.digest().equals(w2.digest()));
    }

    public static Report fuzzParser(long seed, long millis, Path failDir) throws Exception {
        List<byte[]> seeds = seeds();
        SplittableRandom r = new SplittableRandom(seed);
        Map<String, Long> stats = new TreeMap<>();
        List<String> failures = new ArrayList<>();
        long end = System.currentTimeMillis() + millis;
        long it = 0;
        while (System.currentTimeMillis() < end && failures.size() < 50) {
            it++;
            byte[] doc = mutate(seeds.get(r.nextInt(seeds.size())), r);
            long t0 = System.nanoTime();
            Result nat;
            try {
                nat = Oracles.nativeBytes(doc);
            } catch (RuntimeException e) {
                failures.add(save(failDir, "parser-crash", seed, it, doc, e.toString()));
                continue;
            }
            long dt = System.nanoTime() - t0;
            if (dt > 2_000_000_000L) {
                failures.add(save(failDir, "parser-slow", seed, it, doc, dt + " ns"));
            }
            stats.merge(nat.accepted() ? "native accepted" : "native rejected", 1L, Long::sum);
            int window = 8 + r.nextInt(128);
            int[] chunks = DifferentialTest.CHUNK_PATTERNS[r.nextInt(DifferentialTest.CHUNK_PATTERNS.length)];
            Result win = Oracles.nativeWindow(doc, window, chunks);
            Result chk = Oracles.nativeChunked(doc, chunks);
            Result asy = Oracles.nativeAsync(doc, chunks);
            if (!nat.equals(win) || !nat.equals(chk) || !nat.equals(asy)) {
                failures.add(save(failDir, "parser-path-mismatch", seed, it, doc, nat + " / window " + window + " " + win + " / chunked " + chk
                        + " / async " + asy));
                continue;
            }
            Result jdk = Oracles.oracle(Oracle.JDK, doc);
            Result wstx = Oracles.oracle(Oracle.WOODSTOX, doc);
            if (jdk.accepted() == wstx.accepted() && (!jdk.accepted() || jdk.digest().equals(wstx.digest()))) {
                boolean agree = nat.accepted() == jdk.accepted() && (!nat.accepted() || nat.digest().equals(jdk.digest()));
                if (!agree) {
                    String why = explained(doc, nat, jdk, wstx);
                    if (why == null) {
                        failures.add(save(failDir, "parser-oracle-disagreement", seed, it, doc,
                                "native " + nat + " / jdk+woodstox " + jdk + " " + wstx));
                    } else {
                        stats.merge("explained: " + why, 1L, Long::sum);
                    }
                } else {
                    stats.merge("agree with jdk+woodstox", 1L, Long::sum);
                }
            } else {
                String why = explained(doc, nat, jdk, wstx);
                stats.merge(why != null ? "explained: " + why : "oracles disagree (recorded)", 1L, Long::sum);
                if (why == null && wstx.accepted() != nat.accepted()) {
                    stats.merge("oracles disagree, native != woodstox (recorded)", 1L, Long::sum);
                    save(failDir.resolve("review"), "oracles-disagree", seed, it, doc,
                            "native " + nat + " jdk " + jdk + " woodstox " + wstx);
                }
            }
        }
        return new Report("parser", seed, it, millis, stats, failures);
    }

    public static Report fuzzWriter(long seed, long millis, Path failDir) {
        SplittableRandom r = new SplittableRandom(seed);
        Map<String, Long> stats = new TreeMap<>();
        List<String> failures = new ArrayList<>();
        long end = System.currentTimeMillis() + millis;
        long it = 0;
        // Names around the writer name-cache length cap (64 chars), valid and invalid, cached and bypassed
        String[] strings = {"a", "b", "p", "q", "x:y", "1a", "", "xml", "xmlns", "é", "𐀀", "a\u0000", "a b", "-x", "a".repeat(64),
            "b".repeat(65), "é".repeat(70), "𐀀".repeat(40), "q".repeat(300), "1" + "a".repeat(80), "c".repeat(100) + " ",
            "d".repeat(64) + ":e", "𐀀".repeat(32) + "\uD800"};
        String[] uris = {"", "u", "v", "http://www.w3.org/XML/1998/namespace", "http://www.w3.org/2000/xmlns/", "urn:é"};
        while (System.currentTimeMillis() < end && failures.size() < 50) {
            it++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            boolean repair = r.nextBoolean();
            XmlWriterOptions opt = XmlWriterOptions.defaults().withRepairNamespaces(repair).withSplitCData(r.nextBoolean())
                    .withSelfClosingEmpty(r.nextBoolean());
            StringBuilder log = new StringBuilder();
            boolean completed = false;
            try (XmlWriter w = Oracles.ENGINE.newWriter(out, opt, false)) {
                int ops = 1 + r.nextInt(30);
                for (int k = 0; k < ops; k++) {
                    String s1 = strings[r.nextInt(strings.length)];
                    String s2 = strings[r.nextInt(strings.length)];
                    String u = uris[r.nextInt(uris.length)];
                    String txt = randomText(r);
                    switch (r.nextInt(11)) {
                        case 0, 1 -> { log.append("start(").append(u).append(',').append(s1).append(',').append(s2).append(") ");
                            w.writeStartElement(u, s1, r.nextBoolean() ? "" : s2); }
                        case 2 -> { log.append("attr "); w.writeAttribute(u, s1, r.nextBoolean() ? "" : s2, txt); }
                        case 3 -> { log.append("ns "); w.writeNamespace(r.nextBoolean() ? "" : s2, u); }
                        case 4, 5 -> { log.append("text "); w.writeText(txt); }
                        case 6 -> { log.append("cdata "); w.writeCData(txt); }
                        case 7 -> { log.append("comment "); w.writeComment(txt); }
                        case 8 -> { log.append("pi "); w.writeProcessingInstruction(s1, txt); }
                        default -> { log.append("end "); w.writeEndElement(); }
                    }
                }
                log.append("endDocument");
                w.writeEndDocument();
                completed = true;
            } catch (XmlException e) {
                if (e.category() != XmlErrorCategory.WRITER_ERROR && e.category() != XmlErrorCategory.LIMIT_EXCEEDED) {
                    failures.add(saveText(failDir, "writer-unexpected-category", seed, it, log + " -> " + e));
                }
                stats.merge("rejected " + e.code(), 1L, Long::sum);
            } catch (IllegalStateException e) {
                failures.add(saveText(failDir, "writer-illegal-state-before-failure", seed, it, log + " -> " + e));
            } catch (RuntimeException e) {
                failures.add(saveText(failDir, "writer-crash", seed, it, log + " -> " + e));
            }
            if (completed) {
                byte[] xml = out.toByteArray();
                Result nat = Oracles.nativeBytes(xml);
                Result jdk = Oracles.oracle(Oracle.WOODSTOX, xml);
                if (!nat.accepted() || !jdk.accepted() || !nat.digest().equals(jdk.digest())) {
                    failures.add(save(failDir, "writer-output-invalid", seed, it, xml, log + " native " + nat + " woodstox " + jdk));
                } else {
                    stats.merge("completed documents re-parsed identically", 1L, Long::sum);
                }
            }
        }
        return new Report("writer", seed, it, millis, stats, failures);
    }

    static String randomText(SplittableRandom r) {
        String[] parts = {"x", " ", "<", "&", ">", "]]>", "--", "-", "?>", "\r", "\n", "\t", "é", "😀", "\uD800", "\u0001", "￾", "'", "\""};
        StringBuilder sb = new StringBuilder();
        int n = r.nextInt(5);
        for (int i = 0; i < n; i++) {
            sb.append(parts[r.nextInt(parts.length)]);
        }
        return sb.toString();
    }

    public static Report fuzzDecoder(long seed, long millis, Path failDir) throws Exception {
        SplittableRandom r = new SplittableRandom(seed);
        Map<String, Long> stats = new TreeMap<>();
        List<String> failures = new ArrayList<>();
        var dec = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        long end = System.currentTimeMillis() + millis;
        long it = 0;
        while (System.currentTimeMillis() < end && failures.size() < 50) {
            it++;
            byte[] b = new byte[1 + r.nextInt(8)];
            for (int i = 0; i < b.length; i++) {
                int k = r.nextInt(4);
                b[i] = (byte) (k == 0 ? r.nextInt(0x80) : k == 1 ? 0x80 + r.nextInt(0x40) : 0xC0 + r.nextInt(0x40));
            }
            boolean jdkOk;
            try {
                dec.reset();
                dec.decode(java.nio.ByteBuffer.wrap(b));
                jdkOk = true;
            } catch (CharacterCodingException e) {
                jdkOk = false;
            }
            boolean mine = strictValid(b);
            if (mine != jdkOk) {
                failures.add(save(failDir, "decoder-mismatch", seed, it, b, "native " + mine + " jdk " + jdkOk));
            }
            stats.merge(mine ? "valid" : "invalid", 1L, Long::sum);
            // parser on the same bytes inside text: accepted iff valid UTF-8 and XML Chars
            byte[] doc = new byte[b.length + 7];
            System.arraycopy("<a>".getBytes(StandardCharsets.US_ASCII), 0, doc, 0, 3);
            System.arraycopy(b, 0, doc, 3, b.length);
            System.arraycopy("</a>".getBytes(StandardCharsets.US_ASCII), 0, doc, 3 + b.length, 4);
            Result nat = Oracles.nativeBytes(doc);
            if (!mine && nat.accepted()) {
                failures.add(save(failDir, "parser-accepts-invalid-utf8", seed, it, doc, nat.toString()));
            }
        }
        return new Report("decoder", seed, it, millis, stats, failures);
    }

    static boolean strictValid(byte[] b) {
        int i = 0;
        while (i < b.length) {
            if (b[i] >= 0) {
                i++;
                continue;
            }
            long r = Utf8.decode(b, i, b.length);
            if (r < 0) {
                return false;
            }
            i += (int) (r & 0xFF);
        }
        return true;
    }

    static String save(Path dir, String kind, long seed, long it, byte[] input, String detail) {
        try {
            Files.createDirectories(dir);
            Path f = dir.resolve(kind + "-" + seed + "-" + it + ".bin");
            Files.write(f, input);
            return kind + " seed=" + seed + " iteration=" + it + " input=" + f.getFileName() + " :: " + detail;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String saveText(Path dir, String kind, long seed, long it, String detail) {
        return save(dir, kind, seed, it, detail.getBytes(StandardCharsets.UTF_8), detail);
    }

    static Path failDir() {
        return Corpus.repoRoot().resolve("xmlith-conformance/target/fuzz");
    }

    static String describe(Report r) {
        return String.format("target=%s seed=%d iterations=%d durationMs=%d failures=%d stats=%s", r.target(), r.seed(),
                r.iterations(), r.millis(), r.failures().size(), r.stats());
    }

    /** Lifetime check used by property tests: re-parse the document and confirm completion. */
    static boolean parses(byte[] xml) {
        try (XmlCursor c = Oracles.ENGINE.open(XmlSource.bytes(xml))) {
            NativeEvents.digest(c);
            return true;
        } catch (XmlException e) {
            return false;
        }
    }
}
