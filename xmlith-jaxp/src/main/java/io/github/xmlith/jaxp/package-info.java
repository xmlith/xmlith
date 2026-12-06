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
/**
 * Explicit, fail-closed provider bridges for standard XPath, XSLT and DOM interoperability.
 * {@link io.github.xmlith.jaxp.JdkProvider} is the JDK route (XPath 1.0, XSLT 1.0); the optional
 * {@code xmlith-saxon} module adds Saxon HE (XPath 3.1, XSLT 3.0). Provider execution is materialized and delegated: it is
 * not a native XPath or XSLT implementation, it is independent of the native PathExpr and Transform DSL, and its memory
 * is outside the native budget. Contract and support matrix: {@code docs/interop/xpath-xslt.md}.
 */
package io.github.xmlith.jaxp;
