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

import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlElementWrapper;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigDecimal;
import java.util.List;

@XmlType(propOrder = {"placed", "customer", "lines", "channel", "notes", "total", "gift"})
public class Order {
    @XmlAttribute(name = "id", required = true) @JacksonXmlProperty(isAttribute = true, localName = "id")
    public String id;
    @XmlAttribute(name = "status") @JacksonXmlProperty(isAttribute = true, localName = "status")
    public Status status;
    @XmlAttribute(name = "priority") @JacksonXmlProperty(isAttribute = true, localName = "priority")
    public int priority;
    /** xs:date carried as a string (JAXB RI 4 has no java.time support without adapters, P2-v1 amendment). */
    @XmlElement(name = "Placed") @JacksonXmlProperty(localName = "Placed", namespace = OrdersModel.NS)
    public String placed;
    @XmlElement(name = "Customer", required = true) @JacksonXmlProperty(localName = "Customer", namespace = OrdersModel.NS)
    public Customer customer;
    @XmlElementWrapper(name = "Lines") @XmlElement(name = "Line")
    @JacksonXmlElementWrapper(localName = "Lines", namespace = OrdersModel.NS)
    @JacksonXmlProperty(localName = "Line", namespace = OrdersModel.NS)
    public List<Line> lines;
    @XmlElement(name = "Channel") @JacksonXmlProperty(localName = "Channel", namespace = OrdersModel.NS)
    public Channel channel;
    @XmlElementWrapper(name = "Notes") @XmlElement(name = "Note")
    @JacksonXmlElementWrapper(localName = "Notes", namespace = OrdersModel.NS)
    @JacksonXmlProperty(localName = "Note", namespace = OrdersModel.NS)
    public List<String> notes;
    @XmlElement(name = "Total") @JacksonXmlProperty(localName = "Total", namespace = OrdersModel.NS)
    public BigDecimal total;
    @XmlElement(name = "Gift") @JacksonXmlProperty(localName = "Gift", namespace = OrdersModel.NS)
    public boolean gift;
}
