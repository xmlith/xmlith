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

import java.math.BigDecimal;
import java.util.Objects;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.bench.bind.Binders;
import io.github.xmlith.bench.bind.Model;
import io.github.xmlith.bench.bind.Transaction;

/**
 * B03 PROJECT baselines: optimized hand-written StAX extraction over C03 records with the
 * frozen filter {@code Amount > 10000.00}. The whole document is consumed by the provider
 * (each provider validates skipped content as part of {@code next()}).
 */
public final class Projections {
    public static final BigDecimal THRESHOLD = new BigDecimal("10000.00");

    private Projections() {
    }

    /** Result accumulator; equal across engines for equivalent work. */
    public static final class Result {
        public long records;
        public long accepted;
        public long idHash = 1;
        public BigDecimal amountSum = BigDecimal.ZERO;
        public long textHash = 1;

        @Override
        public boolean equals(Object o) {
            return o instanceof Result r && records == r.records && accepted == r.accepted && idHash == r.idHash
                    && amountSum.compareTo(r.amountSum) == 0 && textHash == r.textHash;
        }

        @Override
        public int hashCode() {
            return Objects.hash(records, accepted, idHash, textHash);
        }

        @Override
        public String toString() {
            return "Result{records=" + records + ", accepted=" + accepted + ", idHash=" + idHash + ", amountSum="
                    + amountSum.toPlainString() + ", textHash=" + textHash + '}';
        }
    }

    /** 3-of-20: Id (long), Amount (decimal), @currency (string). */
    public static Result threeOfTwenty(StaxEngine engine, XMLInputFactory f, byte[] xml) throws XMLStreamException {
        XMLStreamReader r = engine.open(f, xml);
        Result res = new Result();
        r.nextTag(); // root
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            // positioned on Transaction
            String currency = r.getAttributeValue(null, "currency");
            long id = 0;
            BigDecimal amount = null;
            boolean haveId = false;
            while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
                String ln = r.getLocalName();
                if (ln.equals("Id") && Model.NS.equals(r.getNamespaceURI())) {
                    id = Long.parseLong(r.getElementText());
                    haveId = true;
                } else if (ln.equals("Amount") && Model.NS.equals(r.getNamespaceURI())) {
                    amount = new BigDecimal(r.getElementText());
                } else {
                    skipElement(r);
                }
            }
            if (!haveId || amount == null || currency == null) {
                throw new XMLStreamException("required projected field missing");
            }
            res.records++;
            if (amount.compareTo(THRESHOLD) > 0) {
                res.accepted++;
                res.idHash = res.idHash * 31 + id;
                res.amountSum = res.amountSum.add(amount);
                res.textHash = res.textHash * 31 + currency.hashCode();
            }
        }
        drain(r);
        return res;
    }

    /** 20-of-20: every field typed into a Transaction (not retained), same filter. */
    public static Result twentyOfTwenty(StaxEngine engine, XMLInputFactory f, byte[] xml) throws XMLStreamException {
        XMLStreamReader r = engine.open(f, xml);
        Result res = new Result();
        r.nextTag();
        while (r.nextTag() == XMLStreamConstants.START_ELEMENT) {
            Transaction x = Binders.readTransactionPublic(r);
            res.records++;
            if (x.amount.compareTo(THRESHOLD) > 0) {
                res.accepted++;
                res.idHash = res.idHash * 31 + x.id;
                res.amountSum = res.amountSum.add(x.amount);
                res.textHash = res.textHash * 31 + fieldsHash(x);
            }
        }
        drain(r);
        return res;
    }

    public static long fieldsHash(Transaction x) {
        long h = Objects.hash(x.idAttr, x.currency, x.status, x.account, x.timestamp, x.description, x.channel,
                x.cardType, x.authCode, x.reference, x.memo, x.postalCode, x.region, x.tags,
                x.merchant.name, x.merchant.category, x.merchant.city, x.merchant.country);
        h = h * 31 + x.fee.unscaledValue().longValue() * 31 + x.fee.scale();
        h = h * 31 + x.rate.unscaledValue().longValue() * 31 + x.rate.scale();
        h = h * 31 + x.score.unscaledValue().longValue() * 31 + x.score.scale();
        h = h * 31 + x.batchId * 31L + x.installments + (x.recurring ? 1 : 0);
        return h;
    }

    static void skipElement(XMLStreamReader r) throws XMLStreamException {
        int depth = 1;
        while (depth > 0) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                depth++;
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                depth--;
            }
        }
    }

    static void drain(XMLStreamReader r) throws XMLStreamException {
        while (r.hasNext()) {
            r.next();
        }
        r.close();
    }
}
