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

/**
 * A document materialized in one provider's tree model (JDK: W3C DOM; Saxon: TinyTree). It belongs to the provider
 * that loaded it; using it with another provider fails with {@link ProviderErrorCode#DOCUMENT_MISMATCH}. Its memory is
 * provider-managed and outside Xmlith's native budget.
 */
public interface ProviderDocument {
    /** Name of the provider that owns this document. */
    String provider();

    /** Materialized nodes counted against {@link ProviderPolicy#maxNodes()}. */
    long nodeCount();
}
