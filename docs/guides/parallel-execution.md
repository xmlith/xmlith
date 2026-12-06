---
title: Parallel execution
parent: Guides
nav_order: 8
---

# Parallel execution and concurrency
{: .no_toc }

Xmlith manages its own internal execution; your application manages its own concurrency. Every API runs
synchronously on the thread that calls it. Xmlith starts worker threads only when you explicitly ask one record
transform to run in parallel, and it never needs an executor, a thread pool or an application framework.

1. TOC
{:toc}

## The threading model

| Mode | When | Threads used |
|---|---|---|
| Synchronous (default) | Every API: parsing, writing, binding, validation, queries, record transforms, typed batches, JDBC, checkpointed batches | Only the calling thread: a platform thread, a virtual thread, a pool thread or a framework thread. No thread type is required or detected, and no thread is created. |
| Xmlith-managed record parallelism | Only when `PipelineOptions.parallel(ParallelOptions.workers(n))` is set on an eligible record transform | The calling thread coordinates (it parses and cuts records); exactly `n` platform daemon threads named `xmlith-worker-<i>` run the records. All of them are joined before the call returns. |
| Non-blocking input | `XmlEngine.openAsync()` returns an `AsyncXmlFeeder` | The thread that feeds and polls. No background thread or virtual thread is started. |

Xmlith creates no executor, does not use the common fork-join pool and keeps no global worker pool. It does not accept
a caller's executor, because none is needed: the caller's own thread runs the work. It never shuts down or blocks an
executor that belongs to your application.

### Who is responsible for what

| Xmlith (inside one execution) | Your application (across executions) |
|---|---|
| Record partitioning, worker creation and shutdown, worker-local parser state, bounded queues, backpressure, output ordering, error propagation, cancellation, checkpoint coordination, per-execution memory limits | How many documents or jobs run at once (executor, virtual threads, semaphore), the CPU budget across concurrent executions, the database connection budget, process-wide memory (`-Xmx`), retries and scheduling |

### What to share and what to own

Configuration and compiled objects are immutable and can be shared by every thread: `XmlEngine`, `XmlLimits`,
`PipelineOptions`, `ParallelOptions`, `TransformPlan`, `QueryPlan`, `BatchSchema`, `XmlBinder`, `RecordSchema`
and the provider objects. Create them once.

Everything that holds the state of one run belongs to one task at a time: cursors, sessions, writers, feeders, sinks
(including `JdbcTypedSink`) and the checkpoint directory of a batch run. `RunControl` is the exception: it is
thread-safe so that any thread can cancel a run. Borrowed values (`ValueView`, `QueryValue`, `TypedBatch` chunks) are
valid only until the producer moves on; copy what you keep. The full matrix is in
[Thread safety](../operations/thread-safety.md).

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#shared -->
```java
// Immutable and thread-safe: create once, share everywhere.
static final XmlEngine ENGINE = XmlEngine.secure();
static final TransformPlan ORDERS = Transform.records("/orders/o", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("amount", "amount", FieldType.DECIMAL)
        .toNdjson();
```

## Synchronous execution (the default)

A call such as `Pipeline.run` parses, transforms and writes on the calling thread and returns when the run is over.
Nothing runs in the background afterwards.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#sequential -->
```java
ByteArrayOutputStream out = new ByteArrayOutputStream();
TransformReport report = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
        OutputTarget.stream(out), PipelineOptions.staged()); // runs on the calling thread
// report.execution() == "sequential"
```

## Parallel record execution

For a few very large documents, one record transform can use several workers. Ask for it explicitly with
`ParallelOptions.workers(n)`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#parallel -->
```java
ByteArrayOutputStream parallelOut = new ByteArrayOutputStream();
TransformReport parallel = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
        OutputTarget.stream(parallelOut),
        PipelineOptions.staged().parallel(ParallelOptions.workers(4)));
if (!parallel.committed()) {
    throw parallel.failure();
}
// parallel.execution() describes the parallel configuration that ran;
// the ordered output is byte-for-byte the sequential output
```

How a parallel run works:

- The **calling thread is the coordinator**. It parses the whole document (well-formedness, limits, namespaces) and
  cuts it into owned record fragments, which it hands to the workers in batches.
- **Exactly `n` platform daemon threads** (`xmlith-worker-0` … `xmlith-worker-<n-1>`) are created for this run and
  for no other. They run the plan on the records and produce output batches.
- **Bounded hand-off.** The queue between coordinator and workers is bounded, and *byte credits*
  (`ParallelOptions.creditBytes`) bound the record bytes queued or in the workers plus the result bytes waiting to
  be written. When the credits are used up, the coordinator waits: this is the backpressure that keeps memory flat
  when the output is slow. A single batch larger than the bound is admitted only when nothing else is in flight.
- **Ordered output by default.** Results are merged in document order, so the output is byte-for-byte the output of
  the sequential run. `ParallelOptions.unordered()` writes in completion order instead; each record still appears
  exactly once and contiguous.
- **Failures.** The first failure in document order is reported, as the sequential run would report it.
- **Cleanup.** Every worker is joined before `Pipeline.run` returns, on success, failure, cancellation and interrupt.
  No thread outlives the call.

`TransformReport.execution()` says what ran: `"sequential"`, `"sequential (fallback: <reason>)"`, or the parallel
configuration (for example `parallel(4, ordered): …` followed by batch and high-water statistics).

### Tuning

`ParallelOptions.workers(n)` gives ordered output, batches of up to 256 records or 256 KiB, 64 MiB of credits,
32 MiB per worker and a 1 GiB execution budget. Each setting can be changed:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#tuning -->
```java
ParallelOptions tuned = ParallelOptions.workers(4)
        .unordered()                          // completion order; each record still exactly once
        .withBatch(512, 512 * 1024)           // records / bytes per dispatched batch
        .withCredits(16L << 20)               // in-flight record and result bytes
        .withMemory(32L << 20, 512L << 20);   // per-worker memory, whole-execution budget
```

| Setting | Meaning |
|---|---|
| `workers` | Fixed number of worker threads, 1 to 1,024. `1` (`ParallelOptions.sequential()`) is the sequential path. |
| `ordered` / `unordered()` | Document order (default) or completion order. |
| `withBatch(records, bytes)` | Upper bounds of one dispatched batch; a larger single record forms its own batch. |
| `withCredits(bytes)` | Bound of record bytes queued or in workers plus result bytes awaiting output. |
| `withMemory(perWorker, budget)` | Per-worker memory (half for the worker's parser, half for run, validation and writer state) and the budget the whole configuration (coordinator parser, workers, credits) must fit. The budget is checked before any input is read; a configuration that does not fit is rejected with `WORKING_MEMORY_LIMIT`. |

### When a run stays sequential

Parallel execution is used only where it cannot change the result. Otherwise the run falls back to the sequential
path and `execution()` gives the reason:

| Situation | Reason reported |
|---|---|
| `workers = 1` | none (plain `"sequential"`) |
| A rewrite transform (`Transform.rewrite`) | a rewrite is one whole-document stream |
| A caller `RecordSink` (`OutputTarget.sink`, and therefore typed outputs and JDBC) | a caller RecordSink is called in order on one thread |
| XML record output (`toXml`) | XML record output needs one namespace-repair context |
| A provider pre-pass (`PipelineOptions.validateDocument`) | a provider pre-pass validates the whole document first |
| Input that is not UTF-8 | transcoded (non-UTF-8) input |

NDJSON, JSON and CSV record transforms are eligible, including runs with native record validation
(`PipelineOptions.validate`). Typed-batch runs (`Pipeline.runTyped`, `runTypedBatches`) and checkpointed batch runs
(`runBatches`) are always sequential.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#fallback -->
```java
byte[] latin1 = "<?xml version='1.0' encoding='ISO-8859-1'?><orders><o id='1'><amount>1.00</amount></o></orders>"
        .getBytes(StandardCharsets.ISO_8859_1);
TransformReport fallback = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(latin1),
        OutputTarget.stream(new ByteArrayOutputStream()),
        PipelineOptions.staged().parallel(ParallelOptions.workers(4)));
// fallback.execution() == "sequential (fallback: transcoded (non-UTF-8) input)"
```

### Cancellation

`RunControl` cancels a run cooperatively. The coordinator checks it between records and the workers between batches;
your own callbacks are never interrupted. A cancelled run fails with `CANCELLED`. With STAGED publication nothing is
published; with BATCH publication the committed batches stay (see [Checkpoint and recovery](checkpoint-recovery.md)).

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#cancel -->
```java
RunControl control = new RunControl();          // thread-safe: cancel() from any thread
OutputStream slowConsumer = new FilterOutputStream(new ByteArrayOutputStream()) {
    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        control.cancel();                       // e.g. the client went away
        super.write(b, off, len);
    }
};
TransformReport cancelled = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
        OutputTarget.stream(slowConsumer),
        PipelineOptions.provisional().parallel(ParallelOptions.workers(4)).withControl(control));
// cancelled.status() == FAILED, cancelled.failure().code() == XmlErrorCode.CANCELLED;
// every worker has been joined when run(...) returns
```

## Non-blocking input

`AsyncXmlFeeder` parses bytes as they arrive, for example from a non-blocking channel or a network callback. No call
blocks and no thread is created: you push chunks with `feed`, signal the end with `endOfInput()` and pull events
with `poll()`, which answers `EVENT`, `NEED_INPUT`, `END` or `ERROR`.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#feeder -->
```java
int pos = 0;
int elements = 0;
try (AsyncXmlFeeder feeder = ENGINE.openAsync()) {
    boolean done = false;
    while (!done) {
        switch (feeder.poll()) {
            case EVENT -> {
                if (feeder.cursor().event() == XmlEvent.START_ELEMENT) {
                    elements++;
                }
            }
            case NEED_INPUT -> {
                if (pos == xml.length) {
                    feeder.endOfInput();
                } else {                 // bytes arrive in arbitrary chunks, e.g. from a network callback
                    int chunk = Math.min(37, xml.length - pos);
                    pos += feeder.feed(xml, pos, chunk); // copies the accepted bytes
                }
            }
            case END -> done = true;
            case ERROR -> throw feeder.failure();
        }
    }
}
```

- **Same results for every chunking.** Grammar, limits, values, locations and errors are those of
  `XmlEngine.open` over the concatenated bytes, however the input is split.
- **Copying.** `feed` copies the bytes it accepts before returning, so you may reuse your buffer at once. It returns
  how many bytes it accepted, which can be fewer than offered: feed the rest after the next `poll`.
- **Backpressure.** Feed only while `needsInput()` is true. Buffered bytes stay within the working-memory budget.
- **End of input.** An empty chunk is not the end of the input; call `endOfInput()`. `cancel()` makes the next poll
  return `ERROR` with `CANCELLED`.
- **Ownership.** A feeder is used by one thread at a time. You may hand it between threads if your code provides the
  happens-before ordering. The cursor's values are valid until the next `poll`.

The feeder is described in detail in [Nonblocking parsing](async-parsing.md).

## Virtual threads and application-level concurrency

Every Xmlith API runs unchanged on virtual threads. For many small or medium documents, run ordinary sequential calls
concurrently and bound the number in flight yourself, because each in-flight document holds its own parser window and
output buffer:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#virtual-threads -->
```java
long total = 0;
Semaphore inFlight = new Semaphore(8);            // the application bounds its own concurrency
List<Future<Long>> results = new ArrayList<>();
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 64; i++) {
        byte[] document = orders(500, i);
        results.add(executor.submit(() -> {
            inFlight.acquire();
            try {                                 // an ordinary, sequential Xmlith call per task
                TransformReport r = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
                        OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged());
                if (!r.committed()) {
                    throw r.failure();
                }
                return r.emitted();
            } finally {
                inFlight.release();
            }
        }));
    }
    for (Future<Long> f : results) {
        total += f.get();                         // a task's failure surfaces here
    }
}
```

Notes for virtual threads:

- Xmlith contains no code that requires or detects a thread type, and the only `ThreadLocal` it uses is set and
  removed within one call of the optional Saxon provider.
- Short internal monitors guard memory accounting, lazily built index parts and evaluation of one provider document.
  On Java 21, a virtual thread that waits for byte credits as the coordinator of a parallel run, or that writes a
  provider transformation's output to a file, can block its carrier thread; the JDK compensates with an extra carrier.
- JDBC drivers and file `force` can block inside their own code; that behaviour depends on the driver and the JDK.

## Resource limits are per execution

Every Xmlith limit bounds one execution, not the whole process. When executions run concurrently, the totals are the
sums:

| Limit | Scope |
|---|---|
| `ParallelOptions.workers` | threads of one parallel run |
| `ParallelOptions.creditBytes`, `workerMemoryBytes`, `executionBudgetBytes` | in-flight data and memory of one parallel run |
| `XmlLimits.maxWorkingMemoryBytes` | one parser (each parallel worker has its own) |
| `XmlLimits.maxInputBytes`, `maxOutputBytes`, ... | one document |
| `PipelineOptions.maxOutputBytes`, `maxStagedBytes` | one run |
| `TypedOptions.maxMemoryBytes` | typed batch buffers of one run |
| `JdbcOptions.maxRowsPerTransaction` | one database transaction |

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#limits -->
```java
XmlEngine bounded = XmlEngine.builder()
        .limits(XmlLimits.secureDefaults().toBuilder()
                .maxInputBytes(64L << 20)           // per document
                .maxWorkingMemoryBytes(16L << 20)   // per parser (each worker has its own)
                .build())
        .build();
TransformReport r = Pipeline.run(bounded, ORDERS, XmlSource.bytes(document),
        OutputTarget.stream(new ByteArrayOutputStream()),
        PipelineOptions.staged()
                .withMaxOutputBytes(256L << 20)     // engine-written output of this run
                .parallel(ParallelOptions.workers(2).withMemory(16L << 20, 256L << 20)));
```

A few process-wide structures (for example the writer's name cache and static symbol tables) have a fixed capacity
and sit outside the per-execution budgets. See [Resource limits](../operations/resource-limits.md) and the
[configuration reference](../reference/configuration.md).

## Sizing guidance

- **Many small documents:** run them concurrently with sequential Xmlith calls on virtual threads or a pool, bounded by
  a semaphore or the pool size.
- **A few very large documents:** run one execution with `ParallelOptions.workers(n)`, `n` no larger than the number
  of cores, and bound how many large jobs run at once.
- **Avoid oversubscription:** concurrent executions × workers is the number of platform threads competing for the
  cores (100 requests × 8 workers is 800 threads). Keep the sum of workers at or below the number of physical cores.
- **Databases:** each JDBC run holds one connection, plus a short-lived one for marker and reconciliation reads in the
  idempotent and marker-recovery profiles. Allow at most half of the connection budget as concurrent runs.

## Related pages

- [Checkpoint and recovery](checkpoint-recovery.md)
- [Typed batches](typed-batches.md)
- [Thread safety](../operations/thread-safety.md)
- [Resource limits](../operations/resource-limits.md)
- [Migrating thread-per-stream parsing](../migration/async-and-parallel.md)
