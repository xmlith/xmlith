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

import io.github.xmlith.XmlException;
import io.github.xmlith.transform.TransactionState;
import io.github.xmlith.validate.ValidationReport;

/**
 * Outcome of one pipeline run, complete on every terminal path. {@code COMMITTED}: complete
 * success and (STAGED) the output was published; {@code FAILED}: nothing was published (STAGED) or the provisional
 * output must be discarded (PROVISIONAL); {@code COMMIT_UNKNOWN}: a transactional sink's commit failed after it may have
 * taken effect: the output may or may not be published and must be reconciled with the sink.
 *
 * @param status COMMITTED, FAILED or COMMIT_UNKNOWN
 * @param publication the run's publication mode
 * @param recordsSeen records examined (selected by the record path; 1 for a rewrite)
 * @param filtered records whose filter was false
 * @param rejected records rejected by validation (quarantine) or by their contract (REJECT_RECORD)
 * @param emitted records produced (rewrite: kept filtered elements)
 * @param removed removed elements (rewrite)
 * @param bytesWritten bytes written to the destination: committed bytes for STAGED (0 unless committed), delivered
 *     bytes for PROVISIONAL (see {@link Output#exact()})
 * @param validation native validation report (null without a schema); its counts give records validated
 * @param providerValidation provider pre-pass report (null without a document validator)
 * @param failure the failure, or null; cleanup failures are suppressed into it
 * @param firstRejection first contract violation of a rejected record, or null
 * @param managedHighWater run memory high-water of the native pass (kernel + projection + transform + validation +
 *     engine writer buffers; bytes)
 * @param output record and byte delivery accounting
 * @param transaction lifecycle state of a transactional sink, or null
 * @param resources memory and storage outside the managed budget
 * @param execution how the run executed: "sequential", "sequential (fallback: reason)" or the parallel configuration
 *     with its batch, credit and reorder high-water marks
 */
public record TransformReport(Status status, Publication publication, long recordsSeen, long filtered, long rejected, long emitted,
        long removed, long bytesWritten, ValidationReport validation, ValidationReport providerValidation, XmlException failure,
        XmlException firstRejection, long managedHighWater, Output output, TransactionState transaction, Resources resources,
        String execution) {

    /** Run status. */
    public enum Status { COMMITTED, FAILED, COMMIT_UNKNOWN }

    public boolean committed() {
        return status == Status.COMMITTED;
    }

    /**
     * Delivery accounting. Records: {@code produced} = handed to the writer or sink; {@code buffered} =
     * produced but held in engine staging (STAGED before commit, or in a writer buffer); {@code delivered} = reached the
     * destination (PROVISIONAL: written or accepted; STAGED: published), -1 when unknown after a partial write;
     * {@code committed} = part of a COMMITTED result. Bytes likewise (0 for caller sinks, whose bytes the engine does not
     * see). {@code exact} is false when a destination write failed part-way: the destination may hold more than
     * {@code bytesDelivered}. {@code durable}: committed file output and its directory entry were synced.
     */
    public record Output(long produced, long buffered, long delivered, long committed, long bytesProduced, long bytesDelivered,
            long bytesCommitted, boolean exact, boolean durable) {
        static final Output NONE = new Output(0, 0, 0, 0, 0, 0, 0, true, false);
    }

    /**
     * Memory and storage outside the managed run budget: the two-pass source snapshot (heap) or spool (disk),
     * in-memory STAGED stream capacity (bounded by {@code maxStagedBytes}) and staging-file bytes. Caller-owned objects,
     * third-party provider memory, JVM heap and process RSS are not engine-accounted.
     */
    public record Resources(long snapshotHeapBytes, long snapshotSpoolBytes, long stagingHeapHighWater, long stagingDiskBytes) {
        static final Resources NONE = new Resources(0, 0, 0, 0);
    }
}
