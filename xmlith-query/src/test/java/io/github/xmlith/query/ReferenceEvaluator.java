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
package io.github.xmlith.query;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.query.internal.NameTest;
import io.github.xmlith.query.internal.PathSpec;
import io.github.xmlith.query.internal.Program;
import io.github.xmlith.query.internal.VPath;

/**
 * Independent reference semantics of PathExpr v2 over a JDK DOM: whole sequences, BigDecimal values, no
 * three-valued shortcuts, no shared code with the engine's evaluators beyond the compiled AST. Test oracle only.
 */
final class ReferenceEvaluator {
    static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    /** One result: kind, value, nil, complex. */
    record Item(String kind, String value, boolean nil, boolean complex) {
    }

    /** A reference run outcome: results or an error code. */
    record Outcome(List<Item> items, XmlErrorCode error) {
    }

    static final class RefError extends RuntimeException {
        final XmlErrorCode code;

        RefError(XmlErrorCode code) {
            super(code.name(), null, false, false);
            this.code = code;
        }
    }

    private final Document doc;
    private final Map<Node, Integer> order = new IdentityHashMap<>();
    private final boolean strict;

    ReferenceEvaluator(byte[] xml, boolean strict) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        f.setCoalescing(false);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        this.strict = strict;
        number(doc.getDocumentElement());
    }

    private void number(Node root) {
        List<Node> stack = new ArrayList<>();
        stack.add(root);
        while (!stack.isEmpty()) {
            Node n = stack.remove(stack.size() - 1);
            order.put(n, order.size());
            List<Node> kids = new ArrayList<>();
            for (Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
                kids.add(c);
            }
            for (int i = kids.size() - 1; i >= 0; i--) {
                stack.add(kids.get(i));
            }
        }
    }

    Outcome run(PathSpec spec, Map<String, Object> vars) {
        try {
            List<Node> set = new ArrayList<>();
            Element root = doc.getDocumentElement();
            for (int i = 0; i < spec.steps.length; i++) {
                PathSpec.Step st = spec.steps[i];
                List<Node> next = new ArrayList<>();
                if (i == 0) {
                    if (st.descendant) {
                        collectDesc(doc, st.test, next);
                    } else if (matches(st.test, root)) {
                        next.add(root);
                    }
                } else {
                    for (Node p : set) {
                        if (st.descendant) {
                            collectDesc(p, st.test, next);
                        } else {
                            for (Node c = p.getFirstChild(); c != null; c = c.getNextSibling()) {
                                if (c instanceof Element e && matches(st.test, e)) {
                                    next.add(e);
                                }
                            }
                        }
                    }
                }
                next = sortUnique(next);
                if (st.predicate != null) {
                    List<Node> keep = new ArrayList<>();
                    for (Node n : next) {
                        if (eval(st.predicate, (Element) n, vars)) {
                            keep.add(n);
                        }
                    }
                    next = keep;
                }
                set = next;
            }
            List<Item> out = new ArrayList<>();
            switch (spec.terminal) {
                case PathSpec.TERM_ATTRIBUTE -> {
                    for (Node n : set) {
                        Attr a = attr((Element) n, spec.terminalAttr);
                        if (a != null) {
                            out.add(new Item("ATTRIBUTE", a.getValue(), false, false));
                        }
                    }
                }
                case PathSpec.TERM_TEXT -> {
                    List<Node> texts = new ArrayList<>();
                    for (Node n : set) {
                        for (Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
                            if (c.getNodeType() == Node.TEXT_NODE || c.getNodeType() == Node.CDATA_SECTION_NODE) {
                                texts.add(c);
                            }
                        }
                    }
                    for (Node t : sortUnique(texts)) {
                        out.add(new Item("TEXT", t.getNodeValue(), false, false));
                    }
                }
                default -> {
                    for (Node n : set) {
                        Val v = value((Element) n);
                        out.add(new Item("ELEMENT", v.s, v.nil, v.complex));
                    }
                }
            }
            return new Outcome(out, null);
        } catch (RefError e) {
            return new Outcome(null, e.code);
        }
    }

    private List<Node> sortUnique(List<Node> l) {
        List<Node> r = new ArrayList<>(new java.util.LinkedHashSet<>(l));
        r.sort((x, y) -> Integer.compare(order.get(x), order.get(y)));
        return r;
    }

    private void collectDesc(Node p, NameTest t, List<Node> out) {
        List<Node> stack = new ArrayList<>();
        for (Node c = p.getLastChild(); c != null; c = c.getPreviousSibling()) {
            stack.add(c);
        }
        while (!stack.isEmpty()) {
            Node n = stack.remove(stack.size() - 1);
            if (n instanceof Element e) {
                if (matches(t, e)) {
                    out.add(e);
                }
                for (Node c = n.getLastChild(); c != null; c = c.getPreviousSibling()) {
                    stack.add(c);
                }
            }
        }
    }

    private static String uri(Node n) {
        return n.getNamespaceURI() == null ? "" : n.getNamespaceURI();
    }

    private static boolean matches(NameTest t, Element e) {
        return (t.uri == null || t.uri.equals(uri(e))) && (t.local == null || t.local.equals(e.getLocalName()));
    }

    private static Attr attr(Element e, NameTest t) {
        NamedNodeMap m = e.getAttributes();
        for (int i = 0; i < m.getLength(); i++) {
            Attr a = (Attr) m.item(i);
            if ("http://www.w3.org/2000/xmlns/".equals(a.getNamespaceURI())) {
                continue;
            }
            if (t.uri.equals(uri(a)) && t.local.equals(a.getLocalName())) {
                return a;
            }
        }
        return null;
    }


    record Val(String s, boolean nil, boolean complex) {
    }

    static Val value(Element e) {
        String nil = e.getAttributeNS(XSI, "nil").strip();
        if (e.hasAttributeNS(XSI, "nil") && (nil.equals("true") || nil.equals("1"))) {
            return new Val("", true, false);
        }
        StringBuilder b = new StringBuilder();
        for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element) {
                return new Val("", false, true);
            }
            if (c.getNodeType() == Node.TEXT_NODE || c.getNodeType() == Node.CDATA_SECTION_NODE) {
                b.append(c.getNodeValue());
            }
        }
        return new Val(b.toString(), false, false);
    }

    private List<Val> values(Element ctx, VPath vp) {
        List<Element> set = new ArrayList<>();
        set.add(ctx);
        for (NameTest t : vp.steps) {
            List<Element> next = new ArrayList<>();
            for (Element p : set) {
                for (Node c = p.getFirstChild(); c != null; c = c.getNextSibling()) {
                    if (c instanceof Element e && matches(t, e)) {
                        next.add(e);
                    }
                }
            }
            set = next;
        }
        List<Val> out = new ArrayList<>();
        for (Element e : set) {
            switch (vp.terminal) {
                case VPath.ATTRIBUTE -> {
                    Attr a = attr(e, vp.attr);
                    if (a != null) {
                        out.add(new Val(a.getValue(), false, false));
                    }
                }
                case VPath.TEXT -> {
                    for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                        if (c.getNodeType() == Node.TEXT_NODE || c.getNodeType() == Node.CDATA_SECTION_NODE) {
                            out.add(new Val(c.getNodeValue(), false, false));
                        }
                    }
                }
                default -> out.add(value(e));
            }
        }
        return out;
    }


    private static final Object MISSING = new Object();

    private boolean eval(Program p, Element ctx, Map<String, Object> vars) {
        List<Object> st = new ArrayList<>();
        for (int pc = 0; pc < p.op.length; pc++) {
            int a = p.a[pc];
            switch (p.op[pc]) {
                case Program.STR -> st.add(p.stringText[a]);
                case Program.DEC -> st.add(p.decimals[a]);
                case Program.VAR -> {
                    Object v = vars.get(p.varNames[a]);
                    st.add(v);
                }
                case Program.PATH -> st.add(values(ctx, p.paths[a]));
                case Program.EXISTS -> st.add(!values(ctx, p.paths[a]).isEmpty());
                case Program.ISNULL -> st.add(values(ctx, p.paths[a]).stream().anyMatch(Val::nil));
                case Program.NOT -> st.add(!(Boolean) pop(st));
                case Program.AND -> {
                    boolean r = (Boolean) pop(st);
                    boolean l = (Boolean) pop(st);
                    st.add(l && r);
                }
                case Program.OR -> {
                    boolean r = (Boolean) pop(st);
                    boolean l = (Boolean) pop(st);
                    st.add(l || r);
                }
                case Program.CMP -> {
                    Object r = pop(st);
                    Object l = pop(st);
                    st.add(compare(l, r, a, p.b[pc]));
                }
                case Program.ADD, Program.SUB, Program.MUL -> {
                    Object r = dec(pop(st));
                    Object l = dec(pop(st));
                    if (l == MISSING || r == MISSING) {
                        st.add(MISSING);
                    } else {
                        BigDecimal x = (BigDecimal) l;
                        BigDecimal y = (BigDecimal) r;
                        BigDecimal z = p.op[pc] == Program.ADD ? x.add(y) : p.op[pc] == Program.SUB ? x.subtract(y) : x.multiply(y);
                        digits(z);
                        st.add(z);
                    }
                }
                case Program.ROUND -> {
                    Object x = dec(pop(st));
                    if (x == MISSING) {
                        st.add(MISSING);
                    } else {
                        try {
                            BigDecimal z = ((BigDecimal) x).setScale(a, RoundingMode.values()[p.b[pc]]);
                            digits(z);
                            st.add(z);
                        } catch (ArithmeticException e) {
                            throw new RefError(XmlErrorCode.QUERY_ARITHMETIC);
                        }
                    }
                }
                case Program.DIVIDE -> {
                    Object y = dec(pop(st));
                    Object x = dec(pop(st));
                    if (x == MISSING || y == MISSING) {
                        st.add(MISSING);
                    } else if (((BigDecimal) y).signum() == 0) {
                        throw new RefError(XmlErrorCode.QUERY_ARITHMETIC);
                    } else {
                        try {
                            BigDecimal z = ((BigDecimal) x).divide((BigDecimal) y, a, RoundingMode.values()[p.b[pc]]);
                            digits(z);
                            st.add(z);
                        } catch (ArithmeticException e) {
                            throw new RefError(XmlErrorCode.QUERY_ARITHMETIC);
                        }
                    }
                }
                case Program.LENGTH -> {
                    Object x = pop(st);
                    if (x instanceof String s) {
                        st.add(BigDecimal.valueOf(s.codePointCount(0, s.length())));
                    } else {
                        Val v = single(x);
                        if (v == null || v.nil) {
                            st.add(MISSING);
                        } else if (v.complex) {
                            mismatch();
                            st.add(MISSING);
                        } else {
                            st.add(BigDecimal.valueOf(v.s.codePointCount(0, v.s.length())));
                        }
                    }
                }
                case Program.STARTS, Program.ENDS, Program.CONTAINS -> {
                    Object needle = pop(st);
                    Object hay = pop(st);
                    String n;
                    if (needle instanceof String s) {
                        n = s;
                    } else {
                        Val v = single(needle);
                        if (v == null || v.nil) {
                            st.add(false);
                            continue;
                        }
                        if (v.complex) {
                            mismatch();
                            st.add(false);
                            continue;
                        }
                        n = v.s;
                    }
                    List<String> hs = new ArrayList<>();
                    if (hay instanceof String s) {
                        hs.add(s);
                    } else {
                        for (Val v : vals(hay)) {
                            if (v.nil) {
                                continue;
                            }
                            if (v.complex) {
                                mismatch();
                                continue;
                            }
                            hs.add(v.s);
                        }
                    }
                    int op = p.op[pc];
                    st.add(hs.stream().anyMatch(h -> op == Program.STARTS ? h.startsWith(n) : op == Program.ENDS ? h.endsWith(n)
                            : h.contains(n)));
                }
                default -> throw new IllegalStateException();
            }
        }
        return (Boolean) st.get(0);
    }

    private static Object pop(List<Object> st) {
        return st.remove(st.size() - 1);
    }

    @SuppressWarnings("unchecked")
    private static List<Val> vals(Object o) {
        return (List<Val>) o;
    }

    private static Val single(Object o) {
        List<Val> l = vals(o);
        if (l.size() > 1) {
            throw new RefError(XmlErrorCode.QUERY_CARDINALITY);
        }
        return l.isEmpty() ? null : l.get(0);
    }

    private void mismatch() {
        if (strict) {
            throw new RefError(XmlErrorCode.QUERY_TYPE_ERROR);
        }
    }

    private static void digits(BigDecimal z) {
        if (z.precision() > 1000) {
            throw new RefError(XmlErrorCode.QUERY_LIMIT);
        }
    }

    private Object dec(Object o) {
        if (o instanceof BigDecimal || o == MISSING) {
            return o;
        }
        Val v = single(o);
        if (v == null || v.nil) {
            return MISSING;
        }
        if (v.complex) {
            mismatch();
            return MISSING;
        }
        BigDecimal d = decimal(v.s);
        if (d == null) {
            mismatch();
            return MISSING;
        }
        return d;
    }

    /** xs:decimal lexical (whitespace-collapsed, no exponent), independent of the engine's DecimalText. */
    static BigDecimal decimal(String s) {
        String t = s.strip();
        if (t.isEmpty() || t.chars().anyMatch(ch -> ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r')) {
            return null;
        }
        int i = 0;
        if (t.charAt(0) == '+' || t.charAt(0) == '-') {
            i++;
        }
        int digits = 0;
        boolean dot = false;
        for (; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
            } else if (c == '.' && !dot) {
                dot = true;
            } else {
                return null;
            }
        }
        if (digits == 0) {
            return null;
        }
        String u = t.startsWith("+") ? t.substring(1) : t;
        if (u.startsWith(".")) {
            u = "0" + u;
        } else if (u.startsWith("-.")) {
            u = "-0" + u.substring(1);
        }
        if (u.endsWith(".")) {
            u = u.substring(0, u.length() - 1);
        }
        return new BigDecimal(u, MathContext.UNLIMITED);
    }

    private boolean compare(Object l, Object r, int op, int mode) {
        if (mode == Program.BOOLEAN_MODE) {
            return holds(op, Boolean.compare((Boolean) l, (Boolean) r));
        }
        if (mode == Program.NUMERIC_MODE) {
            if (l == MISSING || r == MISSING) {
                return false;
            }
            List<BigDecimal> ls = nums(l);
            List<BigDecimal> rs = nums(r);
            for (BigDecimal x : ls) {
                for (BigDecimal y : rs) {
                    if (holds(op, x.compareTo(y))) {
                        return true;
                    }
                }
            }
            return false;
        }
        List<String> ls = strs(l);
        List<String> rs = strs(r);
        for (String x : ls) {
            for (String y : rs) {
                if (holds(op, codePointCompare(x, y))) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<BigDecimal> nums(Object o) {
        if (o instanceof BigDecimal d) {
            return List.of(d);
        }
        List<BigDecimal> r = new ArrayList<>();
        for (Val v : vals(o)) {
            if (v.nil) {
                continue;
            }
            if (v.complex) {
                mismatch();
                continue;
            }
            BigDecimal d = decimal(v.s);
            if (d == null) {
                mismatch();
                continue;
            }
            r.add(d);
        }
        return r;
    }

    private List<String> strs(Object o) {
        if (o instanceof String s) {
            return List.of(s);
        }
        List<String> r = new ArrayList<>();
        for (Val v : vals(o)) {
            if (v.nil) {
                continue;
            }
            if (v.complex) {
                mismatch();
                continue;
            }
            r.add(v.s);
        }
        return r;
    }

    static int codePointCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) {
                return Integer.compare(x, y);
            }
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private static boolean holds(int op, int c) {
        return switch (op) {
            case Program.EQ -> c == 0;
            case Program.NE -> c != 0;
            case Program.LT -> c < 0;
            case Program.LE -> c <= 0;
            case Program.GT -> c > 0;
            default -> c >= 0;
        };
    }
}
