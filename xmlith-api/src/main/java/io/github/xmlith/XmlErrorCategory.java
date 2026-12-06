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
package io.github.xmlith;

/** Error families from the specification's error taxonomy. */
public enum XmlErrorCategory {
    MALFORMED_XML,
    INVALID_ENCODING,
    NAMESPACE_ERROR,
    SECURITY_POLICY,
    LIMIT_EXCEEDED,
    UNSUPPORTED_FEATURE,
    CONVERSION_ERROR,
    WRITER_ERROR,
    SOURCE_IO,
    SINK_IO,
    /** Projection contract violations: required fields, cardinality, nil, mixed content. */
    PROJECTION_ERROR,
    /** Data binding: XML does not match the compiled mapping, or a value cannot be written. */
    BINDING_ERROR,
    /** A schema document is not a valid schema, or cannot be compiled by the selected capability. */
    SCHEMA_ERROR,
    /** A selected record is not valid against its schema declaration (local constraints). */
    RECORD_VALIDATION,
    /** The document is not valid against the full schema. */
    DOCUMENT_VALIDATION,
    /** A query expression is invalid, mistyped or fails at run time; index lifetime misuse. */
    QUERY_ERROR,
    /** A transform specification is invalid, or input does not satisfy its output contract. */
    TRANSFORM_ERROR,
    /** Output could not be published with the requested guarantee. */
    OUTPUT_PUBLICATION,
    /** The run or feeder was cancelled by the caller. */
    CANCELLED
}
