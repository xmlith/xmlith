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

import java.util.List;

/**
 * A reusable, thread-safe compiled XPath expression of one provider. The context item is the document node. Result
 * conversions follow XPath 1.0 rules ({@code boolean()}, {@code number()}, {@code string()} of the first item); on
 * Saxon a multi-item atomic sequence converts through its first item for number and string, and through the
 * effective boolean value for boolean.
 */
public interface CompiledXPath {
    String expression();

    /** Name of the provider that compiled this expression. */
    String provider();

    boolean evaluateBoolean(ProviderDocument document, Params params);

    double evaluateNumber(ProviderDocument document, Params params);

    String evaluateString(ProviderDocument document, Params params);

    /** Nodes in document order as owned values; a non-node result is {@link ProviderErrorCode#RESULT_TYPE}. */
    List<NodeValue> evaluateNodes(ProviderDocument document, Params params);
}
