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
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.XmlEmitter;
import io.github.xmlith.testkit.XmlEmitter.GAttr;
import io.github.xmlith.testkit.XmlEmitter.NsDecl;

/**
 * Seeded random generator of well-formed, namespace-well-formed UTF-8 documents together with
 * the expected canonical digest computed from the generator model (independent of any parser).
 * Exercises: Unicode names (BMP and supplementary), prefixes, default namespace set/undeclare,
 * rebinding, prefixed attributes, all escape forms, CRLF/CR, character references, CDATA,
 * comments, PIs, whitespace, deep nesting, empty elements, XML declaration and BOM.
 */
public final class RandomDocs {
    public record Doc(long seed, byte[] bytes, String digest, String traceDigest) {
    }

    private static final String[] NAME_STARTS = {"a", "b", "item", "x", "_u", "Élan", "名前", "δ", "z", "𐀀q", "data", "row"};
    private static final String[] NAME_TAILS = {"", "1", "-x", ".y", "_z", "·k", "é", "́", "9", "ab", ""};
    private static final String[] URIS = {"urn:a", "urn:b", "http://example.org/ns", "urn:x?y=1&z=2", "urn:é", "urn:c"};
    private static final String[] PREFIXES = {"p", "q", "r", "ns1", "é"};
    private static final String[] TEXT_PARTS = {"hello", " ", "\n", "\t", "<", ">", "&", "\"", "'", "]]", "]", "é", "日本",
        "😀", "\r", "a b c", "0123456789", "&amp;", " ", "�", "x\ny"};

    private RandomDocs() {
    }

    public static Doc generate(long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        CanonicalDigest d = new CanonicalDigest();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        XmlEmitter.Style style = new XmlEmitter.Style(r.nextDouble() * 0.2, r.nextDouble() * 0.5, r.nextDouble() * 0.5,
                r.nextDouble(), r.nextBoolean());
        try (XmlEmitter e = new XmlEmitter(bos, d, r, style)) {
            if (r.nextInt(8) == 0) {
                e.rawBytes(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            }
            if (r.nextBoolean()) {
                e.raw(r.nextBoolean() ? "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" : "<?xml version='1.0' standalone='yes'?>");
            }
            e.startDocument();
            misc(e, r);
            Scope root = new Scope(null);
            element(e, r, root, 0, 1 + r.nextInt(10), new int[]{20 + r.nextInt(200)});
            misc(e, r);
            e.endDocument();
        }
        return new Doc(seed, bos.toByteArray(), d.hex(), null);
    }

    /** Namespace scope of the generator model. */
    private static final class Scope {
        final Scope parent;
        final List<String[]> bindings = new ArrayList<>();

        Scope(Scope parent) {
            this.parent = parent;
        }

        String uri(String prefix) {
            for (Scope s = this; s != null; s = s.parent) {
                for (int i = s.bindings.size() - 1; i >= 0; i--) {
                    if (s.bindings.get(i)[0].equals(prefix)) {
                        return s.bindings.get(i)[1];
                    }
                }
            }
            return prefix.isEmpty() ? "" : null;
        }
    }

    private static String name(SplittableRandom r) {
        return NAME_STARTS[r.nextInt(NAME_STARTS.length)] + NAME_TAILS[r.nextInt(NAME_TAILS.length)];
    }

    private static void misc(XmlEmitter e, SplittableRandom r) {
        int n = r.nextInt(3);
        for (int i = 0; i < n; i++) {
            switch (r.nextInt(3)) {
                case 0 -> e.whitespace(r.nextBoolean() ? "\n" : " \t");
                case 1 -> e.comment(r.nextBoolean() ? " c " : "é-x");
                default -> e.pi("pi" + r.nextInt(3), r.nextBoolean() ? "" : "d a=\"1\" ?");
            }
        }
    }

    private static void element(XmlEmitter e, SplittableRandom r, Scope parent, int depth, int maxDepth, int[] budget) {
        budget[0]--;
        Scope s = new Scope(parent);
        List<NsDecl> decls = new ArrayList<>();
        int nd = r.nextInt(4) == 0 ? 1 + r.nextInt(3) : 0;
        for (int i = 0; i < nd; i++) {
            boolean dflt = r.nextInt(3) == 0;
            String prefix = dflt ? "" : PREFIXES[r.nextInt(PREFIXES.length)];
            boolean dup = false;
            for (NsDecl x : decls) {
                dup |= x.prefix().equals(prefix);
            }
            if (dup) {
                continue;
            }
            String uri = dflt && r.nextInt(3) == 0 ? "" : URIS[r.nextInt(URIS.length)];
            decls.add(new NsDecl(prefix, uri));
            s.bindings.add(new String[]{prefix, uri});
        }
        // element name: prefix only if bound
        String prefix = "";
        if (r.nextBoolean()) {
            String p = PREFIXES[r.nextInt(PREFIXES.length)];
            if (s.uri(p) != null) {
                prefix = p;
            }
        }
        String local = name(r);
        String ns = s.uri(prefix);
        List<GAttr> attrs = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        int na = r.nextInt(5);
        for (int i = 0; i < na; i++) {
            String ap = "";
            if (r.nextInt(3) == 0) {
                String p = PREFIXES[r.nextInt(PREFIXES.length)];
                if (s.uri(p) != null) {
                    ap = p;
                }
            }
            String al = name(r);
            String auri = ap.isEmpty() ? "" : s.uri(ap);
            String key = auri + "|" + al;
            if (keys.contains(key) || (ap.isEmpty() && al.equals("xmlns"))) {
                continue;
            }
            keys.add(key);
            attrs.add(new GAttr(ap, al, auri, text(r, 4)));
        }
        if (r.nextInt(5) == 0 && !keys.contains("http://www.w3.org/XML/1998/namespace|lang")) {
            attrs.add(new GAttr("xml", "lang", "http://www.w3.org/XML/1998/namespace", "en"));
        }
        boolean empty = depth >= maxDepth || budget[0] <= 0 || r.nextInt(6) == 0;
        if (empty) {
            e.empty(prefix, local, ns, decls, attrs);
            return;
        }
        e.start(prefix, local, ns, decls, attrs);
        int children = r.nextInt(6);
        for (int i = 0; i < children && budget[0] > 0; i++) {
            switch (r.nextInt(7)) {
                case 0, 1 -> element(e, r, s, depth + 1, maxDepth, budget);
                case 2, 3 -> e.text(text(r, 6));
                case 4 -> {
                    String c = text(r, 3).replace("]]>", "]] >").replace("\r", "");
                    e.cdata(c);
                }
                case 5 -> e.comment(text(r, 2).replace("-", "_").replace("\r", ""));
                default -> e.pi("t" + r.nextInt(5), text(r, 2).replace("?>", "? >").replace("\r", "").stripLeading());
            }
        }
        e.end();
    }

    private static String text(SplittableRandom r, int maxParts) {
        int n = r.nextInt(maxParts + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(TEXT_PARTS[r.nextInt(TEXT_PARTS.length)]);
        }
        return sb.toString();
    }
}
