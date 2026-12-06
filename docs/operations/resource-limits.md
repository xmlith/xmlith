---
title: Memory and resource management
parent: Operating Xmlith
nav_order: 2
---

# Memory and resource management
{: .no_toc }

Every Xmlith execution runs within explicit, configurable bounds. This page explains how memory is accounted, which
limits apply where, how streaming, indexed and materialized execution differ, and what to configure for very large
inputs. The exact option names and defaults are in the [Configuration reference](../reference/configuration.md).

1. TOC
{:toc}

## The memory model

### Engine-managed working memory

Each parse, query, transform or validation run has one working-memory budget, `XmlLimits.maxWorkingMemoryBytes`
(default 64 MiB). The engine **reserves memory against the budget before it allocates**:

- Reservations cover the input window, symbol and namespace tables, element stack, scratch buffers and normalized
  values, plus the run state of record projection, query, transform and native validation, and the buffers of the
  engine's JSON, CSV and XML writers.
- When an array grows, the new capacity is reserved while the old array is still alive, and the old capacity is
  released only after the copy. The recorded high-water mark is therefore a true upper bound of the engine arrays that
  were reachable at any moment.
- Exceeding the budget fails with `WORKING_MEMORY_LIMIT`; the exception's `limit()` holds the budget.
- On completion, failure or close, every reservation is released exactly once and all document arrays are dropped.

The high-water marks are reported: `RecordReader.workingMemoryHighWater()` (with `kernelMemoryHighWater()` and
`projectionMemoryHighWater()`), `managedHighWater` in `TransformStats`, `TransformReport`, `ValidationReport` and
`QueryReport`, and `memoryHighWater` in `TypedReport`.

### What the budget does not cover

The budget is the engine's own memory. Reported separately, or not bounded by Xmlith at all:

- caller-owned arrays and objects, including objects returned by getters, bound Java object graphs and what caller
  sinks keep;
- JVM object headers of non-array engine objects, garbage-collection overhead and the process RSS;
- the source snapshot of a two-pass run (heap up to `maxSnapshotBytes`, otherwise a private spool file), in-memory
  staging of STAGED stream output (up to `maxStagedBytes`), fixed publication buffers and staging files;
- memory inside third-party providers (JDK DOM, XPath and XSLT, Saxon, the JAXB reference implementation);
- a small process-wide writer name cache with a fixed capacity of at most 225,296 bytes, plus static tables.

Size the JVM heap (`-Xmx`) for the sum of the engine budgets of all concurrent executions plus these items.

### The input window

- `byte[]` sources are used in place: the caller's array is the window, nothing is copied, and the array is not charged
  to the budget.
- Streams, channels, files and `ByteBuffer`s are read through a sliding window. The initial window is 64 KiB, halved
  until it is at most a quarter of the remaining budget (minimum 512 bytes). It grows only for tokens that do not fit.
- Because growth holds the old and new arrays at once, the largest single token (one text run, attribute value or
  comment) that a streaming window can hold is about one third of `maxWorkingMemoryBytes`. Logical size limits
  (`maxTextLength` 16 MiB, `maxAttributeValueLength` 1 MiB) normally apply first.
- Non-UTF-8 input is transcoded to UTF-8 through a fixed-size buffer.

## Limits at a glance

| Scope | Limit | Default |
|---|---|---|
| Source size | `XmlLimits.maxInputBytes` | 256 MiB |
| Engine working memory per run | `XmlLimits.maxWorkingMemoryBytes` | 64 MiB |
| One projected record | `XmlLimits.maxRecordBytes` | 16 MiB |
| One text run / attribute value | `maxTextLength` / `maxAttributeValueLength` | 16 MiB / 1 MiB |
| Depth, attributes, names | `maxDepth` / `maxAttributes` / `maxDistinctNames` | 256 / 1,024 / 65,536 |
| Writer output | `XmlLimits.maxOutputBytes`, `XmlWriterOptions.maxOutputBytes` | 256 MiB |
| Pipeline output | `PipelineOptions.maxOutputBytes` | 4 GiB |
| STAGED in-memory staging for stream targets | `PipelineOptions.maxStagedBytes` | 256 MiB |
| Two-pass source snapshot on the heap | `PipelineOptions.maxSnapshotBytes` | 64 MiB (larger sources are spooled) |
| Engine-owned source spool (BATCH and two-pass runs) | `PipelineOptions.maxSourceSpoolBytes` | 1 GiB |
| Compressed input | `GzipLimits` | 256 MiB compressed, 200:1 expansion, decompressed up to `maxInputBytes` |
| Structural index | `IndexOptions.maxMemoryBytes` | 1 GiB, including the owned source snapshot |
| Typed batches | `TypedOptions.maxMemoryBytes` | 64 MiB |
| Parallel execution | `ParallelOptions` | 32 MiB per worker, 64 MiB credits, 1 GiB total budget |
| Schema compilation | `SchemaLimits` | 64 documents, 16 MiB total |
| Provider materialization | `ProviderPolicy.maxNodes` / `maxChars` | 5,000,000 nodes / 64 Mi characters |

## Streaming, indexed and materialized execution

Every operation belongs to one of three execution classes. APIs and the CLI `explain` output say which one ran.

| Class | Examples | Memory |
|---|---|---|
| **Native streaming** | Cursor, StAX and SAX adapters, record projection, streaming PathExpr queries, record transforms, native validation, typed batches, streaming record binding (`XmlBinder.stream`) | Bounded by the working-memory budget, independent of document size. Queries that must hold results until a predicate resolves are bounded by `QueryLimits.maxDeferredResults` and `maxDeferredBytes`. |
| **Native indexed** | `XmlIndex` and indexed PathExpr queries | The index owns an immutable snapshot of the source plus compact structure columns, all reserved against `IndexOptions.maxMemoryBytes`. A source can be at most 2<sup>31</sup> − 17 bytes (a single array). Each query run over the index has its own budget (`maxQueryMemoryBytes`). |
| **Materialized provider** | JAXP DOM, XPath and XSLT, Saxon, the JAXB reference implementation bridge | The whole document is materialized by or for the provider. Xmlith bounds the native parse and the number of nodes and characters handed over, but provider memory and CPU time are outside its budget. |

Whole-document binding (`XmlBinder.read`) builds a complete Java object graph; the graph is caller-owned and not
accounted. Use `XmlBinder.stream` or record projection to keep memory independent of document size.

When strict resource guarantees matter, prefer the native classes. If you need a provider route under a hard memory
limit, run it in a separate JVM with its own `-Xmx`.

## Disk: staging and spooling

- **STAGED publication.** File targets are staged in a file beside the target and published atomically; stream
  targets are staged in memory up to `maxStagedBytes`, or in a temporary file if `stagingDirectory` is set
  (`OUTPUT_STAGING_LIMIT` otherwise).
- **Two-pass runs** (for example a provider validation pre-pass) keep an immutable source snapshot on the heap up to
  `maxSnapshotBytes`, or spool it to a private file in the staging directory (default: the JVM temporary directory).
- **BATCH runs** spool the source to an engine-owned file bounded by `maxSourceSpoolBytes` (`SOURCE_SPOOL_LIMIT`), by
  `maxInputBytes` and by the free space of the staging file system. Raise `maxSourceSpoolBytes` explicitly for inputs
  larger than 1 GiB, and make sure the staging directory has room for the spool.
- Spooled data is re-verified when it is read back; a modified spool fails with `SOURCE_CHANGED`.

## Parallel execution

Parallel record execution is opt-in (`ParallelOptions.workers(n)`). Its memory is fixed before any input is read:
the coordinator's parser, `workers × workerMemoryBytes` and the byte credits (`creditBytes`) for records in flight and
results awaiting output must fit in `executionBudgetBytes`, or the run is refused. `TransformPlan.parallelRequiredBytes`
computes the requirement for a configuration. Credits apply backpressure: when they are used up, the coordinator waits
until output drains. See [Parallel execution](../guides/parallel-execution.md).

## Typed outputs

Typed batches are built in chunks (`TypedOptions.maxChunkRows`, `maxChunkBytes`) under a `BatchMemory` limit
(`TypedOptions.maxMemoryBytes`, default 64 MiB) that the adapter shares. Adapter budgets add to it: the Arrow adapter's
off-heap allocator limit (`ArrowOptions.allocatorLimit`, default 64 MiB), the Parquet adapter's conversion scratch
(`ParquetOptions.maxScratchBytes`, default 32 MiB) plus the third-party writer's row-group buffer, and for JDBC the
transaction size (`JdbcOptions.maxRowsPerTransaction`).

## Large files

The secure defaults are sized for untrusted messages, not for bulk files. For large trusted inputs:

1. Raise `maxInputBytes` (and `maxOutputBytes` where output grows with input), or start from `XmlLimits.largeFeed()`
   (128 GiB input and output, 256 MiB working memory, same syntax limits).
2. Keep `maxDepth`, `maxAttributes`, `maxTextLength` and the other syntax limits unless your data needs more.
3. Use a streaming route: cursor, record projection, streaming binding or a record transform. Memory stays flat.
4. For BATCH runs, raise `maxSourceSpoolBytes` and provide enough disk in the staging directory.
5. Compressed input can be read directly with `XmlSource.gzip(...)`; set `GzipLimits.maxDecompressedBytes` (or rely
   on `maxInputBytes`) and an expansion ratio that fits your data.

Byte offsets and locations are 64-bit and exact beyond 4 GiB. A screening run over a 100 GiB document (159,909,195
records, records to NDJSON, `-Xmx512m`, 256 MiB working-memory budget) used at most 92,590 bytes of engine-managed
working memory, a 107.7 MB heap peak and 433 MB peak RSS; see the [Benchmark report](../performance/benchmark-report.md).

## Limits are per execution

All limits apply to one execution (one parse, run, index or provider call). They are not process-wide: Xmlith has no
global memory governor, so the totals are the sums over concurrent executions. Bound concurrency in your application:

- **Many small documents:** run them concurrently at the application level (virtual threads or a pool) with sequential
  Xmlith calls, bounded by a semaphore or the pool size. Each in-flight document holds its parser window and output
  buffers.
- **A few very large documents:** one execution with `ParallelOptions.workers(n)`, `n` at most the number of cores,
  and bound the number of concurrent large jobs.
- **Threads:** concurrent executions × workers gives the number of worker threads (100 requests × 8 workers = 800
  threads). Keep the total number of workers at or below the physical cores.
- **Databases:** each JDBC run holds one connection, plus a short-lived one for marker and reconciliation reads in the
  idempotent and marker-recovery profiles; allow at most half the connection pool to concurrent runs.

See [Thread safety](thread-safety.md) for the threading model.
