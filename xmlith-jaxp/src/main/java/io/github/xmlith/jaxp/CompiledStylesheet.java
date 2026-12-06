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
 * An immutable, thread-safe compiled stylesheet (the "templates" of a provider). Each {@link #transform} creates a new
 * provider transformer, applies the typed parameters (stylesheet {@code xsl:param} names), and serializes the
 * principal result to the target: bounded by {@link ProviderPolicy#maxOutputBytes()} and staged, so nothing reaches
 * the target unless the whole transformation succeeds.
 */
public interface CompiledStylesheet {
    /** Name of the provider that compiled this stylesheet. */
    String provider();

    TransformResult transform(ProviderDocument input, Params params, OutputTarget target);
}
