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
import jakarta.xml.bind.annotation.XmlElementWrapper;
import jakarta.xml.bind.annotation.XmlRootElement;
import jakarta.xml.bind.annotation.XmlType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** Test model inside the native Jakarta subset: read by native codecs, the RI and the RI bridge alike. */
@XmlRootElement(name = "order")
@XmlAccessorType(XmlAccessType.FIELD)
@XmlType(name = "order", propOrder = {"customer", "status", "total", "note", "lines"})
public class Order {
    @XmlAttribute(name = "id", required = true)
    public long id;
    @XmlAttribute(name = "rush")
    public Boolean rush;
    @XmlElement(name = "customer", required = true)
    public String customer;
    @XmlElement(name = "status")
    public Status status;
    @XmlElement(name = "total")
    public BigDecimal total;
    @XmlElement(name = "note", nillable = true)
    public String note;
    @XmlElementWrapper(name = "lines")
    @XmlElement(name = "line")
    public List<Line> lines;

    @Override
    public boolean equals(Object o) {
        return o instanceof Order x && id == x.id && Objects.equals(rush, x.rush) && Objects.equals(customer, x.customer) && status == x.status
                && Objects.equals(total, x.total) && Objects.equals(note, x.note) && Objects.equals(lines, x.lines);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, customer);
    }

    @Override
    public String toString() {
        return "Order[" + id + "," + rush + "," + customer + "," + status + "," + total + "," + note + "," + lines + "]";
    }
}
