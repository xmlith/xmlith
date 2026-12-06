---
title: Checkpoint and recovery
parent: Guides
nav_order: 9
---

# Checkpoint and recovery
{: .no_toc }

Long-running loads can be interrupted by a crash, a cancellation, a full disk or a lost connection. Xmlith offers two
different guarantees for that situation, and it is important to pick the right one: **whole-document atomicity**
(nothing is visible unless the whole document succeeded) or a **durable committed prefix** (output is committed in
batches, and a rerun of the same call resumes after the last committed batch).

1. TOC
{:toc}

## Choosing a publication mode

Every pipeline run has exactly one `Publication` mode:

| Mode | API | What a failure leaves behind | Use it for |
|---|---|---|---|
| `STAGED` (default) | `Pipeline.run`, `Pipeline.runTyped` with `PipelineOptions.staged()` | Nothing. Output is staged privately and published only after the whole document was parsed, validated and converted. Files are published atomically and never replace an existing file. | Documents whose output must be all or nothing |
| `PROVISIONAL` | `PipelineOptions.provisional()` | Whatever was already written. The output is provisional until the report says `COMMITTED`; discard it otherwise. | Streaming to a consumer that can handle a partial result |
| `BATCH` | `Pipeline.runBatches`, `Pipeline.runTypedBatches` | The committed batches. They stay durable, and the same call resumes after them. | Large loads where redoing finished work is too expensive |

{: .important }
BATCH publication is **not** whole-document atomic. After a failure, the destination holds a committed prefix of the
document until a resumed run completes it. Whole-document completion is signalled only by the destination's final
manifest or completion record, and by `BatchReport.complete()`.

## Running a checkpointed batch load

`Pipeline.runBatches` runs a serialized record transform (NDJSON, JSON, CSV or XML records) into a `BatchSink`.
`FileBatchSink` is the built-in sink: a directory of immutable part files plus a manifest.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/CheckpointRecoveryExample.java#batch-run -->
```java
XmlEngine engine = XmlEngine.secure();
TransformPlan plan = Transform.records("/feed/r", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("v", "v", FieldType.STRING)
        .toNdjson();
Path out = dir.resolve("parts");
BatchOptions options = BatchOptions.of(100, BatchOptions.sidecar(out)); // 100 records per batch

BatchReport report = Pipeline.runBatches(engine, plan, XmlSource.path(input),
        new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), options);
if (!report.complete()) {
    // batches 0..lastCommittedBatch() are durable; run the same call again to resume
    throw report.failure();
}
```

What happens during the run:

1. **The source is identified.** The run takes one engine-owned snapshot of the source and computes its full SHA-256
   before anything is written. The source must be a file, a byte array or a buffer, gzip-compressed or not. Byte
   sources are copied; files up to 1 MiB are held on the heap and larger files are spooled to a private file in the
   staging directory (default: the JVM temporary directory), bounded by `PipelineOptions.maxSourceSpoolBytes`
   (default 1 GiB; exceeding it is `SOURCE_SPOOL_LIMIT`). Later changes to the original file never reach the output.
2. **Output records are cut into batches** of `BatchOptions.batchRecords` records. Each batch is streamed into the
   sink's private staging area (never held in memory by the engine), bounded by `BatchOptions.maxBatchBytes`
   (default 64 MiB), and committed with a stable idempotency key.
3. **The checkpoint is updated durably** after each committed batch. It lives in
   `BatchOptions.checkpointDirectory()`; `BatchOptions.sidecar(dir)` gives `<dir>/.checkpoint`.
4. **Completion.** Only after the whole document was parsed and validated, every batch was committed or verified and
   the parsed bytes equal the identified bytes does the sink publish its final manifest (`_MANIFEST.json` for the
   file-based sinks). Consumers should read a part directory only when that manifest exists.

`BatchReport` describes the outcome: `status()` (`COMPLETE` or `FAILED`), `resumed()`, `batchesCommitted()` (by
this run), `batchesSkipped()` (committed earlier, verified again), `batchesReconciled()`, `lastCommittedBatch()`,
`committedRecords()`, `sourceSha256()`, `guarantee()` and `failure()`.

Running the call again on a complete checkpoint replays and verifies the document and writes nothing:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/CheckpointRecoveryExample.java#rerun -->
```java
BatchReport again = Pipeline.runBatches(engine, plan, XmlSource.path(input),
        new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), options);
// again.complete() is true, again.batchesCommitted() == 0, again.batchesSkipped() == 10
```

Typed destinations (Arrow, Parquet, JDBC, your own `TypedBatchSink`) use `Pipeline.runTypedBatches` with the same
`BatchOptions`; see [Typed batches](typed-batches.md).

## Resuming after an interruption

A resume is the same call again, with the same source, plan, sink and batch size. There is no separate resume API.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/CheckpointRecoveryExample.java#interrupted -->
```java
// The first attempt stops part-way. Here an output limit stops it; in production it may be
// a crash, a cancellation, a full disk or a lost connection.
BatchReport first = Pipeline.runBatches(engine, plan, XmlSource.path(input),
        new FileBatchSink(out, "ndjson"), PipelineOptions.staged().withMaxOutputBytes(8_000), options);
// first.status() == FAILED; batches 0..first.lastCommittedBatch() stay committed

// Resuming is the same call with the same source, plan, sink and batch size.
BatchReport resumed = Pipeline.runBatches(engine, plan, XmlSource.path(input),
        new FileBatchSink(out, "ndjson"), PipelineOptions.staged(), options);
// resumed.resumed() is true; resumed.batchesSkipped() == first.batchesCommitted()
```

On resume:

- The document is **replayed from the start**: every record is parsed and validated again.
- Every batch the checkpoint records as committed is rebuilt and checked against the destination by content. The sink
  answers whether it holds that batch with an identical digest: `YES` confirms it, `NO` (the destination lost a
  committed batch) or a conflicting publication refuses the resume, `UNKNOWN` relies on the replayed digest chain.
  At the last committed batch, the replayed digest chain, record count and byte count must equal the checkpoint's.
- The first uncommitted batch is reconciled with the sink, then the run continues committing.
- A replay that produces fewer batches than recorded is refused.

Committed batches are verified, never rewritten. Output limits (`maxOutputBytes`, `maxBatchBytes`) are not part of the
run identity, so a run that stopped on a limit can be resumed with a raised limit.

## Delivery guarantees

A batch sink declares its guarantee with `BatchSink.Guarantee`, and the report repeats it in `BatchReport.guarantee()`:

| Guarantee | Meaning | Behaviour after a lost commit acknowledgement |
|---|---|---|
| `IDEMPOTENT` | Committing an already committed key is a no-op or an overwrite with identical, verified content. The sink can answer `YES` or `NO` when asked whether a batch is committed. | The batch is reconciled: it is adopted if the destination holds it, committed otherwise. **Exactly once.** |
| `AT_LEAST_ONCE` | A re-commit may duplicate the batch. The sink cannot tell whether a batch is committed (`UNKNOWN`). | The resume is refused with `CHECKPOINT_UNCERTAIN`, unless you accept duplicates with `BatchOptions.acceptingDuplicates()`; the batch may then be delivered twice. |

Exactly-once delivery is claimed only for `IDEMPOTENT` sinks. For typed sinks the same distinction is expressed by the
`TypedBatchSink.Capability` values `DURABLE_BATCHES` (required for BATCH publication) and `IDEMPOTENT`.

| Sink | Guarantee |
|---|---|
| `FileBatchSink` (serialized records) | `IDEMPOTENT`: a part that already exists is accepted only with identical content |
| `ReferenceTypedSink.batches(dir)` | `IDEMPOTENT` |
| `ArrowTypedSink.batches(dir, ...)` | `IDEMPOTENT`: parts are read back and their typed content digested |
| `ParquetTypedSink.batches(dir, ...)` | `IDEMPOTENT`: parts are read back and their typed content digested |
| `JdbcTypedSink` with `atLeastOnceBatches()` | `AT_LEAST_ONCE` |
| `JdbcTypedSink` with `idempotentBatches(...)` | `IDEMPOTENT`, through a marker table, under the ownership assumptions in [JDBC](../integrations/jdbc.md) |
| `JdbcTypedSink` with `markerRecoveryBatches(...)` | `IDEMPOTENT`, with the database as the recovery record (below) |

## Incompatible checkpoints are refused

A checkpoint is bound to the canonical identity of its run. Every one of these must be unchanged for a resume:

- the source: its kind (plain or gzip), absolute path, length, full SHA-256 and gzip limits;
- the parser profile and every configured `XmlLimits` value;
- the compiled plan and its output format, and the values of its variables (`Bindings`);
- the native validation schema and policy, if any;
- the typed mapping (`BatchSchema`), for typed runs;
- the sink's identity and guarantee;
- the batch size (`batchRecords`).

If anything differs, the run is refused before anything is written: `Pipeline.runBatches` and
`Pipeline.runTypedBatches` throw an `XmlException` with code `CHECKPOINT_MISMATCH`. A checkpoint is never resumed
silently with another configuration, and it is never reset automatically.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/CheckpointRecoveryExample.java#mismatch -->
```java
// Another batch size (or another source, plan, mapping, schema or sink) against the same checkpoint:
try {
    Pipeline.runBatches(engine, plan, XmlSource.path(input), new FileBatchSink(out, "ndjson"),
            PipelineOptions.staged(), BatchOptions.of(50, BatchOptions.sidecar(out)));
} catch (XmlException e) {
    // e.code() == XmlErrorCode.CHECKPOINT_MISMATCH: refused before anything was written;
    // the committed batches stay as they are
}
```

The same refusal applies to a corrupt checkpoint, to a checkpoint written in an older format (they are not migrated),
and to a complete checkpoint whose destination no longer holds the matching manifest. Durable output is never
overwritten or recreated without an explicit decision: to start over, delete both the output and the checkpoint
directory.

## Exclusive ownership

A batch run takes an operating-system file lock on its checkpoint directory before reading the checkpoint, and the
file-based sinks lock their output directory when they open. The lock file (`.xmlengine.lock`) is created once and
never deleted; the lock itself is released on every exit path and by the operating system when the process dies.
A second run on the same checkpoint directory or output directory, in the same JVM or another process, fails with
`RUN_IN_PROGRESS`. A directory that already holds parts or a manifest is refused to a run that is not a resume
(`OUTPUT_EXISTS`).

## Cancellation and failures

`PipelineOptions.withControl(RunControl)` cancels a batch run cooperatively (checked between records). A cancelled,
failed or invalid run keeps its committed prefix: `lastCommittedBatch()` and `committedRecords()` say how far it got.
Cancellation never rolls back committed batches.

## Database-marker recovery (opt-in, JDBC only)

By default the local checkpoint file is the recovery record, written durably after every committed batch. With
`JdbcOptions.markerRecoveryBatches(markerTable)` the database becomes the authoritative recovery record instead:

- each batch's rows and its marker row (batch key, record range, row count, typed digest, status) commit in **one
  database transaction**;
- the engine keeps one local *run record* per run (identity binding and lock), written at start and at completion,
  instead of a durable checkpoint per batch;
- every run reads the committed prefix from the marker table, verifies it is contiguous and consistent, and verifies
  it again by replay before continuing. A batch is skipped only when the database holds its committed marker and the
  replay reproduced its digest;
- if the local run record is lost, the identical run resumes from the database and writes nothing that is already
  committed.

The guarantee is per-batch atomicity, exactly-once delivery of every batch under the ownership assumptions, and a
committed, verified, contiguous prefix after any failure. It is **not** whole-document atomicity; use the default
`stagedDocument()` profile for that. Details, supported databases and the marker table:
[JDBC](../integrations/jdbc.md#database-marker-recovery-opt-in).

## Operational notes

- **Publish sources immutably** (write, then rename). Acquisition compares size, modification time and file key
  before and after copying and fails with `SOURCE_CHANGED` on a difference, but it cannot prove a coherent copy of a
  file that is modified in place.
- **Resumes re-read committed output.** Every resume and every completion verifies all committed batches, so the cost
  grows with the committed output.
- **Orphaned spool files.** After a process kill, a private spool named `xmlith-snapshot-*.spool` may remain in the
  staging directory. It holds a copy of the input and can be deleted whenever no run is active.
- **Moving the input** changes its absolute path and therefore the run identity.

## Related pages

- [Typed batches](typed-batches.md)
- [JDBC](../integrations/jdbc.md), [Apache Arrow](../integrations/arrow.md), [Parquet](../integrations/parquet.md)
- [Error codes](../reference/error-codes.md)
- [Known limitations](../operations/known-limitations.md)
