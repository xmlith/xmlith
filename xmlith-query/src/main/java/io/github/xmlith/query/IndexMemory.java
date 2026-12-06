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

/**
 * Memory held by an index (bytes), all reserved in its budget.
 *
 * @param sourceBytes the engine-owned source snapshot
 * @param structureBytes node columns, attribute table, name table, namespace declarations
 * @param arenaBytes normalized value copies
 * @param postingsBytes name postings (0 until a plan needs them)
 */
public record IndexMemory(long sourceBytes, long structureBytes, long arenaBytes, long postingsBytes) {
    public long total() {
        return sourceBytes + structureBytes + arenaBytes + postingsBytes;
    }
}
