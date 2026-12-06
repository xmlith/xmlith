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
package io.github.xmlith.pipeline;

/** How output is published. There is no default that allows silent partial success. */
public enum Publication {
    /** Output is staged and committed only after complete success; nothing is visible before; atomic for files. */
    STAGED,
    /** Output is written immediately and is provisional until the report says COMMITTED. */
    PROVISIONAL,
    /**
     * Sealed batches are committed through a {@link BatchSink} with idempotency keys and a checkpoint:
     * committed prefixes persist across failures; the document is complete only when the final manifest is written.
     */
    BATCH
}
