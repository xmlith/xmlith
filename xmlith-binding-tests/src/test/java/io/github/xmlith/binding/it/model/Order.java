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
package io.github.xmlith.binding.it.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlIgnore;
import io.github.xmlith.binding.annotation.XmlRoot;
import io.github.xmlith.binding.annotation.XmlWrapper;

/** POJO: nested records, wrapped and unwrapped lists, nil, enum, optional date (SEQUENCE, REJECT). */
@XmlBound(namespace = "urn:orders")
@XmlRoot(name = "order")
public class Order {
    @XmlAttr(required = true) public String id;
    @XmlAttr public Kind kind;
    @XmlChild(required = true) public Customer customer;
    @XmlWrapper(name = "lines") @XmlChild(name = "line", minOccurs = 1, maxOccurs = 100) public List<Line> lines;
    @XmlChild(nillable = true) public Nillable<BigDecimal> discount;
    @XmlChild public LocalDate shipped;
    @XmlChild(name = "tag") public List<String> tags;
    @XmlIgnore public transient String cache;
    private String comment;

    @XmlChild
    public String getComment() {
        return comment;
    }

    public void setComment(String c) {
        comment = c;
    }
}
