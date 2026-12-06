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

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import io.github.xmlith.testkit.XmlEmitter.GAttr;
import io.github.xmlith.testkit.XmlEmitter.NsDecl;
import io.github.xmlith.testkit.XmlEmitter.Style;

/**
 * Deterministic, streaming fixture generator. The same (shape, seed, target size)
 * always produces byte-identical output; {@link #GENERATOR_VERSION} changes whenever output
 * would change.
 */
public final class FixtureGenerator {
    public static final String GENERATOR_VERSION = "1";

    public enum Shape {
        /** Small namespaced order message. */
        C01_MESSAGE,
        /** Mixed application document: sections, mixed content, comments, PIs, CDATA. */
        C02_MIXED,
        /** Repeated 20-field transaction records. */
        C03_RECORDS,
        /** Attribute-heavy rows. */
        C04_ATTRIBUTES,
        /** Namespace declarations, rebinding, default undeclaration, prefixed attributes. */
        C05_NAMESPACES,
        /** Escaped, non-ASCII, CRLF, mixed content, CDATA, char references. */
        C06_UNICODE_MIXED
    }

    /** Result of generating one fixture. */
    public record Generated(long bytes, String sha256, long elements, long attributes, String canonicalDigest,
                            long records) {
    }

    public static final String TX_NS = "urn:example:tx";

    private FixtureGenerator() {
    }

    public static Generated generate(Shape shape, long seed, long targetBytes, OutputStream rawOut) {
        CanonicalDigest digest = new CanonicalDigest();
        SplittableRandom rnd = new SplittableRandom(seed);
        OutputStream out = new BufferedOutputStream(rawOut, 1 << 16);
        long records;
        String sha;
        long bytes;
        try (XmlEmitter e = new XmlEmitter(out, digest, rnd, styleFor(shape))) {
            records = switch (shape) {
                case C01_MESSAGE -> message(e, rnd, targetBytes);
                case C02_MIXED -> mixed(e, rnd, targetBytes);
                case C03_RECORDS -> records(e, rnd, targetBytes);
                case C04_ATTRIBUTES -> attributeRows(e, rnd, targetBytes);
                case C05_NAMESPACES -> namespaces(e, rnd, targetBytes);
                case C06_UNICODE_MIXED -> unicode(e, rnd, targetBytes);
            };
            sha = e.sha256Hex();
            bytes = e.bytesWritten();
        }
        return new Generated(bytes, sha, digest.elements(), digest.attributes(), digest.hex(), records);
    }

    public static Generated generate(Shape shape, long seed, long targetBytes, Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (OutputStream os = Files.newOutputStream(file)) {
            return generate(shape, seed, targetBytes, os);
        }
    }

    public static byte[] generateBytes(Shape shape, long seed, long targetBytes) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(Integer.MAX_VALUE - 8, targetBytes + 4096));
        generate(shape, seed, targetBytes, bos);
        return bos.toByteArray();
    }

    static Style styleFor(Shape shape) {
        return switch (shape) {
            case C06_UNICODE_MIXED -> new Style(0.03, 0.5, 0.2, 0.1, true);
            case C02_MIXED -> new Style(0.002, 0.0, 0.0, 0.05, false);
            default -> Style.PLAIN;
        };
    }


    private static final String[] WORDS = {
        "alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet",
        "kilo", "lima", "mike", "november", "oscar", "papa", "quebec", "romeo", "sierra", "tango",
        "uniform", "victor", "whiskey", "xray", "yankee", "zulu", "payment", "invoice", "order", "ledger",
        "account", "transfer", "settlement", "merchant", "customer", "branch", "region", "network"
    };
    private static final String[] CURRENCIES = {"USD", "EUR", "GBP", "JPY", "INR", "CHF", "AUD", "CAD"};
    private static final String[] STATUSES = {"SETTLED", "PENDING", "REVERSED", "AUTHORIZED"};
    private static final String[] CHANNELS = {"ONLINE", "POS", "ATM", "MOBILE", "BRANCH"};
    private static final String[] CARDS = {"VISA", "MASTERCARD", "AMEX", "RUPAY", "DISCOVER"};
    private static final String[] CITIES = {"Springfield", "Riverton", "Lakeside", "Hillview", "Fairmont", "Brookfield"};
    private static final String[] COUNTRIES = {"US", "DE", "GB", "JP", "IN", "CH", "AU", "CA"};
    private static final String[] UNICODE_WORDS = {
        "café", "naïve", "Zürich", "smörgåsbord", "αβγδε", "Ελληνικά", "русский", "日本語", "中文字符",
        "한국어", "עברית", "العربية", "emoji😀", "music𝄞", "math𝔸𝔹", "fiancée", "Ångström", "Œuvre"
    };

    private static String word(SplittableRandom r) {
        return WORDS[r.nextInt(WORDS.length)];
    }

    private static String sentence(SplittableRandom r, int minWords, int maxWords) {
        int n = minWords + r.nextInt(maxWords - minWords + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(word(r));
        }
        return sb.toString();
    }

    private static String decimal(SplittableRandom r, int intDigits, int scale) {
        long ip = r.nextLong((long) Math.pow(10, intDigits));
        StringBuilder sb = new StringBuilder().append(ip);
        if (scale > 0) {
            sb.append('.');
            String f = Long.toString(r.nextLong((long) Math.pow(10, scale)));
            sb.append("0".repeat(scale - f.length())).append(f);
        }
        return sb.toString();
    }

    private static String pick(SplittableRandom r, String[] a) {
        return a[r.nextInt(a.length)];
    }


    private static long message(XmlEmitter e, SplittableRandom r, long target) {
        String ns = "urn:example:order";
        String cns = "urn:example:common";
        e.declaration();
        e.startDocument();
        e.whitespace("\n");
        e.start("", "Order", ns, List.of(new NsDecl("", ns), new NsDecl("c", cns)),
                List.of(GAttr.plain("id", "ORD-" + r.nextInt(1_000_000)), GAttr.plain("version", "2")));
        e.whitespace("\n  ");
        e.start("", "Header", ns, List.of(), List.of());
        e.leaf("c", "Created", cns, "2026-11-27T10:15:30Z");
        e.leaf("c", "Source", cns, "web &amp; mobile".replace("&amp;", "&"));
        e.end();
        e.whitespace("\n  ");
        e.start("", "Lines", ns, List.of(), List.of());
        long lines = 0;
        while (e.bytesWritten() < target - 200) {
            e.whitespace("\n    ");
            e.start("", "Line", ns, List.of(), List.of(GAttr.plain("no", Long.toString(++lines)),
                    new GAttr("c", "unit", cns, "EA")));
            e.leaf("", "Sku", ns, "SKU-" + r.nextInt(100_000));
            e.leaf("", "Qty", ns, Integer.toString(1 + r.nextInt(20)));
            e.leaf("", "Price", ns, decimal(r, 3, 2));
            e.leaf("", "Note", ns, sentence(r, 1, 4));
            e.end();
        }
        e.whitespace("\n  ");
        e.end();
        e.whitespace("\n");
        e.end();
        e.whitespace("\n");
        e.endDocument();
        return lines;
    }


    private static long mixed(XmlEmitter e, SplittableRandom r, long target) {
        String ns = "urn:example:doc";
        e.declaration();
        e.startDocument();
        e.whitespace("\n");
        e.pi("render", "mode=\"print\" quality=\"high\"");
        e.whitespace("\n");
        e.comment(" generated mixed-content document ");
        e.whitespace("\n");
        e.start("", "Document", ns, List.of(new NsDecl("", ns)), List.of(GAttr.plain("lang", "en")));
        long sections = 0;
        while (e.bytesWritten() < target - 300) {
            e.whitespace("\n  ");
            e.start("", "Section", ns, List.of(), List.of(GAttr.plain("id", "s" + (++sections)),
                    GAttr.plain("title", sentence(r, 2, 5))));
            int paras = 1 + r.nextInt(4);
            for (int p = 0; p < paras; p++) {
                e.whitespace("\n    ");
                e.start("", "Para", ns, List.of(), List.of());
                int parts = 2 + r.nextInt(5);
                for (int k = 0; k < parts; k++) {
                    int kind = r.nextInt(10);
                    if (kind < 5) {
                        e.text(sentence(r, 2, 10) + (r.nextInt(8) == 0 ? " & co <ltd> " : " "));
                    } else if (kind < 7) {
                        e.start("", r.nextBoolean() ? "b" : "i", ns, List.of(), List.of());
                        e.text(sentence(r, 1, 3));
                        e.end();
                    } else if (kind < 8) {
                        e.start("", "link", ns, List.of(), List.of(GAttr.plain("href", "https://example.org/" + word(r) + "?a=1&b=2")));
                        e.text(word(r));
                        e.end();
                    } else if (kind < 9) {
                        e.comment(" " + word(r) + " ");
                    } else {
                        e.empty("", "br", ns, List.of(), List.of());
                    }
                }
                e.end();
            }
            if (r.nextInt(4) == 0) {
                e.whitespace("\n    ");
                e.start("", "Code", ns, List.of(), List.of(GAttr.plain("lang", "java")));
                e.cdata("if (a < b && c > d) { return \"x\"; }\nint[] q = {1, 2};");
                e.end();
            }
            if (r.nextInt(6) == 0) {
                e.whitespace("\n    ");
                e.pi("page-break", "");
            }
            e.whitespace("\n  ");
            e.end();
        }
        e.whitespace("\n");
        e.end();
        e.whitespace("\n");
        e.comment(" end ");
        e.whitespace("\n");
        e.endDocument();
        return sections;
    }


    /** Field names of the 20-field transaction record, in document order. */
    public static final List<String> TX_FIELDS = List.of(
            "Id", "Account", "Timestamp", "Amount", "Fee", "Rate", "Description", "Merchant", "Channel", "CardType",
            "AuthCode", "Reference", "BatchId", "Installments", "Recurring", "Score", "Memo", "Tags", "PostalCode",
            "Region");

    private static long records(XmlEmitter e, SplittableRandom r, long target) {
        String ns = TX_NS;
        e.declaration();
        e.startDocument();
        e.whitespace("\n");
        e.start("t", "Transactions", ns, List.of(new NsDecl("t", ns)), List.of(GAttr.plain("batch", "B-" + r.nextInt(10_000))));
        long n = 0;
        while (e.bytesWritten() < target - 900) {
            n++;
            e.whitespace("\n  ");
            e.start("t", "Transaction", ns, List.of(), List.of(
                    GAttr.plain("id", Long.toString(n)),
                    GAttr.plain("currency", pick(r, CURRENCIES)),
                    GAttr.plain("status", pick(r, STATUSES))));
            String ind = "\n    ";
            e.whitespace(ind); e.leaf("t", "Id", ns, Long.toString(n));
            e.whitespace(ind); e.leaf("t", "Account", ns, "ACC-" + String.format("%07d", r.nextInt(10_000_000)));
            e.whitespace(ind); e.leaf("t", "Timestamp", ns, String.format("2026-%02d-%02dT%02d:%02d:%02dZ",
                    1 + r.nextInt(12), 1 + r.nextInt(28), r.nextInt(24), r.nextInt(60), r.nextInt(60)));
            e.whitespace(ind); e.leaf("t", "Amount", ns, decimal(r, 1 + r.nextInt(6), 2));
            e.whitespace(ind); e.leaf("t", "Fee", ns, decimal(r, 2, 2));
            e.whitespace(ind); e.leaf("t", "Rate", ns, "1." + decimal(r, 4, 0));
            e.whitespace(ind); e.leaf("t", "Description", ns, sentence(r, 2, 8) + (r.nextInt(10) == 0 ? " & sons" : ""));
            e.whitespace(ind);
            e.start("t", "Merchant", ns, List.of(), List.of());
            e.leaf("t", "Name", ns, word(r) + " " + word(r));
            e.leaf("t", "Category", ns, Integer.toString(1000 + r.nextInt(9000)));
            e.leaf("t", "City", ns, pick(r, CITIES));
            e.leaf("t", "Country", ns, pick(r, COUNTRIES));
            e.end();
            e.whitespace(ind); e.leaf("t", "Channel", ns, pick(r, CHANNELS));
            e.whitespace(ind); e.leaf("t", "CardType", ns, pick(r, CARDS));
            e.whitespace(ind); e.leaf("t", "AuthCode", ns, Long.toHexString(r.nextLong(1L << 24, 1L << 28)).toUpperCase());
            e.whitespace(ind); e.leaf("t", "Reference", ns, "REF-" + r.nextInt(1_000_000_000));
            e.whitespace(ind); e.leaf("t", "BatchId", ns, Integer.toString(r.nextInt(100_000)));
            e.whitespace(ind); e.leaf("t", "Installments", ns, Integer.toString(1 + r.nextInt(12)));
            e.whitespace(ind); e.leaf("t", "Recurring", ns, r.nextBoolean() ? "true" : "false");
            e.whitespace(ind); e.leaf("t", "Score", ns, "0." + decimal(r, 3, 0));
            if (r.nextInt(10) < 7) {
                e.whitespace(ind); e.leaf("t", "Memo", ns, sentence(r, 1, 5));
            }
            e.whitespace(ind);
            e.start("t", "Tags", ns, List.of(), List.of());
            int tags = r.nextInt(4);
            for (int i = 0; i < tags; i++) {
                e.leaf("t", "Tag", ns, word(r));
            }
            e.end();
            e.whitespace(ind); e.leaf("t", "PostalCode", ns, Integer.toString(10000 + r.nextInt(89999)));
            e.whitespace(ind); e.leaf("t", "Region", ns, word(r).toUpperCase());
            e.whitespace("\n  ");
            e.end();
        }
        e.whitespace("\n");
        e.end();
        e.whitespace("\n");
        e.endDocument();
        return n;
    }


    private static long attributeRows(XmlEmitter e, SplittableRandom r, long target) {
        String ns = "urn:example:grid";
        String mns = "urn:example:meta";
        e.declaration();
        e.startDocument();
        e.start("", "Grid", ns, List.of(new NsDecl("", ns), new NsDecl("m", mns)), List.of());
        long rows = 0;
        while (e.bytesWritten() < target - 2000) {
            rows++;
            e.whitespace("\n");
            int na = 8 + r.nextInt(9);
            List<GAttr> attrs = new ArrayList<>(na + 2);
            attrs.add(GAttr.plain("row", Long.toString(rows)));
            for (int i = 0; i < na; i++) {
                String v = switch (r.nextInt(5)) {
                    case 0 -> Integer.toString(r.nextInt(1_000_000));
                    case 1 -> decimal(r, 4, 3);
                    case 2 -> word(r);
                    case 3 -> sentence(r, 2, 4) + (r.nextInt(6) == 0 ? " \"q\" & <x>" : "");
                    default -> r.nextBoolean() ? "true" : "false";
                };
                attrs.add(GAttr.plain("a" + i, v));
            }
            attrs.add(new GAttr("m", "src", mns, word(r)));
            e.start("", "Row", ns, List.of(), attrs);
            int cells = 2 + r.nextInt(4);
            for (int c = 0; c < cells; c++) {
                e.empty("", "Cell", ns, List.of(), List.of(GAttr.plain("k", word(r)), GAttr.plain("v", decimal(r, 3, 2)),
                        new GAttr("m", "t", mns, r.nextBoolean() ? "n" : "s")));
            }
            e.end();
        }
        e.whitespace("\n");
        e.end();
        e.endDocument();
        return rows;
    }


    private static long namespaces(XmlEmitter e, SplittableRandom r, long target) {
        String root = "urn:example:feed";
        String[] uris = {"urn:example:a", "urn:example:b", "urn:example:c", "http://example.org/ns/d",
            "http://example.org/ns/e?v=1&amp;w=2".replace("&amp;", "&"), "urn:example:f"};
        // record-local prefixes never shadow the root bindings a/b used by a:flag and b:Ref
        String[] prefixes = {"c", "d", "p", "q"};
        e.declaration();
        e.startDocument();
        e.start("", "Feed", root, List.of(new NsDecl("", root), new NsDecl("a", uris[0]), new NsDecl("b", uris[1])), List.of());
        long n = 0;
        while (e.bytesWritten() < target - 2000) {
            n++;
            e.whitespace("\n ");
            // record-local bindings: rebind a prefix and/or change the default namespace
            int pi = r.nextInt(prefixes.length);
            String recPrefix = prefixes[pi];
            String recUri = uris[r.nextInt(uris.length)];
            boolean rebindDefault = r.nextInt(3) == 0;
            String defUri = rebindDefault ? uris[r.nextInt(uris.length)] : root;
            List<NsDecl> decls = new ArrayList<>();
            decls.add(new NsDecl(recPrefix, recUri));
            if (rebindDefault) {
                decls.add(new NsDecl("", defUri));
            }
            e.start("", "Entry", defUri, decls, List.of(GAttr.plain("n", Long.toString(n)),
                    new GAttr(recPrefix, "kind", recUri, word(r)),
                    new GAttr("a", "flag", uris[0], r.nextBoolean() ? "1" : "0")));
            e.leaf(recPrefix, "Value", recUri, decimal(r, 4, 2));
            e.leaf("", "Title", defUri, sentence(r, 1, 4));
            if (r.nextInt(4) == 0) {
                // default namespace undeclared for a nested element
                e.start("", "Plain", "", List.of(new NsDecl("", "")), List.of(GAttr.plain("x", word(r))));
                e.leaf("", "Inner", "", word(r));
                e.end();
            }
            // same prefix bound to a different URI in a nested scope
            // never uris[1]: p:attr and b:attr would then collide as expanded names
            int ik = r.nextInt(uris.length - 1);
            String inner = uris[ik >= 1 ? ik + 1 : ik];
            e.start(recPrefix, "Nested", inner, List.of(new NsDecl(recPrefix, inner)),
                    List.of(new GAttr(recPrefix, "attr", inner, word(r)), new GAttr("b", "attr", uris[1], word(r))));
            e.leaf(recPrefix, "Leaf", inner, word(r));
            e.end();
            e.leaf("b", "Ref", uris[1], "R" + r.nextInt(100_000));
            e.end();
        }
        e.whitespace("\n");
        e.end();
        e.endDocument();
        return n;
    }


    private static long unicode(XmlEmitter e, SplittableRandom r, long target) {
        String ns = "urn:example:text";
        e.declaration();
        e.startDocument();
        e.whitespace("\n");
        e.start("", "Corpus", ns, List.of(new NsDecl("", ns)), List.of(GAttr.plain("note", "tabs\tand\nnewlines")));
        long n = 0;
        while (e.bytesWritten() < target - 2000) {
            n++;
            e.whitespace("\n");
            e.start("", "Item", ns, List.of(), List.of(GAttr.plain("n", Long.toString(n)),
                    GAttr.plain("label", UNICODE_WORDS[r.nextInt(UNICODE_WORDS.length)] + " " + word(r) + " x"),
                    GAttr.plain("q", "it's \"quoted\" & <tagged>")));
            int parts = 2 + r.nextInt(5);
            for (int k = 0; k < parts; k++) {
                switch (r.nextInt(7)) {
                    case 0, 1 -> e.text(UNICODE_WORDS[r.nextInt(UNICODE_WORDS.length)] + " " + sentence(r, 1, 4) + "\n");
                    case 2 -> e.text("a < b & c > d ]] > \"q\" 'a' \t" + word(r) + "\n");
                    case 3 -> {
                        e.start("", "em", ns, List.of(), List.of());
                        e.text(UNICODE_WORDS[r.nextInt(UNICODE_WORDS.length)]);
                        e.end();
                    }
                    case 4 -> e.cdata("raw <markup> & " + UNICODE_WORDS[r.nextInt(UNICODE_WORDS.length)] + "\nline2 ]]");
                    case 5 -> e.text("cr\rref " + word(r));
                    default -> e.text(sentence(r, 3, 8) + " ");
                }
            }
            e.end();
        }
        e.whitespace("\n");
        e.end();
        e.whitespace("\n");
        e.endDocument();
        return n;
    }

    public static Shape shapeOf(String id) {
        String p = id.substring(0, 3);
        for (Shape s : Shape.values()) {
            if (s.name().startsWith(p)) {
                return s;
            }
        }
        throw new IllegalArgumentException("unknown fixture id " + id);
    }

    static void write(OutputStream os, byte[] b) throws IOException {
        os.write(b);
    }
}
