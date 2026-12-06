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
/** JPMS interoperability check: the library jars as automatic modules on the module path. */
module io.github.xmlith.jpmscheck {
    requires io.github.xmlith.api;
    requires io.github.xmlith.core;
    requires io.github.xmlith.query;
    requires io.github.xmlith.transform;
    requires io.github.xmlith.validate;
    requires io.github.xmlith.pipeline;
    requires io.github.xmlith.binding;
    requires io.github.xmlith.stax;
    requires io.github.xmlith.sax;
    requires io.github.xmlith.jaxp;
    requires io.github.xmlith.saxon;
    requires java.xml;
}
