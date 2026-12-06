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
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.dataformat.xml.XmlFactory;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.transform.sax.SAXSource;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import io.github.xmlith.bench.StaxEngine;

/**
 * B02 BIND_FULL baselines. Every binder reads the complete document into the same
 * {@link Transactions} object graph; equivalence is checked with {@link Model#digest}.
 */
public final class Binders {
    private Binders() {
    }

    public interface Binder {
        Transactions read(byte[] xml) throws Exception;
    }


    private static JAXBContext jaxbContext;

    static synchronized JAXBContext jaxb() throws JAXBException {
        if (jaxbContext == null) {
            jaxbContext = JAXBContext.newInstance(Transactions.class);
        }
        return jaxbContext;
    }

    /** JAXB RI over the JDK SAX parser (explicit default instance, secure features). */
    public static Binder jaxbSaxJdk() throws Exception {
        JAXBContext ctx = jaxb();
        SAXParserFactory spf = SAXParserFactory.newDefaultNSInstance();
        spf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        spf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        spf.setFeature("http://xml.org/sax/features/external-general-entities", false);
        spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        return xml -> {
            XMLReader reader = spf.newSAXParser().getXMLReader();
            Unmarshaller u = ctx.createUnmarshaller();
            return (Transactions) u.unmarshal(new SAXSource(reader, new InputSource(new ByteArrayInputStream(xml))));
        };
    }

    /** JAXB RI over an explicitly created Woodstox stream reader. */
    public static Binder jaxbStaxWoodstox() throws Exception {
        JAXBContext ctx = jaxb();
        XMLInputFactory f = StaxEngine.WOODSTOX.newFactory();
        return xml -> {
            XMLStreamReader r = StaxEngine.WOODSTOX.open(f, xml);
            Unmarshaller u = ctx.createUnmarshaller();
            Transactions t = (Transactions) u.unmarshal(r);
            r.close();
            return t;
        };
    }


    public static Binder jackson() {
        XmlMapper mapper = new XmlMapper(new XmlFactory(StaxEngine.WOODSTOX.newFactory(), new WstxOutputFactory()));
        mapper.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        // an empty <t:Tags/> wrapper must bind to an empty list, as in JAXB and the hand binder
        mapper.configOverride(List.class).setSetterInfo(JsonSetter.Value.forValueNulls(Nulls.AS_EMPTY));
        var reader = mapper.readerFor(Transactions.class);
        return xml -> reader.readValue(xml);
    }


    /** Hand-written mapping with namespace checks and required-field check for Id. */
    public static Binder hand(StaxEngine engine) {
        XMLInputFactory f = engine.newFactory();
        return xml -> {
            XMLStreamReader r = engine.open(f, xml);
            Transactions t = readTransactions(r);
            r.close();
            return t;
        };
    }

    static Transactions readTransactions(XMLStreamReader r) throws XMLStreamException {
        r.nextTag();
        expect(r, "Transactions");
        Transactions t = new Transactions();
        t.batch = r.getAttributeValue(null, "batch");
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            expect(r, "Transaction");
            t.transaction.add(readTransaction(r));
        }
        while (r.hasNext()) {
            r.next();
        }
        return t;
    }

    static Transaction readTransaction(XMLStreamReader r) throws XMLStreamException {
        Transaction x = new Transaction();
        x.idAttr = r.getAttributeValue(null, "id");
        x.currency = r.getAttributeValue(null, "currency");
        x.status = r.getAttributeValue(null, "status");
        boolean haveId = false;
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            if (!Model.NS.equals(r.getNamespaceURI())) {
                throw new XMLStreamException("unexpected namespace " + r.getNamespaceURI());
            }
            switch (r.getLocalName()) {
                case "Id" -> { x.id = Long.parseLong(r.getElementText()); haveId = true; }
                case "Account" -> x.account = r.getElementText();
                case "Timestamp" -> x.timestamp = r.getElementText();
                case "Amount" -> x.amount = new BigDecimal(r.getElementText());
                case "Fee" -> x.fee = new BigDecimal(r.getElementText());
                case "Rate" -> x.rate = new BigDecimal(r.getElementText());
                case "Description" -> x.description = r.getElementText();
                case "Merchant" -> x.merchant = readMerchant(r);
                case "Channel" -> x.channel = r.getElementText();
                case "CardType" -> x.cardType = r.getElementText();
                case "AuthCode" -> x.authCode = r.getElementText();
                case "Reference" -> x.reference = r.getElementText();
                case "BatchId" -> x.batchId = Integer.parseInt(r.getElementText());
                case "Installments" -> x.installments = Integer.parseInt(r.getElementText());
                case "Recurring" -> x.recurring = parseBoolean(r.getElementText());
                case "Score" -> x.score = new BigDecimal(r.getElementText());
                case "Memo" -> x.memo = r.getElementText();
                case "Tags" -> {
                    while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
                        expect(r, "Tag");
                        x.tags.add(r.getElementText());
                    }
                }
                case "PostalCode" -> x.postalCode = r.getElementText();
                case "Region" -> x.region = r.getElementText();
                default -> throw new XMLStreamException("unknown field " + r.getLocalName());
            }
        }
        if (!haveId) {
            throw new XMLStreamException("required field Id missing");
        }
        return x;
    }

    /** Reads one Transaction element (cursor on its START_ELEMENT); used by B03 20-of-20. */
    public static Transaction readTransactionPublic(XMLStreamReader r) throws XMLStreamException {
        expect(r, "Transaction");
        return readTransaction(r);
    }

    static Merchant readMerchant(XMLStreamReader r) throws XMLStreamException {
        Merchant m = new Merchant();
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            switch (r.getLocalName()) {
                case "Name" -> m.name = r.getElementText();
                case "Category" -> m.category = r.getElementText();
                case "City" -> m.city = r.getElementText();
                case "Country" -> m.country = r.getElementText();
                default -> throw new XMLStreamException("unknown merchant field " + r.getLocalName());
            }
        }
        return m;
    }

    static boolean parseBoolean(String s) throws XMLStreamException {
        return switch (s) {
            case "true", "1" -> true;
            case "false", "0" -> false;
            default -> throw new XMLStreamException("invalid boolean");
        };
    }

    static void expect(XMLStreamReader r, String local) throws XMLStreamException {
        if (!local.equals(r.getLocalName()) || !Model.NS.equals(r.getNamespaceURI())) {
            throw new XMLStreamException("expected {" + Model.NS + "}" + local + " but found {" + r.getNamespaceURI() + "}" + r.getLocalName());
        }
    }
}
