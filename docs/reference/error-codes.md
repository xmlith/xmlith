---
title: Error codes
parent: Reference
nav_order: 3
---

# Error codes
{: .no_toc }

Xmlith reports failures with stable, machine-readable codes. Codes are part of the public contract: new codes may be
added, but existing codes are never renamed or moved to another category within a major version. Route on the code or
the category, never on message text.

This page is generated from the enum sources and lists every constant: `XmlErrorCode` (124 codes), `ValidationCode`
(18 codes) and `ProviderErrorCode` (23 codes).

1. TOC
{:toc}

## How errors are reported

- **`XmlException`** (`io.github.xmlith`, unchecked) is raised by parsing, conversion, writing, binding, query,
  transformation and publication. `code()` returns the `XmlErrorCode`, `category()` its `XmlErrorCategory`,
  `location()` the `XmlLocation` (line, column, byte offset where known) and `limit()` the configured limit for limit
  failures (otherwise -1).
- **`ValidationException`** (`io.github.xmlith.validate`) extends `XmlException` with code `RECORD_INVALID` or
  `DOCUMENT_INVALID`; `report()` returns the `ValidationReport`, whose `ValidationError` entries carry a
  `ValidationCode`, the record ordinal, a path, a location and the violated constraint.
- **`ProviderException`** (`io.github.xmlith.jaxp`, unchecked) is raised by the XPath, XSLT and DOM provider bridges.
  `code()` returns a `ProviderErrorCode`; `category()` reuses `XmlErrorCategory` so provider failures can be routed like
  native ones; `nativeCode()` holds the native parser's `XmlErrorCode` when the secure parser rejected an input or
  stylesheet.

Messages are sanitized: they contain codes, limits, offsets and engine-generated descriptions, never raw input
payload. Provider diagnostics are additionally redacted (quoted provider text and URIs are replaced).

Catching a limit failure, with an engine configured with `maxDepth(64)` as shown in the
[Configuration reference](configuration.md) (`check` is the example's assertion helper):

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ConfigurationExample.java#limit-error -->
```java
byte[] deep = ("<a>".repeat(65) + "</a>".repeat(65)).getBytes(StandardCharsets.UTF_8);
try (XmlCursor cursor = engine.open(XmlSource.bytes(deep))) {
    while (cursor.next() != XmlEvent.END_DOCUMENT) {
        // consume events
    }
    throw new AssertionError("65 nested elements must exceed maxDepth 64");
} catch (XmlException e) {
    // stable code, its category, and the configured limit that was exceeded
    check(e.code() == XmlErrorCode.DEPTH_LIMIT, "code " + e.code());
    check(e.category() == XmlErrorCategory.LIMIT_EXCEEDED, "category " + e.category());
    check(e.limit() == 64, "limit " + e.limit());
}
```

## Categories (`XmlErrorCategory`)

| Category | Meaning |
|---|---|
| `MALFORMED_XML` | The input is not well-formed XML 1.0 |
| `INVALID_ENCODING` | Malformed byte sequences, or a declared encoding that contradicts the input |
| `NAMESPACE_ERROR` | Violations of Namespaces in XML 1.0 |
| `SECURITY_POLICY` | The input or request needs something the secure profile forbids (DOCTYPE, external resolution, insecure provider) |
| `LIMIT_EXCEEDED` | A configured limit was exceeded; `XmlException.limit()` holds its value |
| `UNSUPPORTED_FEATURE` | A valid construct that Xmlith rejects explicitly instead of approximating it |
| `CONVERSION_ERROR` | A value cannot be converted to the requested type |
| `WRITER_ERROR` | A writer call would produce output that is not well formed |
| `SOURCE_IO` | Reading the source failed, or the source changed or is corrupt |
| `SINK_IO` | Writing output failed, or a caller sink callback threw |
| `PROJECTION_ERROR` | Record projection contract violations: required fields, cardinality, nil, mixed content |
| `BINDING_ERROR` | The XML does not match the compiled binding, or a value cannot be written |
| `SCHEMA_ERROR` | A schema document is not a valid schema, or the selected provider cannot compile it |
| `RECORD_VALIDATION` | A selected record is not valid against its schema declaration |
| `DOCUMENT_VALIDATION` | The document is not valid against the full schema |
| `QUERY_ERROR` | A query expression is invalid, mistyped or fails at run time; index lifetime misuse |
| `TRANSFORM_ERROR` | A transform specification is invalid, or input does not satisfy its output contract |
| `OUTPUT_PUBLICATION` | Output could not be published with the requested guarantee |
| `CANCELLED` | The run or feeder was cancelled by the caller |

## `XmlErrorCode`

Package `io.github.xmlith`, module `xmlith-api`. Listed in source order.

| Code | Category | Meaning |
|---|---|---|
| `UNEXPECTED_EOF` | `MALFORMED_XML` | The input ended inside a construct (tag, reference, comment, CDATA section, open element). |
| `INVALID_CHARACTER` | `MALFORMED_XML` | A character that the XML 1.0 `Char` production (or the local grammar) does not allow. |
| `INVALID_NAME` | `MALFORMED_XML` | An element, attribute, entity or processing-instruction name is not a valid XML name. |
| `INVALID_XML_DECLARATION` | `MALFORMED_XML` | The XML declaration is malformed (version, encoding or standalone pseudo-attributes). |
| `MISPLACED_XML_DECLARATION` | `MALFORMED_XML` | An XML declaration appears anywhere but at the very start of the document. |
| `RESERVED_PI_TARGET` | `MALFORMED_XML` | A processing instruction uses a reserved target (`xml` in any case). |
| `MALFORMED_START_TAG` | `MALFORMED_XML` | A start tag is not well formed. |
| `MALFORMED_END_TAG` | `MALFORMED_XML` | An end tag is not well formed. |
| `MISMATCHED_END_TAG` | `MALFORMED_XML` | An end tag does not match the open element. |
| `UNCLOSED_ELEMENT` | `MALFORMED_XML` | The input ended while elements were still open. |
| `DUPLICATE_ATTRIBUTE` | `MALFORMED_XML` | The same attribute name occurs twice on one element. |
| `MALFORMED_ATTRIBUTE_VALUE` | `MALFORMED_XML` | An attribute value is not correctly quoted or contains invalid content. |
| `LT_IN_ATTRIBUTE_VALUE` | `MALFORMED_XML` | A literal `<` inside an attribute value. |
| `MALFORMED_REFERENCE` | `MALFORMED_XML` | A character or entity reference is not well formed. |
| `UNDECLARED_ENTITY` | `MALFORMED_XML` | A reference to an entity other than the five predefined ones (`lt`, `gt`, `amp`, `apos`, `quot`). |
| `INVALID_CHARACTER_REFERENCE` | `MALFORMED_XML` | A character reference denotes a character that XML does not allow. |
| `CDATA_END_IN_TEXT` | `MALFORMED_XML` | The sequence `]]>` appears in character data outside a CDATA section. |
| `MALFORMED_COMMENT` | `MALFORMED_XML` | A comment is not well formed (for example it contains `--`). |
| `MALFORMED_PI` | `MALFORMED_XML` | A processing instruction is not well formed. |
| `MALFORMED_CDATA` | `MALFORMED_XML` | A CDATA section is not well formed. |
| `MALFORMED_MARKUP` | `MALFORMED_XML` | Markup that matches no XML construct. |
| `NO_ROOT_ELEMENT` | `MALFORMED_XML` | The document has no document element. |
| `CONTENT_OUTSIDE_ROOT` | `MALFORMED_XML` | Text or CDATA before or after the document element. |
| `MULTIPLE_ROOTS` | `MALFORMED_XML` | A second element after the document element. |
| `INVALID_UTF8` | `INVALID_ENCODING` | Ill-formed UTF-8 (overlong forms, surrogates, values above U+10FFFF, truncated sequences). |
| `ENCODING_MISMATCH` | `INVALID_ENCODING` | The declared encoding contradicts the detected one (byte order mark or encoding signature), or a caller-declared encoding does not match. |
| `INVALID_ENCODED_CHARACTER` | `INVALID_ENCODING` | Malformed or unmappable input in a non-UTF-8 encoding (UTF-16 surrogates, odd length, charset errors, unpaired surrogates from a `Reader`). |
| `UNBOUND_PREFIX` | `NAMESPACE_ERROR` | A namespace prefix is used without a binding in scope. |
| `INVALID_QNAME` | `NAMESPACE_ERROR` | A name is not a valid qualified name under Namespaces in XML 1.0. |
| `RESERVED_NAMESPACE_BINDING` | `NAMESPACE_ERROR` | An illegal binding of the reserved `xml` or `xmlns` prefixes or namespace URIs. |
| `EMPTY_PREFIX_BINDING` | `NAMESPACE_ERROR` | A prefix is bound to the empty namespace name (`xmlns:p=""`), which Namespaces 1.0 forbids. |
| `DUPLICATE_EXPANDED_ATTRIBUTE` | `NAMESPACE_ERROR` | Two attributes of one element have the same expanded name (namespace URI and local name). |
| `DOCTYPE_PROHIBITED` | `SECURITY_POLICY` | The document contains a document type declaration; the secure profile rejects every DOCTYPE. |
| `INPUT_SIZE_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxInputBytes` exceeded. |
| `DEPTH_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxDepth` exceeded. |
| `ATTRIBUTE_COUNT_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxAttributes` exceeded. |
| `NAME_LENGTH_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxNameLength` exceeded. |
| `ATTRIBUTE_VALUE_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxAttributeValueLength` exceeded. |
| `TEXT_LENGTH_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxTextLength` exceeded. |
| `DISTINCT_NAMES_LIMIT` | `LIMIT_EXCEEDED` | `XmlLimits.maxDistinctNames` exceeded. |
| `WORKING_MEMORY_LIMIT` | `LIMIT_EXCEEDED` | A working-memory budget was exceeded: `XmlLimits.maxWorkingMemoryBytes`, a parallel or typed-batch memory bound, or an adapter allocator limit. |
| `OUTPUT_SIZE_LIMIT` | `LIMIT_EXCEEDED` | An output bound was exceeded (writer `maxOutputBytes`, pipeline `maxOutputBytes`, batch, chunk, part or transaction size). |
| `RECORD_SIZE_LIMIT` | `LIMIT_EXCEEDED` | A projected record exceeds `XmlLimits.maxRecordBytes`. |
| `UNSUPPORTED_ENCODING` | `UNSUPPORTED_FEATURE` | An encoding outside the supported set (for example UTF-32, EBCDIC, multi-byte legacy charsets, unknown names). |
| `UNSUPPORTED_XML_VERSION` | `UNSUPPORTED_FEATURE` | An XML version that is not processed (XML 1.1 is rejected). |
| `INVALID_LEXICAL_VALUE` | `CONVERSION_ERROR` | A value is not in the lexical space of the requested type. |
| `NUMERIC_OVERFLOW` | `CONVERSION_ERROR` | A numeric value does not fit the requested type. |
| `PROJECTION_REQUIRED_FIELD` | `PROJECTION_ERROR` | A required projected field is absent from a record. |
| `PROJECTION_CARDINALITY` | `PROJECTION_ERROR` | A projected field occurs more often than its declared cardinality. |
| `PROJECTION_MIXED_CONTENT` | `PROJECTION_ERROR` | A projected field has mixed content where a simple value is expected. |
| `PROJECTION_NIL` | `PROJECTION_ERROR` | A nil value where the projection does not allow one. |
| `BIND_UNEXPECTED_ELEMENT` | `BINDING_ERROR` | The document element (or a streamed record element) is not the element the codec maps. |
| `BIND_UNKNOWN_ELEMENT` | `BINDING_ERROR` | A child element that is not in the mapping, with the reject policy for unknown content. |
| `BIND_UNKNOWN_ATTRIBUTE` | `BINDING_ERROR` | An attribute that is not in the mapping, with the reject policy for unknown content. |
| `BIND_REQUIRED` | `BINDING_ERROR` | A required element or attribute is absent. |
| `BIND_DUPLICATE` | `BINDING_ERROR` | A single-valued element or attribute occurs more than once. |
| `BIND_CARDINALITY` | `BINDING_ERROR` | A repeated element occurs fewer than its minimum or more than its maximum number of times. |
| `BIND_ORDER` | `BINDING_ERROR` | A child element appears out of the declared sequence order. |
| `BIND_NIL` | `BINDING_ERROR` | `xsi:nil` on a non-nillable mapping, an invalid `xsi:nil` value, or a nil element with content. |
| `BIND_UNEXPECTED_TEXT` | `BINDING_ERROR` | Non-whitespace text in element-only content. |
| `BIND_UNEXPECTED_CHILD` | `BINDING_ERROR` | A child element inside simple content. |
| `BIND_INVALID_ENUM` | `BINDING_ERROR` | A lexical value that is not one of the enum's declared lexical forms. |
| `BIND_UNSUPPORTED` | `BINDING_ERROR` | A construct the binding profile does not support (for example `xsi:type`). |
| `BIND_INVALID_VALUE` | `BINDING_ERROR` | Writing: a required value is null, or a value cannot be represented. |
| `BIND_DEPTH_LIMIT` | `LIMIT_EXCEEDED` | Bound nesting deeper than `BindingOptions.maxDepth` (also stops cyclic object graphs). |
| `BIND_LIST_LIMIT` | `LIMIT_EXCEEDED` | A list longer than `BindingOptions.maxListSize`. |
| `SCHEMA_INVALID` | `SCHEMA_ERROR` | A schema document violates the XSD 1.0 schema-component constraints. |
| `SCHEMA_UNSUPPORTED` | `UNSUPPORTED_FEATURE` | A valid XSD construct outside the native validation profile. |
| `SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC` | `UNSUPPORTED_FEATURE` | A content model that is not provably deterministic under the native profile. |
| `SCHEMA_NATIVE_REQUIRES_DOCUMENT` | `UNSUPPORTED_FEATURE` | The schema has document-wide constraints (keys, IDs); native record validation is refused and document validation is required. |
| `SCHEMA_RESOLUTION_DENIED` | `SECURITY_POLICY` | Schema resolution denied by the offline resolution policy. |
| `SCHEMA_RESOLUTION_CYCLE` | `SECURITY_POLICY` | An include/import cycle while cycles are not permitted. |
| `SCHEMA_LIMIT` | `LIMIT_EXCEEDED` | A `SchemaLimits` bound was exceeded. |
| `SCHEMA_PROVIDER_INSECURE` | `SECURITY_POLICY` | The selected schema provider does not support a mandatory security setting. |
| `SCHEMA_PROVIDER_ERROR` | `SCHEMA_ERROR` | The schema provider failed for a reason other than schema invalidity. |
| `RECORD_INVALID` | `RECORD_VALIDATION` | A record is invalid (raised by `ValidationReport.requireValid()` and by fused validate-and-bind). |
| `DOCUMENT_INVALID` | `DOCUMENT_VALIDATION` | A document is invalid (raised by `ValidationReport.requireValid()`). |
| `VALIDATION_ERROR_LIMIT` | `LIMIT_EXCEEDED` | More validation errors or quarantined records than the configured bound. |
| `QUERY_INVALID` | `QUERY_ERROR` | Syntax or static error in a PathExpr or expression text (located by character position). |
| `QUERY_UNSUPPORTED` | `UNSUPPORTED_FEATURE` | Valid XPath, or a plausible construct, outside PathExpr; it is never reinterpreted. |
| `QUERY_LIMIT` | `LIMIT_EXCEEDED` | A `QueryLimits` compile or run-time bound was exceeded. |
| `QUERY_TYPE_ERROR` | `QUERY_ERROR` | Strict mode: a value is not of the type an expression requires. |
| `QUERY_CARDINALITY` | `QUERY_ERROR` | Arithmetic or a length function applied to more than one value. |
| `QUERY_ARITHMETIC` | `QUERY_ERROR` | Division by zero, or an inexact result with `UNNECESSARY` rounding. |
| `QUERY_VARIABLE` | `QUERY_ERROR` | A missing, extra, mistyped or malformed variable binding. |
| `QUERY_REQUIRES_INDEX` | `UNSUPPORTED_FEATURE` | The plan's strategy is `INDEX_REQUIRED` and it was run in streaming mode. |
| `INDEX_MEMORY_LIMIT` | `LIMIT_EXCEEDED` | Index construction would exceed its memory budget or its node, attribute or arena caps. |
| `INDEX_SOURCE_CHANGED` | `SOURCE_IO` | The source file changed while its snapshot was being read. |
| `INDEX_CLOSED` | `QUERY_ERROR` | The index was used after it was closed. |
| `INDEX_FOREIGN_NODE` | `QUERY_ERROR` | A node handle that belongs to a different index. |
| `TRANSFORM_INVALID` | `TRANSFORM_ERROR` | The transform specification is invalid. |
| `TRANSFORM_UNSUPPORTED` | `UNSUPPORTED_FEATURE` | The transform uses a construct that is not supported. |
| `TRANSFORM_LIMIT` | `LIMIT_EXCEEDED` | A transform compile or run-time bound was exceeded. |
| `TRANSFORM_REQUIRED` | `TRANSFORM_ERROR` | A required output field is missing, or a group has fewer items than its minimum. |
| `TRANSFORM_CARDINALITY` | `TRANSFORM_ERROR` | An output field or group occurs outside its declared cardinality. |
| `TRANSFORM_NIL` | `TRANSFORM_ERROR` | A nil value where the output contract does not allow one. |
| `TRANSFORM_MIXED_CONTENT` | `TRANSFORM_ERROR` | Mixed content where the output contract expects a simple value. |
| `TRANSFORM_VALUE` | `TRANSFORM_ERROR` | A value violates the output contract of its field. |
| `TRANSFORM_CONVERSION` | `TRANSFORM_ERROR` | A value cannot be converted to the field's output type. |
| `TRANSFORM_INTERNAL` | `TRANSFORM_ERROR` | An engine invariant was violated (never a data error). |
| `OUTPUT_STAGING_LIMIT` | `LIMIT_EXCEEDED` | Staged output exceeds `PipelineOptions.maxStagedBytes`, or the staging file system lacks the space a source spool needs. |
| `OUTPUT_EXISTS` | `OUTPUT_PUBLICATION` | The output file exists and replacement was not requested (no-clobber). |
| `OUTPUT_ATOMIC_UNAVAILABLE` | `OUTPUT_PUBLICATION` | Atomic publication is not possible (a STAGED run into a `RecordSink` that is not a `TransactionalSink`, or a file system without atomic rename or hard links). There is no non-atomic fallback. |
| `OUTPUT_COMMIT_FAILED` | `OUTPUT_PUBLICATION` | Preparing or committing output failed (staging, a checkpoint manifest or a batch commit). |
| `OUTPUT_COMMIT_INCOMPLETE` | `OUTPUT_PUBLICATION` | Copying staged output to the destination stream failed after part of it was written; the stream may hold partial output. |
| `OUTPUT_ALIASES_INPUT` | `OUTPUT_PUBLICATION` | The output target is, or became, the input file; rejected before anything is opened or truncated. |
| `OUTPUT_COMMIT_UNKNOWN` | `OUTPUT_PUBLICATION` | A transactional commit failed after it may have taken effect; the outcome is unknown. |
| `WRITER_STATE` | `WRITER_ERROR` | A writer call is not allowed in the writer's current state (for example a second document element, or a namespace declaration that does not directly follow a start element). |
| `WRITER_INVALID_NAME` | `WRITER_ERROR` | The writer was given an invalid XML name. |
| `WRITER_INVALID_CHARACTER` | `WRITER_ERROR` | The writer was given a character that XML cannot represent. |
| `WRITER_INVALID_CONTENT` | `WRITER_ERROR` | Content that cannot be written in its context (for example `--` in a comment, or `]]>` in CDATA without `splitCData`). |
| `WRITER_NAMESPACE` | `WRITER_ERROR` | A namespace error while writing (for example an unbound prefix without namespace repair). |
| `WRITER_DUPLICATE_ATTRIBUTE` | `WRITER_ERROR` | The writer was asked to write the same attribute twice on one element. |
| `SOURCE_IO_ERROR` | `SOURCE_IO` | Reading the source failed with an I/O error. |
| `CHECKPOINT_MISMATCH` | `SOURCE_IO` | A checkpoint does not match this run (source, plan, bindings, schema, sink or format) or is corrupt. |
| `CHECKPOINT_UNCERTAIN` | `OUTPUT_PUBLICATION` | A batch's commit outcome is unknown and the sink cannot reconcile it without risking a duplicate. |
| `COMPRESSED_INPUT_INVALID` | `SOURCE_IO` | Malformed, truncated or corrupt compressed input (gzip header, deflate stream, CRC-32, length, trailing data). |
| `COMPRESSED_INPUT_LIMIT` | `LIMIT_EXCEEDED` | A `GzipLimits` bound (compressed bytes, decompressed bytes, expansion ratio, members, header fields) was exceeded. |
| `SOURCE_CHANGED` | `SOURCE_IO` | The bytes read by two passes over one source differ (an engine-owned spool was modified). |
| `SOURCE_SPOOL_LIMIT` | `LIMIT_EXCEEDED` | The source exceeds `PipelineOptions.maxSourceSpoolBytes` of a BATCH or two-pass run. |
| `RUN_IN_PROGRESS` | `OUTPUT_PUBLICATION` | Another run holds exclusive use of the checkpoint or output. |
| `SINK_IO_ERROR` | `SINK_IO` | Writing the output failed with an I/O error. |
| `SINK_CALLBACK_FAILED` | `SINK_IO` | A caller sink callback (open, accept, finish, prepare, commit, rollback) threw; the cause is preserved. |
| `CANCELLED` | `CANCELLED` | Cancelled by the caller (feeder, `RunControl`, parallel run); no further events or output. |

## `ValidationCode`

Package `io.github.xmlith.validate`, module `xmlith-validate`. Carried by each `ValidationError` in a
`ValidationReport`. The two refusal codes (`ValidationCode.isRefusal()` is `true`) mean "not validated by the native
profile": they are never a validity judgement in either direction. Use the document provider route for such inputs.

| Code | Meaning |
|---|---|
| `ROOT_NOT_DECLARED` | The document or record element does not match a global element declaration. |
| `ELEMENT_UNEXPECTED` | An element that the content model does not allow at this position (or repeated in `xs:all`). |
| `ELEMENT_INCOMPLETE` | Required content is missing when the element ends. |
| `TEXT_NOT_ALLOWED` | Character content where the type allows none (element-only content may contain whitespace; EMPTY content none). |
| `ATTRIBUTE_MISSING` | A required attribute is absent. |
| `ATTRIBUTE_UNEXPECTED` | An attribute that is not declared (including unsupported `xsi:*` attributes). |
| `VALUE_LEXICAL` | A value is not in the lexical space of its simple type. |
| `VALUE_ENUMERATION` | A value is not one of the enumerated values. |
| `VALUE_RANGE` | A value violates a `minInclusive`, `minExclusive`, `maxInclusive` or `maxExclusive` facet. |
| `VALUE_LENGTH` | A value violates a `length`, `minLength` or `maxLength` facet. |
| `VALUE_DIGITS` | A value violates a `totalDigits` or `fractionDigits` facet. |
| `FIXED_MISMATCH` | An element or attribute value differs from its declared fixed value. |
| `NIL_NOT_ALLOWED` | `xsi:nil` on an element that is not nillable. |
| `NIL_HAS_CONTENT` | An element with `xsi:nil="true"` has content. |
| `UNSUPPORTED_INSTANCE_FEATURE` | Refusal: the instance uses a feature the native profile does not validate (for example `xsi:type` naming another type). Not a validity judgement. |
| `VALUE_OUT_OF_NATIVE_RANGE` | Refusal: the value lies outside what the native profile can judge reliably. Not a validity judgement. |
| `PROVIDER_CONSTRAINT` | Reported by a document validation provider; `ValidationError.constraint()` holds the provider's constraint id. |
| `RECORD_BINDING` | Fused validate-and-bind: a quarantined record failed binding (not schema validation). |

## `ProviderErrorCode`

Package `io.github.xmlith.jaxp`, used by `xmlith-jaxp` (JDK XPath 1.0, XSLT 1.0, DOM) and `xmlith-saxon`
(XPath 3.1, XSLT 3.0). Codes never change meaning; new codes are only appended. A run that recorded a denied resource
access fails with the denial code even when the provider itself swallowed the error.

| Code | Category | Meaning |
|---|---|---|
| `PROVIDER_INSECURE` | `SECURITY_POLICY` | A mandatory security setting could not be applied or read back on a provider object (fail closed). |
| `RESOLUTION_DENIED` | `SECURITY_POLICY` | An external resource was requested (`xsl:import`/`xsl:include` outside the approved root, `document()`, `doc()`, `unparsed-text()`, `collection()`, ...). |
| `EXTENSION_DENIED` | `SECURITY_POLICY` | An extension function or element, or a Java-binding namespace (Java code invocation). |
| `SECONDARY_OUTPUT_DENIED` | `SECURITY_POLICY` | A secondary result document (`xsl:result-document`, redirect or XSLTC output extensions). |
| `OUTPUT_REJECTED` | `SECURITY_POLICY` | The output destination is unsafe (a directory, a symbolic link, a missing parent). |
| `OUTPUT_EXISTS` | `OUTPUT_PUBLICATION` | The output file exists and replacement was not requested. |
| `OUTPUT_FAILED` | `SINK_IO` | Staging, publication or copying of the output failed. |
| `INPUT_REJECTED` | `MALFORMED_XML` | The native secure parser rejected an input document; `ProviderException.nativeCode()` has the native code. |
| `INPUT_LIMIT` | `LIMIT_EXCEEDED` | An input document exceeds a native or materialization limit (bytes, depth, nodes, characters). |
| `STYLESHEET_REJECTED` | `MALFORMED_XML` | The native secure parser rejected a stylesheet; `ProviderException.nativeCode()` has the native code. |
| `STYLESHEET_LIMIT` | `LIMIT_EXCEEDED` | A stylesheet exceeds a size, node or character limit. |
| `EXPRESSION_LIMIT` | `LIMIT_EXCEEDED` | An expression exceeds a size, nesting or provider operator/group limit. |
| `OUTPUT_LIMIT` | `LIMIT_EXCEEDED` | Serialized transformation output exceeds `ProviderPolicy.maxOutputBytes()`. |
| `RESULT_LIMIT` | `LIMIT_EXCEEDED` | An XPath result exceeds the item or character limit. |
| `EXECUTION_LIMIT` | `LIMIT_EXCEEDED` | Provider execution exhausted the thread stack or its own nesting guard (runaway recursion, deep input). |
| `XPATH_INVALID` | `QUERY_ERROR` | Static error in an XPath expression (syntax, unbound prefix, unknown function). |
| `XPATH_DYNAMIC` | `QUERY_ERROR` | Dynamic error while evaluating an XPath expression. |
| `XSLT_INVALID` | `TRANSFORM_ERROR` | Static error in a stylesheet. |
| `XSLT_DYNAMIC` | `TRANSFORM_ERROR` | Dynamic error during a transformation, including `xsl:message terminate="yes"`. |
| `PARAMETER_INVALID` | `CONVERSION_ERROR` | A parameter is undeclared, missing, wrongly typed or wrongly named. |
| `RESULT_TYPE` | `CONVERSION_ERROR` | The result cannot be returned as the requested type (for example a number as a node list). |
| `DOCUMENT_MISMATCH` | `UNSUPPORTED_FEATURE` | A document, expression or stylesheet was used with a different provider instance than the one that created it. |
| `UNSUPPORTED` | `UNSUPPORTED_FEATURE` | The request is outside the provider's supported profile. |

## Related pages

- [Configuration reference](configuration.md): the limits behind the `LIMIT_EXCEEDED` codes.
- [Security](../operations/security.md): the secure profile behind the `SECURITY_POLICY` codes.
- [Supported feature matrix](feature-matrix.md): what `UNSUPPORTED_FEATURE` rejects.
