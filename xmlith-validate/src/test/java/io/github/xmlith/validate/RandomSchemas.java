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
package io.github.xmlith.validate;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Random schema and instance generator for differential property tests and timed fuzzing. Schemas mix in-profile
 * constructs with deliberately tricky ones (name clashes that break determinism, inconsistent facets, out-of-range
 * literals); instances are sampled from the generator's own model with random cardinality and value mutations.
 */
final class RandomSchemas {
    static final String NS = "urn:p";
    static final String[] NAMES = {"a", "b", "c", "d", "e"};

    final Random r;
    int typeCounter;
    final StringBuilder globals = new StringBuilder();

    RandomSchemas(long seed) {
        this.r = new Random(seed);
    }

    /** Generated simple type: schema text (attribute or anonymous definition) and value pool. */
    record SType(String typeAttr, String anon, String[] pool) {
        String ref() {
            return typeAttr != null ? " type='" + typeAttr + "'" : "";
        }
    }

    /** Generated particle. kind: 0 leaf, 1 seq, 2 choice, 3 all. */
    static final class P {
        int kind;
        long min = 1;
        long max = 1;
        String name;
        SType simple;
        CType complex;
        List<P> kids = new ArrayList<>();
        boolean nillable;
        String fixed;
        String dflt;
    }

    static final class CType {
        P model;
        boolean mixed;
        List<String[]> attrs = new ArrayList<>(); // name, use, typeAttr, anon, default, fixed
        List<SType> attrTypes = new ArrayList<>();
        SType simpleContent;
    }

    static final String[] STR_POOL = {"", "a", "ab", "abc", " a b ", "abcdefgh", "A", "x y", "é", "&#x10000;x", "  ", "a\tb", "12", "_n", "n:m"};
    static final String[] INT_POOL = {"0", "1", "-1", "5", "10", "127", "128", "-129", "255", "1000", "70000", "2147483648", "99999999999999999999",
        "1.0", "+5", " 7 ", "x", "", "-0", "0010"};
    static final String[] DEC_POOL = {"0", "1.5", "0.05", "123.456", "-0", "1.", ".5", ".", "12345.6", "-2.25", "100", "1e2", "0.000", "+3.14"};
    static final String[] BOOL_POOL = {"true", "false", "1", "0", "TRUE", "yes", " true "};
    static final String[] DATE_POOL = {"2024-02-29", "2023-02-29", "2024-01-01Z", "2024-13-01", "0001-01-01", "10000-12-31", "2024-01-01+14:00", "x"};
    static final String[] DT_POOL = {"2024-01-01T00:00:00", "2024-01-01T24:00:00", "2024-01-01T12:00:00.5Z", "2024-01-01", "2024-01-01T12:00"};
    static final String[] FLT_POOL = {"1", "1.5e3", "INF", "-INF", "NaN", "+INF", "1e400", "-0", "0.1", "1e", ".5"};

    SType simpleType() {
        int k = r.nextInt(12);
        String base;
        String[] pool;
        switch (k) {
            case 0, 1 -> {
                base = pick("xs:string", "xs:token", "xs:normalizedString", "xs:NCName", "xs:language", "xs:NMTOKEN");
                pool = STR_POOL;
            }
            case 2, 3 -> {
                base = pick("xs:int", "xs:byte", "xs:short", "xs:long", "xs:integer", "xs:unsignedByte", "xs:positiveInteger", "xs:nonNegativeInteger");
                pool = INT_POOL;
            }
            case 4, 5 -> {
                base = "xs:decimal";
                pool = DEC_POOL;
            }
            case 6 -> {
                base = "xs:boolean";
                pool = BOOL_POOL;
            }
            case 7 -> {
                base = pick("xs:date", "xs:dateTime");
                pool = base.equals("xs:date") ? DATE_POOL : DT_POOL;
            }
            case 8 -> {
                base = pick("xs:float", "xs:double");
                pool = FLT_POOL;
            }
            default -> {
                base = pick("xs:string", "xs:int", "xs:decimal");
                pool = base.equals("xs:string") ? STR_POOL : base.equals("xs:int") ? INT_POOL : DEC_POOL;
            }
        }
        if (r.nextInt(2) == 0) {
            return new SType(base, null, pool);
        }
        StringBuilder f = new StringBuilder();
        boolean str = pool == STR_POOL;
        boolean num = pool == INT_POOL || pool == DEC_POOL || pool == FLT_POOL;
        int n = 1 + (r.nextInt(4) == 0 ? 1 : 0);
        for (int i = 0; i < n; i++) {
            int which = r.nextInt(6);
            if (str && which < 3) {
                f.append("<xs:").append(pick("length", "minLength", "maxLength")).append(" value='").append(r.nextInt(5)).append("'/>");
            } else if (num && which < 2) {
                f.append("<xs:").append(pick("minInclusive", "maxInclusive", "minExclusive", "maxExclusive")).append(" value='")
                        .append(pick(pool == FLT_POOL ? new String[] {"0", "1.5", "-1", "100"} : new String[] {"0", "1", "-1", "10", "127", "1.5", "100"}))
                        .append("'/>");
            } else if ((pool == INT_POOL || pool == DEC_POOL) && which < 4) {
                f.append("<xs:").append(pick("totalDigits", "fractionDigits")).append(" value='").append(r.nextInt(5)).append("'/>");
            } else if (which < 5 && pool != BOOL_POOL && pool != DATE_POOL && pool != DT_POOL) {
                int m = 1 + r.nextInt(3);
                for (int j = 0; j < m; j++) {
                    f.append("<xs:enumeration value='").append(r.nextInt(6) == 0 ? pick(pool) : pick(enumPool(pool))).append("'/>");
                }
            } else if (str) {
                f.append("<xs:whiteSpace value='").append(pick("preserve", "replace", "collapse")).append("'/>");
            }
        }
        String def = "<xs:restriction base='" + base + "'>" + f + "</xs:restriction>";
        if (r.nextInt(3) == 0) {
            String name = "T" + (typeCounter++);
            globals.append("<xs:simpleType name='").append(name).append("'>").append(def).append("</xs:simpleType>");
            return new SType("p:" + name, null, pool);
        }
        return new SType(null, "<xs:simpleType>" + def + "</xs:simpleType>", pool);
    }

    static String[] enumPool(String[] pool) {
        if (pool == STR_POOL) {
            return new String[] {"a", "ab", "abc", "A", "x y"};
        }
        if (pool == INT_POOL) {
            return new String[] {"0", "1", "5", "10"};
        }
        if (pool == DEC_POOL) {
            return new String[] {"0", "1.5", "100", "0.05"};
        }
        return new String[] {"1", "1.5e3", "INF", "NaN", "0.1"};
    }

    String pick(String... s) {
        return s[r.nextInt(s.length)];
    }

    long occ() {
        return switch (r.nextInt(8)) {
            case 0 -> 0;
            case 1, 2 -> 2;
            case 3 -> 3;
            default -> 1;
        };
    }

    P particle(int depth) {
        P p = new P();
        boolean leaf = depth >= 3 || r.nextInt(3) > 0;
        if (leaf) {
            p.kind = 0;
            p.name = pick(NAMES);
            if (depth < 3 && r.nextInt(6) == 0) {
                p.complex = complexType(depth + 1);
            } else {
                p.simple = simpleType();
                if (r.nextInt(8) == 0) {
                    p.nillable = true;
                }
                if (r.nextInt(10) == 0) {
                    String v = pick(p.simple.pool());
                    if (r.nextBoolean()) {
                        p.fixed = v;
                    } else {
                        p.dflt = v;
                    }
                }
            }
        } else {
            p.kind = 1 + r.nextInt(2);
            int n = 1 + r.nextInt(3);
            for (int i = 0; i < n; i++) {
                p.kids.add(particle(depth + 1));
            }
        }
        p.min = occ();
        p.max = r.nextInt(5) == 0 ? Long.MAX_VALUE : Math.max(p.min, occ());
        if (r.nextInt(25) == 0) {
            p.max = Math.max(0, p.min - 1); // sometimes invalid: min > max
        }
        return p;
    }

    CType complexType(int depth) {
        CType t = new CType();
        int shape = r.nextInt(10);
        if (shape == 0) {
            t.simpleContent = simpleType();
        } else if (shape == 1) {
            P all = new P();
            all.kind = 3;
            all.min = r.nextInt(2);
            int n = 1 + r.nextInt(3);
            for (int i = 0; i < n; i++) {
                P l = new P();
                l.kind = 0;
                l.name = NAMES[i];
                l.simple = simpleType();
                l.min = r.nextInt(2);
                l.max = 1;
                all.kids.add(l);
            }
            t.model = all;
        } else if (shape != 2) {
            t.model = particle(depth);
            t.mixed = r.nextInt(8) == 0;
        }
        int na = r.nextInt(3);
        for (int i = 0; i < na; i++) {
            SType st = simpleType();
            String use = pick("optional", "required", "optional");
            String dv = null;
            String fv = null;
            if (r.nextInt(5) == 0) {
                if (r.nextBoolean()) {
                    fv = pick(st.pool());
                } else if (use.equals("optional")) {
                    dv = pick(st.pool());
                }
            }
            t.attrs.add(new String[] {"x" + i, use, st.typeAttr(), st.anon(), dv, fv});
            t.attrTypes.add(st);
        }
        return t;
    }


    String schema(P root) {
        String body = elementDecl(root, true);
        return "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:p='" + NS + "' targetNamespace='" + NS
                + "' elementFormDefault='qualified'>" + body + globals + "</xs:schema>";
    }

    private static String occurs(P p) {
        return (p.min != 1 ? " minOccurs='" + p.min + "'" : "") + (p.max != 1 ? " maxOccurs='" + (p.max == Long.MAX_VALUE ? "unbounded" : p.max) + "'" : "");
    }

    String elementDecl(P p, boolean global) {
        StringBuilder b = new StringBuilder("<xs:element name='").append(global ? "root" : p.name).append("'");
        if (!global) {
            b.append(occurs(p));
        }
        if (p.nillable) {
            b.append(" nillable='true'");
        }
        if (p.fixed != null) {
            b.append(" fixed='").append(p.fixed).append("'");
        }
        if (p.dflt != null) {
            b.append(" default='").append(p.dflt).append("'");
        }
        if (p.simple != null) {
            b.append(p.simple.ref()).append('>');
            if (p.simple.anon() != null) {
                b.append(p.simple.anon());
            }
        } else {
            b.append('>').append(complexText(p.complex));
        }
        return b.append("</xs:element>").toString();
    }

    String complexText(CType t) {
        StringBuilder b = new StringBuilder("<xs:complexType").append(t.mixed ? " mixed='true'" : "").append('>');
        StringBuilder attrs = new StringBuilder();
        for (String[] a : t.attrs) {
            attrs.append("<xs:attribute name='").append(a[0]).append("' use='").append(a[1]).append("'");
            if (a[2] != null) {
                attrs.append(" type='").append(a[2]).append("'");
            }
            if (a[4] != null) {
                attrs.append(" default='").append(a[4]).append("'");
            }
            if (a[5] != null) {
                attrs.append(" fixed='").append(a[5]).append("'");
            }
            attrs.append('>').append(a[3] == null ? "" : a[3]).append("</xs:attribute>");
        }
        if (t.simpleContent != null) {
            String base = t.simpleContent.typeAttr() != null ? t.simpleContent.typeAttr() : "xs:string";
            b.append("<xs:simpleContent><xs:extension base='").append(base).append("'>").append(attrs).append("</xs:extension></xs:simpleContent>");
        } else {
            if (t.model != null) {
                b.append(group(t.model));
            }
            b.append(attrs);
        }
        return b.append("</xs:complexType>").toString();
    }

    String group(P p) {
        if (p.kind == 0) {
            return elementDecl(p, false);
        }
        String tag = p.kind == 1 ? "sequence" : p.kind == 2 ? "choice" : "all";
        StringBuilder b = new StringBuilder("<xs:").append(tag).append(occurs(p)).append('>');
        for (P k : p.kids) {
            b.append(group(k));
        }
        return b.append("</xs:").append(tag).append('>').toString();
    }


    String instance(P root) {
        StringBuilder b = new StringBuilder();
        element(root, "root", b, true);
        return b.toString();
    }

    private int count(P p) {
        long hi = p.max == Long.MAX_VALUE ? 4 : p.max;
        int c = (int) (p.min + r.nextInt((int) Math.max(1, hi - p.min + 1)));
        if (r.nextInt(12) == 0) {
            c += r.nextBoolean() ? 1 : -1;
        }
        return Math.max(0, c);
    }

    private void element(P p, String name, StringBuilder b, boolean root) {
        b.append('<').append(name);
        if (root) {
            b.append(" xmlns='").append(NS).append("' xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'");
        }
        if (p.complex != null) {
            for (int i = 0; i < p.complex.attrs.size(); i++) {
                String[] a = p.complex.attrs.get(i);
                if (a[1].equals("required") || r.nextBoolean()) {
                    if (r.nextInt(15) != 0) {
                        b.append(' ').append(a[0]).append("='").append(pick(p.complex.attrTypes.get(i).pool())).append("'");
                    }
                }
            }
            if (r.nextInt(30) == 0) {
                b.append(" zz='1'");
            }
        }
        boolean nil = p.nillable && r.nextInt(3) == 0;
        if (nil) {
            b.append(" xsi:nil='true'");
        }
        b.append('>');
        if (nil && r.nextInt(3) > 0) {
            b.append("</").append(name).append('>');
            return;
        }
        if (p.simple != null) {
            if (!(p.fixed != null || p.dflt != null) || r.nextInt(3) > 0) {
                b.append(pick(p.simple.pool()));
            }
        } else if (p.complex.simpleContent != null) {
            b.append(pick(p.complex.simpleContent.pool()));
        } else if (p.complex.model != null) {
            if (p.complex.mixed && r.nextBoolean()) {
                b.append("text");
            }
            content(p.complex.model, b);
            if (r.nextInt(20) == 0) {
                b.append(r.nextBoolean() ? "stray" : "<zz/>");
            }
        } else if (r.nextInt(6) == 0) {
            b.append(r.nextBoolean() ? " " : "x");
        }
        b.append("</").append(name).append('>');
    }

    private void content(P p, StringBuilder b) {
        int n = count(p);
        for (int i = 0; i < n; i++) {
            switch (p.kind) {
                case 0 -> element(p, p.name, b, false);
                case 1 -> {
                    for (P k : p.kids) {
                        content(k, b);
                    }
                }
                case 2 -> content(p.kids.get(r.nextInt(p.kids.size())), b);
                default -> {
                    List<P> ks = new ArrayList<>(p.kids);
                    java.util.Collections.shuffle(ks, r);
                    for (P k : ks) {
                        content(k, b);
                    }
                }
            }
        }
    }

    /** One random root element declaration. */
    P root() {
        P p = new P();
        p.kind = 0;
        p.name = "root";
        p.complex = complexType(0);
        return p;
    }
}
