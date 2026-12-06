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

/**
 * Stable error codes. Codes are part of the public contract: they may be added but are never
 * renamed or re-categorized within a major version.
 */
public enum XmlErrorCode {
    UNEXPECTED_EOF(XmlErrorCategory.MALFORMED_XML),
    INVALID_CHARACTER(XmlErrorCategory.MALFORMED_XML),
    INVALID_NAME(XmlErrorCategory.MALFORMED_XML),
    INVALID_XML_DECLARATION(XmlErrorCategory.MALFORMED_XML),
    MISPLACED_XML_DECLARATION(XmlErrorCategory.MALFORMED_XML),
    RESERVED_PI_TARGET(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_START_TAG(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_END_TAG(XmlErrorCategory.MALFORMED_XML),
    MISMATCHED_END_TAG(XmlErrorCategory.MALFORMED_XML),
    UNCLOSED_ELEMENT(XmlErrorCategory.MALFORMED_XML),
    DUPLICATE_ATTRIBUTE(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_ATTRIBUTE_VALUE(XmlErrorCategory.MALFORMED_XML),
    LT_IN_ATTRIBUTE_VALUE(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_REFERENCE(XmlErrorCategory.MALFORMED_XML),
    UNDECLARED_ENTITY(XmlErrorCategory.MALFORMED_XML),
    INVALID_CHARACTER_REFERENCE(XmlErrorCategory.MALFORMED_XML),
    CDATA_END_IN_TEXT(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_COMMENT(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_PI(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_CDATA(XmlErrorCategory.MALFORMED_XML),
    MALFORMED_MARKUP(XmlErrorCategory.MALFORMED_XML),
    NO_ROOT_ELEMENT(XmlErrorCategory.MALFORMED_XML),
    CONTENT_OUTSIDE_ROOT(XmlErrorCategory.MALFORMED_XML),
    MULTIPLE_ROOTS(XmlErrorCategory.MALFORMED_XML),
    INVALID_UTF8(XmlErrorCategory.INVALID_ENCODING),
    ENCODING_MISMATCH(XmlErrorCategory.INVALID_ENCODING),
    /** Malformed or unmappable input in a non-UTF-8 encoding (UTF-16 surrogates, odd length, charset errors, Reader surrogates). */
    INVALID_ENCODED_CHARACTER(XmlErrorCategory.INVALID_ENCODING),
    UNBOUND_PREFIX(XmlErrorCategory.NAMESPACE_ERROR),
    INVALID_QNAME(XmlErrorCategory.NAMESPACE_ERROR),
    RESERVED_NAMESPACE_BINDING(XmlErrorCategory.NAMESPACE_ERROR),
    EMPTY_PREFIX_BINDING(XmlErrorCategory.NAMESPACE_ERROR),
    DUPLICATE_EXPANDED_ATTRIBUTE(XmlErrorCategory.NAMESPACE_ERROR),
    DOCTYPE_PROHIBITED(XmlErrorCategory.SECURITY_POLICY),
    INPUT_SIZE_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    DEPTH_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    ATTRIBUTE_COUNT_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    NAME_LENGTH_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    ATTRIBUTE_VALUE_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    TEXT_LENGTH_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    DISTINCT_NAMES_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    WORKING_MEMORY_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    OUTPUT_SIZE_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** A projected record exceeds {@code XmlLimits.maxRecordBytes}. */
    RECORD_SIZE_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    UNSUPPORTED_ENCODING(XmlErrorCategory.UNSUPPORTED_FEATURE),
    UNSUPPORTED_XML_VERSION(XmlErrorCategory.UNSUPPORTED_FEATURE),
    INVALID_LEXICAL_VALUE(XmlErrorCategory.CONVERSION_ERROR),
    NUMERIC_OVERFLOW(XmlErrorCategory.CONVERSION_ERROR),
    PROJECTION_REQUIRED_FIELD(XmlErrorCategory.PROJECTION_ERROR),
    PROJECTION_CARDINALITY(XmlErrorCategory.PROJECTION_ERROR),
    PROJECTION_MIXED_CONTENT(XmlErrorCategory.PROJECTION_ERROR),
    PROJECTION_NIL(XmlErrorCategory.PROJECTION_ERROR),

    /** The document element (or a streamed record element) is not the element the codec maps. */
    BIND_UNEXPECTED_ELEMENT(XmlErrorCategory.BINDING_ERROR),
    /** A child element not in the mapping, with the REJECT policy. */
    BIND_UNKNOWN_ELEMENT(XmlErrorCategory.BINDING_ERROR),
    /** An attribute not in the mapping, with the REJECT policy. */
    BIND_UNKNOWN_ATTRIBUTE(XmlErrorCategory.BINDING_ERROR),
    /** A required element or attribute is absent. */
    BIND_REQUIRED(XmlErrorCategory.BINDING_ERROR),
    /** A single-valued element or attribute occurs more than once. */
    BIND_DUPLICATE(XmlErrorCategory.BINDING_ERROR),
    /** A repeated element occurs fewer than minOccurs or more than maxOccurs times. */
    BIND_CARDINALITY(XmlErrorCategory.BINDING_ERROR),
    /** A child element appears out of the declared sequence order. */
    BIND_ORDER(XmlErrorCategory.BINDING_ERROR),
    /** xsi:nil on a non-nillable mapping, an invalid xsi:nil value, or a nil element with content. */
    BIND_NIL(XmlErrorCategory.BINDING_ERROR),
    /** Non-whitespace text in element-only content. */
    BIND_UNEXPECTED_TEXT(XmlErrorCategory.BINDING_ERROR),
    /** A child element inside simple content. */
    BIND_UNEXPECTED_CHILD(XmlErrorCategory.BINDING_ERROR),
    /** A lexical value that is not one of the enum's declared lexical forms. */
    BIND_INVALID_ENUM(XmlErrorCategory.BINDING_ERROR),
    /** A construct the binding profile does not support (for example xsi:type). */
    BIND_UNSUPPORTED(XmlErrorCategory.BINDING_ERROR),
    /** Writing: a required value is null, or a value cannot be represented. */
    BIND_INVALID_VALUE(XmlErrorCategory.BINDING_ERROR),
    /** Bound nesting deeper than BindingOptions.maxDepth. */
    BIND_DEPTH_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** A list longer than BindingOptions.maxListSize. */
    BIND_LIST_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** A schema document violates XSD 1.0 schema-component constraints. */
    SCHEMA_INVALID(XmlErrorCategory.SCHEMA_ERROR),
    /** A valid XSD construct outside the native profile (docs/guides/xsd-validation.md). */
    SCHEMA_UNSUPPORTED(XmlErrorCategory.UNSUPPORTED_FEATURE),
    /** A content model that is not provably deterministic under the native profile. */
    SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC(XmlErrorCategory.UNSUPPORTED_FEATURE),
    /** The schema has document-wide constraints (keys, IDs): native record validation refused. */
    SCHEMA_NATIVE_REQUIRES_DOCUMENT(XmlErrorCategory.UNSUPPORTED_FEATURE),
    /** Schema resolution denied by the offline policy. */
    SCHEMA_RESOLUTION_DENIED(XmlErrorCategory.SECURITY_POLICY),
    /** An include/import cycle with cycles not permitted. */
    SCHEMA_RESOLUTION_CYCLE(XmlErrorCategory.SECURITY_POLICY),
    /** A SchemaLimits bound was exceeded. */
    SCHEMA_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** The selected provider does not support a mandatory security setting. */
    SCHEMA_PROVIDER_INSECURE(XmlErrorCategory.SECURITY_POLICY),
    /** The provider failed for a reason other than schema invalidity. */
    SCHEMA_PROVIDER_ERROR(XmlErrorCategory.SCHEMA_ERROR),
    /** A record is invalid (thrown by requireValid / fused binding). */
    RECORD_INVALID(XmlErrorCategory.RECORD_VALIDATION),
    /** A document is invalid (thrown by requireValid). */
    DOCUMENT_INVALID(XmlErrorCategory.DOCUMENT_VALIDATION),
    /** More validation errors or quarantined records than the configured bound. */
    VALIDATION_ERROR_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** Syntax or static error in a PathExpr v2 / Expr text (located by character position). */
    QUERY_INVALID(XmlErrorCategory.QUERY_ERROR),
    /** Valid XPath or a plausible construct outside PathExpr v2 (never reinterpreted). */
    QUERY_UNSUPPORTED(XmlErrorCategory.UNSUPPORTED_FEATURE),
    /** A QueryLimits compile or run-time bound was exceeded. */
    QUERY_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** Strict mode: a value is not of the type an expression requires. */
    QUERY_TYPE_ERROR(XmlErrorCategory.QUERY_ERROR),
    /** Arithmetic or length over more than one value. */
    QUERY_CARDINALITY(XmlErrorCategory.QUERY_ERROR),
    /** Division by zero or an inexact UNNECESSARY rounding. */
    QUERY_ARITHMETIC(XmlErrorCategory.QUERY_ERROR),
    /** Missing, extra, mistyped or malformed variable binding. */
    QUERY_VARIABLE(XmlErrorCategory.QUERY_ERROR),
    /** The plan's strategy is INDEX_REQUIRED and it was run in streaming mode. */
    QUERY_REQUIRES_INDEX(XmlErrorCategory.UNSUPPORTED_FEATURE),
    /** Index construction would exceed its memory budget or node/attribute/arena caps. */
    INDEX_MEMORY_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** The source file changed while its snapshot was being read. */
    INDEX_SOURCE_CHANGED(XmlErrorCategory.SOURCE_IO),
    /** The index was closed. */
    INDEX_CLOSED(XmlErrorCategory.QUERY_ERROR),
    /** A node handle from a different index. */
    INDEX_FOREIGN_NODE(XmlErrorCategory.QUERY_ERROR),
    TRANSFORM_INVALID(XmlErrorCategory.TRANSFORM_ERROR),
    TRANSFORM_UNSUPPORTED(XmlErrorCategory.UNSUPPORTED_FEATURE),
    TRANSFORM_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    TRANSFORM_REQUIRED(XmlErrorCategory.TRANSFORM_ERROR),
    TRANSFORM_CARDINALITY(XmlErrorCategory.TRANSFORM_ERROR),
    TRANSFORM_NIL(XmlErrorCategory.TRANSFORM_ERROR),
    TRANSFORM_MIXED_CONTENT(XmlErrorCategory.TRANSFORM_ERROR),
    TRANSFORM_VALUE(XmlErrorCategory.TRANSFORM_ERROR),
    TRANSFORM_CONVERSION(XmlErrorCategory.TRANSFORM_ERROR),
    /** An engine invariant was violated (never a data error). */
    TRANSFORM_INTERNAL(XmlErrorCategory.TRANSFORM_ERROR),
    OUTPUT_STAGING_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    OUTPUT_EXISTS(XmlErrorCategory.OUTPUT_PUBLICATION),
    OUTPUT_ATOMIC_UNAVAILABLE(XmlErrorCategory.OUTPUT_PUBLICATION),
    OUTPUT_COMMIT_FAILED(XmlErrorCategory.OUTPUT_PUBLICATION),
    OUTPUT_COMMIT_INCOMPLETE(XmlErrorCategory.OUTPUT_PUBLICATION),
    /** The output target is (or became) the input file: rejected before anything is opened or truncated. */
    OUTPUT_ALIASES_INPUT(XmlErrorCategory.OUTPUT_PUBLICATION),
    /** A transactional commit failed after it may have taken effect: the outcome is unknown. */
    OUTPUT_COMMIT_UNKNOWN(XmlErrorCategory.OUTPUT_PUBLICATION),
    WRITER_STATE(XmlErrorCategory.WRITER_ERROR),
    WRITER_INVALID_NAME(XmlErrorCategory.WRITER_ERROR),
    WRITER_INVALID_CHARACTER(XmlErrorCategory.WRITER_ERROR),
    WRITER_INVALID_CONTENT(XmlErrorCategory.WRITER_ERROR),
    WRITER_NAMESPACE(XmlErrorCategory.WRITER_ERROR),
    WRITER_DUPLICATE_ATTRIBUTE(XmlErrorCategory.WRITER_ERROR),
    SOURCE_IO_ERROR(XmlErrorCategory.SOURCE_IO),
    /** A checkpoint does not match this run (source, plan, bindings, schema, sink, format) or is corrupt. */
    CHECKPOINT_MISMATCH(XmlErrorCategory.SOURCE_IO),
    /** A batch's commit outcome is unknown and the sink cannot reconcile it without risking a duplicate. */
    CHECKPOINT_UNCERTAIN(XmlErrorCategory.OUTPUT_PUBLICATION),
    /** Malformed, truncated or corrupt compressed input (gzip header, deflate stream, CRC-32, length). */
    COMPRESSED_INPUT_INVALID(XmlErrorCategory.SOURCE_IO),
    /** A compressed-input limit (compressed bytes, decompressed bytes, expansion ratio) was exceeded. */
    COMPRESSED_INPUT_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** The bytes read by two passes over one source differ (an engine-owned spool was modified). */
    SOURCE_CHANGED(XmlErrorCategory.SOURCE_IO),
    /** The source exceeds the engine-owned source spool bound (maxSourceSpoolBytes) of a BATCH or two-pass run. */
    SOURCE_SPOOL_LIMIT(XmlErrorCategory.LIMIT_EXCEEDED),
    /** Another run holds exclusive ownership of the checkpoint or output. */
    RUN_IN_PROGRESS(XmlErrorCategory.OUTPUT_PUBLICATION),
    SINK_IO_ERROR(XmlErrorCategory.SINK_IO),
    /** A caller sink callback (open, accept, finish, prepare, commit, rollback) threw; the cause is preserved. */
    SINK_CALLBACK_FAILED(XmlErrorCategory.SINK_IO),
    /** Cancelled by the caller (feeder, parallel run); no further events or output. */
    CANCELLED(XmlErrorCategory.CANCELLED);

    private final XmlErrorCategory category;

    XmlErrorCode(XmlErrorCategory category) {
        this.category = category;
    }

    public XmlErrorCategory category() {
        return category;
    }
}
