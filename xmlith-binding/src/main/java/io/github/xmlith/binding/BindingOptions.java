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
package io.github.xmlith.binding;

/**
 * Binding limits: bound nesting depth (reading and writing; also stops cyclic object graphs) and the
 * maximum number of items in one list. Input, record, text and memory limits are the engine's {@code XmlLimits}.
 */
public record BindingOptions(int maxDepth, int maxListSize) {
    public static final int DEFAULT_MAX_DEPTH = 256;
    public static final int DEFAULT_MAX_LIST_SIZE = 1 << 20;

    public BindingOptions {
        if (maxDepth < 1 || maxListSize < 0) {
            throw new IllegalArgumentException("maxDepth >= 1 and maxListSize >= 0 required");
        }
    }

    public static BindingOptions defaults() {
        return new BindingOptions(DEFAULT_MAX_DEPTH, DEFAULT_MAX_LIST_SIZE);
    }

    public BindingOptions withMaxDepth(int v) {
        return new BindingOptions(v, maxListSize);
    }

    public BindingOptions withMaxListSize(int v) {
        return new BindingOptions(maxDepth, v);
    }
}
