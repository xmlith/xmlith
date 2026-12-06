---
title: Configuration reference
parent: Reference
nav_order: 2
---

# Configuration reference
{: .no_toc }

Every option, limit and policy in Xmlith is an immutable Java value that you pass explicitly. The library modules
read no system properties or environment variables, and there are no global registries or configuration files: an
engine, plan or run uses exactly the values it was given. Option types are records or final classes; `with…` methods and builders return new instances, and invalid
values fail immediately with `IllegalArgumentException`.

This page lists every option type of the public modules with its defaults as defined in the source code. For how the
limits interact with memory, see [Memory and resource management](../operations/resource-limits.md); for the codes
raised when a limit is exceeded, see [Error codes](error-codes.md).

1. TOC
{:toc}

## Engine and parser limits (`xmlith-api`, `xmlith-core`)

### `XmlLimits`

`XmlLimits` bounds every parsing path: the native cursor, record projection, binding, validation, query, transform,
the StAX and SAX adapters, and the native parse that feeds the standards providers. Exceeding a limit fails with an
`XmlException` of category `LIMIT_EXCEEDED`; `XmlException.limit()` returns the configured value.

| Limit | Default (`secureDefaults()`) | Meaning | Error code |
|---|---|---|---|
| `maxInputBytes` | 256 MiB | Raw source bytes read | `INPUT_SIZE_LIMIT` |
| `maxWorkingMemoryBytes` | 64 MiB (minimum 64 KiB) | Engine-managed working memory: input window, scratch, symbol tables, stacks, and the run state of projection, query, transform and validation | `WORKING_MEMORY_LIMIT` |
| `maxDepth` | 256 | Element nesting depth | `DEPTH_LIMIT` |
| `maxAttributes` | 1,024 | Attributes per element, namespace declarations included | `ATTRIBUTE_COUNT_LIMIT` |
| `maxNameLength` | 1,024 | Length of a qualified name, in Unicode code points | `NAME_LENGTH_LIMIT` |
| `maxAttributeValueLength` | 1 MiB | Normalized attribute value length, in UTF-8 bytes | `ATTRIBUTE_VALUE_LIMIT` |
| `maxTextLength` | 16 MiB | Logical UTF-8 length of one text run, CDATA section, comment or processing instruction | `TEXT_LENGTH_LIMIT` |
| `maxDistinctNames` | 65,536 | Distinct names and namespace URIs interned per document (the predefined `xml`/`xmlns` entries do not count) | `DISTINCT_NAMES_LIMIT` |
| `maxOutputBytes` | 256 MiB | Bytes produced by a writer | `OUTPUT_SIZE_LIMIT` |
| `maxRecordBytes` | 16 MiB | Size of one projected record, from the first byte of its start tag to the last byte of its end tag, including content that is skipped or filtered out | `RECORD_SIZE_LIMIT` |

Two predefined profiles exist:

- `XmlLimits.secureDefaults()`: the values above.
- `XmlLimits.largeFeed()`: the same syntax limits with larger byte budgets: `maxInputBytes` 128 GiB,
  `maxWorkingMemoryBytes` 256 MiB, `maxOutputBytes` 128 GiB.

Change individual values with `toBuilder()` (or start from `XmlLimits.builder()`, which has the secure defaults) and
build an engine with them:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ConfigurationExample.java#limits -->
```java
XmlLimits limits = XmlLimits.secureDefaults().toBuilder()
        .maxDepth(64)                      // default 256
        .maxInputBytes(2L << 30)           // default 256 MiB; here 2 GiB
        .maxWorkingMemoryBytes(32L << 20)  // default 64 MiB
        .build();
XmlEngine engine = XmlEngine.builder().limits(limits).build();  // immutable, share it
```

`XmlEngine.secure()` is shorthand for an engine with `XmlLimits.secureDefaults()`. The engine has no other settings:
the parsing profile is fixed (see [Security](../operations/security.md)).

### `GzipLimits`

Passed to `XmlSource.gzip(source, limits)`. Enforced while decompressing, before bytes reach the parser.

| Limit | Default (`secureDefaults()`) | Meaning |
|---|---|---|
| `maxCompressedBytes` | 256 MiB | Compressed bytes read |
| `maxDecompressedBytes` | 0 (= use the engine's `maxInputBytes`, which applies in any case) | Decompressed bytes produced |
| `maxExpansionRatio` | 200 | Decompressed / compressed ratio, checked once 1 MiB has been produced |
| `maxMembers` | 1,024 | Concatenated gzip members |
| `maxHeaderFieldBytes` | 64 KiB | Length of each of the `FEXTRA`, `FNAME` and `FCOMMENT` header fields |

Malformed, truncated or trailing-garbage input fails with `COMPRESSED_INPUT_INVALID`; an exceeded bound with
`COMPRESSED_INPUT_LIMIT`. `GzipStats` (from the returned `XmlSource.Gzip`) reports compressed bytes, decompressed bytes
and members after reading.

### `XmlWriterOptions`

Used by `XmlEngine.newWriter(OutputStream, XmlWriterOptions, boolean)` and by binders that write XML.

| Option | Default (`defaults()`) | Meaning |
|---|---|---|
| `repairNamespaces` | `false` | Declare missing namespace bindings automatically with deterministic generated prefixes (`ns0`, `ns1`, …) |
| `selfClosingEmpty` | `true` | Write empty elements as `<a/>` instead of `<a></a>` |
| `splitCData` | `false` | Split CDATA content containing `]]>` into adjacent sections instead of rejecting it |
| `maxOutputBytes` | 256 MiB (the secure `maxOutputBytes`) | Output byte budget (`OUTPUT_SIZE_LIMIT`) |
| `encoding` | `UTF-8` | One of `UTF-8`, `UTF-16` (big-endian with byte order mark), `UTF-16BE`, `UTF-16LE` (no byte order mark) |

### Sessions and nonblocking input

`XmlEngine.newSession()` returns an `XmlSession` that reuses one bounded parser workspace across documents, and
`XmlEngine.openAsync()` returns an `AsyncXmlFeeder` for push-style input. Both take their limits from the engine; they
have no options of their own. See [Thread safety](../operations/thread-safety.md) for their usage rules.

## Standard API adapters (`xmlith-stax`, `xmlith-sax`)

`XmlEngineInputFactory`, `XmlEngineOutputFactory` (StAX) and `XmlEngineXMLReader` / `XmlEngineSAXParserFactory` (SAX2)
accept one engine-specific property, `io.github.xmlith.limits` (constants `XmlEngineInputFactory.LIMITS`,
`XmlEngineOutputFactory.LIMITS`, `XmlEngineXMLReader.LIMITS`), whose value is an `XmlLimits` instance (default
`XmlLimits.secureDefaults()`). Standard properties and features are accepted only with the values the secure profile
supports; anything else fails with `IllegalArgumentException` (StAX) or `SAXNotSupportedException` /
`SAXNotRecognizedException` (SAX). The factories are never registered as service providers: instantiate them
explicitly. The supported property and feature lists are part of the [Supported feature matrix](feature-matrix.md).

## Data binding (`xmlith-binding`)

### `BindingOptions`

Passed to `XmlBinder.of(engine, registry, options)`. Input, record, text and memory limits come from the engine's
`XmlLimits`.

| Option | Default (`defaults()`) | Meaning | Error code |
|---|---|---|---|
| `maxDepth` | 256 (`DEFAULT_MAX_DEPTH`) | Bound nesting depth when reading and writing; also stops cyclic object graphs | `BIND_DEPTH_LIMIT` |
| `maxListSize` | 1,048,576 (`DEFAULT_MAX_LIST_SIZE`) | Items in one bound list | `BIND_LIST_LIMIT` |

The codec set is configured with `CodecRegistry` (`CodecRegistry.of(...)`, `CodecRegistry.builder()`, or
`CodecRegistry.load(ClassLoader)` for generated codecs visible to one class loader). There is no automatic global
discovery.

### `SchemaCodegen.Options` (`xmlith-schema-codegen`)

| Option | Default (`Options.records(packageName)`) | Meaning |
|---|---|---|
| `packageName` | required | Java package of the generated sources |
| `pojos` | `false` | Generate POJOs instead of records |
| `offsetDateTime` | `false` | Map `xs:dateTime` to `OffsetDateTime` instead of `LocalDateTime` |

## Validation (`xmlith-validate`)

### `SchemaLimits`

Bounds schema compilation (native and provider routes). Exceeding a bound fails compilation with `SCHEMA_LIMIT`;
nothing is truncated.

| Limit | Default (`defaults()`) |
|---|---|
| `maxDocuments` | 64 schema documents |
| `maxDocumentBytes` | 4 MiB per schema document |
| `maxTotalBytes` | 16 MiB over all schema documents |
| `maxResolutionDepth` | 16 include/import levels |
| `maxComponents` | 10,000 |
| `maxParticlesPerModel` | 4,096 |
| `maxTransitionsPerModel` | 65,536 |
| `maxTotalTransitions` | 1,000,000 |
| `maxEnumerationValues` | 10,000 |
| `maxNestingDepth` | 64 (minimum 4) |
| `maxLiteralLength` | 4,096 |

### `ValidationOptions` and `ValidationPolicy`

| Factory | Policy | `maxErrors` | `maxDiagnosticLength` | `maxQuarantinedRecords` |
|---|---|---|---|---|
| `ValidationOptions.failFast()` | `FAIL_FAST`: stop at the first validation error | 1 | 256 | 1 |
| `ValidationOptions.collect(n)` | `COLLECT_BOUNDED`: record up to `n` errors; the next error stops validation (fail closed) | `n` | 256 | 1 |
| `ValidationOptions.quarantine(n)` | `RECORD_QUARANTINE`: for record selections, exclude invalid records and continue | `n` | 256 | 10,000 |

`withMaxDiagnosticLength` (minimum 16) and `withMaxQuarantinedRecords` adjust the bounds. `DEFAULT_MAX_ERRORS` is 100.
Exceeding `maxErrors` or `maxQuarantinedRecords` fails with `VALIDATION_ERROR_LIMIT`. Well-formedness failures are
always terminal, whatever the policy.

### `SchemaResolver` and `ProviderSelection`

- `SchemaResolver.denyAll()`: no `xs:include` / `xs:import` is resolved (the safe choice for single-document schemas).
- `SchemaResolver.offline()` returns a builder: `approvedRoot(Path)` (canonicalized immediately, symbolic links
  resolved), `namespace(String, Path)` and `location(String, Path)` catalog entries that must lie under an approved root,
  and `allowCycles(boolean)` (default `false`; a cycle then fails with `SCHEMA_RESOLUTION_CYCLE`). Anything else fails with
  `SCHEMA_RESOLUTION_DENIED`. No network resolution exists.
- `ProviderSelection.jdk()` selects the JDK's built-in XSD 1.0 provider for full-document validation;
  `ProviderSelection.of(factoryClass, loader)` names another `SchemaFactory` explicitly. A provider that cannot apply a
  mandatory security setting fails with `SCHEMA_PROVIDER_INSECURE`.
- `RecordSelection.document()` validates the whole document natively; `RecordSelection.records(ancestors, record)`
  validates each selected record. `ValidationRouting.plan(...)` chooses explicitly between native record validation and
  the document provider and explains why.

## Query and structural index (`xmlith-query`)

### `QueryLimits`

| Limit | Default (`defaults()`) | Meaning |
|---|---|---|
| `maxExpressionBytes` | 65,536 | UTF-8 length of the expression text |
| `maxSteps` | 128 | Element steps of one path |
| `maxAstDepth` | 128 | Nesting depth of the expression tree |
| `maxAstNodes` | 4,096 | Nodes of the compiled expression program |
| `maxLiteralBytes` | 65,536 | UTF-8 length of one string literal |
| `maxDecimalDigits` | 1,000 | Precision of decimal literals and intermediate results |
| `maxPredicateValues` | 64 | Captured occurrences per value path per predicated element |
| `maxDeferredResults` | 1,048,576 | Results held while predicates are unresolved |
| `maxDeferredBytes` | 64 MiB | Value bytes held while predicates are unresolved |
| `maxResults` | 0 (unbounded) | Results per run |

Exceeding a limit fails with `QUERY_LIMIT`. Adjust with `withCompile(...)`, `withMaxPredicateValues(...)`,
`withMaxDeferred(...)` and `withMaxResults(...)`.

### `QueryOptions`

| Option | Default (`defaults()`) | Meaning |
|---|---|---|
| `limits` | `QueryLimits.defaults()` | Compile and run-time limits |
| `variables` | none | Declared typed variables (`withVariables`) |
| `strict` | `false` | Type mismatches are errors (`QUERY_TYPE_ERROR`) instead of non-matching values (`strictTypes()`) |
| `outermost` | `false` | Element results under `//` report only outermost matches (`outermostOnly()`) |

### `IndexOptions`

Bounds of one `XmlIndex`. Every allocation is reserved before it happens; exceeding a bound fails the build with
`INDEX_MEMORY_LIMIT` and leaves no partial index.

| Option | Default (`defaults()`) | Meaning |
|---|---|---|
| `maxMemoryBytes` | 1 GiB | Total index memory, including the owned source snapshot |
| `maxSourceBytes` | 2,147,483,631 (2<sup>31</sup> − 17, the hard maximum) | Largest source accepted |
| `maxNodes` | 2,147,483,646 | Element and text nodes |
| `maxAttributes` | 2,147,483,646 | Attributes in the whole document |
| `maxArenaBytes` | 1 GiB | Normalized value copies (values that differ from their raw bytes) |
| `maxQueryMemoryBytes` | 256 MiB | Working memory of one query run over the index |

## Transformation (`xmlith-transform`)

Record transforms are built with `Transform.records(recordPath, namespaces)` and compiled to a `TransformPlan` by
`toNdjson()`, `toJson(JsonOptions)`, `toCsv(CsvOptions)`, `toXml(XmlRecordOptions)` or `toSink()`. Builder settings on
`RecordTransform`: `filter(expression)`, `variables(...)`, `onError(OnError)`, `lossy()`, `explode(group)` and
`limits(QueryLimits)`.

| Type | Factories and defaults |
|---|---|
| `JsonOptions` | `ndjson()`: one object per line; `jsonArray()`: one JSON array closed on success. Both escape U+2028/U+2029 (`escapeLineSeparators = true`) and fail on NaN/±Infinity unless `withNonFiniteAsString()` |
| `CsvOptions` | `rfc4180()`: delimiter `,`, line separator CRLF, header row on, formula neutralization off. `withDelimiter`, `withLineSeparator` (CRLF or LF only), `withoutHeader()`, `withFormulaNeutralization()` (prefixes `'` to values starting with `=`, `+`, `-`, `@`, TAB or CR; changes values) |
| `XmlRecordOptions` | `of(rootName, recordName)`: no namespace, no prefix; field and group names must be NCNames |
| `OnError` | `FAIL` (default): terminal failure with code, location, field and record ordinal. `REJECT_RECORD`: the record is excluded and counted, the first error kept in the report |
| `MissingPolicy` | `NULL` (default): JSON `null`, CSV empty unquoted field, XML element omitted. `OMIT`: JSON key omitted, CSV empty, XML element omitted |
| `RunControl` | Cooperative cancellation (`cancel()` from any thread); a cancelled run fails with `CANCELLED` |

### `ParallelOptions`

Parallel record execution is opt-in. `ParallelOptions.sequential()` (equivalent to `workers(1)`) is the default
everywhere.

| Option | Default (`workers(n)`) | Meaning |
|---|---|---|
| `workers` | `n` (1 to 1,024) | Fixed number of worker threads; 1 = sequential fused path |
| `ordered` | `true` | Output in document order; `unordered()` = completion order (each record still contiguous and exactly once) |
| `batchRecords` | 256 | Records per dispatched batch (upper bound) |
| `batchBytes` | 256 KiB | Record bytes per dispatched batch (a larger single record forms its own batch) |
| `creditBytes` | 64 MiB | Bound on record bytes queued or in workers plus result bytes awaiting output |
| `workerMemoryBytes` | 32 MiB (minimum 128 KiB) | Per-worker memory partition |
| `executionBudgetBytes` | 1 GiB | The whole configuration (coordinator parser, workers, credits) must fit; checked before any input is read |

Adjust with `withBatch(records, bytes)`, `withCredits(bytes)` and `withMemory(perWorker, budget)`. See
[Parallel execution](../guides/parallel-execution.md).

## Pipeline and publication (`xmlith-pipeline`)

### `PipelineOptions`

`Pipeline.run`, `runTyped`, `runTypedBatches` and `runBatches` take a `PipelineOptions`.

| Option | Default (`staged()`) | Meaning |
|---|---|---|
| `publication` | `STAGED` | `STAGED`, or `PROVISIONAL` (`provisional()`); BATCH runs use the batch entry points |
| `schema` / `validation` | none / `ValidationOptions.failFast()` | Native record validation fused into the traversal (`validate(schema, options)`) |
| `documentValidator` | none | Full-document provider validation as an explicit pre-pass (`validateDocument(...)`, STAGED only) |
| `bindings` | none | Values of the plan's declared variables (`withBindings`) |
| `maxStagedBytes` | 256 MiB | In-memory staging bound for stream targets |
| `stagingDirectory` | none (JVM temporary directory) | Stage stream output in a temporary file instead of memory, and spool large two-pass snapshots here. File targets always stage beside the target |
| `maxOutputBytes` | 4 GiB | Output bound of the engine writers (JSON, NDJSON, CSV, XML records, rewrite); every byte counts and the limit is enforced before output grows. Caller record sinks are not bounded |
| `maxSnapshotBytes` | 64 MiB | Heap bound of the immutable source snapshot of a two-pass run; larger inputs are spooled to a private file |
| `maxSourceSpoolBytes` | 1 GiB | Bound of the private engine-owned source spool of a BATCH or two-pass run (`SOURCE_SPOOL_LIMIT`); also limited by `maxInputBytes` and the free space of the staging file system. Raise it explicitly for larger BATCH inputs |
| `parallel` | `ParallelOptions.sequential()` | Parallel record execution; ineligible plans and inputs fall back to the sequential path and the report says which path ran and why |
| `control` | none | `RunControl` for cooperative cancellation |

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ConfigurationExample.java#pipeline-options -->
```java
PipelineOptions options = PipelineOptions.staged()      // STAGED publication, sequential
        .withMaxOutputBytes(1L << 30)                    // default 4 GiB
        .parallel(ParallelOptions.workers(4));           // opt-in: 4 Xmlith-managed workers
```

### `Publication` and `OutputTarget`

| `Publication` | Behaviour |
|---|---|
| `STAGED` | Output is staged and committed only after complete success; nothing is visible before; files are published atomically |
| `PROVISIONAL` | Output is written immediately and is provisional until the report says `COMMITTED` |
| `BATCH` | Sealed batches are committed through a `BatchSink` with idempotency keys and a checkpoint; committed prefixes persist across failures |

`OutputTarget.path(file)` (no-clobber; `replaceExisting()` allows atomic replacement), `OutputTarget.stream(out)` (not
transactional; STAGED writes nothing before the commit decision) and `OutputTarget.sink(recordSink)` (STAGED requires a
`TransactionalSink`). An output that is, or becomes, the input file is rejected with `OUTPUT_ALIASES_INPUT`.

### `BatchOptions`

| Option | Default (`of(batchRecords, checkpointDirectory)`) | Meaning |
|---|---|---|
| `batchRecords` | required (≥ 1) | Output records per batch |
| `checkpointDirectory` | required | Where the checkpoint manifest lives; `BatchOptions.sidecar(outputDirectory)` gives `<dir>/.checkpoint` |
| `acceptDuplicates` | `false` | `acceptingDuplicates()`: for an at-least-once sink, continue past a batch whose commit outcome is unknown (the batch may then be delivered twice). Otherwise such a run fails with `CHECKPOINT_UNCERTAIN` |
| `maxBatchBytes` | 64 MiB (`DEFAULT_MAX_BATCH_BYTES`) | Hard bound of one serialized batch; exceeding it fails with `OUTPUT_SIZE_LIMIT` before the batch is committed |

### Typed batches: `TypedOptions` and `TypedMapping`

| `TypedOptions` option | Default (`defaults()`) | Meaning |
|---|---|---|
| `maxChunkRows` | 8,192 | Rows per typed chunk handed to the sink |
| `maxChunkBytes` | 8 MiB | Data bytes per chunk; a single larger row fails with `OUTPUT_SIZE_LIMIT` |
| `maxMemoryBytes` | 64 MiB | Limit of the `BatchMemory` shared by the batch builder and the adapter |
| `onConversionError` | `OnError.FAIL` | `rejectingRecords()`: exclude and count records with conversion errors |
| `digest` | `false` | Compute a canonical typed-value digest for STAGED/PROVISIONAL runs (`withDigest(true)`); BATCH runs always digest every batch |

`TypedMapping.of(plan)` maps a record transform's output to a typed `BatchSchema`. Defaults are lossless where a
lossless choice exists; every lossy or destination-specific decision must be made explicitly or `build()` fails before
any output:

- `DECIMAL` columns need `decimal(column, precision, scale)` (precision ≤ 76) or `text(column)`; `BIG_INTEGER` needs
  `integer(column, precision)` or `text(column)`. Inexact rescaling is rejected unless a `RoundingMode` is given.
- Timestamps default to `TimestampUnit.MICROS` (`timestamps(...)` changes it); finer fractions are rejected unless
  `allowTemporalTruncation()`.
- `OFFSET_DATE_TIME` columns need an `OffsetPolicy` via `offsets(...)`: `INSTANT_WITH_OFFSET` (lossless companion
  column) or `INSTANT_ONLY` (lossy).
- Columns that can be both missing and nil need `presenceColumn(...)` / `presenceColumns()` (lossless) or
  `collapseMissingAndNil(...)` (lossy).
- `rejectNonFinite(...)` makes NaN and ±Infinity conversion errors.
- Repeated and nested columns are rejected (flat profile).

## Standards providers (`xmlith-jaxp`, `xmlith-saxon`)

### `ProviderPolicy`

Passed to `JdkProvider.create(policy)` or `SaxonProvider.create(policy)`. There is no switch that enables external
resources, extension functions or secondary output. `ProviderPolicy.secureDefaults()` gives the values below.

| Bound | Default | Applies to |
|---|---|---|
| `inputLimits` | `XmlLimits.secureDefaults()` | Native secure parse of input documents |
| `maxStylesheetBytes` | 1 MiB | Native parse of each stylesheet (and each approved stylesheet module) |
| `maxNodes` | 5,000,000 | Materialized nodes per document or stylesheet |
| `maxChars` | 64 Mi characters | Materialized characters per document or stylesheet |
| `maxDomDepth` | 256 | Caller-supplied DOM input |
| `maxExpressionChars` | 16,384 | One XPath expression |
| `maxExpressionNesting` | 64 | Bracket nesting in an expression or stylesheet attribute value |
| `xpathGroupLimit` / `xpathOperatorLimit` / `xpathTotalOperatorLimit` | 10 / 100 / 10,000 (the JDK defaults) | JDK provider only |
| `maxOutputBytes` | 64 MiB | Serialized transformation output; also the in-memory staging bound for stream targets |
| `maxResultItems` / `maxResultChars` | 100,000 / 16 Mi characters | XPath results |
| `maxMessages` | 64 | `xsl:message` texts kept in a `TransformResult` |
| `maxMessageChars` / `maxRetainedMessageChars` | 8,192 / 65,536 | Characters kept per message / over all messages |
| `maxParameters` / `maxParameterChars` | 1,024 / 4 Mi characters | Bound parameters per evaluation or transformation |
| `stylesheetModules(root)` | not set (every `xsl:import`/`xsl:include` denied) | The single approved offline directory for stylesheet modules |
| `maxStylesheetModules` | 64 | Stylesheet modules resolved per compilation |

### `XPathOptions`

`XPathOptions.none()` or `XPathOptions.builder()` with `namespaces(Namespaces)`, `variable(name, ParamType)` and
`xpath10Compatibility(boolean)` (default `false`; the JDK provider is XPath 1.0 in every case, Saxon then compiles in
its XPath 1.0 backwards-compatible mode). Every declared variable must be bound at evaluation with a value of the
declared type, and only declared variables may be bound.

## Typed-output adapters (`xmlith-arrow`, `xmlith-parquet`, `xmlith-jdbc`)

### `ArrowOptions`

| Option | Default (`defaults()`) | Meaning |
|---|---|---|
| `allocatorLimit` | 64 MiB (`DEFAULT_ALLOCATOR_LIMIT`) | Limit of the sink's own off-heap Arrow allocator; exceeding it fails with `WORKING_MEMORY_LIMIT`. It does not bound the engine's typed-batch buffers or the JVM heap: the budgets are additive |
| `ipc` | `IpcOption.DEFAULT` | Arrow IPC options; part of the sink identity because it changes the bytes written |

### `ParquetOptions` (experimental module)

| Option | Default (`defaults()`) |
|---|---|
| `codec` | `UNCOMPRESSED` (`GZIP` also supported) |
| `pageTargetBytes` / `pageTargetRows` | 1 MiB / 20,000 |
| `rowGroupBufferTargetBytes` / `rowGroupTargetRows` | 16 MiB / 1,048,576 |
| `maxPartRows` / `maxPartBytes` | 67,108,864 / 1 GiB per Parquet file |
| `maxScratchBytes` | 32 MiB of conversion buffers |
| `writerThreads` | `min(4, available processors)`; 0 = calling thread only |

Codec, page and row-group targets are part of the sink identity (a BATCH run cannot resume with a different layout);
the limits are not and may be raised on resume.

### `JdbcOptions`

`JdbcOptions.of(dataSource, table)` or `JdbcOptions.of(connectionSource, table)`:

| Setting | Default | Meaning |
|---|---|---|
| `dialect(...)` | detected from driver metadata at open | PostgreSQL, Oracle, MySQL, MariaDB, H2, SQLite or SQL Server; an unknown database is refused |
| `schema(...)`, `column(...)` | connection's current schema; batch column names | Target schema and column renames; all names are validated and quoted |
| delivery | `stagedDocument()` | Alternatives: `atLeastOnceBatches()`, `idempotentBatches(markerTable)`, `markerRecoveryBatches(markerTable)` |
| `maxRowsPerExecute` | 1,000 | Rows bound before one `executeBatch` |
| `maxRowsPerTransaction` | 1,000,000 | Rows of one transaction (the whole document for STAGED, one group for BATCH); exceeding it fails with `OUTPUT_SIZE_LIMIT` and rolls back |
| `statementTimeoutSeconds` | 0 (none) | `Statement.setQueryTimeout` for every statement |
| `allowTimestampTruncation()`, `allowEmptyStringAsNull()`, `utcInstantsAsLocalTimestamps()`, `allowNegativeZeroAsZero()` | off | Explicit lossy decisions; without them such mappings are rejected at open |
| `destination(label)` | empty | Stable database label bound into checkpoints |

The data table (and the marker table, where used) must already exist; the sink never creates or alters schemas. See
[JDBC](../integrations/jdbc.md) for delivery guarantees.
