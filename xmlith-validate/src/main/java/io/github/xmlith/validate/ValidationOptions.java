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
package io.github.xmlith.validate;

import java.util.Objects;

/** Per-run validation options. Defaults: maxErrors 100, diagnostics 256 chars, 10,000 quarantined records. */
public record ValidationOptions(ValidationPolicy policy, int maxErrors, int maxDiagnosticLength, long maxQuarantinedRecords) {
    public static final int DEFAULT_MAX_ERRORS = 100;

    public ValidationOptions {
        Objects.requireNonNull(policy, "policy");
        if (maxErrors < 1 || maxDiagnosticLength < 16 || maxQuarantinedRecords < 1) {
            throw new IllegalArgumentException("maxErrors >= 1, maxDiagnosticLength >= 16, maxQuarantinedRecords >= 1 required");
        }
    }

    public static ValidationOptions failFast() {
        return new ValidationOptions(ValidationPolicy.FAIL_FAST, 1, 256, 1);
    }

    public static ValidationOptions collect(int maxErrors) {
        return new ValidationOptions(ValidationPolicy.COLLECT_BOUNDED, maxErrors, 256, 1);
    }

    public static ValidationOptions quarantine(int maxErrors) {
        return new ValidationOptions(ValidationPolicy.RECORD_QUARANTINE, maxErrors, 256, 10_000);
    }

    public ValidationOptions withMaxQuarantinedRecords(long v) {
        return new ValidationOptions(policy, maxErrors, maxDiagnosticLength, v);
    }

    public ValidationOptions withMaxDiagnosticLength(int v) {
        return new ValidationOptions(policy, maxErrors, v, maxQuarantinedRecords);
    }
}
