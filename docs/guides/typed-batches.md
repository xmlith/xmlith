---
title: Typed batches
parent: Guides
nav_order: 10
---

# Typed batches
{: .no_toc }

Typed batches turn the records of a record transform into typed, columnar rows for a destination such as Apache
Arrow, Parquet or a database table. The conversion is exact and every potentially lossy decision is made explicitly in
code. The engine produces the rows; a `TypedBatchSink` writes them.

1. TOC
{:toc}

## Overview

A typed run has three parts:

1. a **record transform** compiled with `toSink()`, which selects records and fields;
2. a **typed mapping** (`TypedMapping` → `BatchSchema`), which fixes the column types and every decision about
   precision, time zones and nulls;
3. a **sink** (`TypedBatchSink`): `ArrowTypedSink`, `ParquetTypedSink`, `JdbcTypedSink`, the JDK-only
   `ReferenceTypedSink`, or your own.

| Entry point | Publication | Returns |
|---|---|---|
| `Pipeline.runTyped(engine, plan, source, schema, sink, options, typedOptions)` | STAGED (`PipelineOptions.staged()`) or PROVISIONAL (`provisional()`) | `TypedReport` |
| `Pipeline.runTypedBatches(engine, plan, source, schema, sink, options, batchOptions, typedOptions)` | BATCH, with checkpoints | `BatchReport` |

Typed runs execute sequentially on the calling thread; the engine calls the sink in order on that thread.

## Defining the mapping

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TypedBatchesExample.java#mapping -->
```java
TransformPlan plan = Transform.records("/orders/o", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("amount", "amount", FieldType.DECIMAL)
        .field("day", "day", FieldType.DATE)
        .toSink();                               // typed batches need a sink-format record transform
BatchSchema schema = TypedMapping.of(plan)
        .decimal("amount", 10, 2)                // DECIMAL needs an explicit precision and scale (or text())
        .build();
```

Defaults are lossless where a lossless choice exists. Everything else must be decided, otherwise `build()` fails with
an `IllegalArgumentException` that names the first problem, before any input is read:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TypedBatchesExample.java#undecided -->
```java
try {
    TypedMapping.of(plan).build();               // no decision for the DECIMAL column
} catch (IllegalArgumentException e) {
    // rejected before any input is read
}
```

| Source field | Required decision | Options |
|---|---|---|
| `DECIMAL` | precision and scale, or text | `decimal(col, p, s)` with p up to 76; `decimal(col, p, s, RoundingMode)` to allow rounding of inexact values (otherwise rejected); `text(col)` for a lossless textual column |
| `BIG_INTEGER` | precision, or text | `integer(col, p)` (DECIMAL(p, 0)); `text(col)` |
| `OFFSET_DATE_TIME` | how to keep the offset | `offsets(OffsetPolicy.INSTANT_WITH_OFFSET)` adds `<col>__offset` with the original offset in seconds (lossless); `offsets(OffsetPolicy.INSTANT_ONLY)` drops it |
| `DATE_TIME`, `OFFSET_DATE_TIME` | none (unit defaults to microseconds) | `timestamps(TimestampUnit.MILLIS / MICROS / NANOS)`, per column or for all; `allowTemporalTruncation()` floors finer fractions instead of rejecting them |
| A field that can be both missing and `xsi:nil` | how to keep them apart | `presenceColumn(col)` or `presenceColumns()` adds `<col>__presence` (lossless); `collapseMissingAndNil(col)` maps both to null (lossy) |
| `DOUBLE` | none | `rejectNonFinite(col)` or `rejectNonFinite()` turns NaN and ±infinity into conversion errors |

Repeated (`many`) and nested (group) fields are not supported by typed batches and are rejected; schemas are flat.

### Column kinds

| Source `FieldType` | `ColumnKind` | Value |
|---|---|---|
| `INT` | `INT32` | `int` |
| `LONG` | `INT64` | `long` |
| `DOUBLE` | `FLOAT64` | IEEE double; NaN, ±infinity and −0.0 are preserved unless rejected |
| `BOOLEAN` | `BOOLEAN` | |
| `DECIMAL`, `BIG_INTEGER` | `DECIMAL` (or `STRING` with `text`) | exact unscaled value at the column scale, 16 bytes for p ≤ 38, 32 bytes for p ≤ 76 |
| `STRING` | `STRING` | UTF-8, as produced (never normalized) |
| `DATE` | `DATE` | days since 1970-01-01 |
| `DATE_TIME` | `TIMESTAMP_LOCAL` | time-zone-free timestamp in the column unit |
| `OFFSET_DATE_TIME` | `TIMESTAMP_INSTANT` (+ `OFFSET_SECONDS` companion) | UTC instant in the column unit |
| companion `<col>__presence` | `PRESENCE` | never null: 0 `MISSING`, 1 `NIL`, 2 `PRESENT_EMPTY`, 3 `PRESENT_VALUE` |

An empty string is a value, not a null; zero and false are values; a declared default is a value. The value column is
null for `MISSING` and `NIL`.

## Conversion errors

A value that does not fit its column (decimal overflow, inexact rescaling, a timestamp out of range, a rejected
non-finite double) is a conversion error. By default (`OnError.FAIL`) it ends the run and, with STAGED publication,
nothing is published:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TypedBatchesExample.java#fail -->
```java
CollectingSink sink = new CollectingSink();
TypedReport failed = Pipeline.runTyped(engine, plan, XmlSource.bytes(XML), schema, sink,
        PipelineOptions.staged(), TypedOptions.defaults());
// failed.committed() is false: 12345678901.00 does not fit DECIMAL(10,2); the sink published nothing
```

With `TypedOptions.rejectingRecords()` (`OnError.REJECT_RECORD`) the record is excluded and counted, and the first
error is kept:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TypedBatchesExample.java#reject -->
```java
CollectingSink lenient = new CollectingSink();
TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.bytes(XML), schema, lenient,
        PipelineOptions.staged(), TypedOptions.defaults().rejectingRecords());
// report.committed() is true; report.rows() == 2, report.rejected() == 1,
// report.firstRejection() describes the overflow
```

In a BATCH run, rejected records are excluded from the destination rows: a complete run has
`committedRecords() == emitted() - typed().rejected()`, and a batch whose records were all rejected carries zero rows.

## Bounds and memory

`TypedOptions` bounds one typed run:

| Option | Default | Meaning |
|---|---|---|
| `maxChunkRows` | 8,192 | rows per chunk handed to the sink |
| `maxChunkBytes` | 8 MiB | data bytes per chunk; a single larger row fails with `OUTPUT_SIZE_LIMIT` |
| `maxMemoryBytes` | 64 MiB | the run's `BatchMemory`, shared by the chunk builder and any adapter that attaches to it |
| `onConversionError` | `FAIL` | or `REJECT_RECORD` (`rejectingRecords()`) |
| `digest` | false | STAGED and PROVISIONAL runs: also compute the canonical typed digest (`TypedReport.sha256()`); BATCH runs always digest every batch |

`PipelineOptions.maxOutputBytes` bounds the logical typed bytes of the run. Memory that a destination library manages
itself (for example Arrow's off-heap allocator) has its own explicit limit; see each integration page.

## Publication and sink capabilities

Each sink declares `TypedBatchSink.Capability` values, and the engine checks them before any output. An unsupported
mode is rejected with an `IllegalArgumentException`.

| Capability | Meaning |
|---|---|
| `STAGED_DOCUMENT` | STAGED: the whole document is one group, published atomically after complete parsing and validation |
| `PROVISIONAL` | Rows are delivered as they are produced; a failure leaves delivered rows (not atomic) |
| `DURABLE_BATCHES` | BATCH: durable per-batch commits with reconciliation and verified completion |
| `IDEMPOTENT` | The sink reliably answers whether a batch is committed: exactly once with checkpoints (otherwise at least once) |
| `DESTINATION_RECOVERY` | BATCH: the destination's transactional markers are the authoritative recovery record |

| Sink | Capabilities |
|---|---|
| `ReferenceTypedSink.file(path)` | `STAGED_DOCUMENT` |
| `ReferenceTypedSink.batches(dir)` | `DURABLE_BATCHES`, `IDEMPOTENT` |
| `ArrowTypedSink.file` / `stream` / `batches` | `STAGED_DOCUMENT` / `PROVISIONAL` / `DURABLE_BATCHES` + `IDEMPOTENT` |
| `ParquetTypedSink.file` / `batches` | `STAGED_DOCUMENT` / `DURABLE_BATCHES` + `IDEMPOTENT` |
| `JdbcTypedSink` | depends on the delivery profile; see [JDBC](../integrations/jdbc.md) |

`ReferenceTypedSink` needs nothing beyond the JDK. It writes the canonical typed lines of each row, which makes it
useful for tests and for comparing destinations:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TypedBatchesExample.java#reference-sink -->
```java
Path file = dir.resolve("orders.typed");
TypedReport staged = Pipeline.runTyped(engine, plan, XmlSource.bytes(XML), schema,
        ReferenceTypedSink.file(file), PipelineOptions.staged(),
        TypedOptions.defaults().rejectingRecords().withChunk(1_024, 1L << 20).withMaxMemoryBytes(16L << 20));

Path parts = dir.resolve("orders-parts");
BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.bytes(XML), schema,
        ReferenceTypedSink.batches(parts), PipelineOptions.staged(),
        BatchOptions.of(2, BatchOptions.sidecar(parts)), TypedOptions.defaults().rejectingRecords());
```

BATCH publication, resume and delivery guarantees are described in [Checkpoint and recovery](checkpoint-recovery.md).

## Writing your own sink

The engine drives a sink on one thread, in order:

```text
open -> ( beginBatch -> accept* -> prepare -> commit | discard )* -> completed / complete | abort -> close
```

A *group* is one durable commit unit: one batch in a BATCH run, or the whole document with STAGED and PROVISIONAL
publication. A group arrives as any number of bounded chunks. Chunks are **borrowed**: a `TypedBatch` and every array
it returns are valid only during `accept`, so copy what you keep. A STAGED sink must not make anything visible before
`commit`.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TypedBatchesExample.java#custom-sink -->
```java
/** Collects "id=amount" lines; publishes them only when the engine commits the whole document. */
static final class CollectingSink implements TypedBatchSink {
    final List<String> published = new ArrayList<>();
    private final List<String> pending = new ArrayList<>();
    private int id;
    private int amount;

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.of(Capability.STAGED_DOCUMENT);
    }

    @Override
    public String identity() {
        return "collecting-sink";
    }

    @Override
    public void open(BatchSchema schema, BatchSink.Run run) {
        id = schema.indexOf("id");
        amount = schema.indexOf("amount");
    }

    @Override
    public void beginBatch(BatchSink.BatchId batch) {
        pending.clear();
    }

    @Override
    public void accept(TypedBatch chunk) { // borrowed: copy what you keep before returning
        for (int r = 0; r < chunk.rows(); r++) {
            String value = chunk.isNull(amount, r) ? "null" : chunk.getDecimal(amount, r).toPlainString();
            pending.add(chunk.getLong(id, r) + "=" + value);
        }
    }

    @Override
    public void commit(BatchSink.BatchId batch, long logicalBytes, String sha256) {
        published.addAll(pending);
    }

    @Override
    public void discard(BatchSink.BatchId batch) {
        pending.clear();
    }

    @Override
    public BatchSink.Committed committed(BatchSink.BatchId batch, String sha256) {
        return BatchSink.Committed.UNKNOWN; // only needed for DURABLE_BATCHES
    }

    @Override
    public void abort(XmlException cause) {
        pending.clear();
    }

    @Override
    public void close() {
    }
}
```

For BATCH publication a sink must also declare `DURABLE_BATCHES`, answer `committed(id, sha256)` from what the
destination really holds, and implement `complete` and `completed` to publish and verify its final state. Declare
`IDEMPOTENT` only if `committed` reliably answers `YES` or `NO`. A sink that keeps heap buffers can account them in the
run's budget by overriding `attach(BatchMemory)`.

## Related pages

- [Apache Arrow](../integrations/arrow.md), [Parquet](../integrations/parquet.md), [JDBC](../integrations/jdbc.md)
- [Checkpoint and recovery](checkpoint-recovery.md)
- [Migrating hand-written CSV and ETL code](../migration/typed-outputs.md)
