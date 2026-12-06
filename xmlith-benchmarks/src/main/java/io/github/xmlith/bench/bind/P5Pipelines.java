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
package io.github.xmlith.bench.bind;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.StreamWriteFeature;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import io.github.xmlith.XmlSource;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.bench.P4Fixtures;
import io.github.xmlith.bench.P4Rows;
import io.github.xmlith.bench.StaxEngine;
import io.github.xmlith.bench.bind.orders.Customer;
import io.github.xmlith.bench.bind.orders.Line;
import io.github.xmlith.bench.bind.orders.Order;
import io.github.xmlith.bench.bind.orders.Orders;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.FieldSpec;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;

/**
 * P5-v1 rows (docs/performance/methodology.md): the native fused plan, the engine's unfused steps, the staged
 * third-party pipelines, the T3 tree rewrites and the manual single-pass StAX pipelines. Each {@link Op} turns the
 * input bytes into the complete output; compiled plans, schemas, templates, mappers and factories are prepared once.
 */
public final class P5Pipelines {
    private P5Pipelines() {
    }

    /** One timed operation: input bytes -> complete output. */
    public interface Op {
        void run(byte[] xml, OutputStream out) throws Exception;
    }

    public static final List<String> WORKLOADS = List.of("T1", "T2", "T3", "T4", "T5");
    public static final List<String> CELLS = List.of("T1/C03-1M", "T1/C03-10M", "T2/C03-1M", "T2/C03-10M", "T3/C03-1M", "T3/C03-10M",
            "T4/ORD-1M", "T4/ORD-10M", "T5/C03-1M", "T5/C03-10M");
    public static final List<String> BIND_ROWS = List.of("NATIVE_FUSED", "NATIVE_UNFUSED", "STAGED_HAND_AALTO", "STAGED_HAND_WOODSTOX",
            "STAGED_JACKSON_XML", "MANUAL_STAX_SINGLE_PASS");
    public static final List<String> REWRITE_ROWS = List.of("NATIVE_FUSED", "STAGED_DOM", "STAGED_XSLT_JDK", "MANUAL_STAX_SINGLE_PASS");
    /** Rows that compete for the gating reference per workload. */
    public static final List<String> GATING_BIND = List.of("STAGED_HAND_AALTO", "STAGED_HAND_WOODSTOX", "STAGED_JACKSON_XML");
    public static final List<String> GATING_REWRITE = List.of("STAGED_DOM", "STAGED_XSLT_JDK");

    public static List<String> rows(String workload) {
        if (workload.equals("T3")) {
            return REWRITE_ROWS;
        }
        if (workload.equals("T5")) {
            return BIND_ROWS.subList(0, BIND_ROWS.size() - 1); // a manual single pass has no validator (reported N/A)
        }
        return BIND_ROWS;
    }

    static final String TX = Model.NS;
    static final String ORD = io.github.xmlith.bench.bind.orders.OrdersModel.NS;
    static final BigDecimal HUNDRED = new BigDecimal("100.00");
    static final XmlEngine ENGINE = XmlEngine.secure();


    public static TransformPlan plan(String workload) {
        Namespaces t = Namespaces.of("t", TX);
        Namespaces o = Namespaces.of("o", ORD);
        return switch (workload) {
            case "T1", "T5" -> Transform.records("/t:Transactions/t:Transaction", t).filter("@currency = 'USD' and t:Amount > 100.00")
                    .required("id", "t:Id", FieldType.LONG).required("account", "t:Account", FieldType.STRING)
                    .required("amount", "t:Amount", FieldType.DECIMAL).field("currency", "@currency", FieldType.STRING)
                    .field("merchant", "t:Merchant/t:Name", FieldType.STRING).derive("net", "t:Amount - t:Fee", FieldType.DECIMAL)
                    .toNdjson();
            case "T2" -> Transform.records("/t:Transactions/t:Transaction", t).required("id", "t:Id", FieldType.LONG)
                    .field("account", "t:Account", FieldType.STRING).field("timestamp", "t:Timestamp", FieldType.STRING)
                    .field("amount", "t:Amount", FieldType.DECIMAL).field("channel", "t:Channel", FieldType.STRING)
                    .field("cardType", "t:CardType", FieldType.STRING).field("city", "t:Merchant/t:City", FieldType.STRING)
                    .field(FieldSpec.of("tags", "t:Tags/t:Tag", FieldType.STRING).many(10_000).join("|"))
                    .toCsv(CsvOptions.rfc4180());
            case "T3" -> Transform.rewrite(t).rename("/t:Transactions/t:Transaction", "t:Txn").remove("//t:Description").remove("//t:Tags")
                    .removeAttribute("/t:Transactions/t:Transaction", "status").compile();
            case "T4" -> Transform.records("/o:Orders/o:Order", o).required("id", "@id", FieldType.STRING)
                    .field("status", "@status", FieldType.STRING).field("tier", "o:Customer/@tier", FieldType.STRING)
                    .group("lines", "o:Lines/o:Line", 0, 100_000, g -> g.required("sku", "@sku", FieldType.STRING)
                            .required("qty", "@qty", FieldType.INT).required("unitPrice", "o:UnitPrice", FieldType.DECIMAL)
                            .field(FieldSpec.of("discount", "o:Discount", FieldType.DECIMAL).nillable())
                            .derive("lineTotal", "@qty * o:UnitPrice", FieldType.DECIMAL))
                    .required("total", "o:Total", FieldType.DECIMAL).toJson(JsonOptions.jsonArray());
            default -> throw new IllegalArgumentException(workload);
        };
    }

    static RecordSchema txSchema() {
        return RecordSchema.compile(SchemaSource.bytes(P4Fixtures.schema("tx"), "tx.xsd"));
    }


    public static Op op(String row, String workload) throws Exception {
        boolean t5 = workload.equals("T5");
        String base = t5 ? "T1" : workload;
        switch (row) {
            case "NATIVE_FUSED" -> {
                TransformPlan p = plan(workload);
                PipelineOptions po = t5 ? PipelineOptions.staged().validate(txSchema(), ValidationOptions.failFast())
                        : PipelineOptions.staged();
                long[] expect = {-1};
                return (xml, out) -> {
                    TransformReport r = Pipeline.run(ENGINE, p, XmlSource.bytes(xml), OutputTarget.stream(out), po);
                    if (!r.committed()) {
                        throw new IllegalStateException("native run not committed: " + r.failure(), r.failure());
                    }
                };
            }
            case "NATIVE_UNFUSED" -> {
                if (workload.equals("T3")) {
                    throw new IllegalArgumentException("T3 NATIVE_UNFUSED: binding cannot express a tree rewrite (N/A)");
                }
                TransformPlan p = plan(base);
                XmlBinder binder = XmlBinder.of(ENGINE, P2Binders.REGISTRY);
                RecordSchema s = t5 ? txSchema() : null;
                Class<?> model = base.equals("T4") ? Orders.class : Transactions.class;
                return (xml, out) -> {
                    if (s != null) {
                        s.validate(ENGINE, XmlSource.bytes(xml), RecordSelection.document(), ValidationOptions.failFast()).requireValid();
                    }
                    Object m = binder.read(xml, model);
                    RecordSink sink = p.newSink(out, Long.MAX_VALUE);
                    sink.open(p.shape());
                    Views.write(base, m, p.shape(), sink);
                    sink.finish();
                };
            }
            case "STAGED_HAND_AALTO", "STAGED_HAND_WOODSTOX", "STAGED_JACKSON_XML" -> {
                if (workload.equals("T3")) {
                    throw new IllegalArgumentException("T3 uses STAGED_DOM / STAGED_XSLT_JDK");
                }
                String binderRow = row.substring("STAGED_".length());
                P2Binders.Reader reader = P2Binders.reader(binderRow, base.equals("T4") ? Orders.class : Transactions.class);
                Schema schema = t5 ? P4Rows.jdkSchema(P4Fixtures.schema("tx")) : null;
                return (xml, out) -> {
                    if (schema != null) {
                        schema.newValidator().validate(new StreamSource(new ByteArrayInputStream(xml)));
                    }
                    Object m = reader.read(xml);
                    switch (base) {
                        case "T1" -> stagedT1((Transactions) m, out);
                        case "T2" -> stagedT2((Transactions) m, out);
                        default -> stagedT4((Orders) m, out);
                    }
                };
            }
            case "STAGED_DOM" -> {
                DocumentBuilderFactory f = secureDom();
                TransformerFactory tf = secureTransformers();
                return (xml, out) -> {
                    Document d = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
                    domRewrite(d);
                    Transformer t = tf.newTransformer();
                    t.transform(new DOMSource(d), new StreamResult(out));
                };
            }
            case "STAGED_XSLT_JDK" -> {
                TransformerFactory tf = secureTransformers();
                Templates tpl = tf.newTemplates(new StreamSource(new ByteArrayInputStream(XSLT.getBytes(StandardCharsets.UTF_8))));
                return (xml, out) -> tpl.newTransformer().transform(new StreamSource(new ByteArrayInputStream(xml)), new StreamResult(out));
            }
            case "MANUAL_STAX_SINGLE_PASS" -> {
                XMLInputFactory f = StaxEngine.AALTO.newFactory();
                XMLOutputFactory of = new com.fasterxml.aalto.stax.OutputFactoryImpl();
                return switch (workload) {
                    case "T1" -> (xml, out) -> manualT1(StaxEngine.AALTO.open(f, xml), out);
                    case "T2" -> (xml, out) -> manualT2(StaxEngine.AALTO.open(f, xml), out);
                    case "T3" -> (xml, out) -> manualT3(StaxEngine.AALTO.open(f, xml), of.createXMLStreamWriter(out, "UTF-8"));
                    case "T4" -> (xml, out) -> manualT4(StaxEngine.AALTO.open(f, xml), out);
                    default -> throw new IllegalArgumentException("T5 MANUAL_STAX_SINGLE_PASS: no validator in a hand single pass (N/A)");
                };
            }
            default -> throw new IllegalArgumentException(row);
        }
    }


    static final JsonFactory JSON = JsonFactory.builder().enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET).build();

    static JsonGenerator json(OutputStream out) throws IOException {
        JsonGenerator g = JSON.createGenerator(out, JsonEncoding.UTF8);
        g.setRootValueSeparator(null);
        return g;
    }

    static boolean t1(Transaction t) {
        return "USD".equals(t.currency) && t.amount.compareTo(HUNDRED) > 0;
    }

    static void t1Record(JsonGenerator g, long id, String account, BigDecimal amount, String currency, String merchant, BigDecimal fee)
            throws IOException {
        g.writeStartObject();
        g.writeNumberField("id", id);
        g.writeStringField("account", account);
        g.writeNumberField("amount", amount);
        g.writeStringField("currency", currency);
        g.writeStringField("merchant", merchant);
        g.writeNumberField("net", amount.subtract(fee));
        g.writeEndObject();
        g.writeRaw('\n');
    }

    static void stagedT1(Transactions m, OutputStream out) throws IOException {
        try (JsonGenerator g = json(out)) {
            for (Transaction t : m.transaction) {
                if (t1(t)) {
                    t1Record(g, t.id, t.account, t.amount, t.currency, t.merchant == null ? null : t.merchant.name, t.fee);
                }
            }
        }
    }

    static final String CSV_HEADER = "id,account,timestamp,amount,channel,cardType,city,tags\r\n";

    /** RFC 4180 field with the quoting rule (null: empty; "" quoted; quote only where required). */
    static void csv(Writer w, String v) throws IOException {
        if (v == null) {
            return;
        }
        int n = v.length();
        boolean q = n == 0 || v.charAt(0) == ' ' || v.charAt(n - 1) == ' ';
        for (int i = 0; i < n && !q; i++) {
            char c = v.charAt(i);
            q = c == ',' || c == '"' || c == '\r' || c == '\n';
        }
        if (!q) {
            w.write(v);
            return;
        }
        w.write('"');
        for (int i = 0; i < n; i++) {
            char c = v.charAt(i);
            if (c == '"') {
                w.write('"');
            }
            w.write(c);
        }
        w.write('"');
    }

    static void t2Row(Writer w, long id, String account, String ts, BigDecimal amount, String channel, String card, String city, List<String> tags)
            throws IOException {
        w.write(Long.toString(id));
        w.write(',');
        csv(w, account);
        w.write(',');
        csv(w, ts);
        w.write(',');
        csv(w, amount == null ? null : amount.toPlainString());
        w.write(',');
        csv(w, channel);
        w.write(',');
        csv(w, card);
        w.write(',');
        csv(w, city);
        w.write(',');
        if (!tags.isEmpty()) {
            csv(w, String.join("|", tags));
        }
        w.write("\r\n");
    }

    static Writer text(OutputStream out) {
        return new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 1 << 16);
    }

    static void stagedT2(Transactions m, OutputStream out) throws IOException {
        Writer w = text(out);
        w.write(CSV_HEADER);
        for (Transaction t : m.transaction) {
            t2Row(w, t.id, t.account, t.timestamp, t.amount, t.channel, t.cardType, t.merchant == null ? null : t.merchant.city, t.tags);
        }
        w.flush();
    }

    static void stagedT4(Orders m, OutputStream out) throws IOException {
        try (JsonGenerator g = json(out)) {
            g.writeStartArray();
            for (Order o : m.order) {
                g.writeStartObject();
                g.writeStringField("id", o.id);
                g.writeStringField("status", o.status == null ? null : P2Binders.lexical(o.status));
                Customer c = o.customer;
                g.writeStringField("tier", c == null || c.tier == null ? null : P2Binders.lexical(c.tier));
                g.writeArrayFieldStart("lines");
                if (o.lines != null) {
                    for (Line l : o.lines) {
                        t4Line(g, l.sku, l.qty, l.unitPrice, l.discount);
                    }
                }
                g.writeEndArray();
                g.writeNumberField("total", o.total);
                g.writeEndObject();
            }
            g.writeEndArray();
        }
    }

    static void t4Line(JsonGenerator g, String sku, int qty, BigDecimal unitPrice, BigDecimal discount) throws IOException {
        g.writeStartObject();
        g.writeStringField("sku", sku);
        g.writeNumberField("qty", qty);
        g.writeNumberField("unitPrice", unitPrice);
        if (discount == null) {
            g.writeNullField("discount");
        } else {
            g.writeNumberField("discount", discount);
        }
        g.writeNumberField("lineTotal", BigDecimal.valueOf(qty).multiply(unitPrice));
        g.writeEndObject();
    }


    static final String XSLT = "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform' xmlns:t='" + TX + "'>"
            + "<xsl:template match='@*|node()'><xsl:copy><xsl:apply-templates select='@*|node()'/></xsl:copy></xsl:template>"
            + "<xsl:template match='/t:Transactions/t:Transaction'><t:Txn>"
            + "<xsl:apply-templates select=\"@*[not(local-name() = 'status' and namespace-uri() = '')]|node()\"/></t:Txn></xsl:template>"
            + "<xsl:template match='t:Description|t:Tags'/>"
            + "</xsl:stylesheet>";

    static DocumentBuilderFactory secureDom() throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
        f.setNamespaceAware(true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setExpandEntityReferences(false);
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return f;
    }

    static TransformerFactory secureTransformers() throws Exception {
        TransformerFactory tf = TransformerFactory.newDefaultInstance();
        tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        return tf;
    }

    static void domRewrite(Document d) {
        List<Element> drop = new ArrayList<>();
        for (String local : new String[] {"Description", "Tags"}) {
            NodeList nl = d.getElementsByTagNameNS(TX, local);
            for (int i = 0; i < nl.getLength(); i++) {
                drop.add((Element) nl.item(i));
            }
        }
        for (Element e : drop) {
            e.getParentNode().removeChild(e);
        }
        Element root = d.getDocumentElement();
        List<Element> tx = new ArrayList<>();
        for (org.w3c.dom.Node c = root.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element e && TX.equals(e.getNamespaceURI()) && "Transaction".equals(e.getLocalName())) {
                tx.add(e);
            }
        }
        for (Element e : tx) {
            e.removeAttributeNS(null, "status");
            d.renameNode(e, TX, e.getPrefix() == null ? "Txn" : e.getPrefix() + ":Txn");
        }
    }


    static void manualT1(XMLStreamReader r, OutputStream out) throws Exception {
        try (JsonGenerator g = json(out)) {
            int depth = 0;
            String currency = null;
            String account = null;
            String merchant = null;
            BigDecimal amount = null;
            BigDecimal fee = null;
            long id = 0;
            boolean inMerchant = false;
            while (r.hasNext()) {
                int e = r.next();
                if (e == XMLStreamConstants.START_ELEMENT) {
                    depth++;
                    String l = r.getLocalName();
                    if (depth == 2) {
                        currency = r.getAttributeValue(null, "currency");
                        account = null;
                        merchant = null;
                        amount = null;
                        fee = null;
                    } else if (depth == 3) {
                        switch (l) {
                            case "Id" -> id = Long.parseLong(r.getElementText().strip());
                            case "Account" -> account = r.getElementText();
                            case "Amount" -> amount = new BigDecimal(r.getElementText().strip());
                            case "Fee" -> fee = new BigDecimal(r.getElementText().strip());
                            case "Merchant" -> inMerchant = true;
                            default -> {
                                skip(r);
                            }
                        }
                        if (!l.equals("Merchant")) {
                            depth--;
                        }
                    } else if (depth == 4 && inMerchant) {
                        if (l.equals("Name")) {
                            merchant = r.getElementText();
                        } else {
                            skip(r);
                        }
                        depth--;
                    }
                } else if (e == XMLStreamConstants.END_ELEMENT) {
                    if (depth == 3) {
                        inMerchant = false;
                    } else if (depth == 2 && "USD".equals(currency) && amount.compareTo(HUNDRED) > 0) {
                        t1Record(g, id, account, amount, currency, merchant, fee);
                    }
                    depth--;
                }
            }
            r.close();
        }
    }

    static void skip(XMLStreamReader r) throws Exception {
        int d = 1;
        while (d > 0) {
            int e = r.next();
            if (e == XMLStreamConstants.START_ELEMENT) {
                d++;
            } else if (e == XMLStreamConstants.END_ELEMENT) {
                d--;
            }
        }
    }

    static void manualT2(XMLStreamReader r, OutputStream out) throws Exception {
        Writer w = text(out);
        w.write(CSV_HEADER);
        int depth = 0;
        long id = 0;
        String account = null;
        String ts = null;
        String channel = null;
        String card = null;
        String city = null;
        BigDecimal amount = null;
        List<String> tags = new ArrayList<>();
        while (r.hasNext()) {
            int e = r.next();
            if (e == XMLStreamConstants.START_ELEMENT) {
                depth++;
                String l = r.getLocalName();
                if (depth == 2) {
                    account = ts = channel = card = city = null;
                    amount = null;
                    tags.clear();
                } else if (depth == 3) {
                    switch (l) {
                        case "Id" -> id = Long.parseLong(r.getElementText().strip());
                        case "Account" -> account = r.getElementText();
                        case "Timestamp" -> ts = r.getElementText();
                        case "Amount" -> amount = new BigDecimal(r.getElementText().strip());
                        case "Channel" -> channel = r.getElementText();
                        case "CardType" -> card = r.getElementText();
                        case "Merchant", "Tags" -> {
                            continue;
                        }
                        default -> skip(r);
                    }
                    depth--;
                } else if (depth == 4) {
                    if (l.equals("City")) {
                        city = r.getElementText();
                    } else if (l.equals("Tag")) {
                        tags.add(r.getElementText());
                    } else {
                        skip(r);
                    }
                    depth--;
                }
            } else if (e == XMLStreamConstants.END_ELEMENT) {
                if (depth == 2) {
                    t2Row(w, id, account, ts, amount, channel, card, city, tags);
                }
                depth--;
            }
        }
        r.close();
        w.flush();
    }

    static void manualT3(XMLStreamReader r, XMLStreamWriter w) throws Exception {
        w.writeStartDocument("UTF-8", "1.0");
        int depth = 0;
        while (r.hasNext()) {
            int e = r.next();
            switch (e) {
                case XMLStreamConstants.START_ELEMENT -> {
                    depth++;
                    String l = r.getLocalName();
                    String ns = r.getNamespaceURI();
                    if (TX.equals(ns) && (l.equals("Description") || l.equals("Tags"))) {
                        skip(r);
                        depth--;
                        continue;
                    }
                    boolean tx = depth == 2 && TX.equals(ns) && l.equals("Transaction");
                    String p = r.getPrefix();
                    w.writeStartElement(p == null ? "" : p, tx ? "Txn" : l, ns == null ? "" : ns);
                    for (int k = 0; k < r.getNamespaceCount(); k++) {
                        String np = r.getNamespacePrefix(k);
                        if (np == null || np.isEmpty()) {
                            w.writeDefaultNamespace(r.getNamespaceURI(k));
                        } else {
                            w.writeNamespace(np, r.getNamespaceURI(k));
                        }
                    }
                    for (int a = 0; a < r.getAttributeCount(); a++) {
                        String an = r.getAttributeNamespace(a);
                        String al = r.getAttributeLocalName(a);
                        if (tx && (an == null || an.isEmpty()) && al.equals("status")) {
                            continue;
                        }
                        if (an == null || an.isEmpty()) {
                            w.writeAttribute(al, r.getAttributeValue(a));
                        } else {
                            w.writeAttribute(r.getAttributePrefix(a), an, al, r.getAttributeValue(a));
                        }
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    w.writeEndElement();
                    depth--;
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.SPACE -> w.writeCharacters(r.getTextCharacters(), r.getTextStart(),
                        r.getTextLength());
                case XMLStreamConstants.CDATA -> w.writeCData(r.getText());
                case XMLStreamConstants.COMMENT -> w.writeComment(r.getText());
                case XMLStreamConstants.PROCESSING_INSTRUCTION -> w.writeProcessingInstruction(r.getPITarget(), r.getPIData());
                default -> {
                }
            }
        }
        w.writeEndDocument();
        w.flush();
        w.close();
        r.close();
    }

    static void manualT4(XMLStreamReader r, OutputStream out) throws Exception {
        try (JsonGenerator g = json(out)) {
            g.writeStartArray();
            int depth = 0;
            String sku = null;
            int qty = 0;
            BigDecimal unit = null;
            BigDecimal disc = null;
            while (r.hasNext()) {
                int e = r.next();
                if (e == XMLStreamConstants.START_ELEMENT) {
                    depth++;
                    String l = r.getLocalName();
                    if (depth == 2) {
                        g.writeStartObject();
                        g.writeStringField("id", r.getAttributeValue(null, "id"));
                        g.writeStringField("status", r.getAttributeValue(null, "status"));
                    } else if (depth == 3) {
                        switch (l) {
                            case "Customer" -> {
                                g.writeStringField("tier", r.getAttributeValue(null, "tier"));
                                skip(r);
                                depth--;
                            }
                            case "Lines" -> g.writeArrayFieldStart("lines");
                            case "Total" -> {
                                g.writeNumberField("total", new BigDecimal(r.getElementText().strip()));
                                depth--;
                            }
                            default -> {
                                skip(r);
                                depth--;
                            }
                        }
                    } else if (depth == 4) {
                        sku = r.getAttributeValue(null, "sku");
                        qty = Integer.parseInt(r.getAttributeValue(null, "qty").strip());
                        unit = null;
                        disc = null;
                    } else if (depth == 5) {
                        if (l.equals("UnitPrice")) {
                            unit = new BigDecimal(r.getElementText().strip());
                        } else if (l.equals("Discount")) {
                            String nil = r.getAttributeValue(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI, "nil");
                            String v = r.getElementText();
                            disc = "true".equals(nil) ? null : new BigDecimal(v.strip());
                        } else {
                            skip(r);
                        }
                        depth--;
                    }
                } else if (e == XMLStreamConstants.END_ELEMENT) {
                    if (depth == 4) {
                        t4Line(g, sku, qty, unit, disc);
                    } else if (depth == 3) {
                        g.writeEndArray(); // only Lines stays open at depth 3
                    } else if (depth == 2) {
                        g.writeEndObject();
                    }
                    depth--;
                }
            }
            g.writeEndArray();
            r.close();
        }
    }


    /** Record views over bound models, reporting the plan's shapes (by identity) to the engine writer. */
    static final class Views implements RecordView {
        private final OutputShape shape;
        private final Object[] v;
        private final long ordinal;

        Views(OutputShape shape, Object[] v, long ordinal) {
            this.shape = shape;
            this.v = v;
            this.ordinal = ordinal;
        }

        static void write(String w, Object m, OutputShape s, RecordSink sink) {
            long ord = 0;
            if (w.equals("T4")) {
                OutputShape ls = s.column(3).nested();
                for (Order o : ((Orders) m).order) {
                    List<Views> lines = new ArrayList<>();
                    if (o.lines != null) {
                        for (Line l : o.lines) {
                            lines.add(new Views(ls, new Object[] {l.sku, (long) l.qty, l.unitPrice, l.discount,
                                BigDecimal.valueOf(l.qty).multiply(l.unitPrice)}, ord));
                        }
                    }
                    sink.accept(new Views(s, new Object[] {o.id, o.status == null ? null : P2Binders.lexical(o.status),
                        o.customer == null || o.customer.tier == null ? null : P2Binders.lexical(o.customer.tier), lines, o.total}, ord++));
                }
                return;
            }
            for (Transaction t : ((Transactions) m).transaction) {
                if (w.equals("T1")) {
                    if (t1(t)) {
                        sink.accept(new Views(s, new Object[] {t.id, t.account, t.amount, t.currency, t.merchant == null ? null
                                : t.merchant.name, t.amount.subtract(t.fee)}, ord));
                    }
                } else {
                    sink.accept(new Views(s, new Object[] {t.id, t.account, t.timestamp, t.amount, t.channel, t.cardType,
                        t.merchant == null ? null : t.merchant.city, t.tags}, ord));
                }
                ord++;
            }
        }

        private Object at(int f, int i) {
            Object o = v[f];
            return o instanceof List<?> l ? l.get(i) : o;
        }

        @Override
        public OutputShape shape() {
            return shape;
        }

        @Override
        public int count(int f) {
            Object o = v[f];
            if (o instanceof List<?> l) {
                return l.size();
            }
            return o == null ? 0 : 1;
        }

        @Override
        public boolean isNull(int f) {
            return v[f] == null;
        }

        @Override
        public boolean isNullAt(int f, int i) {
            return at(f, i) == null;
        }

        @Override
        public boolean isOmitted(int f) {
            return false;
        }

        @Override
        public long getLong(int f, int i) {
            return ((Number) at(f, i)).longValue();
        }

        @Override
        public boolean getBoolean(int f, int i) {
            return (Boolean) at(f, i);
        }

        @Override
        public double getDouble(int f, int i) {
            return ((Number) at(f, i)).doubleValue();
        }

        @Override
        public BigDecimal getDecimal(int f, int i) {
            return (BigDecimal) at(f, i);
        }

        @Override
        public String getString(int f, int i) {
            Object o = at(f, i);
            return o instanceof BigDecimal d ? d.toPlainString() : String.valueOf(o);
        }

        private byte[] cur;

        @Override
        public byte[] utf8Array(int f, int i) {
            cur = getString(f, i).getBytes(StandardCharsets.UTF_8);
            return cur;
        }

        @Override
        public int utf8Offset(int f, int i) {
            return 0;
        }

        @Override
        public int utf8Length(int f, int i) {
            return utf8Array(f, i).length;
        }

        @Override
        public RecordView item(int f, int i) {
            return (RecordView) ((List<?>) v[f]).get(i);
        }

        @Override
        public long ordinal() {
            return ordinal;
        }

        @Override
        public long sourceOffset() {
            return -1;
        }
    }
}
