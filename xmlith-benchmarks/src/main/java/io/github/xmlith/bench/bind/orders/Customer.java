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

@XmlType(propOrder = {"name", "email", "address"})
public class Customer {
    @XmlAttribute(name = "tier") @JacksonXmlProperty(isAttribute = true, localName = "tier")
    public Tier tier;
    @XmlElement(name = "Name", required = true) @JacksonXmlProperty(localName = "Name", namespace = OrdersModel.NS)
    public String name;
    @XmlElement(name = "Email") @JacksonXmlProperty(localName = "Email", namespace = OrdersModel.NS)
    public String email;
    @XmlElement(name = "Address") @JacksonXmlProperty(localName = "Address", namespace = OrdersModel.NS)
    public Address address;
}
