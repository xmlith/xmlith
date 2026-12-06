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
 * Lifecycle of a {@link TransactionalSink} under STAGED publication. Transitions:
 * {@code OPEN -> FINISHED -> PREPARED -> COMMITTED}; any failure before {@code commit} is called leads to
 * {@code rollback} and {@code ROLLED_BACK} (or {@code ROLLBACK_FAILED} when rollback itself throws); a failure of
 * {@code commit} leads to {@code COMMIT_UNKNOWN}: the external commit may have taken effect before the acknowledgement
 * failed, so the engine neither calls rollback nor reports a clean rollback. The sink (for example through a batch idempotency key)
 *  must reconcile.
 */
public enum TransactionState {
    /** Opened; records may have been accepted. */
    OPEN,
    /** {@code finish} returned: the input completed successfully. */
    FINISHED,
    /** {@code prepare} returned. */
    PREPARED,
    /** {@code commit} returned: published. */
    COMMITTED,
    /** {@code rollback} returned after a failure: nothing published. */
    ROLLED_BACK,
    /** {@code rollback} threw: the sink may hold unpublished, unreleased state. */
    ROLLBACK_FAILED,
    /** {@code commit} threw: the outcome is unknown. */
    COMMIT_UNKNOWN
}
