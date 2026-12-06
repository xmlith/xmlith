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
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlSource;
import io.github.xmlith.bench.bind.Merchant;
import io.github.xmlith.bench.bind.Model;
import io.github.xmlith.bench.bind.Transaction;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Filter;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.Record;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;

/**
 * Native B03 projections with the same typed results, filter and output consumer as
 * {@link Projections} (the frozen StAX baselines). Plans are compiled once.
 */
public final class NativeProjections {
    private NativeProjections() {
    }

    static final Namespaces NS = Namespaces.of("t", Model.NS);
    static final String RECORDS = "/t:Transactions/t:Transaction";

    /** 3-of-20 with the filter pushed into the plan. */
    public static final RecordPlan THREE = RecordPlan.builder(NS).records(RECORDS)
            .field(Field.of("id", "t:Id", FieldType.LONG).required())
            .field(Field.of("amount", "t:Amount", FieldType.DECIMAL).required())
            .field(Field.of("currency", "@currency", FieldType.STRING).required())
            .filter(Filter.gt("amount", Projections.THRESHOLD))
            .build();

    /** 3-of-20 without pushdown (filter in consumer code, as in the StAX baseline). */
    public static final RecordPlan THREE_NO_FILTER = RecordPlan.builder(NS).records(RECORDS)
            .field(Field.of("id", "t:Id", FieldType.LONG).required())
            .field(Field.of("amount", "t:Amount", FieldType.DECIMAL).required())
            .field(Field.of("currency", "@currency", FieldType.STRING).required())
            .build();

    /** 20-of-20: every Transaction field typed (filter in consumer code, Transaction built for every record). */
    public static final RecordPlan TWENTY = RecordPlan.builder(NS).records(RECORDS)
            .field(Field.of("idAttr", "@id", FieldType.STRING))
            .field(Field.of("currency", "@currency", FieldType.STRING))
            .field(Field.of("status", "@status", FieldType.STRING))
            .field(Field.of("id", "t:Id", FieldType.LONG).required())
            .field(Field.of("account", "t:Account", FieldType.STRING))
            .field(Field.of("timestamp", "t:Timestamp", FieldType.STRING))
            .field(Field.of("amount", "t:Amount", FieldType.DECIMAL).required())
            .field(Field.of("fee", "t:Fee", FieldType.DECIMAL))
            .field(Field.of("rate", "t:Rate", FieldType.DECIMAL))
            .field(Field.of("description", "t:Description", FieldType.STRING))
            .field(Field.of("mName", "t:Merchant/t:Name", FieldType.STRING))
            .field(Field.of("mCategory", "t:Merchant/t:Category", FieldType.STRING))
            .field(Field.of("mCity", "t:Merchant/t:City", FieldType.STRING))
            .field(Field.of("mCountry", "t:Merchant/t:Country", FieldType.STRING))
            .field(Field.of("channel", "t:Channel", FieldType.STRING))
            .field(Field.of("cardType", "t:CardType", FieldType.STRING))
            .field(Field.of("authCode", "t:AuthCode", FieldType.STRING))
            .field(Field.of("reference", "t:Reference", FieldType.STRING))
            .field(Field.of("batchId", "t:BatchId", FieldType.INT))
            .field(Field.of("installments", "t:Installments", FieldType.INT))
            .field(Field.of("recurring", "t:Recurring", FieldType.BOOLEAN))
            .field(Field.of("score", "t:Score", FieldType.DECIMAL))
            .field(Field.of("memo", "t:Memo", FieldType.STRING))
            .field(Field.of("tags", "t:Tags/t:Tag", FieldType.STRING).repeated(1_000_000))
            .field(Field.of("postalCode", "t:PostalCode", FieldType.STRING))
            .field(Field.of("region", "t:Region", FieldType.STRING))
            .build();

    public static Projections.Result threeOfTwenty(XmlEngine engine, byte[] xml) {
        Projections.Result res = new Projections.Result();
        try (RecordReader r = THREE.open(engine, XmlSource.bytes(xml))) {
            while (r.next()) {
                Record rec = r.record();
                BigDecimal amount = rec.getDecimal(1);
                res.accepted++;
                res.idHash = res.idHash * 31 + rec.getLong(0);
                res.amountSum = res.amountSum.add(amount);
                res.textHash = res.textHash * 31 + rec.getString(2).hashCode();
            }
            res.records = r.recordsScanned();
        }
        return res;
    }

    public static Projections.Result threeOfTwentyNoPushdown(XmlEngine engine, byte[] xml) {
        Projections.Result res = new Projections.Result();
        try (RecordReader r = THREE_NO_FILTER.open(engine, XmlSource.bytes(xml))) {
            while (r.next()) {
                Record rec = r.record();
                BigDecimal amount = rec.getDecimal(1);
                res.records++;
                if (amount.compareTo(Projections.THRESHOLD) > 0) {
                    res.accepted++;
                    res.idHash = res.idHash * 31 + rec.getLong(0);
                    res.amountSum = res.amountSum.add(amount);
                    res.textHash = res.textHash * 31 + rec.getString(2).hashCode();
                }
            }
        }
        return res;
    }

    public static Projections.Result twentyOfTwenty(XmlEngine engine, byte[] xml) {
        Projections.Result res = new Projections.Result();
        try (RecordReader r = TWENTY.open(engine, XmlSource.bytes(xml))) {
            while (r.next()) {
                Transaction x = toTransaction(r.record());
                res.records++;
                if (x.amount.compareTo(Projections.THRESHOLD) > 0) {
                    res.accepted++;
                    res.idHash = res.idHash * 31 + x.id;
                    res.amountSum = res.amountSum.add(x.amount);
                    res.textHash = res.textHash * 31 + Projections.fieldsHash(x);
                }
            }
        }
        return res;
    }

    static Transaction toTransaction(Record r) {
        Transaction x = new Transaction();
        x.idAttr = str(r, 0);
        x.currency = str(r, 1);
        x.status = str(r, 2);
        x.id = r.getLong(3);
        x.account = str(r, 4);
        x.timestamp = str(r, 5);
        x.amount = r.getDecimal(6);
        x.fee = r.isPresent(7) ? r.getDecimal(7) : null;
        x.rate = r.isPresent(8) ? r.getDecimal(8) : null;
        x.description = str(r, 9);
        Merchant m = new Merchant();
        m.name = str(r, 10);
        m.category = str(r, 11);
        m.city = str(r, 12);
        m.country = str(r, 13);
        x.merchant = m;
        x.channel = str(r, 14);
        x.cardType = str(r, 15);
        x.authCode = str(r, 16);
        x.reference = str(r, 17);
        x.batchId = r.isPresent(18) ? r.getInt(18) : 0;
        x.installments = r.isPresent(19) ? r.getInt(19) : 0;
        x.recurring = r.isPresent(20) && r.getBoolean(20);
        x.score = r.isPresent(21) ? r.getDecimal(21) : null;
        x.memo = str(r, 22);
        List<Object> tags = r.getList(23);
        x.tags = new ArrayList<>(tags.size());
        for (Object t : tags) {
            x.tags.add((String) t);
        }
        x.postalCode = str(r, 24);
        x.region = str(r, 25);
        return x;
    }

    private static String str(Record r, int f) {
        return r.isPresent(f) ? r.getString(f) : null;
    }
}
