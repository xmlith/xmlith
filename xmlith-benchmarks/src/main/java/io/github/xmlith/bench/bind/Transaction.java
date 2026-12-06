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

import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlElementWrapper;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 20 child fields + 3 attributes; see FixtureGenerator.TX_FIELDS. */
@XmlType(propOrder = {"id", "account", "timestamp", "amount", "fee", "rate", "description", "merchant", "channel",
    "cardType", "authCode", "reference", "batchId", "installments", "recurring", "score", "memo", "tags",
    "postalCode", "region"})
public class Transaction {
    @XmlAttribute(name = "id") @JacksonXmlProperty(isAttribute = true, localName = "id")
    public String idAttr;
    @XmlAttribute(name = "currency") @JacksonXmlProperty(isAttribute = true, localName = "currency")
    public String currency;
    @XmlAttribute(name = "status") @JacksonXmlProperty(isAttribute = true, localName = "status")
    public String status;

    @XmlElement(name = "Id", required = true) @JacksonXmlProperty(localName = "Id", namespace = Model.NS)
    public long id;
    @XmlElement(name = "Account") @JacksonXmlProperty(localName = "Account", namespace = Model.NS)
    public String account;
    @XmlElement(name = "Timestamp") @JacksonXmlProperty(localName = "Timestamp", namespace = Model.NS)
    public String timestamp;
    @XmlElement(name = "Amount") @JacksonXmlProperty(localName = "Amount", namespace = Model.NS)
    public BigDecimal amount;
    @XmlElement(name = "Fee") @JacksonXmlProperty(localName = "Fee", namespace = Model.NS)
    public BigDecimal fee;
    @XmlElement(name = "Rate") @JacksonXmlProperty(localName = "Rate", namespace = Model.NS)
    public BigDecimal rate;
    @XmlElement(name = "Description") @JacksonXmlProperty(localName = "Description", namespace = Model.NS)
    public String description;
    @XmlElement(name = "Merchant") @JacksonXmlProperty(localName = "Merchant", namespace = Model.NS)
    public Merchant merchant;
    @XmlElement(name = "Channel") @JacksonXmlProperty(localName = "Channel", namespace = Model.NS)
    public String channel;
    @XmlElement(name = "CardType") @JacksonXmlProperty(localName = "CardType", namespace = Model.NS)
    public String cardType;
    @XmlElement(name = "AuthCode") @JacksonXmlProperty(localName = "AuthCode", namespace = Model.NS)
    public String authCode;
    @XmlElement(name = "Reference") @JacksonXmlProperty(localName = "Reference", namespace = Model.NS)
    public String reference;
    @XmlElement(name = "BatchId") @JacksonXmlProperty(localName = "BatchId", namespace = Model.NS)
    public int batchId;
    @XmlElement(name = "Installments") @JacksonXmlProperty(localName = "Installments", namespace = Model.NS)
    public int installments;
    @XmlElement(name = "Recurring") @JacksonXmlProperty(localName = "Recurring", namespace = Model.NS)
    public boolean recurring;
    @XmlElement(name = "Score") @JacksonXmlProperty(localName = "Score", namespace = Model.NS)
    public BigDecimal score;
    /** Optional: null when absent. */
    @XmlElement(name = "Memo") @JacksonXmlProperty(localName = "Memo", namespace = Model.NS)
    public String memo;
    @XmlElementWrapper(name = "Tags") @XmlElement(name = "Tag")
    @JacksonXmlElementWrapper(localName = "Tags", namespace = Model.NS)
    @JacksonXmlProperty(localName = "Tag", namespace = Model.NS)
    public List<String> tags = new ArrayList<>();
    @XmlElement(name = "PostalCode") @JacksonXmlProperty(localName = "PostalCode", namespace = Model.NS)
    public String postalCode;
    @XmlElement(name = "Region") @JacksonXmlProperty(localName = "Region", namespace = Model.NS)
    public String region;
}
