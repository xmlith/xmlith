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
 * Bounds of one structural index. Every allocation (snapshot, columns, attribute table, value arena,
 * postings) is reserved against {@code maxMemoryBytes} before it happens; exceeding any bound fails the build with
 * INDEX_MEMORY_LIMIT and leaves no partial index.
 *
 * @param maxMemoryBytes total index memory including the owned source snapshot
 * @param maxSourceBytes largest source accepted
 * @param maxNodes element and text nodes
 * @param maxAttributes attributes in the whole document
 * @param maxArenaBytes normalized value copies (values that differ from their raw bytes)
 * @param maxQueryMemoryBytes working memory of one query run over the index
 *
 * <p> indexes elements, text/CDATA (in order, mixed content included), attributes and namespace declarations;
 * comments and processing instructions are not indexed.
 */
public record IndexOptions(long maxMemoryBytes, long maxSourceBytes, int maxNodes, int maxAttributes, long maxArenaBytes,
        long maxQueryMemoryBytes) {

    public IndexOptions {
        if (maxMemoryBytes <= 0 || maxSourceBytes <= 0 || maxNodes <= 0 || maxAttributes < 0 || maxArenaBytes < 0 || maxQueryMemoryBytes <= 0) {
            throw new IllegalArgumentException("index options must be positive");
        }
        if (maxSourceBytes > Integer.MAX_VALUE - 16) {
            throw new IllegalArgumentException("index snapshots are single arrays: maxSourceBytes <= 2^31-17");
        }
    }

    public static IndexOptions defaults() {
        return new IndexOptions(1L << 30, Integer.MAX_VALUE - 16, Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 1, 1L << 30, 256L << 20);
    }

    public IndexOptions withMaxMemoryBytes(long v) {
        return new IndexOptions(v, maxSourceBytes, maxNodes, maxAttributes, maxArenaBytes, maxQueryMemoryBytes);
    }

    public IndexOptions withMaxNodes(int v) {
        return new IndexOptions(maxMemoryBytes, maxSourceBytes, v, maxAttributes, maxArenaBytes, maxQueryMemoryBytes);
    }

    public IndexOptions withMaxSourceBytes(long v) {
        return new IndexOptions(maxMemoryBytes, v, maxNodes, maxAttributes, maxArenaBytes, maxQueryMemoryBytes);
    }

    public IndexOptions withMaxQueryMemoryBytes(long v) {
        return new IndexOptions(maxMemoryBytes, maxSourceBytes, maxNodes, maxAttributes, maxArenaBytes, v);
    }
}
