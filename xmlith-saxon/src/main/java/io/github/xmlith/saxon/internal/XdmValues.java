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
package io.github.xmlith.saxon.internal;

import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.XdmNode;
import io.github.xmlith.jaxp.NodeValue;
import io.github.xmlith.jaxp.spi.Checks;

/** Copies Saxon nodes into owned {@link NodeValue}s. */
final class XdmValues {
    private XdmValues() {
    }

    static NodeValue of(XdmNode n, Checks.ResultBudget budget) {
        budget.item();
        QName q = n.getNodeName();
        String uri = q == null ? "" : q.getNamespace();
        String local = q == null ? "" : q.getLocalName();
        NodeValue.Kind kind = switch (n.getNodeKind()) {
            case DOCUMENT -> NodeValue.Kind.DOCUMENT;
            case ELEMENT -> NodeValue.Kind.ELEMENT;
            case ATTRIBUTE -> NodeValue.Kind.ATTRIBUTE;
            case TEXT -> NodeValue.Kind.TEXT;
            case COMMENT -> NodeValue.Kind.COMMENT;
            case PROCESSING_INSTRUCTION -> NodeValue.Kind.PROCESSING_INSTRUCTION;
            case NAMESPACE -> NodeValue.Kind.NAMESPACE;
        };
        if (kind == NodeValue.Kind.PROCESSING_INSTRUCTION || kind == NodeValue.Kind.NAMESPACE) {
            uri = "";
        }
        String value = n.getStringValue();
        budget.chars(value.length());
        return new NodeValue(kind, uri, local, value);
    }
}
