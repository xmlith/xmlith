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
package io.github.xmlith.transform;

/**
 * Counters of one execution, filled on <em>every</em> terminal path (success, data failure, limit, I/O or sink failure).
 * Single-use, owned by the caller of {@code TransformPlan.execute}; not thread-safe.
 *
 * <p>{@code bytesProduced} counts every byte the engine's serializer produced (including bytes still in its buffer);
 * {@code bytesDelivered} counts bytes handed to the output stream without error. {@code bytesExact} is false when an
 * output write failed part-way, so the stream may hold an unknown number of the bytes beyond {@code bytesDelivered}.
 * Caller {@link RecordSink}s are not serialized by the engine: their byte counts are 0 and the engine cannot enforce a
 * byte limit on them (it counts records only).
 */
public final class RunProgress {
    long seen;
    long filtered;
    long rejected;
    long emitted;
    long removed;
    long delivered;
    long bytesProduced;
    long bytesDelivered;
    boolean bytesExact = true;
    long typeMismatches;
    long managedHighWater;
    boolean complete;
    String execution = "sequential";
    RunControl control;

    /** Cooperative cancellation observed by the sequential record and rewrite loops. */
    public RunProgress control(RunControl c) {
        this.control = c;
        return this;
    }

    public RunControl control() {
        return control;
    }

    /** Records selected by the record path (1 for a rewrite). */
    public long recordsSeen() {
        return seen;
    }

    public long filtered() {
        return filtered;
    }

    public long rejected() {
        return rejected;
    }

    /** Records produced (handed to the writer or sink). */
    public long emitted() {
        return emitted;
    }

    /** Records whose {@code accept} returned normally (caller sinks) or whose bytes were fully delivered (writers). */
    public long delivered() {
        return delivered;
    }

    public long removed() {
        return removed;
    }

    public long bytesProduced() {
        return bytesProduced;
    }

    public long bytesDelivered() {
        return bytesDelivered;
    }

    public boolean bytesExact() {
        return bytesExact;
    }

    public long typeMismatches() {
        return typeMismatches;
    }

    public long managedHighWater() {
        return managedHighWater;
    }

    /** How the run executed ("sequential", or the parallel configuration with its batch and credit high-water marks). */
    public String execution() {
        return execution;
    }

    /** Sets the execution description (the pipeline records sequential fallback reasons). */
    public void execution(String description) {
        this.execution = description;
    }

    /** True when the traversal and the writer's {@code finish} completed. */
    public boolean complete() {
        return complete;
    }

    @Override
    public String toString() {
        return "RunProgress{seen=" + seen + ", filtered=" + filtered + ", rejected=" + rejected + ", emitted=" + emitted + ", delivered="
                + delivered + ", removed=" + removed + ", bytesProduced=" + bytesProduced + ", bytesDelivered=" + bytesDelivered
                + (bytesExact ? "" : " (inexact)") + ", complete=" + complete + '}';
    }
}
