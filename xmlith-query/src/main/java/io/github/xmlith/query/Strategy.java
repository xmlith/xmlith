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
package io.github.xmlith.query;

/** Execution strategy chosen by deterministic rules at compile time. */
public enum Strategy {
    /** One forward pass, state bounded by the plan. */
    STREAMABLE,
    /** One forward pass; deferred results of data-dependent size held until predicates resolve (bounded by limits). */
    RECORD_BUFFERED,
    /** Needs random access: runs only against an {@link XmlIndex}. */
    INDEX_REQUIRED,
    /** Not executable (reported as a compile error; never returned by a successful compile). */
    UNSUPPORTED
}
