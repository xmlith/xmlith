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
package io.github.xmlith.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.Bindings;

/**
 * Record transforms against an independent DOM reference (random documents × random specs): the native NDJSON output
 * equals the reference serialization of the same specification (selection, value paths, groups, repeated values,
 * missing/empty/nil, STRING/LONG/DECIMAL conversion, REJECT_RECORD on contract or conversion violations).
 */
class TransformDifferentialTest {
    static final XmlEngine E = XmlEngine.secure();
    static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";
    static final String[] V = {"1", "-2", "3.50", "007", " 7 ", "", "abc", "x\"y", "a&amp;b", "0.00", "12345678901234567890"};

    record F(String name, String path, FieldType type, boolean many) {
    }

    static String doc(SplittableRandom r) {
        StringBuilder b = new StringBuilder("<r xmlns:xsi='" + XSI + "'>");
        for (int i = 0, n = r.nextInt(5); i < n; i++) {
            b.append("<a").append(r.nextBoolean() ? " k='" + V[r.nextInt(V.length)] + "'" : "").append('>');
            for (int k = 0, m = r.nextInt(6); k < m; k++) {
                String v = V[r.nextInt(V.length)];
                switch (r.nextInt(6)) {
                    case 0 -> b.append("<b>").append(v).append("</b>");
                    case 1 -> b.append("<c k='").append(V[r.nextInt(V.length)]).append("'>").append(v).append("</c>");
                    case 2 -> b.append("<x><b>").append(v).append("</b></x>");
                    case 3 -> b.append("<g k='").append(V[r.nextInt(V.length)]).append("'><v>").append(v).append("</v></g>");
                    case 4 -> b.append("<b xsi:nil='true'/>");
                    default -> b.append("<b>").append(v).append("<z/></b>");
                }
            }
            b.append("</a>");
        }
        return b.append("</r>").toString();
    }

    static List<F> spec(SplittableRandom r) {
        String[] paths = {"@k", "b", "c", "c/@k", "x/b"};
        FieldType[] types = {FieldType.STRING, FieldType.LONG, FieldType.DECIMAL};
        List<F> fs = new ArrayList<>();
        for (int i = 0, n = 1 + r.nextInt(4); i < n; i++) {
            String p = paths[r.nextInt(paths.length)];
            fs.add(new F("f" + i, p, types[r.nextInt(types.length)], !p.startsWith("@") && r.nextBoolean()));
        }
        return fs;
    }


    record V2(String s, boolean nil, boolean complex) {
    }

    static List<V2> values(Element ctx, String path) {
        List<Element> set = List.of(ctx);
        String[] parts = path.split("/");
        String attr = null;
        for (String p : parts) {
            if (p.startsWith("@")) {
                attr = p.substring(1);
                break;
            }
            List<Element> next = new ArrayList<>();
            for (Element e : set) {
                for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                    if (c instanceof Element ce && ce.getLocalName().equals(p) && ce.getNamespaceURI() == null) {
                        next.add(ce);
                    }
                }
            }
            set = next;
        }
        List<V2> out = new ArrayList<>();
        for (Element e : set) {
            if (attr != null) {
                if (e.hasAttributeNS(null, attr)) {
                    out.add(new V2(e.getAttributeNS(null, attr), false, false));
                }
                continue;
            }
            if (e.hasAttributeNS(XSI, "nil") && e.getAttributeNS(XSI, "nil").strip().equals("true")) {
                out.add(new V2("", true, false));
                continue;
            }
            StringBuilder b = new StringBuilder();
            boolean complex = false;
            for (Node c = e.getFirstChild(); c != null; c = c.getNextSibling()) {
                if (c instanceof Element) {
                    complex = true;
                } else if (c.getNodeType() == Node.TEXT_NODE || c.getNodeType() == Node.CDATA_SECTION_NODE) {
                    b.append(c.getNodeValue());
                }
            }
            out.add(new V2(complex ? "" : b.toString(), false, complex));
        }
        return out;
    }

    /** Converted JSON text or null when the value is not convertible. */
    static String convert(String s, FieldType t) {
        String v = s.strip();
        switch (t) {
            case STRING -> {
                return json(s);
            }
            case LONG -> {
                if (!v.matches("[+-]?[0-9]+")) {
                    return null;
                }
                try {
                    return Long.toString(Long.parseLong(v.startsWith("+") ? v.substring(1) : v));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            default -> {
                if (!v.matches("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)")) {
                    return null;
                }
                return new BigDecimal(v.startsWith("+") ? v.substring(1) : v).toPlainString();
            }
        }
    }

    static String json(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\t' -> b.append("\\t");
                case '\r' -> b.append("\\r");
                default -> b.append(ch);
            }
        }
        return b.append('"').toString();
    }

    static String reference(byte[] xml, List<F> spec, boolean group, long[] rejected) throws Exception {
        var f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        var d = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        StringBuilder out = new StringBuilder();
        for (Node rec = d.getDocumentElement().getFirstChild(); rec != null; rec = rec.getNextSibling()) {
            if (!(rec instanceof Element a) || !a.getLocalName().equals("a")) {
                continue;
            }
            StringBuilder o = new StringBuilder("{");
            boolean bad = false;
            for (F fl : spec) {
                List<V2> vs = values(a, fl.path());
                if (vs.size() > (fl.many() ? 5 : 1) || vs.stream().anyMatch(V2::complex)) {
                    bad = true;
                    break;
                }
                List<String> js = new ArrayList<>();
                for (V2 v : vs) {
                    if (v.nil()) {
                        js.add("null");
                        continue;
                    }
                    String c = convert(v.s(), fl.type());
                    if (c == null) {
                        bad = true;
                        break;
                    }
                    js.add(c);
                }
                if (bad) {
                    break;
                }
                o.append(o.length() > 1 ? "," : "").append('"').append(fl.name()).append("\":");
                o.append(fl.many() ? "[" + String.join(",", js) + "]" : js.isEmpty() ? "null" : js.get(0));
            }
            if (!bad && group) {
                StringBuilder g = new StringBuilder("[");
                for (Node c = a.getFirstChild(); c != null; c = c.getNextSibling()) {
                    if (c instanceof Element ge && ge.getLocalName().equals("g")) {
                        String k = ge.getAttribute("k");
                        List<V2> vs = values(ge, "v");
                        g.append(g.length() > 1 ? "," : "").append("{\"k\":").append(json(k)).append(",\"v\":")
                                .append(vs.isEmpty() ? "null" : json(vs.get(0).s())).append('}');
                    }
                }
                o.append(o.length() > 1 ? "," : "").append("\"g\":").append(g).append(']');
            }
            if (bad) {
                rejected[0]++;
                continue;
            }
            out.append(o).append("}\n");
        }
        return out.toString();
    }

    @Test
    void randomSpecsMatchTheReference() throws Exception {
        long seed = Long.getLong("xmlith.transformSeed", 8101);
        long secs = Long.getLong("xmlith.fuzzSeconds", 0);
        long deadline = System.nanoTime() + secs * 1_000_000_000L;
        SplittableRandom r = new SplittableRandom(seed);
        int n = secs > 0 ? Integer.MAX_VALUE : 3000;
        long records = 0;
        long cases = 0;
        for (int i = 0; i < n && (secs == 0 || System.nanoTime() < deadline); i++) {
            String xml = doc(r);
            byte[] x = xml.getBytes(StandardCharsets.UTF_8);
            List<F> spec = spec(r);
            boolean group = r.nextBoolean();
            RecordTransform t = Transform.records("/r/a", Namespaces.none()).onError(OnError.REJECT_RECORD);
            for (F fl : spec) {
                FieldSpec fs = FieldSpec.of(fl.name(), fl.path(), fl.type()).nillable();
                t.field(fl.many() ? fs.many(5) : fs);
            }
            if (group) {
                t.group("g", "g", 0, 100, g -> g.field("k", "@k", FieldType.STRING).field("v", "v", FieldType.STRING));
            }
            long[] rej = {0};
            String want = reference(x, spec, group, rej);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            TransformStats st;
            try (XmlCursor c = E.open(XmlSource.bytes(x))) {
                st = t.toNdjson().execute(c, Bindings.none(), null, bo, 1L << 30);
            }
            assertEquals(want, bo.toString(StandardCharsets.UTF_8), "spec " + spec + " group=" + group + "\n" + xml);
            assertEquals(rej[0], st.rejected(), "rejections, spec " + spec + "\n" + xml);
            records += st.emitted();
            cases++;
        }
        String summary = "target=transformDifferential seed=" + seed + " cases=" + cases + " emitted=" + records + " failures=0";
        Path out = Path.of("target/fuzz");
        Files.createDirectories(out);
        Files.writeString(out.resolve(secs > 0 ? "timed-transform.txt" : "property-transform.txt"), summary + "\n");
        assertTrue(records > 1000 || secs > 0, summary);
    }
}
