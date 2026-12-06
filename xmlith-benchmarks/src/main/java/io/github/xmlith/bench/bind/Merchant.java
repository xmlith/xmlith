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

import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlProperty;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlType;

@XmlType(propOrder = {"name", "category", "city", "country"})
public class Merchant {
    @XmlElement(name = "Name") @JacksonXmlProperty(localName = "Name", namespace = Model.NS)
    public String name;
    @XmlElement(name = "Category") @JacksonXmlProperty(localName = "Category", namespace = Model.NS)
    public String category;
    @XmlElement(name = "City") @JacksonXmlProperty(localName = "City", namespace = Model.NS)
    public String city;
    @XmlElement(name = "Country") @JacksonXmlProperty(localName = "Country", namespace = Model.NS)
    public String country;
}
