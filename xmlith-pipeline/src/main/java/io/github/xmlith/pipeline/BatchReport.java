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
import io.github.xmlith.validate.ValidationReport;

/**
 * Outcome of a BATCH run. {@code COMPLETE}: the whole document was parsed and validated, every batch committed
 * and the sink published its final manifest. {@code FAILED}: batches {@code 0..lastCommittedBatch} are committed and
 * persist (the checkpoint allows a resume); the document is not complete.
 *
 * @param status COMPLETE or FAILED
 * @param resumed a checkpoint was continued (replay from the start, committed batches skipped)
 * @param recordsSeen input records examined (the whole document, including replayed ones)
 * @param emitted transform output records produced (including those of skipped batches); batches are segmented by these.
 *     For a typed run they are the candidates of the typed mapping: some may be rejected by conversion
 * @param filtered records whose filter was false
 * @param rejected every rejected record: those rejected by the transform plus, for a typed run, those rejected by the
 *     typed mapping's conversion under {@code REJECT_RECORD} ({@code typed().rejected()}, a subset)
 * @param batchesCommitted batches committed by this run
 * @param batchesSkipped batches already committed by an earlier run (replayed and verified, not re-published)
 * @param batchesReconciled batches found already published by reconciliation (adopted after a digest check)
 * @param lastCommittedBatch index of the last contiguous committed batch, -1 if none
 * @param committedRecords destination rows in committed batches (rows actually committed; for a typed run conversion-rejected
 *     records are excluded, so a COMPLETE typed run has {@code committedRecords == emitted - typed().rejected()})
 * @param sourceSha256 full-content digest of the source (computed before the run)
 * @param sourceDigestNanos cost of that digest
 * @param guarantee the sink's guarantee ("exactly once" only for IDEMPOTENT sinks)
 * @param validation native validation report, or null
 * @param failure the failure, or null
 * @param typed typed-batch statistics of a typed run, or null
 */
public record BatchReport(Status status, boolean resumed, long recordsSeen, long emitted, long filtered, long rejected, long batchesCommitted,
        long batchesSkipped, long batchesReconciled, long lastCommittedBatch, long committedRecords, String sourceSha256,
        long sourceDigestNanos, BatchSink.Guarantee guarantee, ValidationReport validation, XmlException failure, Typed typed) {

    /**
     * Typed-batch statistics.
     *
     * @param rows rows accepted into typed batches (including replayed committed batches and, after a failure, the rows of
     *     the uncommitted group that was being produced; {@code committedRecords} counts committed rows only)
     * @param rejected records rejected by mapping conversion under REJECT_RECORD
     * @param firstRejection the first such error, or null
     * @param memoryHighWater peak of the run's {@code BatchMemory}
     */
    public record Typed(long rows, long rejected, XmlException firstRejection, long memoryHighWater) {
    }

    public enum Status { COMPLETE, FAILED }

    public boolean complete() {
        return status == Status.COMPLETE;
    }
}
