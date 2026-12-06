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

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathFactory;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmItem;
import net.sf.saxon.s9api.XdmNode;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.Record;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;
import io.github.xmlith.query.Bindings;
import io.github.xmlith.query.IndexOptions;
import io.github.xmlith.query.IndexSource;
import io.github.xmlith.query.Query;
import io.github.xmlith.query.QueryPlan;
import io.github.xmlith.query.QueryValue;
import io.github.xmlith.query.XmlIndex;

/**
 * P6-v1 rows (docs/performance/methodology.md). A row prepares a structure from the input bytes (owned copy,
 * parse, build), compiles the dataset's four queries, and executes compiled query k against the structure, folding
 * every result value into a checksum (or collecting it, for the preflight). VTD_XML is supplied by the isolated,
 * undistributed {@code xmlith-benchmarks-vtd} harness (GPL-2.0) through {@link #VTD_CLASS}.
 */
public final class P6Rows {
    private P6Rows() {
    }

    public static final String TX = "urn:example:tx";
    public static final String ORD = "urn:example:orders";
    public static final List<String> DATASETS = List.of("C03-1M", "C03-10M", "ORD-1M", "ORD-10M");
    public static final List<String> GATED = List.of("NATIVE_INDEXED", "JDK_DOM_XPATH", "SAXON_HE", "VTD_XML");
    public static final List<String> COMPETITORS = List.of("JDK_DOM_XPATH", "SAXON_HE", "VTD_XML");
    public static final List<String> REPORTED = List.of("NATIVE_STREAMING", "M2_PROJECTION");
    public static final String VTD_CLASS = "io.github.xmlith.bench.vtd.VtdRow";
    static final XmlEngine ENGINE = XmlEngine.secure();

    /** {native PathExpr v2, XPath 1.0} for Q1..Q8 (preregistered). */
    public static final String[][] QUERIES = {
        {"//t:Transaction[@currency = 'EUR']/t:Id", "//t:Transaction[@currency = 'EUR']/t:Id"},
        {"/t:Transactions/t:Transaction[t:Amount > 900]/t:Reference", "/t:Transactions/t:Transaction[t:Amount > 900]/t:Reference"},
        {"//t:Merchant[t:Country = 'DE' and t:Category > 5000]/t:City", "//t:Merchant[t:Country = 'DE' and t:Category > 5000]/t:City"},
        {"//t:Tags/t:Tag", "//t:Tags/t:Tag"},
        {"//o:Line[@qty >= 18]/@sku", "//o:Line[@qty >= 18]/@sku"},
        {"/o:Orders/o:Order[o:Customer/@tier = 'gold']/@id", "/o:Orders/o:Order[o:Customer/@tier = 'gold']/@id"},
        {"//o:Customer[exists(o:Email)]/o:Name", "//o:Customer[o:Email]/o:Name"},
        {"/o:Orders/o:Order[@status = 'shipped' and o:Total > 2000]/o:Total", "/o:Orders/o:Order[@status = 'shipped' and o:Total > 2000]/o:Total"},
    };

    /** Query ids (0-based into {@link #QUERIES}) of a dataset. */
    public static int[] queries(String dataset) {
        return dataset.startsWith("C03") ? new int[] {0, 1, 2, 3} : new int[] {4, 5, 6, 7};
    }

    public static Map<String, String> prefixes() {
        return Map.of("t", TX, "o", ORD);
    }

    /** Value consumer: a checksum, or a collector in the preflight. */
    public interface Out {
        void chars(CharSequence s);

        default void utf8(byte[] a, int o, int l) {
            chars(new String(a, o, l, java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    /** Folds values into a checksum (the timed consumer). */
    public static final class Sum implements Out {
        public long h;

        @Override
        public void chars(CharSequence s) {
            long x = h;
            for (int i = 0, n = s.length(); i < n; i++) {
                x = x * 31 + s.charAt(i);
            }
            h = x * 17 + 1;
        }

        @Override
        public void utf8(byte[] a, int o, int l) {
            long x = h;
            for (int i = o; i < o + l; i++) {
                x = x * 31 + a[i];
            }
            h = x * 17 + 1;
        }
    }

    /** Collects values (preflight). */
    public static final class Collect implements Out {
        public final List<String> values = new ArrayList<>();

        @Override
        public void chars(CharSequence s) {
            values.add(s.toString());
        }
    }

    /** A row: prepare, compile, query, close. */
    public interface Row {
        /** Acquire, parse and build the row's structure (null for streaming rows). */
        Object build(byte[] xml) throws Exception;

        /** Compiles query {@code q} (an index into {@link #QUERIES}). */
        Object compile(int q) throws Exception;

        /** Executes a compiled query against the structure (streaming rows: against {@code xml}). */
        void query(Object structure, byte[] xml, Object compiled, Out out) throws Exception;

        /** Releases the structure. */
        default void close(Object structure) {
        }

        /** Whether the row can express query q (_PROJECTION is partial). */
        default boolean supports(int q) {
            return true;
        }
    }

    public static Row row(String name) throws Exception {
        return switch (name) {
            case "NATIVE_INDEXED" -> new NativeIndexed();
            case "NATIVE_STREAMING" -> new NativeStreaming();
            case "JDK_DOM_XPATH" -> new JdkDom();
            case "SAXON_HE" -> new Saxon();
            case "M2_PROJECTION" -> new ProjectionRow();
            case "VTD_XML" -> {
                try {
                    yield (Row) Class.forName(VTD_CLASS).getConstructor().newInstance();
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException("VTD_XML runs only from the isolated xmlith-benchmarks-vtd harness (-Pgpl-bench)", e);
                }
            }
            default -> throw new IllegalArgumentException(name);
        };
    }

    public static boolean vtdAvailable() {
        try {
            Class.forName(VTD_CLASS);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }


    static final Namespaces NS = Namespaces.of("t", TX, "o", ORD);

    static void emit(QueryValue v, Out out) {
        out.utf8(v.utf8Array(), v.utf8Offset(), v.utf8Length());
    }

    static final class NativeIndexed implements Row {
        @Override
        public Object build(byte[] xml) {
            return XmlIndex.build(ENGINE, IndexSource.copyOf(xml), IndexOptions.defaults());
        }

        @Override
        public Object compile(int q) {
            return Query.compile(QUERIES[q][0], NS);
        }

        @Override
        public void query(Object s, byte[] xml, Object c, Out out) {
            ((QueryPlan) c).run((XmlIndex) s, Bindings.none(), v -> emit(v, out));
        }

        @Override
        public void close(Object s) {
            ((XmlIndex) s).close();
        }
    }

    static final class NativeStreaming implements Row {
        @Override
        public Object build(byte[] xml) {
            return null;
        }

        @Override
        public Object compile(int q) {
            return Query.compile(QUERIES[q][0], NS);
        }

        @Override
        public void query(Object s, byte[] xml, Object c, Out out) {
            ((QueryPlan) c).stream(ENGINE, XmlSource.bytes(xml), Bindings.none(), v -> emit(v, out));
        }
    }


    static NamespaceContext context() {
        return new NamespaceContext() {
            @Override
            public String getNamespaceURI(String p) {
                return prefixes().getOrDefault(p, XMLConstants.NULL_NS_URI);
            }

            @Override
            public String getPrefix(String uri) {
                return null;
            }

            @Override
            public Iterator<String> getPrefixes(String uri) {
                return List.<String>of().iterator();
            }
        };
    }

    static final class JdkDom implements Row {
        final DocumentBuilderFactory f;
        final XPathFactory xf = XPathFactory.newDefaultInstance();

        JdkDom() throws Exception {
            f = DocumentBuilderFactory.newDefaultInstance();
            f.setNamespaceAware(true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setExpandEntityReferences(false);
        }

        @Override
        public Object build(byte[] xml) throws Exception {
            return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
        }

        @Override
        public Object compile(int q) throws Exception {
            XPath x = xf.newXPath();
            x.setNamespaceContext(context());
            return x.compile(QUERIES[q][1]);
        }

        @Override
        public void query(Object s, byte[] xml, Object c, Out out) throws Exception {
            NodeList nl = (NodeList) ((XPathExpression) c).evaluate((Document) s, XPathConstants.NODESET);
            for (int i = 0, n = nl.getLength(); i < n; i++) {
                out.chars(nl.item(i).getTextContent());
            }
        }
    }


    static final class Saxon implements Row {
        final Processor proc = new Processor(false);
        final net.sf.saxon.s9api.DocumentBuilder db = proc.newDocumentBuilder();
        final SAXParserFactory spf;

        Saxon() throws Exception {
            spf = SAXParserFactory.newDefaultNSInstance();
            spf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            spf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            spf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        }

        @Override
        public Object build(byte[] xml) throws Exception {
            XMLReader r = spf.newSAXParser().getXMLReader();
            return db.build(new SAXSource(r, new InputSource(new ByteArrayInputStream(xml))));
        }

        @Override
        public Object compile(int q) throws Exception {
            XPathCompiler xc = proc.newXPathCompiler();
            xc.declareNamespace("t", TX);
            xc.declareNamespace("o", ORD);
            return xc.compile(QUERIES[q][1]);
        }

        @Override
        public void query(Object s, byte[] xml, Object c, Out out) throws Exception {
            XPathSelector sel = ((net.sf.saxon.s9api.XPathExecutable) c).load();
            sel.setContextItem((XdmNode) s);
            for (XdmItem it : sel) {
                out.chars(it.getStringValue());
            }
        }
    }


    static final class ProjectionRow implements Row {
        @Override
        public boolean supports(int q) {
            return q == 1 || q == 5 || q == 7;
        }

        @Override
        public Object build(byte[] xml) {
            return null;
        }

        @Override
        public Object compile(int q) {
            return switch (q) {
                case 1 -> RecordPlan.builder(Namespaces.of("t", TX)).records("/t:Transactions/t:Transaction")
                        .field(Field.of("v", "t:Reference", FieldType.STRING)).field(Field.of("a", "t:Amount", FieldType.DECIMAL))
                        .filter(new Filter.Compare("a", Filter.Op.GT, new BigDecimal("900"))).build();
                case 5 -> RecordPlan.builder(Namespaces.of("o", ORD)).records("/o:Orders/o:Order")
                        .field(Field.of("v", "@id", FieldType.STRING)).field(Field.of("tier", "o:Customer/@tier", FieldType.STRING))
                        .filter(new Filter.Compare("tier", Filter.Op.EQ, "gold")).build();
                case 7 -> RecordPlan.builder(Namespaces.of("o", ORD)).records("/o:Orders/o:Order")
                        .field(Field.of("v", "o:Total", FieldType.STRING)).field(Field.of("s", "@status", FieldType.STRING))
                        .field(Field.of("tot", "o:Total", FieldType.DECIMAL))
                        .filter(new Filter.And(List.of(new Filter.Compare("s", Filter.Op.EQ, "shipped"),
                                new Filter.Compare("tot", Filter.Op.GT, new BigDecimal("2000"))))).build();
                default -> throw new IllegalArgumentException("Q" + (q + 1) + " is not expressible in M2_PROJECTION (N/A)");
            };
        }

        @Override
        public void query(Object s, byte[] xml, Object c, Out out) {
            try (RecordReader rr = ((RecordPlan) c).open(ENGINE, XmlSource.bytes(xml))) {
                while (rr.next()) {
                    Record r = rr.record();
                    if (r.isPresent(0) && !r.isNil(0)) {
                        out.chars(r.getString(0));
                    }
                }
            }
        }
    }
}
