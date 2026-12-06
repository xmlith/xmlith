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
import java.util.Objects;
import java.util.Set;

/**
 * What an explicitly selected provider supports. Provider execution is always materialized and
 * delegated: {@link #execution()} is {@code MATERIALIZED_PROVIDER}, never a native path.
 *
 * @param name         stable provider name ({@code jdk}, {@code saxon-he})
 * @param version      implementation version (JDK runtime version, Saxon product version)
 * @param xpathVersion XPath language version ("1.0", "3.1")
 * @param xsltVersion  XSLT language version ("1.0", "3.0")
 * @param features     supported features
 * @param limitations  human-readable statements of what the bridge cannot bound or enforce on this provider
 */
public record ProviderCapabilities(String name, String version, String xpathVersion, String xsltVersion,
        Set<ProviderFeature> features, List<String> limitations) {

    /** Execution model of every provider route. */
    public static final String MATERIALIZED_PROVIDER = "MATERIALIZED_PROVIDER";

    public ProviderCapabilities {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(xpathVersion, "xpathVersion");
        Objects.requireNonNull(xsltVersion, "xsltVersion");
        features = Set.copyOf(features);
        limitations = List.copyOf(limitations);
    }

    public boolean supports(ProviderFeature f) {
        return features.contains(f);
    }

    /** Always {@link #MATERIALIZED_PROVIDER}: the provider bridge is not a native XPath or XSLT implementation. */
    public String execution() {
        return MATERIALIZED_PROVIDER;
    }
}
