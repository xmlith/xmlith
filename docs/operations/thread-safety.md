---
title: Thread safety
parent: Operating Xmlith
nav_order: 3
---

# Thread safety
{: .no_toc }

**Xmlith manages its internal execution; your application manages its own concurrency.** By default every API runs on
the calling thread. Xmlith creates threads only when you explicitly ask for parallel record execution, and those
threads are bounded, owned by the run and joined before the call returns.

1. TOC
{:toc}

## Threading model

| Mode | When | Threads |
|---|---|---|
| **Synchronous (default)** | Every API: parse, write, bind, validate, query, sequential transform, typed batches, JDBC, checkpointed batches | The calling thread only. Platform threads, virtual threads, pool threads and framework threads all work; no thread type is required or detected. No thread is created. |
| **Xmlith-managed record parallelism** | Only with `PipelineOptions.parallel(ParallelOptions.workers(n))` or `TransformPlan.executeParallel` | The calling thread runs the coordinator (parsing and record boundaries); exactly `n` platform daemon threads named `xmlith-worker-<i>` run the records of that one execution |
| **Nonblocking input** | `XmlEngine.openAsync()` returning an `AsyncXmlFeeder` | The thread that feeds and polls. Parsing is truly incremental; no background or virtual thread is used and no call blocks. |

Xmlith creates no executor, uses no common pool and keeps no global worker pool. It does not accept a caller's executor
(none is needed: your own thread runs the work), and it never shuts down or blocks one.

In a parallel run, Xmlith provides a bounded hand-off queue (`2n + 2` batches), byte credits
(`ParallelOptions.creditBytes`) for backpressure, per-worker memory partitions, ordered (default) or unordered output,
propagation of the first failure in document order, cooperative cancellation through `RunControl`, and it joins every
worker before returning, on success, failure, cancellation and interrupt. See
[Parallel execution](../guides/parallel-execution.md).

## Who is responsible for what

| Xmlith | Your application |
|---|---|
| Record partitioning, worker creation and shutdown, worker-local parser state, bounded queues, backpressure, ordering, error propagation, cancellation, checkpoint coordination, per-execution memory limits | How many documents or jobs run at once (executor, virtual threads, semaphore), the CPU budget across concurrent executions, the database connection budget, process-wide memory (`-Xmx`), retries and scheduling |

## Thread-safety by type

| Category | Types | Contract |
|---|---|---|
| Engine configuration | `XmlEngine`, `XmlLimits`, `XmlWriterOptions`, `PipelineOptions`, `ParallelOptions`, `BatchOptions`, `TypedOptions`, `JdbcOptions` | **Immutable, share freely** |
| Compiled plans | `TransformPlan`, `RecordPlan`, `QueryPlan`, `BatchSchema` | **Immutable, share freely**; each execution has its own run state. The `TypedMapping` builder that produces a `BatchSchema` is not thread-safe. |
| Codecs and binders | `XmlCodec`, `CodecRegistry`, `XmlBinder`, `ValidatingBinder` | **Immutable, share freely**; every call uses its own cursor or writer. `BindingReader` (used by generated codecs) is confined to one call. |
| Schemas | `RecordSchema`, `DocumentValidator` | **Immutable, share freely**; every validation has its own bounded state |
| Structural index | `XmlIndex` | **Thread-safe for concurrent queries after `build`** (lazily built parts are created under the index's lock); `close()` must not race with queries |
| Standards providers | `XmlProvider` (`JdkProvider`, `SaxonProvider`), `CompiledXPath`, `CompiledStylesheet` | **Thread-safe.** A JDK-provider document (W3C DOM) is evaluated, and a transformation's output written, by one thread at a time under the document's lock, so concurrent use of one document is serialized. |
| Parser sessions | `XmlSession` | **One user at a time**, one open cursor at a time; reusable sequentially, also from one virtual thread |
| Cursors | `XmlCursor` | **Confined to one thread** while in use |
| Value views | `ValueView`, `QueryValue`, `RecordView`, `TypedBatch` chunks | **Borrowed:** valid until the producer advances (next event, record or chunk). Copy a value to keep it. |
| Writers | `XmlWriter` | **One user at a time** |
| Nonblocking feeders | `AsyncXmlFeeder` | **One user at a time**; may be handed between threads if your code establishes happens-before (for example through a queue) |
| Typed batch builders | `TypedBatchBuilder`, `TypedDigest` | **Local to one execution**; `BatchMemory` is thread-safe (shared by a run and its adapter) |
| Output sinks | `RecordSink`, `TypedBatchSink`, `BatchSink`, `OutputTarget` | **One run at a time**; Xmlith drives a sink from one thread, in order |
| Cancellation | `RunControl` | **Thread-safe**: call `cancel()` from any thread |
| Reports | `TransformReport`, `BatchReport`, `TypedReport` | **Immutable** |
| JDBC | `JdbcTypedSink` and its connections and statements | **One run per sink.** The sink opens its own connections from the `ConnectionSource` or `DataSource` and closes them. Never share a sink between runs. |
| Checkpoints | The checkpoint directory of a BATCH run | **Exclusive per run**: an OS-level lock file refuses a second run on the same directory (`RUN_IN_PROGRESS`) |
| Process-wide state | Writer name cache (at most 225,296 bytes), static symbol seeds, class metadata | Fixed capacity, internally synchronized, outside the per-execution budgets |

The StAX and SAX adapters follow their standard contracts: a `XMLStreamReader` or `XMLReader` is used by one thread at
a time; `XmlEngineXMLReader` can be reused for sequential parses but `parse` is not reentrant.

## Limits are per execution

`ParallelOptions.workers`, `creditBytes`, `XmlLimits.maxWorkingMemoryBytes`, `TypedOptions.maxMemoryBytes` and
`JdbcOptions.maxRowsPerTransaction` apply to **one** execution. There is no process-wide governor; the totals are sums
over concurrent executions. For example, 100 concurrent requests that each use 8 workers create 800 worker threads
competing for the cores. Parallel execution is for a few very large documents; for many small documents, run
sequential Xmlith calls concurrently from your own threads. See
[Memory and resource management](resource-limits.md#limits-are-per-execution) for sizing guidance.

## Virtual threads

All public APIs run unchanged on virtual threads; nothing detects or requires a thread type. The compatibility test
suite, run on JDK 21 and JDK 25, covers:

- 8, 32 and 128 independent jobs (parse, write, indexed query, NDJSON, JSON, typed batches, validated binding) on
  virtual threads and on a pool of 8 platform threads: every output equals the sequential reference;
- one reusable `XmlSession` per virtual thread across 10 documents;
- parallel execution with 4 workers started from 8 virtual threads, including slow consumers: output equal to the
  sequential output, peak live workers exactly the configured bound (32), none left afterwards;
- 16 parallel runs from virtual threads, half cancelled by their consumer and half on malformed input: each failed with
  the expected error, no workers left, heap and thread counts back to their starting values;
- one `XmlIndex`, one compiled XPath expression and one compiled stylesheet shared by 32 virtual threads: every result
  equal;
- 32 JDBC jobs with database-marker recovery on virtual threads against PostgreSQL, 4 concurrent database runs allowed
  by the application: the malformed job failed alone, at most 8 connections were open (2 per run), none afterwards.

**Pinning.** Java Flight Recorder recorded no `jdk.VirtualThreadPinned` events (threshold 1 ms) on Java 21 or Java 25
during the compatibility run. On Java 21, `Object.wait` inside a monitor blocks the carrier thread without producing
that event; Xmlith's only such wait is the parallel coordinator waiting for byte credits (backpressure), which runs on
the calling thread. The JDK compensates with an extra carrier, and Java 24 and later no longer pin there. Other monitors
guard short accounting sections, lazily built index parts and the JDK provider's per-document evaluation; on Java 21 a
virtual thread blocked in a provider's file output keeps its carrier while it holds that lock. JDBC drivers and file
`force` calls can block inside their own code, depending on the driver and the JDK.

The Parquet adapter's writer pool uses platform threads (`ParquetOptions.writerThreads`), so it is not affected by the
virtual-thread defect JDK-8369227 in JDK 25.0.0 to 25.0.2.
