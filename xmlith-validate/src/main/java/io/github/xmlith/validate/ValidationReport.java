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

import java.util.List;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;

/**
 * Outcome of one validation run. Immutable.
 *
 * <p>{@link Status#VALID} means: well-formed through END_DOCUMENT and no validation error in what was validated
 * ({@link #documentValidation()} says whether that was the whole document). {@link Status#FAILED} means a terminal
 * failure (malformed XML, encoding, security, limit, I/O); {@link #failure()} holds it.
 *
 * <p>{@code managedHighWater}: peak engine-managed working memory of the run (kernel + validation/binding reservations)
 *  in bytes, or -1 when the engine parser was not used (direct provider route). Provider
 * internals, heap and RSS are not included.
 */
public record ValidationReport(Status status, DocumentValidation documentValidation, boolean documentWellFormed,
                               long recordsSeen, long recordsValid, long recordsQuarantined, List<ValidationError> errors,
                               boolean errorLimitReached, String capability, XmlException failure, long managedHighWater) {
    public enum Status {
        VALID,
        /** Record selection with RECORD_QUARANTINE: at least one record quarantined, all others valid. */
        VALID_WITH_REJECTS,
        INVALID,
        FAILED
    }

    public enum DocumentValidation {
        /** The whole document was validated and is valid. */
        VALID,
        INVALID,
        /** Validation of the whole document did not complete (failure, error limit, fail-fast stop). */
        INCOMPLETE,
        /** Only selected records were validated. */
        NOT_ASSESSED
    }

    public ValidationReport {
        errors = List.copyOf(errors);
    }

    public boolean isValid() {
        return status == Status.VALID;
    }

    /** Throws {@link ValidationException} unless {@link #isValid()}; a terminal failure is rethrown as the cause. */
    public ValidationReport requireValid() {
        if (status == Status.VALID) {
            return this;
        }
        throw new ValidationException(this);
    }

    /** Code an exception for this report would carry. */
    XmlErrorCode exceptionCode() {
        if (failure != null) {
            return failure.code();
        }
        if (errorLimitReached) {
            return XmlErrorCode.VALIDATION_ERROR_LIMIT;
        }
        return documentValidation == DocumentValidation.NOT_ASSESSED ? XmlErrorCode.RECORD_INVALID : XmlErrorCode.DOCUMENT_INVALID;
    }
}
