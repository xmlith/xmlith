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
package io.github.xmlith.cli;

import java.nio.file.Path;
import java.util.Set;

import io.github.xmlith.XmlException;
import io.github.xmlith.pipeline.BatchSink;
import io.github.xmlith.pipeline.typed.BatchSchema;
import io.github.xmlith.pipeline.typed.ReferenceTypedSink;
import io.github.xmlith.pipeline.typed.TypedBatch;
import io.github.xmlith.pipeline.typed.TypedBatchSink;

/**
 * A stand-in optional adapter with the same factory shape as {@code ArrowTypedSink.file(Path, ArrowOptions)}: proves the
 * CLI's run-time discovery and typed run without depending on a real adapter module. Delegates to the JDK-only
 * {@link ReferenceTypedSink} (STAGED_DOCUMENT, no-clobber).
 */
public class FakeTypedSink implements TypedBatchSink {
    /** Options class with the {@code defaults()} factory the CLI calls. */
    public record FakeOptions(String name) {
        public static FakeOptions defaults() {
            return new FakeOptions("defaults");
        }
    }

    private final TypedBatchSink d;

    FakeTypedSink(TypedBatchSink d) {
        this.d = d;
    }

    public static FakeTypedSink file(Path target, FakeOptions options) {
        return new FakeTypedSink(ReferenceTypedSink.file(target));
    }

    @Override
    public Set<Capability> capabilities() {
        return d.capabilities();
    }

    @Override
    public String identity() {
        return "fake:" + d.identity();
    }

    @Override
    public void open(BatchSchema schema, BatchSink.Run run) {
        d.open(schema, run);
    }

    @Override
    public void beginBatch(BatchSink.BatchId id) {
        d.beginBatch(id);
    }

    @Override
    public void accept(TypedBatch chunk) {
        d.accept(chunk);
    }

    @Override
    public void prepare(BatchSink.BatchId id) {
        d.prepare(id);
    }

    @Override
    public void commit(BatchSink.BatchId id, long logicalBytes, String sha256) {
        d.commit(id, logicalBytes, sha256);
    }

    @Override
    public void discard(BatchSink.BatchId id) {
        d.discard(id);
    }

    @Override
    public BatchSink.Committed committed(BatchSink.BatchId id, String sha256) {
        return d.committed(id, sha256);
    }

    @Override
    public void abort(XmlException cause) {
        d.abort(cause);
    }

    @Override
    public void close() {
        d.close();
    }

    /** An adapter jar present without its dependencies: the factory fails with a linkage error. */
    public static class Broken extends FakeTypedSink {
        Broken() {
            super(null);
        }

        public static FakeTypedSink file(Path target, FakeOptions options) {
            throw new NoClassDefFoundError("org/apache/arrow/vector/VectorSchemaRoot");
        }
    }
}
