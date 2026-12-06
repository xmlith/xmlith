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
package io.github.xmlith.binding.it.jakarta;

import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlTransient;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigDecimal;

@XmlType(propOrder = {"name", "price", "qty", "status"})
public class Item {
    @XmlAttribute(name = "sku", required = true)
    public String sku;
    @XmlElement(name = "Name", required = true)
    public String name;
    @XmlElement(name = "Price", nillable = true)
    public BigDecimal price;
    @XmlElement(name = "Qty")
    public int qty;
    @XmlElement(name = "Status")
    public Status status;
    @XmlTransient
    public String scratch;

    @Override
    public String toString() {
        return "Item{" + sku + "," + name + "," + price + "," + qty + "," + status + "}";
    }
}
