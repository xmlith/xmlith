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

import com.ctc.wstx.stax.WstxOutputFactory;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.dataformat.xml.XmlFactory;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.fasterxml.jackson.dataformat.xml.ser.ToXmlGenerator;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.Marshaller;
import jakarta.xml.bind.Unmarshaller;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.sax.SAXSource;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import io.github.xmlith.bench.StaxEngine;
import io.github.xmlith.bench.bind.orders.Address;
import io.github.xmlith.bench.bind.orders.Channel;
import io.github.xmlith.bench.bind.orders.Customer;
import io.github.xmlith.bench.bind.orders.Line;
import io.github.xmlith.bench.bind.orders.Order;
import io.github.xmlith.bench.bind.orders.Orders;
import io.github.xmlith.bench.bind.orders.OrdersModel;
import io.github.xmlith.bench.bind.orders.Status;
import io.github.xmlith.bench.bind.orders.Tier;
import io.github.xmlith.binding.CodecRegistry;
import io.github.xmlith.binding.XmlBinder;
import io.github.xmlith.core.XmlEngine;

/**
 * P2-v1 rows (docs/performance/methodology.md): one reader and one writer per binder for each model (TX =
 * {@link Transactions}, ORD = {@link Orders}). Context / mapper / registry / factory creation happens here, outside
 * the timed operation; unmarshaller, marshaller, parser and writer creation happen inside it.
 */
public final class P2Binders {
    private P2Binders() {
    }

    public static final List<String> ROWS = List.of("NATIVE", "JAXB_RI", "JAXB_STAX_WOODSTOX", "JACKSON_XML", "HAND_WOODSTOX", "HAND_AALTO",
            "HAND_JDK");
    public static final List<String> CONTENDERS = ROWS.subList(1, ROWS.size());
    public static final List<String> JAXB_ROWS = List.of("JAXB_RI", "JAXB_STAX_WOODSTOX");

    public interface Reader {
        Object read(byte[] xml) throws Exception;
    }

    public interface Writer {
        void write(Object value, OutputStream out) throws Exception;
    }

    public static Class<?> modelOf(String fixture) {
        return fixture.startsWith("ORD") ? Orders.class : Transactions.class;
    }

    public static String digest(Object o) {
        return o instanceof Orders x ? OrdersModel.digest(x) : Model.digest((Transactions) o);
    }


    static final CodecRegistry REGISTRY = CodecRegistry.builder()
            .add(io.github.xmlith.bench.bind.TransactionsXmlCodec.INSTANCE).add(io.github.xmlith.bench.bind.TransactionXmlCodec.INSTANCE)
            .add(io.github.xmlith.bench.bind.MerchantXmlCodec.INSTANCE).add(io.github.xmlith.bench.bind.orders.OrdersXmlCodec.INSTANCE)
            .add(io.github.xmlith.bench.bind.orders.OrderXmlCodec.INSTANCE).add(io.github.xmlith.bench.bind.orders.CustomerXmlCodec.INSTANCE)
            .add(io.github.xmlith.bench.bind.orders.AddressXmlCodec.INSTANCE).add(io.github.xmlith.bench.bind.orders.LineXmlCodec.INSTANCE).build();

    public static CodecRegistry registry() {
        return REGISTRY;
    }

    private static final java.util.Map<Class<?>, JAXBContext> CONTEXTS = new java.util.concurrent.ConcurrentHashMap<>();

    static JAXBContext jaxb(Class<?> model) {
        return CONTEXTS.computeIfAbsent(model, m -> {
            try {
                return JAXBContext.newInstance(m);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    static XmlMapper mapper() {
        XmlMapper mapper = new XmlMapper(new XmlFactory(StaxEngine.WOODSTOX.newFactory(), new WstxOutputFactory()));
        mapper.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.configOverride(List.class).setSetterInfo(JsonSetter.Value.forValueNulls(Nulls.AS_EMPTY));
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.enable(ToXmlGenerator.Feature.WRITE_XML_DECLARATION);
        return mapper;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Reader reader(String row, Class<?> model) throws Exception {
        switch (row) {
            case "NATIVE" -> {
                XmlBinder b = XmlBinder.of(XmlEngine.secure(), REGISTRY);
                return xml -> b.read(xml, (Class) model);
            }
            case "JAXB_RI" -> {
                JAXBContext ctx = jaxb(model);
                SAXParserFactory spf = SAXParserFactory.newDefaultNSInstance();
                spf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                spf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                spf.setFeature("http://xml.org/sax/features/external-general-entities", false);
                spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                return xml -> {
                    XMLReader r = spf.newSAXParser().getXMLReader();
                    Unmarshaller u = ctx.createUnmarshaller();
                    return u.unmarshal(new SAXSource(r, new InputSource(new ByteArrayInputStream(xml))));
                };
            }
            case "JAXB_STAX_WOODSTOX" -> {
                JAXBContext ctx = jaxb(model);
                XMLInputFactory f = StaxEngine.WOODSTOX.newFactory();
                return xml -> {
                    XMLStreamReader r = StaxEngine.WOODSTOX.open(f, xml);
                    Object o = ctx.createUnmarshaller().unmarshal(r);
                    r.close();
                    return o;
                };
            }
            case "JACKSON_XML" -> {
                ObjectReader r = mapper().readerFor(model);
                return r::readValue;
            }
            default -> {
                StaxEngine e = StaxEngine.valueOf(row.substring("HAND_".length()));
                XMLInputFactory f = e.newFactory();
                boolean ord = model == Orders.class;
                return xml -> {
                    XMLStreamReader r = e.open(f, xml);
                    Object o = ord ? readOrders(r) : Binders.readTransactions(r);
                    r.close();
                    return o;
                };
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Writer writer(String row, Class<?> model) throws Exception {
        switch (row) {
            case "NATIVE" -> {
                XmlBinder b = XmlBinder.of(XmlEngine.secure(), REGISTRY);
                return (v, out) -> b.write(v, (Class) model, out);
            }
            case "JAXB_RI" -> {
                JAXBContext ctx = jaxb(model);
                return (v, out) -> {
                    Marshaller m = ctx.createMarshaller();
                    m.marshal(v, out);
                };
            }
            case "JAXB_STAX_WOODSTOX" -> {
                JAXBContext ctx = jaxb(model);
                XMLOutputFactory f = new WstxOutputFactory();
                return (v, out) -> {
                    XMLStreamWriter w = f.createXMLStreamWriter(out, "UTF-8");
                    Marshaller m = ctx.createMarshaller();
                    m.marshal(v, w);
                    w.close();
                };
            }
            case "JACKSON_XML" -> {
                ObjectWriter w = mapper().writerFor(model);
                return (v, out) -> w.writeValue(out, v);
            }
            default -> {
                StaxEngine e = StaxEngine.valueOf(row.substring("HAND_".length()));
                XMLOutputFactory f = switch (e) {
                    case WOODSTOX -> new WstxOutputFactory();
                    case AALTO -> new com.fasterxml.aalto.stax.OutputFactoryImpl();
                    case JDK -> XMLOutputFactory.newDefaultFactory();
                };
                boolean ord = model == Orders.class;
                return (v, out) -> {
                    XMLStreamWriter w = f.createXMLStreamWriter(out, "UTF-8");
                    if (ord) {
                        writeOrders((Orders) v, w);
                    } else {
                        writeTransactions((Transactions) v, w);
                    }
                    w.close();
                };
            }
        }
    }


    static final String NS = OrdersModel.NS;

    static void expect(XMLStreamReader r, String local) throws XMLStreamException {
        if (!local.equals(r.getLocalName()) || !NS.equals(r.getNamespaceURI())) {
            throw new XMLStreamException("expected {" + NS + "}" + local + " but found {" + r.getNamespaceURI() + "}" + r.getLocalName());
        }
    }

    static Orders readOrders(XMLStreamReader r) throws XMLStreamException {
        r.nextTag();
        expect(r, "Orders");
        Orders o = new Orders();
        o.batch = r.getAttributeValue(null, "batch");
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            expect(r, "Order");
            o.order.add(readOrder(r));
        }
        while (r.hasNext()) {
            r.next();
        }
        return o;
    }

    static Status status(String s) throws XMLStreamException {
        return switch (s) {
            case "open" -> Status.OPEN;
            case "shipped" -> Status.SHIPPED;
            case "cancelled" -> Status.CANCELLED;
            case "returned" -> Status.RETURNED;
            default -> throw new XMLStreamException("invalid status " + s);
        };
    }

    static Tier tier(String s) throws XMLStreamException {
        return switch (s) {
            case "gold" -> Tier.GOLD;
            case "silver" -> Tier.SILVER;
            case "bronze" -> Tier.BRONZE;
            default -> throw new XMLStreamException("invalid tier " + s);
        };
    }

    static Order readOrder(XMLStreamReader r) throws XMLStreamException {
        Order x = new Order();
        x.id = r.getAttributeValue(null, "id");
        String st = r.getAttributeValue(null, "status");
        x.status = st == null ? null : status(st);
        String pr = r.getAttributeValue(null, "priority");
        x.priority = pr == null ? 0 : Integer.parseInt(pr);
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            if (!NS.equals(r.getNamespaceURI())) {
                throw new XMLStreamException("unexpected namespace " + r.getNamespaceURI());
            }
            switch (r.getLocalName()) {
                case "Placed" -> x.placed = r.getElementText();
                case "Customer" -> x.customer = readCustomer(r);
                case "Lines" -> {
                    x.lines = new ArrayList<>();
                    while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
                        expect(r, "Line");
                        x.lines.add(readLine(r));
                    }
                }
                case "Channel" -> x.channel = Channel.valueOf(r.getElementText());
                case "Notes" -> {
                    x.notes = new ArrayList<>();
                    while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
                        expect(r, "Note");
                        x.notes.add(r.getElementText());
                    }
                }
                case "Total" -> x.total = new BigDecimal(r.getElementText());
                case "Gift" -> x.gift = Binders.parseBoolean(r.getElementText());
                default -> throw new XMLStreamException("unknown field " + r.getLocalName());
            }
        }
        return x;
    }

    static Customer readCustomer(XMLStreamReader r) throws XMLStreamException {
        Customer c = new Customer();
        String t = r.getAttributeValue(null, "tier");
        c.tier = t == null ? null : tier(t);
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            switch (r.getLocalName()) {
                case "Name" -> c.name = r.getElementText();
                case "Email" -> c.email = r.getElementText();
                case "Address" -> {
                    Address a = new Address();
                    while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
                        switch (r.getLocalName()) {
                            case "Street" -> a.street = r.getElementText();
                            case "City" -> a.city = r.getElementText();
                            case "Postcode" -> a.postcode = r.getElementText();
                            case "Country" -> a.country = r.getElementText();
                            default -> throw new XMLStreamException("unknown address field " + r.getLocalName());
                        }
                    }
                    c.address = a;
                }
                default -> throw new XMLStreamException("unknown customer field " + r.getLocalName());
            }
        }
        return c;
    }

    static Line readLine(XMLStreamReader r) throws XMLStreamException {
        Line l = new Line();
        l.sku = r.getAttributeValue(null, "sku");
        String q = r.getAttributeValue(null, "qty");
        l.qty = q == null ? 0 : Integer.parseInt(q);
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            switch (r.getLocalName()) {
                case "Description" -> l.description = r.getElementText();
                case "UnitPrice" -> l.unitPrice = new BigDecimal(r.getElementText());
                case "Discount" -> {
                    if ("true".equals(r.getAttributeValue(OrdersModel.XSI, "nil"))) {
                        if (!r.getElementText().isEmpty()) {
                            throw new XMLStreamException("nil element with content");
                        }
                        l.discount = null;
                    } else {
                        l.discount = new BigDecimal(r.getElementText());
                    }
                }
                case "TaxRate" -> l.taxRate = new BigDecimal(r.getElementText());
                default -> throw new XMLStreamException("unknown line field " + r.getLocalName());
            }
        }
        return l;
    }


    static void text(XMLStreamWriter w, String ns, String local, String v) throws XMLStreamException {
        if (v != null) {
            w.writeStartElement(ns, local);
            w.writeCharacters(v);
            w.writeEndElement();
        }
    }

    static void writeTransactions(Transactions t, XMLStreamWriter w) throws XMLStreamException {
        String ns = Model.NS;
        w.writeStartDocument("UTF-8", "1.0");
        w.setDefaultNamespace(ns);
        w.writeStartElement(ns, "Transactions");
        w.writeDefaultNamespace(ns);
        if (t.batch != null) {
            w.writeAttribute("batch", t.batch);
        }
        for (Transaction x : t.transaction) {
            w.writeStartElement(ns, "Transaction");
            if (x.idAttr != null) {
                w.writeAttribute("id", x.idAttr);
            }
            if (x.currency != null) {
                w.writeAttribute("currency", x.currency);
            }
            if (x.status != null) {
                w.writeAttribute("status", x.status);
            }
            text(w, ns, "Id", Long.toString(x.id));
            text(w, ns, "Account", x.account);
            text(w, ns, "Timestamp", x.timestamp);
            text(w, ns, "Amount", x.amount == null ? null : x.amount.toPlainString());
            text(w, ns, "Fee", x.fee == null ? null : x.fee.toPlainString());
            text(w, ns, "Rate", x.rate == null ? null : x.rate.toPlainString());
            text(w, ns, "Description", x.description);
            if (x.merchant != null) {
                w.writeStartElement(ns, "Merchant");
                text(w, ns, "Name", x.merchant.name);
                text(w, ns, "Category", x.merchant.category);
                text(w, ns, "City", x.merchant.city);
                text(w, ns, "Country", x.merchant.country);
                w.writeEndElement();
            }
            text(w, ns, "Channel", x.channel);
            text(w, ns, "CardType", x.cardType);
            text(w, ns, "AuthCode", x.authCode);
            text(w, ns, "Reference", x.reference);
            text(w, ns, "BatchId", Integer.toString(x.batchId));
            text(w, ns, "Installments", Integer.toString(x.installments));
            text(w, ns, "Recurring", x.recurring ? "true" : "false");
            text(w, ns, "Score", x.score == null ? null : x.score.toPlainString());
            text(w, ns, "Memo", x.memo);
            if (x.tags != null) {
                w.writeStartElement(ns, "Tags");
                for (String tag : x.tags) {
                    text(w, ns, "Tag", tag);
                }
                w.writeEndElement();
            }
            text(w, ns, "PostalCode", x.postalCode);
            text(w, ns, "Region", x.region);
            w.writeEndElement();
        }
        w.writeEndElement();
        w.writeEndDocument();
    }

    static String lexical(Status s) {
        return switch (s) {
            case OPEN -> "open";
            case SHIPPED -> "shipped";
            case CANCELLED -> "cancelled";
            case RETURNED -> "returned";
        };
    }

    static String lexical(Tier t) {
        return switch (t) {
            case GOLD -> "gold";
            case SILVER -> "silver";
            case BRONZE -> "bronze";
        };
    }

    static void writeOrders(Orders o, XMLStreamWriter w) throws XMLStreamException {
        w.writeStartDocument("UTF-8", "1.0");
        w.setDefaultNamespace(NS);
        w.setPrefix("xsi", OrdersModel.XSI);
        w.writeStartElement(NS, "Orders");
        w.writeDefaultNamespace(NS);
        w.writeNamespace("xsi", OrdersModel.XSI);
        if (o.batch != null) {
            w.writeAttribute("batch", o.batch);
        }
        for (Order x : o.order) {
            w.writeStartElement(NS, "Order");
            if (x.id != null) {
                w.writeAttribute("id", x.id);
            }
            if (x.status != null) {
                w.writeAttribute("status", lexical(x.status));
            }
            w.writeAttribute("priority", Integer.toString(x.priority));
            text(w, NS, "Placed", x.placed);
            Customer c = x.customer;
            if (c != null) {
                w.writeStartElement(NS, "Customer");
                if (c.tier != null) {
                    w.writeAttribute("tier", lexical(c.tier));
                }
                text(w, NS, "Name", c.name);
                text(w, NS, "Email", c.email);
                if (c.address != null) {
                    w.writeStartElement(NS, "Address");
                    text(w, NS, "Street", c.address.street);
                    text(w, NS, "City", c.address.city);
                    text(w, NS, "Postcode", c.address.postcode);
                    text(w, NS, "Country", c.address.country);
                    w.writeEndElement();
                }
                w.writeEndElement();
            }
            if (x.lines != null) {
                w.writeStartElement(NS, "Lines");
                for (Line l : x.lines) {
                    w.writeStartElement(NS, "Line");
                    if (l.sku != null) {
                        w.writeAttribute("sku", l.sku);
                    }
                    w.writeAttribute("qty", Integer.toString(l.qty));
                    text(w, NS, "Description", l.description);
                    text(w, NS, "UnitPrice", l.unitPrice == null ? null : l.unitPrice.toPlainString());
                    if (l.discount == null) {
                        w.writeEmptyElement(NS, "Discount");
                        w.writeAttribute("xsi", OrdersModel.XSI, "nil", "true");
                    } else {
                        text(w, NS, "Discount", l.discount.toPlainString());
                    }
                    text(w, NS, "TaxRate", l.taxRate == null ? null : l.taxRate.toPlainString());
                    w.writeEndElement();
                }
                w.writeEndElement();
            }
            text(w, NS, "Channel", x.channel == null ? null : x.channel.name());
            if (x.notes != null) {
                w.writeStartElement(NS, "Notes");
                for (String n : x.notes) {
                    text(w, NS, "Note", n);
                }
                w.writeEndElement();
            }
            text(w, NS, "Total", x.total == null ? null : x.total.toPlainString());
            text(w, NS, "Gift", x.gift ? "true" : "false");
            w.writeEndElement();
        }
        w.writeEndElement();
        w.writeEndDocument();
    }
}
