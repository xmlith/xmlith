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
package io.github.xmlith.jaxp.internal;

import org.w3c.dom.Document;
import io.github.xmlith.jaxp.ProviderDocument;

/**
 * A DOM materialized for the JDK provider. W3C DOM is not thread-safe even for reads, so evaluations and
 * transformations of one document are serialized on {@link #lock}.
 */
public final class JdkDocument implements ProviderDocument {
    final Document dom;
    final long nodes;
    final Object lock = new Object();
    /** The provider instance that loaded this document (null for internal stylesheet trees). */
    final JdkContext owner;

    JdkDocument(Document dom, long nodes) {
        this(dom, nodes, null);
    }

    JdkDocument(Document dom, long nodes, JdkContext owner) {
        this.dom = dom;
        this.nodes = nodes;
        this.owner = owner;
    }

    @Override
    public String provider() {
        return JdkContext.NAME;
    }

    @Override
    public long nodeCount() {
        return nodes;
    }

    /** The materialized DOM (package access for the JDK provider; callers get copies through JdkProvider.toDom). */
    Document dom() {
        return dom;
    }
}
