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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import io.github.xmlith.testkit.CorpusTool;

/**
 * P4-v1 datasets and schemas (docs/performance/methodology.md). C03 from the frozen corpus, ORD from the
 * P2-v1 generator, ATTR/NEST generated here from fixed seeds; invalid variants are deterministic byte edits. Every
 * generated or derived dataset is checked against the SHA-256 frozen here before use.
 */
public final class P4Fixtures {
    private P4Fixtures() {
    }

    public static final List<String> VALID = List.of("C03-1M", "C03-10M", "ORD-1M", "ORD-10M", "ATTR-1M", "NEST-1M");
    public static final List<String> INVALID = List.of("C03-10M-INVLAST", "ORD-10M-INVLAST", "C03-10M-INVSPARSE");
    public static final List<String> BIND = List.of("C03-1M", "C03-10M", "ORD-1M", "ORD-10M");
    public static final List<String> SCHEMAS = List.of("tx", "orders", "attr", "nest");

    /** Frozen schema files (P4-v1). */
    public static final Map<String, String> SCHEMA_SHA256 = Map.of(
            "tx", "d8fc6d503c159d363c61e5cf3679261ceed17177be6e98a4833963cd548806b1",
            "orders", "ebea732c8f9e2f088de538465013a8bd5e377486bed4f563774bd1e6e7549b00",
            "attr", "fb9aef293ad4338c71a9a5eb9b4f5158b411d0603e8bca0827541f121334ccad",
            "nest", "25bd84ee68b8ced49b631b928fc27a05c8ace0553b33f6ff90fc3dc66b428e49");

    /** Frozen at harness creation, before the first timed P4 run. */
    static final Map<String, String> SHA256 = Map.of(
            "ATTR-1M", "ccbf578171df2ba72a41577c904a17c5a8e226c959ec291d3c832c527650a5d0",
            "NEST-1M", "53ca2a9620e521af7cadf55b7b77b7f3d8820fc31bd3040bb640fade52e1742f",
            "C03-10M-INVLAST", "a5aa204855710bae2611c0e55225ec3b10c359486b5655ac9f566ee4202be415",
            "ORD-10M-INVLAST", "21c4fbf4ca493c3ddf70392cca57194b60fdab7ec621155dab468e3546f86c9f",
            "C03-10M-INVSPARSE", "8ebcdc331dfe983576155e8611ee55646c11ef9e50a2093899e46b9945e249c6");

    private static final Map<String, byte[]> CACHE = new ConcurrentHashMap<>();

    public static String schemaOf(String fixture) {
        if (fixture.startsWith("C03")) {
            return "tx";
        }
        if (fixture.startsWith("ORD")) {
            return "orders";
        }
        return fixture.startsWith("ATTR") ? "attr" : "nest";
    }

    public static boolean valid(String fixture) {
        return !fixture.contains("-INV");
    }

    /** Errors expected per dataset (sites): 0, 1 or many. */
    public static boolean sparse(String fixture) {
        return fixture.endsWith("INVSPARSE");
    }

    public static byte[] schema(String name) {
        try (InputStream in = P4Fixtures.class.getResourceAsStream("/p4/" + name + ".xsd")) {
            byte[] b = in.readAllBytes();
            String sha = CorpusTool.sha256(b);
            if (!sha.equals(SCHEMA_SHA256.get(name))) {
                throw new IllegalStateException("schema " + name + " does not match the frozen SHA-256 (" + sha + ")");
            }
            return b;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] load(String id) {
        if (id.startsWith("C03") && !id.contains("-INV") || id.startsWith("ORD") && !id.contains("-INV")) {
            return P2Fixtures.load(id);
        }
        return CACHE.computeIfAbsent(id, k -> {
            byte[] b = switch (k) {
                case "ATTR-1M" -> attr(4101, 1L << 20);
                case "NEST-1M" -> nest(4201, 1L << 20);
                case "C03-10M-INVLAST" -> lastValue(P2Fixtures.load("C03-10M"), "<t:Amount>", "</t:Amount>", "1.999");
                case "ORD-10M-INVLAST" -> lastValue(P2Fixtures.load("ORD-10M"), "<Total>", "</Total>", "1.999");
                case "C03-10M-INVSPARSE" -> sparseAmounts(P2Fixtures.load("C03-10M"));
                default -> throw new IllegalArgumentException(k);
            };
            String sha = CorpusTool.sha256(b);
            String frozen = SHA256.get(k);
            if (!System.getProperty("p4.freeze", "false").equals("true") && !sha.equals(frozen)) {
                throw new IllegalStateException("dataset " + k + " does not match the frozen SHA-256 (" + sha + ")");
            }
            return b;
        }).clone();
    }

    static byte[] lastValue(byte[] doc, String open, String close, String value) {
        String s = new String(doc, StandardCharsets.UTF_8);
        int at = s.lastIndexOf(open);
        int end = s.indexOf(close, at);
        return (s.substring(0, at + open.length()) + value + s.substring(end)).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] sparseAmounts(byte[] doc) {
        String s = new String(doc, StandardCharsets.UTF_8);
        StringBuilder b = new StringBuilder(s.length() + 1024);
        int from = 0;
        int n = 0;
        for (int at = s.indexOf("</t:Amount>"); at >= 0; at = s.indexOf("</t:Amount>", at + 1)) {
            if (++n % 100 == 0) {
                b.append(s, from, at).append('9'); // a third fraction digit: violates fractionDigits=2
                from = at;
            }
        }
        b.append(s.substring(from));
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    static final String[] WORDS = {"alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet"};

    static byte[] attr(long seed, long target) {
        SplittableRandom r = new SplittableRandom(seed);
        StringBuilder b = new StringBuilder((int) target + 4096);
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Items xmlns=\"urn:example:attr\">\n");
        String[] kinds = {"A", "B", "C", "D"};
        String[] cond = {"new", "used", "refurbished"};
        for (int n = 1; b.length() < target - 400; n++) {
            b.append("  <Item id=\"").append(n).append("\" code=\"C").append(10000 + r.nextInt(90000)).append("\" qty=\"").append(r.nextInt(1001))
                    .append("\" price=\"").append(r.nextInt(100000)).append('.').append(String.format("%02d", r.nextInt(100))).append('"');
            if (r.nextInt(3) > 0) {
                b.append(" rate=\"0.").append(r.nextInt(1000)).append('"');
            }
            b.append(" kind=\"").append(kinds[r.nextInt(4)]).append("\" flag=\"").append(r.nextBoolean()).append('"');
            if (r.nextInt(4) > 0) {
                b.append(" day=\"2024-").append(String.format("%02d-%02d", 1 + r.nextInt(12), 1 + r.nextInt(28))).append('"');
            }
            b.append(" name=\"").append(WORDS[r.nextInt(WORDS.length)]).append(' ').append(WORDS[r.nextInt(WORDS.length)]).append('"');
            if (r.nextBoolean()) {
                b.append(" tag=\"").append(WORDS[r.nextInt(WORDS.length)]).append(r.nextInt(100)).append('"');
            }
            if (r.nextInt(3) == 0) {
                b.append(" unit=\"EA\"");
            }
            if (r.nextInt(3) == 0) {
                b.append(" condition=\"").append(cond[r.nextInt(3)]).append('"');
            }
            b.append("/>\n");
        }
        b.append("</Items>\n");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] nest(long seed, long target) {
        SplittableRandom r = new SplittableRandom(seed);
        StringBuilder b = new StringBuilder((int) target + 65536);
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Doc xmlns=\"urn:example:nest\">\n");
        int[] id = {0};
        while (b.length() < target - 2000) {
            section(r, b, 1, id);
        }
        b.append("</Doc>\n");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String line(SplittableRandom r) {
        StringBuilder s = new StringBuilder();
        for (int i = 0, n = 1 + r.nextInt(8); i < n; i++) {
            s.append(i == 0 ? "" : " ").append(WORDS[r.nextInt(WORDS.length)]);
        }
        return s.toString();
    }

    /** Explicit work stack (no recursion on generated depth beyond the fixed maximum of 8). */
    private static void section(SplittableRandom r, StringBuilder b, int level, int[] id) {
        b.append("<Section id=\"s").append(++id[0]).append("\" level=\"").append(level).append("\">");
        if (r.nextInt(3) == 0) {
            b.append("<Meta>");
            String[] parts = new String[3];
            parts[0] = "<Author>" + line(r) + "</Author>";
            parts[1] = r.nextBoolean() ? "<Date>2024-" + String.format("%02d-%02d", 1 + r.nextInt(12), 1 + r.nextInt(28)) + "</Date>" : "";
            parts[2] = r.nextBoolean() ? "<Version>" + r.nextInt(100) + "." + r.nextInt(10) + "</Version>" : "";
            for (int i = 0; i < 3; i++) {
                int j = r.nextInt(3);
                String t = parts[i];
                parts[i] = parts[j];
                parts[j] = t;
            }
            b.append(parts[0]).append(parts[1]).append(parts[2]).append("</Meta>");
        }
        b.append("<Title>").append(line(r)).append("</Title>");
        for (int i = 0, n = 1 + r.nextInt(4); i < n; i++) {
            switch (r.nextInt(3)) {
                case 0 -> b.append("<Para>").append(line(r)).append("</Para>");
                case 1 -> {
                    b.append("<List>");
                    for (int k = 0, m = 2 + r.nextInt(4); k < m; k++) {
                        b.append("<Item>").append(line(r)).append("</Item>");
                    }
                    b.append("</List>");
                }
                default -> b.append("<Figure src=\"img").append(r.nextInt(1000)).append(".png\"")
                        .append(r.nextBoolean() ? " width=\"" + (1 + r.nextInt(4000)) + "\"" : "").append("/>");
            }
        }
        if (level < 8) {
            for (int i = 0, n = r.nextInt(level <= 2 ? 4 : 3); i < n; i++) {
                section(r, b, level + 1, id);
            }
        }
        b.append("</Section>\n");
    }

    /** Prints the SHA-256 of every generated/derived dataset (used once to freeze P4-v1; run with -Dp4.freeze=true). */
    public static void main(String[] args) {
        for (String k : List.of("ATTR-1M", "NEST-1M", "C03-10M-INVLAST", "ORD-10M-INVLAST", "C03-10M-INVSPARSE")) {
            byte[] b = load(k);
            System.out.println(k + " " + b.length + " " + CorpusTool.sha256(b));
        }
    }
}
