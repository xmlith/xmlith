---
title: CLI reference
parent: Reference
nav_order: 1
---

# CLI reference
{: .no_toc }

`xmlith` runs Xmlith's library functionality from the command line: validation, native queries, record transforms,
format conversion, XSLT through the provider bridges, document inspection and plan explanation. It adds no processing
engine of its own; every command maps its options onto the public library APIs.

1. TOC
{:toc}

## Installation and launching

The command-line tool is the module `xmlith-cli` (main class `io.github.xmlith.cli.Main`). Build the distribution
layout `xmlith-cli/target/xmlith/` from source:

```sh
./mvnw -B -pl xmlith-cli -am package -Pcli-dist
```

The layout has `bin/xmlith` (POSIX shell) and `bin/xmlith.cmd` (Windows), and `lib/` with the CLI jar and the engine
jars. Run it in any of these ways:

```sh
xmlith/bin/xmlith --version                          # launcher: class path = every jar in lib/
java -jar xmlith/lib/xmlith-cli-<version>.jar ...    # the jar's manifest lists the engine jars in lib/
java -cp 'xmlith/lib/*' io.github.xmlith.cli.Main ...
```

| Launcher variable | Meaning |
|---|---|
| `XMLITH_HOME` | installation directory containing `lib/` (default: the parent of `bin/`) |
| `JAVA_HOME` | Java 21 or later (default: `java` on the `PATH`) |
| `JAVA_OPTS` | extra JVM options, for example `-Xmx2g` |

If `lib/` is missing, the launcher exits with status 5. If an archive or copy lost the executable bit, run
`sh bin/xmlith` or `chmod +x bin/xmlith`.

The runtime needs only the JDK and the engine modules. The optional Arrow, Parquet and Saxon modules are found on the
class path when you add them to `lib/` (see [Typed outputs](#typed-outputs) and [transform](#transform)). JDBC is not
exposed by the command-line tool.

## Commands

```text
xmlith validate  --schema XSD --input FILE|- [--engine native|jdk] [--record PATH] [--policy fail-fast|collect|quarantine]
xmlith select    --query EXPR --input FILE|- [--to values|ndjson] [--strategy auto|stream|index] [--output FILE|-]
xmlith transform --input FILE|- --record PATH --field NAME[:TYPE]=PATH ... [--to ndjson|json|csv|xml] [--output FILE|-]
xmlith transform --xslt STYLESHEET [--provider jdk|saxon] [--param NAME=VALUE]... --input FILE|- [--output FILE|-]
xmlith convert   --input FILE|- --record PATH --field ... [--to ndjson|json|csv|arrow|parquet] [--output FILE|-]
xmlith inspect   --input FILE|- [--to text|json]
xmlith explain   --query EXPR | --record PATH --field ... [--to text|json]
xmlith --help | <command> --help | help <command> | --version
```

Every command prints its full option list with `--help`.

### validate

Validates a document against an XSD with an explicitly chosen engine. The native engine never falls back to the JDK
validator silently.

- `--engine native` (default): Xmlith's native validation profile, with bounded memory. A schema outside the profile
  is refused with located diagnostics (`SCHEMA_UNSUPPORTED`, `SCHEMA_NATIVE_REQUIRES_DOCUMENT`) and a hint to use
  `--engine jdk`.
- `--engine jdk`: the JDK's built-in XSD 1.0 validator, fed by Xmlith's secure parser. Whole documents only; memory
  inside the JDK validator is not bounded by Xmlith.
- `--record PATH` (native only): validates each record at `PATH` (for example `/orders/order`) instead of the whole
  document. `--ns PREFIX=URI` binds prefixes for it.
- `--policy`: `fail-fast` stops at the first error; `collect` (default) reports up to `--max-errors` errors (default
  100); `quarantine` counts invalid records and excludes them (needs `--record`; the result is `VALID_WITH_REJECTS`,
  exit 1).
- `--schema-root DIR` approves a directory for `xs:include` and `xs:import` (repeatable). Without it, every reference
  is denied.

Standard output stays empty. Each error is reported on standard error with source, line, column, byte offset, code,
element path, record number and the schema constraint; instance values are never echoed. A final `VALID` or `INVALID`
line is always printed.

```sh
xmlith validate --schema orders.xsd --input orders.xml
xmlith validate --engine jdk --schema full.xsd --input doc.xml --format json
xmlith validate --schema order.xsd --record /orders/order --policy quarantine --input orders.xml.gz
```

### select

Runs a PathExpr query. PathExpr is Xmlith's native path language, **not XPath** (see [Queries](../guides/queries.md)).

- `--strategy auto` (default) follows the planner: STREAMABLE and RECORD_BUFFERED plans stream in one pass;
  INDEX_REQUIRED plans build a bounded index (standard input is read into memory, bounded). `--strategy stream`
  refuses an INDEX_REQUIRED plan with `QUERY_REQUIRES_INDEX` (exit 2); `--strategy index` forces an index. Gzip input
  cannot be indexed (exit 2).
- `--to values` (default) prints one value per line (UTF-8, LF); a value that contains a newline is ambiguous in this
  format, so use `--to ndjson`, which prints one object per result:
  `{"ordinal":0,"kind":"ELEMENT","value":"12.50","nil":false,"complex":false}`.
- The whole document is checked for well-formedness; with the default STAGED publication, results reach the output
  only if it is well-formed.
- Other options: `--ns PREFIX=URI`; `--var NAME[:TYPE]=VALUE` declares a typed variable (`string`, `decimal` or
  `boolean`); `--strict-types` (type mismatches are errors instead of unsatisfied predicates); `--outermost` (under
  `//`, report only the outermost matches); `--max-results N` (exit 4 beyond N); `--max-index-memory SIZE` (default
  1G).

```sh
xmlith select -q '/orders/order/@id' -i orders.xml
xmlith select -q '/orders/order[amount > $min]/@id' --var min:decimal=100 -i orders.xml --to ndjson -o ids.ndjson
```

### transform

Runs a native record transform with STAGED publication by default, or an XSLT stylesheet through a provider bridge.

**Record transform options** (columns appear in command-line order):

| Option | Meaning |
|---|---|
| `--record PATH` | record path (required), for example `/orders/order` |
| `--field NAME[:TYPE]=PATH` | optional field (0 or 1 value), `PATH` relative to the record |
| `--required NAME[:TYPE]=PATH` | required field (exactly one value) |
| `--derive NAME:TYPE=EXPR` | derived value; TYPE `decimal`, `string` or `boolean` |
| `--constant NAME=VALUE` | constant column |
| `--filter EXPR` | keep records where `EXPR` is true |
| `--var NAME[:TYPE]=VALUE`, `--ns PREFIX=URI` | typed variables and namespace bindings |
| `--on-error fail` or `--on-error reject` | a record contract or conversion error fails the run (default) or rejects the record |
| `--to` | `ndjson` (default), `json` (one array), `csv` (RFC 4180, CRLF), `xml` |
| `--csv-delimiter C` (or `tab`), `--csv-no-header`, `--csv-lf`, `--csv-neutralize-formulas` | CSV options |
| `--xml-root NAME`, `--xml-record NAME` | XML output element names (default `records` and `record`) |
| `--schema XSD`, `--validation fail-fast`/`collect`/`quarantine` | fuse native record validation into the run (default policy fail-fast) |
| `--workers N` | parallel record execution; ineligible runs fall back to sequential, and `--verbose` shows which ran |

TYPE is one of `string` (default), `int`, `long`, `big-integer`, `decimal`, `double`, `boolean`, `date`,
`date-time`, `offset-date-time`.

```sh
xmlith transform -i orders.xml --record /orders/order --required id:long=@id \
    --field amount:decimal=amount --field note=note -o orders.ndjson
xmlith transform -i tx.xml --ns t=urn:example:tx --record /t:Transactions/t:Transaction \
    --field ref=t:Reference --filter 't:Amount > $min' --var min:decimal=900 --to csv
```

**XSLT** (`--xslt STYLESHEET`): runs the stylesheet through a provider bridge.

- `--provider jdk` (default) uses the JDK's XSLT 1.0 through `xmlith-jaxp` (included). `--provider saxon` uses Saxon HE
  12.9 XSLT 3.0 (non-streaming, non-schema-aware) and needs `xmlith-saxon`, `Saxon-HE` and `xmlresolver` in `lib/`;
  otherwise the command exits 6 (`PROVIDER_UNAVAILABLE`). The chosen provider is the one that runs; there is no
  fallback.
- `--param NAME=VALUE` passes string parameters (repeatable). `--stylesheet-root DIR` approves `xsl:import` and
  `xsl:include` of files inside `DIR`; by default all modules are denied, and documents, text and network access stay
  denied.
- The input passes the native secure parser. Denied access (imports, `document()`, `doc()`, `unparsed-text`,
  extension functions, secondary results) exits 1 with codes such as `RESOLUTION_DENIED`.
- File output is staged and published only after success (`--overwrite` to replace); `--provisional`,
  `--staging-dir` and `--max-staged-bytes` are refused with `--xslt`. `--max-output-bytes` bounds the staged output.
  Provider memory is outside the native budget.

See [XPath and XSLT providers](../interop/xpath-xslt.md).

### convert

Converts the selected records, with the same record options as `transform`.

- The format comes from `--to`, or from the `--output` extension when `--to` is absent: `.ndjson` or `.jsonl`,
  `.json`, `.csv`, `.arrow`, `.parquet`. The default is `ndjson`.
- Text formats (`ndjson`, `json`, `csv`) run the record transform directly. Typed formats (`arrow`, `parquet`) write
  [typed batches](../guides/typed-batches.md) through the adapter's single-file STAGED sink.

### inspect

Makes one pass with the native cursor and prints facts (`--to text` or `--to json`): well-formedness with the first
error's location; detected and declared encoding, XML version and standalone; root element and namespace; maximum
depth; element, attribute, text, CDATA, comment and processing-instruction counts; namespace declarations (distinct
`prefix=URI` pairs, the first 256 listed, the count complete); file size and gzip statistics.

For a malformed document, the facts gathered up to the error are printed and the exit code is 1. A limit, I/O or
cancellation failure prints no facts.

```sh
xmlith inspect -i orders.xml.gz --to json
```

### explain

Prints the library's deterministic plan explanation of a query (`--query`) or a record transform (`--record`,
`--field`, ...) without reading input. `--to json` prints `{kind, strategy, reasons, cacheKey, explain}`;
`--output-format` sets the transform output format being explained.

```sh
xmlith explain -q '/orders/order[amount > 100]/@id'
xmlith explain --record /orders/order --required id:long=@id --field amount:decimal=amount --to json
```

## Common options

### Input, output and publication

| Option | Meaning |
|---|---|
| `-i`, `--input FILE` | input (required); `-` reads standard input |
| `--gzip auto`, `yes` or `no` | gzip input; `auto` (default) detects the gzip magic bytes |
| `--max-compressed-bytes SIZE`, `--max-gzip-ratio N` | gzip bounds (defaults 256M and 200:1) |
| `-o`, `--output FILE` | output; `-` (default) is standard output |
| `--overwrite` | allow replacing an existing output file (atomic rename). **Default: no-clobber**: an existing file is refused with `OUTPUT_EXISTS`, exit 3, and left untouched |
| `--provisional` | write output as it is produced. Default **STAGED**: nothing is published unless the whole run succeeds; a file is published atomically (staging file beside the target, sync, hard link or rename); standard output is buffered and copied only on success |
| `--staging-dir DIR` | stage standard-output data in a private file in `DIR` instead of memory |
| `--max-staged-bytes SIZE` | in-memory staging bound for standard output (default 256M; `OUTPUT_STAGING_LIMIT`, exit 4) |

- An output that is the input file (including links and gzip input) is refused with `OUTPUT_ALIASES_INPUT` (exit 2).
- Published files keep the owner-only permissions of the private staging file.
- With `--provisional`, data written before a failure stays written; discard it when the exit code is not 0. A
  warning says so.

### Resource limits

SIZE accepts binary suffixes `K`, `M`, `G` and `T` (`64K` is 65,536; `KiB` and `KB` are accepted too). The base
profile is `--limits secure` (default) or `--limits large-feed` (`XmlLimits.largeFeed()`: 128G input and output,
256M working memory). Explicit options override the profile.

| Option | Library setting | Secure default |
|---|---|---|
| `--max-input-bytes SIZE` | `XmlLimits.maxInputBytes` | 256M |
| `--max-working-memory SIZE` | `XmlLimits.maxWorkingMemoryBytes` | 64M |
| `--max-depth N` | `XmlLimits.maxDepth` | 256 |
| `--max-attributes N` | `XmlLimits.maxAttributes` | 1024 |
| `--max-name-length N` | `XmlLimits.maxNameLength` | 1024 |
| `--max-attribute-value-bytes SIZE` | `XmlLimits.maxAttributeValueLength` | 1M |
| `--max-text-bytes SIZE` | `XmlLimits.maxTextLength` | 16M |
| `--max-distinct-names N` | `XmlLimits.maxDistinctNames` | 65536 |
| `--max-output-bytes SIZE` | `XmlLimits.maxOutputBytes` and `PipelineOptions.maxOutputBytes`; also bounds `select` output | 256M |
| `--max-record-bytes SIZE` | `XmlLimits.maxRecordBytes` | 16M |
| `--max-staged-bytes SIZE` | `PipelineOptions.maxStagedBytes` | 256M |
| `--max-results N` (select) | query result limit | unbounded |
| `--max-index-memory SIZE` (select) | index memory bound | 1G |
| `--max-errors N` (validate, `--schema`) | validation error limit | 100 |
| `--max-compressed-bytes SIZE`, `--max-gzip-ratio N` | `GzipLimits` | 256M, 200:1 |

An invalid limit value is a usage error (exit 2); an exceeded limit is exit 4, and the diagnostic carries the
configured `limit`. See [Resource limits](../operations/resource-limits.md).

### Global options

| Option | Meaning |
|---|---|
| `--format human` or `--format json` | diagnostics format on standard error (default `human`) |
| `--verbose` | also print a result summary on success (human format) |
| `-h`, `--help`; `-V`, `--version` | help and version on standard output, exit 0 |

## Exit codes

Exit codes are stable: they are never renumbered, and new codes may only be added. Each library error code maps
through its category, with the overrides listed below.

| Exit | Name | Meaning |
|---:|---|---|
| 0 | OK | success; any output was published |
| 1 | INVALID | input rejected (below) |
| 2 | USAGE | command-line error (below) |
| 3 | IO | input unreadable, output not writable or not publishable (`OUTPUT_EXISTS` without `--overwrite`, `OUTPUT_COMMIT_*`), sink I/O |
| 4 | LIMIT | a configured resource limit was exceeded |
| 5 | INTERNAL | unexpected internal error, out of memory, or an incomplete installation |
| 6 | UNAVAILABLE | an optional module or provider is not on the class path (`PROVIDER_UNAVAILABLE` for XSLT, `ADAPTER_UNAVAILABLE` for Arrow and Parquet) |
| 130 | CANCELLED | cancelled by SIGINT (Ctrl-C) before the commit point: nothing was published. SIGTERM gives 143. |

- **Exit 1** covers malformed XML, encoding and namespace errors, a prohibited DOCTYPE, invalid or unsupported
  schemas, validation errors (including `VALIDATION_ERROR_LIMIT` and `VALID_WITH_REJECTS`), conversion and record
  contract errors, query type errors and corrupt gzip input (`COMPRESSED_INPUT_INVALID`).
- **Exit 2** covers an unknown command or option, a missing or invalid value, an invalid or unsupported expression
  (`QUERY_INVALID`, `QUERY_UNSUPPORTED`, `QUERY_VARIABLE`, `QUERY_REQUIRES_INDEX`, `TRANSFORM_INVALID`,
  `TRANSFORM_UNSUPPORTED`), `OUTPUT_ALIASES_INPUT` and an invalid typed mapping.
- `INDEX_CLOSED`, `INDEX_FOREIGN_NODE`, `TRANSFORM_INTERNAL` and the `WRITER_*` codes give exit 5. `CANCELLED` gives
  exit 130. If cancellation was requested, any non-usage failure is reported as `CANCELLED`.

See also [Error codes](error-codes.md).

## Diagnostics

Data goes only to standard output or `--output`; diagnostics go only to standard error. Every line ends with `\n` and
is UTF-8 on every platform. Stack traces are never printed; add `-Dxmlith.debug=true` to `JAVA_OPTS` to see them for
internal errors.

**Human format** (default):

```text
xmlith select: error: MISMATCHED_END_TAG (MALFORMED_XML) at bad.xml:2:14 (offset 40): ...
orders.xml:3:3 (offset 96): invalid: VALUE_LEXICAL record 2 at /orders/order/@id [xs:long]: ...
xmlith validate: orders.xml: INVALID (native record profile, document, 2 error(s))
xmlith select: usage error: unknown option --bogus for 'select' (see xmlith select --help)
```

**JSON format** (`--format json`): one JSON object per line, with a `type` field.

| type | Fields |
|---|---|
| `error` | `command`, `exit`, `exitName`, `code`, `category` (null for command-line codes such as `USAGE`, `PROVIDER_UNAVAILABLE`, `ADAPTER_UNAVAILABLE`, `IO_ERROR`, `INTERNAL`), `message`, `source`, `line`, `column`, `offset`, `limit` (location and limit only when known) |
| `validation-error` | `command`, `source`, `code`, `record`, `path`, `line`, `column`, `offset`, `constraint`, `message` |
| `schema-diagnostic` | `command`, `code`, `document` (an opaque schema id), `line`, `column`, `component`, `message` |
| `warning`, `note` | `command`, `message` (and `code` for notes about rejected records) |
| `result` | `command`, `status`, `exit`, `exitName` and command-specific fields (counts, strategy, output, publication, execution) |

A `result` line is always printed in JSON format; in human format it appears for `validate`, or with `--verbose`.

**Credentials never reach diagnostics.** Every message passes one redactor, which masks JDBC URLs, `password=`,
`secret=`, `token=`, `apikey=` and `authorization=` style values, and `user:password@` in URLs. Usage errors name the
offending option but never echo option values.

## Security defaults

- **DOCTYPE prohibited**: no DTDs and no entity expansion (`DOCTYPE_PROHIBITED`, exit 1).
- **Bounded**: every limit above is on, and gzip input has expansion and size bounds.
- **No network or external access**: schema references are denied unless approved with `--schema-root`; stylesheet
  modules unless approved with `--stylesheet-root`. Providers are configured fail-closed.
- **Outputs** are STAGED and no-clobber by default, and the input is never overwritten in place. Staging files are
  private (owner-only) and removed on every failure path that reaches cleanup.
- **Diagnostics** are redacted; validation diagnostics never contain instance values.

## Cancellation

SIGINT (Ctrl-C) and SIGTERM start the JVM shutdown: the shutdown hook cancels the run, waits up to 10 seconds for the
command to finish its cleanup, and the process exits with 130 (SIGINT) or 143 (SIGTERM). Nothing is published after a
cancellation, and staged output is discarded.

| Command | How cancellation is observed |
|---|---|
| `transform`, `convert` | per record and at the commit point; a cancelled run never publishes |
| `select`, `validate`, `inspect` | the input stream is interrupted (the next read fails) and `select` checks before each result |

Cancellation is cooperative:

- A run blocked on a read that never returns (for example an idle terminal on standard input) is not interrupted.
  After the 10-second grace period the JVM halts without cleanup, so a private staging file beside a file output
  (`.<name>.<random>.staging`, owner-only) can remain and must be removed by hand. The target itself is never published.
- A signal that arrives after the output was published cannot undo it. The process still exits 130 or 143, without a
  `CANCELLED` diagnostic, and the output is complete.
- Index building (`select` on an INDEX_REQUIRED plan) is not interruptible; cancellation is observed after the index
  is built.
- An XSLT provider run is not interruptible; cancellation is checked before compilation and before the run, and file
  output stays staged until the run succeeds.

## Typed outputs

`convert --to arrow` or `--to parquet` (or a `.arrow` or `.parquet` output) needs the adapter on the class path. The
command looks it up explicitly at run time; if the adapter or one of its dependencies is missing, it exits 6
(`ADAPTER_UNAVAILABLE`) and names the module to install. It never falls back to another format.

To install an adapter, copy into `lib/` the adapter jar and its runtime dependencies:

- **Arrow**: `xmlith-arrow-<version>.jar` and Apache Arrow 20.0.0 (`arrow-vector`, `arrow-format`,
  `arrow-memory-core`, `arrow-memory-unsafe`), `flatbuffers-java`, Jackson, `commons-codec` and `slf4j-api`. Note that
  `arrow-memory-unsafe` is a runtime-scope dependency, so tools that list only compile-scope jars miss it. The launchers
  add `--add-opens=java.base/java.nio=ALL-UNNAMED` only when `arrow-memory-core-*.jar` is in `lib/`; when you run
  `java -cp` yourself, add the flag (see [Apache Arrow](../integrations/arrow.md#required-jvm-flag)).
- **Parquet** (experimental, Hadoop-free): `xmlith-parquet-<version>.jar` and `hardwood-core-1.1.0.CR1.jar`. See
  [Parquet](../integrations/parquet.md).

Every typed-mapping decision is explicit, following the library rules:

| Option | Meaning |
|---|---|
| `--decimal COL=P,S` | a DECIMAL column as fixed-point decimal(P,S); required for each DECIMAL column unless `--text COL` |
| `--integer COL=P` | a BIG_INTEGER column as decimal(P,0) |
| `--text COL` | a DECIMAL or BIG_INTEGER column as text |
| `--rounding MODE` | rounding for `--decimal` rescaling (default: inexact rescaling is rejected) |
| `--timestamp-unit millis`, `micros` or `nanos` | default `micros` |
| `--allow-temporal-truncation` | floor fractions finer than the unit instead of rejecting them |
| `--offsets instant-only` or `instant-with-offset` | required for `offset-date-time` columns |
| `--presence COL` or `all` | add a presence column (lossless missing versus nil) |
| `--collapse-nil COL` or `all` | treat missing and nil alike (lossy, explicit) |
| `--reject-non-finite COL` or `all` | NaN and infinity become conversion errors |

Typed outputs are file-only, STAGED and no-clobber. The adapters never replace a file, so `--overwrite` is refused
(exit 2) and an existing file is `OUTPUT_EXISTS` (exit 3). `--provisional` and `--workers` are not available for
typed outputs.

```sh
xmlith convert -i orders.xml --record /orders/order --required id:long=@id \
    --field amount:decimal=amount --decimal amount=18,2 -o orders.arrow
```

## Limitations

- `select` runs PathExpr (native). XSLT runs through the provider bridges; standards XPath is available in the library
  (`xmlith-jaxp`, `xmlith-saxon`), not as a command.
- Not exposed by the command-line tool: rewrite transforms, checkpointed BATCH publication, JDBC, nested groups and
  explode, and per-field cardinality modifiers (`many`, `join`, `first`, `nillable`, `default`). The library supports
  all of them.
- With `validate --engine jdk`, the provider's memory is outside Xmlith's bounds.
- The Windows launcher (`bin\xmlith.cmd`) is provided, but the tool has not been verified on Windows. The code uses
  portable paths, explicit UTF-8 and `\n` output.
- A GraalVM native image is not provided.

## Related pages

- [Configuration](configuration.md)
- [Error codes](error-codes.md)
- [Resource limits](../operations/resource-limits.md)
- [Known limitations](../operations/known-limitations.md)
