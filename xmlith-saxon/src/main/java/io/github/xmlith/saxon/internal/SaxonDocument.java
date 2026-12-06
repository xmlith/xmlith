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

import net.sf.saxon.s9api.XdmNode;
import io.github.xmlith.jaxp.ProviderDocument;

/** A document materialized as a Saxon TinyTree (immutable; safe for concurrent evaluations). */
public final class SaxonDocument implements ProviderDocument {
    final XdmNode node;
    final long nodes;

    /** The provider instance that built this document. */
    final SaxonContext owner;

    SaxonDocument(XdmNode node, long nodes, SaxonContext owner) {
        this.owner = owner;
        this.node = node;
        this.nodes = nodes;
    }

    @Override
    public String provider() {
        return SaxonSecurity.NAME;
    }

    @Override
    public long nodeCount() {
        return nodes;
    }
}
