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
package io.github.xmlith.bench.bind.orders;

import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigDecimal;

@XmlType(propOrder = {"description", "unitPrice", "discount", "taxRate"})
public class Line {
    @XmlAttribute(name = "sku", required = true) @JacksonXmlProperty(isAttribute = true, localName = "sku")
    public String sku;
    @XmlAttribute(name = "qty") @JacksonXmlProperty(isAttribute = true, localName = "qty")
    public int qty;
    @XmlElement(name = "Description") @JacksonXmlProperty(localName = "Description", namespace = OrdersModel.NS)
    public String description;
    @XmlElement(name = "UnitPrice", required = true) @JacksonXmlProperty(localName = "UnitPrice", namespace = OrdersModel.NS)
    public BigDecimal unitPrice;
    /** nillable: xsi:nil reads as null in every binder (JAXB semantics). */
    @XmlElement(name = "Discount", nillable = true) @JacksonXmlProperty(localName = "Discount", namespace = OrdersModel.NS)
    public BigDecimal discount;
    @XmlElement(name = "TaxRate") @JacksonXmlProperty(localName = "TaxRate", namespace = OrdersModel.NS)
    public BigDecimal taxRate;
}
