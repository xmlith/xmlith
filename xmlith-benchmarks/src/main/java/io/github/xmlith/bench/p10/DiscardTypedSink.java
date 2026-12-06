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
package io.github.xmlith.bench.p10;

import java.util.EnumSet;
import java.util.Set;
import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;

/** A STAGED typed sink that touches every value column array and discards the batch (P10 phase 2). */
final class DiscardTypedSink implements TypedBatchSink {
    long rows;

    public Set<Capability> capabilities() {
        return EnumSet.of(Capability.STAGED_DOCUMENT);
    }

    public String identity() {
        return "p10-discard";
    }

    public void open(BatchSchema s, BatchSink.Run r) {
    }

    public void beginBatch(BatchSink.BatchId id) {
    }

    public void accept(TypedBatch b) {
        rows += b.rows();
    }

    public void commit(BatchSink.BatchId id, long bytes, String sha) {
    }

    public void discard(BatchSink.BatchId id) {
    }

    public BatchSink.Committed committed(BatchSink.BatchId id, String sha) {
        return BatchSink.Committed.UNKNOWN;
    }

    public void abort(XmlException e) {
    }

    public void close() {
    }
}
