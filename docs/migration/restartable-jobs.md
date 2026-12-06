---
title: Restartable jobs
parent: Migration guides
nav_order: 10
---

# Migrating ad-hoc restartable jobs
{: .no_toc }

Restartable loads are often built by hand: a counter of processed records stored somewhere, a "skip the first N
records" loop on restart, and hope that nothing was written twice or lost in between. Xmlith's BATCH publication does
this with checkpoints that are verified by content, never by a bare counter.

1. TOC
{:toc}

## After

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

After an interruption, run the same call again. Committed batches are verified against the destination and skipped;
the run continues with the first uncommitted batch:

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

## What changes compared with a hand-made restart

| Hand-made | Xmlith BATCH publication |
|---|---|
| a record counter decides what to skip | the document is replayed from the start and every committed batch is verified by its content digest before it is skipped |
| a changed input file is silently resumed | the source is identified by its full SHA-256; a different source, plan, mapping, sink or batch size is refused with `CHECKPOINT_MISMATCH` |
| two runs may write to the same output | the checkpoint and output directories are locked; a second run gets `RUN_IN_PROGRESS` |
| completion means "the loop ended" | completion is a verified final manifest, published only after the whole document was parsed and validated |
| duplicates after a crash between write and bookkeeping | idempotent sinks reconcile the batch (exactly once); at-least-once sinks refuse to resume unless you accept duplicates |

{: .important }
A batch load is not whole-document atomic: after a failure, the destination holds a committed prefix until a resumed
run completes it. If you need all-or-nothing output, use STAGED publication instead.

The full behaviour, including delivery guarantees and the opt-in database-marker recovery for JDBC, is in
[Checkpoint and recovery](../guides/checkpoint-recovery.md).
