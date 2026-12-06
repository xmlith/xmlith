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
package io.github.xmlith.validate;

import java.util.Set;

/**
 * Identity and capability of a document validation provider. {@code qualified} is true only for the JDK
 * built-in provider, which passes the qualification suite.
 */
public record ProviderInfo(String name, String factoryClass, String runtimeVersion, String xsdVersion, boolean qualified,
                           Set<String> capabilities) {
    public ProviderInfo {
        capabilities = Set.copyOf(capabilities);
    }
}
