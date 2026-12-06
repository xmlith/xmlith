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

import java.util.List;
import io.github.xmlith.binding.annotation.Order;
import io.github.xmlith.binding.annotation.Unknown;
import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlRoot;

@XmlBound(order = Order.ANY, unknownElements = Unknown.SKIP, unknownAttributes = Unknown.SKIP)
@XmlRoot
public record Lenient(@XmlAttr String a, @XmlChild String x, @XmlChild String y, @XmlChild(name = "i") List<Integer> items) {
}
