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
package io.github.xmlith.jaxp;

import java.util.Objects;

/**
 * One node of an XPath node-list result, copied out of the provider tree (owned; no reference to provider objects).
 *
 * @param kind         node kind
 * @param namespaceUri namespace URI of an element or attribute name, else empty
 * @param localName    local name of an element or attribute, target of a processing instruction, prefix of a
 *                     namespace node; empty otherwise
 * @param value        XPath string value
 */
public record NodeValue(Kind kind, String namespaceUri, String localName, String value) {
    public enum Kind { DOCUMENT, ELEMENT, ATTRIBUTE, TEXT, COMMENT, PROCESSING_INSTRUCTION, NAMESPACE }

    public NodeValue {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(namespaceUri, "namespaceUri");
        Objects.requireNonNull(localName, "localName");
        Objects.requireNonNull(value, "value");
    }
}
