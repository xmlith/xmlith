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

/**
 * Stable validation error codes (docs/guides/xsd-validation.md). Codes may be added, never renamed.
 * {@link #isRefusal()} codes mean "not validated by the native profile", never a validity judgement in either direction.
 */
public enum ValidationCode {
    ROOT_NOT_DECLARED,
    ELEMENT_UNEXPECTED,
    ELEMENT_INCOMPLETE,
    TEXT_NOT_ALLOWED,
    ATTRIBUTE_MISSING,
    ATTRIBUTE_UNEXPECTED,
    VALUE_LEXICAL,
    VALUE_ENUMERATION,
    VALUE_RANGE,
    VALUE_LENGTH,
    VALUE_DIGITS,
    FIXED_MISMATCH,
    NIL_NOT_ALLOWED,
    NIL_HAS_CONTENT,
    UNSUPPORTED_INSTANCE_FEATURE,
    VALUE_OUT_OF_NATIVE_RANGE,
    /** Reported by a document provider; {@link ValidationError#constraint()} holds the provider's constraint id. */
    PROVIDER_CONSTRAINT,
    /** Fused binding: a quarantined record failed binding (not schema validation). */
    RECORD_BINDING;

    public boolean isRefusal() {
        return this == UNSUPPORTED_INSTANCE_FEATURE || this == VALUE_OUT_OF_NATIVE_RANGE;
    }
}
