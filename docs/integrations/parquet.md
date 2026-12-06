---
title: Parquet (Hadoop-free)
parent: Integrations
nav_order: 2
---

# Parquet (Hadoop-free)
{: .no_toc }

{: .warning }
**Experimental.** The Parquet adapter writes through the Hardwood Parquet writer `dev.hardwood:hardwood-core:1.1.0.CR1`,
which is a release candidate. The adapter's API, its options and the file layout may change before a final Hardwood
release is adopted.

The optional `xmlith-parquet` module writes [typed batches](../guides/typed-batches.md) as Apache Parquet files: one
atomic file per document, or durable, idempotent part files with checkpoints. **Apache Hadoop is never used**: no
Hadoop artifact, shim or relocated class is present in any scope, and the build fails if one appears. Hardwood is
Apache-2.0 licensed and has no transitive dependencies.

1. TOC
{:toc}

## Installation

```xml
<dependency>
  <groupId>io.github.xmlith</groupId>
  <artifactId>xmlith-parquet</artifactId>
  <version>0.9.0-SNAPSHOT</version>
</dependency>
```

The public API is `ParquetTypedSink`, `ParquetOptions` and `ParquetReadback`; no Hardwood type appears in it. No other
Xmlith module depends on `xmlith-parquet`. No JVM flag is required.

## Writing a file (STAGED)

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParquetExample.java#file -->
```java
Path output = dir.resolve("orders.parquet");
TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
        ParquetTypedSink.file(output, ParquetOptions.defaults().withCodec(ParquetOptions.Codec.GZIP)),
        PipelineOptions.staged(), TypedOptions.defaults());
if (!report.committed()) {
    throw report.transform().failure(); // nothing was published
}
```

`ParquetTypedSink.file` has the `STAGED_DOCUMENT` capability. The writer streams into a private staging file beside
the target (owner-only permissions). The footer, page index and trailing magic are finalized in staging, and the file
is published without replacement (sync, hard link, directory sync) only after the whole document was parsed and
validated. Any failure (conversion, writer, limit, footer, cancellation, validation) publishes nothing and removes
the staging file. An existing target is never replaced (`OUTPUT_EXISTS`).

## Durable parts with checkpoints (BATCH)

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParquetExample.java#batches -->
```java
Path parts = dir.resolve("orders-parts");
BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.path(input), schema,
        ParquetTypedSink.batches(parts, ParquetOptions.defaults()),
        PipelineOptions.staged(), BatchOptions.of(2, BatchOptions.sidecar(parts)), TypedOptions.defaults());
if (!batches.complete()) {
    throw batches.failure(); // committed parts stay; the same call resumes
}
```

`ParquetTypedSink.batches` has the `DURABLE_BATCHES` and `IDEMPOTENT` capabilities:

- One complete, immutable Parquet file per batch (`part-00000000.parquet`, ...), staged and published without
  replacement. Parts are never appended to, replaced or repaired.
- The directory is owned by one run (`RUN_IN_PROGRESS` otherwise). Leftover staging files of crashed runs are removed
  when it is opened, and a fresh run into a directory with parts or a manifest is refused (`OUTPUT_EXISTS`).
- **Reconciliation by content.** The sink reads a part back and checks its physical schema, mapping identity, layout
  identity, codec and footer row count, then recomputes the canonical typed digest: committed, absent, or
  `CHECKPOINT_MISMATCH` (unreadable, truncated, re-encoded with another codec, or other rows).
- **Completion.** Every part is read once more, then `_MANIFEST.json` is published (one line per part with name,
  file SHA-256, typed SHA-256 and rows; run, identity, schema, codec and digest chain). Read a part directory only when
  the manifest exists.
- The sink identity (bound into checkpoints) includes the directory and the **layout identity**: codec, page and
  row-group targets, mapping profile and the Hardwood build. Resuming with another codec or layout, or after upgrading
  Hardwood mid-run, is refused with `CHECKPOINT_MISMATCH`. The limits `maxPartRows`, `maxPartBytes` and
  `maxScratchBytes` are not part of the identity, so a resume may raise them.

See [Checkpoint and recovery](../guides/checkpoint-recovery.md).

## Reading back

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParquetExample.java#read-back -->
```java
List<String> rows = ParquetReadback.lines(output);              // canonical typed lines
ParquetReadback.Result facts = ParquetReadback.read(output, null); // footer facts without the lines
// facts.rows() == 3, facts.codecs() == [GZIP]
```

`ParquetReadback.lines` returns the canonical typed lines (the same encoding as `ReferenceTypedSink` and
`ArrowTypedReader`), which lets you compare destinations. `ParquetReadback.read(file, consumer)` streams the lines to a
consumer (or none) and returns a `Result` with rows, typed digest, footer rows, row groups, codecs, leaf columns,
footer metadata and the `created_by` string.

## Mapping

| Typed column kind | Parquet physical type | Logical annotation |
|---|---|---|
| `INT32` | INT32 | |
| `INT64` | INT64 | |
| `FLOAT64` | DOUBLE (raw bits: NaN, ±infinity, −0.0 kept) | |
| `BOOLEAN` | BOOLEAN | |
| `DECIMAL`, precision up to 18 | INT64 | DECIMAL(p, s) |
| `DECIMAL`, precision 19 to 38 | FIXED_LEN_BYTE_ARRAY(16) | DECIMAL(p, s) |
| `DECIMAL`, precision 39 to 76 | FIXED_LEN_BYTE_ARRAY(32) | DECIMAL(p, s) |
| `STRING` (also `text()` decimals) | BYTE_ARRAY | STRING |
| `DATE` | INT32 | DATE |
| `TIMESTAMP_LOCAL` | INT64 | TIMESTAMP(unit, isAdjustedToUTC=false) |
| `TIMESTAMP_INSTANT` | INT64 | TIMESTAMP(unit, isAdjustedToUTC=true) |
| `PRESENCE` (`<col>__presence`) | INT32, always REQUIRED | INT(8, signed) |
| `OFFSET_SECONDS` (`<col>__offset`) | INT32 | |

- Non-nullable typed columns are `REQUIRED`, nullable ones `OPTIONAL`. Null means missing or nil; a presence column
  keeps them apart. Empty strings stay empty strings.
- Decimals are written exactly; any value outside the declared precision is rejected and nothing is rounded by the
  adapter. Timestamps are epoch counts in the mapped unit, including the full INT64 nanosecond range.
- The schema is flat; column names are used verbatim.
- Footer key-value metadata: `xmlith.typed.profile`, `xmlith.typed.schema` (the `BatchSchema` identity),
  `xmlith.typed.columns` (per column: name, role, kind, source, nullability, precision, scale, unit and decisions) and
  `xmlith.parquet.layout`. No `ARROW:schema` entry is written; Arrow readers infer types from the Parquet
  annotations.
- Files contain no run id or time stamp. Reconciliation relies on canonical typed content, never on byte identity.

## Options

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParquetExample.java#options -->
```java
ParquetOptions tuned = ParquetOptions.defaults()
        .withCodec(ParquetOptions.Codec.GZIP)
        .withRowGroupTarget(16L << 20, 1L << 20)   // retained bytes / rows per row group
        .withPageTarget(1 << 20, 20_000)           // bytes / rows per data page
        .withMaxPart(64L << 20, 1L << 30)          // hard limits per Parquet file
        .withWriterThreads(0);                     // encode on the calling thread only
```

| Option | Default | Meaning |
|---|---|---|
| `codec` | `UNCOMPRESSED` | `UNCOMPRESSED` or `GZIP` (through `java.util.zip`). Snappy, ZSTD, LZ4 and Brotli are not offered: they need native libraries that the adapter does not declare. |
| `pageTargetBytes` / `pageTargetRows` | 1 MiB / 20,000 | a data page is cut at whichever comes first |
| `rowGroupBufferTargetBytes` / `rowGroupTargetRows` | 16 MiB / 1,048,576 | a row group is cut when the writer's retained bytes or the row count reach the target |
| `maxPartRows` / `maxPartBytes` | 64 Mi rows / 1 GiB | hard limits per Parquet file (STAGED document or BATCH part); exceeding one fails with `OUTPUT_SIZE_LIMIT` and publishes nothing. A STAGED document above the defaults fails: raise them or use BATCH. |
| `maxScratchBytes` | 32 MiB | Xmlith-owned conversion buffers; `WORKING_MEMORY_LIMIT` when exceeded |
| `writerThreads` | min(4, processors) | platform threads that encode column chunks; `0` encodes on the calling thread only. The output bytes are identical either way. |

Encoding is chosen per column chunk by the writer (dictionary or plain, whichever is smaller), with data page V1,
statistics and a page index.

## Memory

| Memory | Bounded by |
|---|---|
| Typed chunk buffers | `TypedOptions.maxMemoryBytes` |
| Conversion scratch per chunk (exact-length copies, one `byte[]` per non-null string or binary decimal cell) | `maxScratchBytes`, reserved before allocation and also counted in the run's `TypedOptions.maxMemoryBytes` |
| The writer's open row group | the writer's own accounting against `rowGroupBufferTargetBytes` (it may overshoot by at most one record; growing buffers can hold up to about twice the accounted bytes) |
| Page index and footer metadata | grow with pages and row groups; bounded only through `maxPartRows`, `maxPartBytes` and the page targets |
| Read-back | parts are memory-mapped; mappings are released by garbage collection, so resident memory may include reclaimable file pages of recently verified parts |

Third-party writer memory is bounded by the writer's own accounting and configuration, not by Xmlith.

## Threads and JDK notes

- **Writing** uses a pool of `writerThreads` platform threads on every JDK (or the calling thread only with `0`).
- **Read-back** (reconciliation and verification) runs on the calling thread over a memory-mapped local file and
  starts no thread, including no virtual thread. This avoids a JDK defect that can leave a virtual thread parked
  (JDK-8369227, affecting JDK 25 through 25.0.2, fixed in 25.0.3 and 26; JDK 21 is not affected). No setting depends
  on the JDK version.
- On JDK 22 and later, Hardwood probes for a native `libdeflate` through the foreign-function API, and the JVM prints
  a warning that a restricted method in `java.lang.foreign.SymbolLookup` has been called. If the library is installed, it is
  used only to decompress GZIP pages during read-back; writing always uses `java.util.zip`. Xmlith applies no flag
  globally: you may add `--enable-native-access=ALL-UNNAMED` (silences the warning) or
  `-Dhardwood.uselibdeflate=false` (disables the probe).

## Limitations

- Experimental: Hardwood 1.1.0.CR1 is a release candidate, and some Hardwood APIs the adapter uses are marked
  experimental by Hardwood.
- Flat schemas only; no `ARROW:schema` metadata; no bloom filters, sorting columns or statistics configuration.
- Codecs: `UNCOMPRESSED` and `GZIP` only.
- Strings and binary decimals are copied once per cell (required by the writer's column API).
- The command-line tool can write Parquet files with `xmlith convert --to parquet`; see the
  [CLI reference](../reference/cli.md).

## Related pages

- [Typed batches](../guides/typed-batches.md)
- [Apache Arrow](arrow.md)
- [Known limitations](../operations/known-limitations.md)
