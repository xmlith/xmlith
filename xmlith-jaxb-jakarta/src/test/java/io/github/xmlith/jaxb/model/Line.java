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
package io.github.xmlith.jaxb.model;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigDecimal;
import java.util.Objects;

@XmlAccessorType(XmlAccessType.FIELD)
@XmlType(name = "line", propOrder = {"sku", "qty", "price"})
public class Line {
    @XmlAttribute(name = "no")
    public Integer no;
    @XmlElement(name = "sku", required = true)
    public String sku;
    @XmlElement(name = "qty")
    public int qty;
    @XmlElement(name = "price")
    public BigDecimal price;

    @Override
    public boolean equals(Object o) {
        return o instanceof Line l && Objects.equals(no, l.no) && Objects.equals(sku, l.sku) && qty == l.qty && Objects.equals(price, l.price);
    }

    @Override
    public int hashCode() {
        return Objects.hash(no, sku, qty, price);
    }

    @Override
    public String toString() {
        return "Line[" + no + "," + sku + "," + qty + "," + price + "]";
    }
}
