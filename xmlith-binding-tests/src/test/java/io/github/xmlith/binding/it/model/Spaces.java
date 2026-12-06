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

import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlRoot;

/** Elements and attributes in several namespaces, including unqualified children of a qualified parent. */
@XmlBound(namespace = "urn:a")
@XmlRoot(name = "root")
public record Spaces(@XmlAttr(namespace = "urn:b") String battr, @XmlAttr(namespace = "urn:a") String aattr, @XmlAttr String plain,
                     @XmlChild(namespace = "") String unqualified, String qualified, @XmlChild(namespace = "urn:b") String other,
                     @XmlChild(namespace = "urn:b") Price price) {
}
