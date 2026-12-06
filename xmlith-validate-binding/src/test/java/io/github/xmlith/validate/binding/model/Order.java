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
package io.github.xmlith.validate.binding.model;

import java.math.BigDecimal;
import java.util.List;
import io.github.xmlith.binding.Nillable;
import io.github.xmlith.binding.annotation.Unknown;
import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlRoot;

/** Fusion test model; unknown elements are skipped by the codec (but still validated in fused mode). */
@XmlBound(namespace = "urn:o", unknownElements = Unknown.SKIP)
@XmlRoot(name = "order")
public record Order(@XmlAttr(required = true) String id, @XmlAttr Integer qty, @XmlAttr String unit,
                    @XmlChild(name = "name", required = true) String name, @XmlChild(name = "price") BigDecimal price,
                    @XmlChild(name = "disc", nillable = true) Nillable<BigDecimal> disc, @XmlChild(name = "tag") List<String> tags,
                    @XmlChild(name = "note") String note, @XmlChild(name = "count") Integer count) {
}
