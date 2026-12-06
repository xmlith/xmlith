---
title: Typed outputs (CSV and ETL code)
parent: Migration guides
nav_order: 9
---

# Migrating hand-written CSV and ETL code
{: .no_toc }

Extraction jobs often parse XML, convert values by hand and write CSV files, columnar files or database rows with
their own code. Xmlith replaces that code with one record transform, one explicit typed mapping and an adapter for
the destination.

1. TOC
{:toc}

## One mapping, several destinations

Declare the records and fields once, and decide every potentially lossy conversion (decimal precision, time zones,
nulls) explicitly:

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

The same plan and mapping then write to any typed destination.

**Apache Arrow IPC** (`xmlith-arrow`):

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

**Parquet** (`xmlith-parquet`, experimental, Hadoop-free):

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

**A database table** (`xmlith-jdbc`, any verified database, driver supplied by you; `PLAN` and `SCHEMA` are the
plan and mapping above, held in constants):

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JdbcExample.java#staged -->
```java
JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders")
        .dialect(JdbcDialect.H2)      // explicit; verified against the database product at open
        .stagedDocument());           // the default profile: one transaction for the whole document
TypedReport report = Pipeline.runTyped(engine, PLAN, XmlSource.path(input), SCHEMA, sink,
        PipelineOptions.staged(), TypedOptions.defaults());
if (!report.committed()) {
    throw report.transform().failure(); // nothing was inserted
}
```

For text formats (NDJSON, JSON, RFC 4180 CSV, XML records), the record transform writes the output itself; see
[Migrating from StAX](from-stax.md#step-3-declare-the-extraction) and [Transformations](../guides/transformations.md).

## What you gain

| Hand-written code | Xmlith |
|---|---|
| values converted with `Double.parseDouble` or `new BigDecimal` per cell | exact conversion into typed columns; overflow and inexact rescaling are errors unless you choose otherwise |
| time zones applied implicitly | explicit `OffsetPolicy` and timestamp unit; no JVM or session time zone involved |
| missing, nil and empty values collapsed to null | an explicit decision per column, or a lossless presence column |
| a partial file or table after a failure | STAGED publication: nothing visible unless the whole document succeeded |
| restart from scratch after a failure | checkpointed batches that resume after the last committed batch |

## Next steps

- [Typed batches](../guides/typed-batches.md): the mapping rules, conversion errors and writing your own sink.
- [Apache Arrow](../integrations/arrow.md), [Parquet](../integrations/parquet.md), [JDBC](../integrations/jdbc.md).
- [Restartable jobs](restartable-jobs.md).
