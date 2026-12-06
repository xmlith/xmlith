---
title: Apache Arrow
parent: Integrations
nav_order: 1
---

# Apache Arrow
{: .no_toc }

The optional `xmlith-arrow` module writes [typed batches](../guides/typed-batches.md) as Apache Arrow IPC: one
atomic IPC file, an IPC stream, or a directory of durable, idempotent part files with checkpoints. It is one
`TypedBatchSink`, `io.github.xmlith.arrow.ArrowTypedSink`.

1. TOC
{:toc}

## Installation

```xml
<dependency>
  <groupId>io.github.xmlith</groupId>
  <artifactId>xmlith-arrow</artifactId>
  <version>0.9.0-SNAPSHOT</version>
</dependency>
```

The module declares (it does not bundle or shade) Apache Arrow 20.0.0: `arrow-vector`, `arrow-format`,
`arrow-memory-core` and, at run time, `arrow-memory-unsafe` (the allocation manager; Netty is not used). Their
transitive dependencies are Jackson 2.23, `flatbuffers-java`, `commons-codec` and `slf4j-api`. No other Xmlith module
depends on `xmlith-arrow`, and no Hadoop artifact is involved.

### Required JVM flag

Arrow's memory module needs `java.nio` opened to it, on Java 21 and Java 25 alike. Add this flag to the `java`
command line of applications that use `xmlith-arrow`:

```text
--add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED
```

On the class path, `ALL-UNNAMED` is the effective part, and `--add-opens=java.base/java.nio=ALL-UNNAMED` alone is
enough (this is the form the `xmlith` command-line launcher adds when it finds the Arrow jars). The JVM may then print
`WARNING: Unknown module: org.apache.arrow.memory.core specified to --add-opens`, which is harmless. Without the flag,
the first write fails with an `XmlException` (`SINK_CALLBACK_FAILED`) whose cause, from Arrow, says that
`sun.misc.Unsafe` or `java.nio.DirectByteBuffer.<init>(long, int)` is not available.

Xmlith never sets this flag globally. Other notices you may see:

- On Java 25 the JVM prints deprecation warnings for `sun.misc.Unsafe` methods called by Arrow's memory module. They
  are expected with Arrow 20.0.0; Xmlith's own code does not use `Unsafe`.
- Arrow logs through `slf4j-api`. Without an SLF4J provider, SLF4J prints a one-time "no providers" notice; add a
  provider (for example `slf4j-jdk14`) to see Arrow's log output.

## Mapping

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ArrowExample.java#mapping -->
```java
TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("amount", "amount", FieldType.DECIMAL)
        .field("placed", "placed", FieldType.OFFSET_DATE_TIME)
        .field(FieldSpec.of("note", "note", FieldType.STRING).nillable())
        .toSink();
BatchSchema schema = TypedMapping.of(plan)
        .decimal("amount", 18, 2)                    // Arrow Decimal(18, 2, 128)
        .offsets(OffsetPolicy.INSTANT_WITH_OFFSET)   // Timestamp(MICROSECOND, "UTC") + placed__offset Int(32)
        .presenceColumn("note")                      // note__presence Int(8): MISSING, NIL, empty, value
        .build();
```

One Arrow record batch is written per engine chunk (`TypedOptions.maxChunkRows` / `maxChunkBytes`); the last may be
partial.

| Typed column kind (source `FieldType`) | Arrow type | Notes |
|---|---|---|
| `INT32` (`INT`) | `Int(32, signed)` | |
| `INT64` (`LONG`) | `Int(64, signed)` | |
| `FLOAT64` (`DOUBLE`) | `FloatingPoint(DOUBLE)` | raw IEEE bits: NaN, ±infinity and −0.0 preserved (`rejectNonFinite` makes them errors) |
| `BOOLEAN` | `Bool` | |
| `DECIMAL`, precision up to 38 | `Decimal(p, s, 128)` | exact |
| `DECIMAL`, precision 39 to 76 | `Decimal(p, s, 256)` | exact |
| `STRING` (also `text()` decimals) | `Utf8` | bytes as produced, never normalized |
| `DATE` | `Date(DAY)` | days since the epoch |
| `TIMESTAMP_LOCAL` (`DATE_TIME`) | `Timestamp(unit)` without time zone | microseconds by default; milliseconds or nanoseconds selectable |
| `TIMESTAMP_INSTANT` (`OFFSET_DATE_TIME`) | `Timestamp(unit, "UTC")` | UTC instant |
| `OFFSET_SECONDS` (`<col>__offset`) | `Int(32, signed)` | original offset; null where the value is null |
| `PRESENCE` (`<col>__presence`) | `Int(8, signed)`, not nullable | 0 missing, 1 nil, 2 present and empty, 3 present with a value |

- **Nullability** follows the typed column: required fields and presence columns are not nullable.
- **Nulls.** Arrow has one null. The value column is null for both missing and nil values; declare
  `presenceColumn(col)` to keep them apart, or accept the loss with `collapseMissingAndNil(col)`. An empty string is a
  non-null empty `Utf8` value.
- **Decimals** are never converted through `double` or `BigDecimal` per cell; the exact unscaled values are copied into
  Arrow's 16- or 32-byte slots.
- **Timestamps** are exact epoch counts in the column unit. With nanoseconds, the representable range is
  1677-09-21T00:12:43.145224192 to 2262-04-11T23:47:16.854775807; values outside it are conversion errors. No server
  or JVM time zone is used; only instants carry `"UTC"`.
- **Metadata.** Field metadata: `xmlith.role` (`value`, `presence` or `offset`), `xmlith.sourceType`, `xmlith.kind`.
  Schema metadata: `xmlith.mapping` (the `BatchSchema` identity) and `xmlith.format` (`xmlith-typed-arrow/1`).
- No dictionary encoding, no IPC compression, flat schemas only.

## Publication modes

`ArrowTypedSink` has three factories. A sink object serves exactly one run; the engine closes it.

| Factory | Capability | Publication | On failure |
|---|---|---|---|
| `file(Path, ArrowOptions)` | `STAGED_DOCUMENT` | IPC **file**, written to a private staging file beside the target, synced and published without replacement after the whole document was parsed and validated | nothing is published; an existing target is never replaced (`OUTPUT_EXISTS`) |
| `stream(OutputStream, ArrowOptions)` | `PROVISIONAL` | IPC **stream**; each record batch is flushed as it is written; the end-of-stream marker is written only on success; your stream is never closed | **not atomic**: batches already written stay, without an end-of-stream marker; only the run report says whether the document completed |
| `batches(Path dir, ArrowOptions)` | `DURABLE_BATCHES`, `IDEMPOTENT` | one immutable IPC file per batch (`part-00000000.arrow`, ...), each published without replacement, and `_MANIFEST.json` at completion | committed parts stay; the same call resumes exactly once |

### Single file (STAGED)

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ArrowExample.java#file -->
```java
Path output = dir.resolve("orders.arrow");
ArrowTypedSink fileSink = ArrowTypedSink.file(output, ArrowOptions.defaults());
TypedReport report = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
        fileSink, PipelineOptions.staged(), TypedOptions.defaults());
if (!report.committed()) {
    throw report.transform().failure(); // nothing was published
}
```

Publication needs hard links on the output file system (no-clobber publication); without them the run fails with
`OUTPUT_ATOMIC_UNAVAILABLE`. If the commit of a STAGED file fails, the engine reports `OUTPUT_COMMIT_UNKNOWN` and the
cause carries the sink's code.

### Durable parts with checkpoints (BATCH)

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ArrowExample.java#batches -->
```java
Path parts = dir.resolve("orders-parts");
BatchReport batches = Pipeline.runTypedBatches(engine, plan, XmlSource.path(input), schema,
        ArrowTypedSink.batches(parts, ArrowOptions.defaults().withAllocatorLimit(32L << 20)),
        PipelineOptions.staged(), BatchOptions.of(2, BatchOptions.sidecar(parts)), TypedOptions.defaults());
if (!batches.complete()) {
    throw batches.failure(); // committed parts stay; the same call resumes
}
```

- **Ownership.** The run locks the directory; a second run gets `RUN_IN_PROGRESS`. A directory that holds parts or a
  manifest is refused to a run that is not a resume (`OUTPUT_EXISTS`). Leftover staging files of crashed runs are
  removed when the directory is opened.
- **Reconciliation by content.** To decide whether a batch is committed, the sink reads the part back, checks that its
  Arrow schema is this mapping's and recomputes the canonical typed digest of its rows: equal (committed), absent
  (not committed) or anything else (`CHECKPOINT_MISMATCH`).
- **Completion.** The sink re-reads every part, verifies the digest chain and that no unlisted part exists, then
  publishes `_MANIFEST.json` (format `xmlith-arrow-batches`, version 1: run, identity, mapping, one line per part with
  file SHA-256, typed SHA-256 and rows, totals and chain). Read a part directory only when the manifest exists.

See [Checkpoint and recovery](../guides/checkpoint-recovery.md) for resume and incompatible-checkpoint behaviour.

### Stream (PROVISIONAL)

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ArrowExample.java#stream -->
```java
ByteArrayOutputStream stream = new ByteArrayOutputStream();
TypedReport streamed = Pipeline.runTyped(engine, plan, XmlSource.path(input), schema,
        ArrowTypedSink.stream(stream, ArrowOptions.defaults()), PipelineOptions.provisional(), TypedOptions.defaults());
if (!streamed.committed()) {
    throw streamed.transform().failure(); // the stream may already hold some record batches
}
```

A reader that stops at the end of input sees a valid prefix of the rows, so a consumer must check the run report
before trusting a stream.

## Reading back

`ArrowTypedReader` turns an IPC file or stream back into canonical typed lines (the same encoding as
`ReferenceTypedSink`) or a digest summary, one record batch at a time. Use it for tests and reconciliation:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ArrowExample.java#read-back -->
```java
List<String> rows = ArrowTypedReader.fileLines(output); // canonical typed lines, one per row
```

`ArrowTypedReader.readFile(path, allocator, lines)` and `readStream(in, allocator, lines)` return a `Summary` with
the Arrow schema, row and batch counts and the typed digest.

## Memory

Each sink owns one off-heap Arrow allocator, limited by `ArrowOptions.allocatorLimit()` (default 64 MiB; change it with
`withAllocatorLimit(bytes)`). It bounds the vectors of the chunk being written (released after each record batch) and,
in BATCH mode, the buffers of one record batch while a part is read back. Exceeding it fails the run with
`WORKING_MEMORY_LIMIT`; nothing is published (STAGED), or the batch is not committed (BATCH: raise the limit and
resume).

The allocator does not bound the engine's typed-batch buffers (`TypedOptions.maxMemoryBytes`, a separate budget), Arrow's
small on-heap IPC metadata, the 64 KiB staging write buffer or the JVM heap in general. `peakAllocatedBytes()`,
`leakedBytes()` and `recordBatches()` stay readable on the sink after the run.

## Options and limitations

`ArrowOptions.defaults()` uses the 64 MiB allocator limit and Arrow's default `IpcOption` (metadata V5);
`withIpc(IpcOption)` passes another one through (the legacy stream framing is supported; V4 metadata is not tested).

- No IPC compression (Arrow's codecs need libraries that are not part of this module) and no dictionary encoding.
- Flat schemas only.
- One stream sink writes one document; a sink object serves one run.
- Every resume and every completion re-reads all committed parts.
- The engine's and the allocator's byte budgets are separate and additive.
- The command-line tool can write Arrow files with `xmlith convert --to arrow`; see the [CLI reference](../reference/cli.md).

## Related pages

- [Typed batches](../guides/typed-batches.md)
- [Parquet (Hadoop-free)](parquet.md)
- [Checkpoint and recovery](../guides/checkpoint-recovery.md)
