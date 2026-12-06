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

import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/** A run was not valid ({@link ValidationReport#requireValid()}, fused binding). Carries the full report. */
public final class ValidationException extends XmlException {
    private static final long serialVersionUID = 1L;
    private final transient ValidationReport report;

    public ValidationException(ValidationReport report) {
        super(report.exceptionCode(), message(report), location(report), -1, report.failure());
        this.report = report;
    }

    private static XmlLocation location(ValidationReport r) {
        if (r.failure() != null) {
            return r.failure().location();
        }
        return r.errors().isEmpty() ? XmlLocation.UNKNOWN : r.errors().get(0).location();
    }

    private static String message(ValidationReport r) {
        if (r.failure() != null) {
            return "validation failed: " + r.failure().getMessage();
        }
        return r.status() + ": " + r.errors().size() + " error(s)" + (r.errorLimitReached() ? " (limit reached)" : "")
                + (r.errors().isEmpty() ? "" : "; first: " + r.errors().get(0));
    }

    public ValidationReport report() {
        return report;
    }
}
