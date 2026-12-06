---
title: JDBC
parent: Integrations
nav_order: 3
---

# JDBC
{: .no_toc }

The optional `xmlith-jdbc` module writes [typed batches](../guides/typed-batches.md) into an **existing** database
table through `io.github.xmlith.jdbc.JdbcTypedSink`. Rows are inserted with a prepared, parameterized `INSERT`, and
every value is bound with its native JDBC type, never as text. One shared implementation serves every database; a
small `JdbcDialect` holds what differs.

1. TOC
{:toc}

## Installation

```xml
<dependency>
  <groupId>io.github.xmlith</groupId>
  <artifactId>xmlith-jdbc</artifactId>
  <version>0.9.0-SNAPSHOT</version>
</dependency>
```

The module uses only `java.sql` and `javax.sql`. **No JDBC driver is bundled** or declared as a dependency: you choose
the driver, add it to your application and hand the sink a `javax.sql.DataSource` or a `ConnectionSource` (a function
that opens a new connection on every call). The sink owns and closes every connection it obtains.

Not provided, by design: an ORM, schema migrations, connection pooling, XA transactions, query generation, bulk
loaders and upserts. The sink never creates or alters a table.

## Supported databases

Support is claimed only for the databases and drivers below, each verified by the project's integration test suite
(the same parameterized tests on every database, plus database-specific tests where behaviour differs) on Java 21 and
Java 25. The project's tests start each server in a Docker container through Testcontainers, with the image pinned by
digest.

| Database (tested version) | Driver tested | `STAGED_DOCUMENT` | `BATCHES_AT_LEAST_ONCE` | `BATCHES_IDEMPOTENT` | `BATCHES_MARKER_RECOVERY` |
|---|---|---|---|---|---|
| PostgreSQL 17.6 | pgjdbc 42.7.15 | verified | verified | verified | verified |
| Oracle AI Database 26ai Free 23.26.4 | ojdbc11 23.26.4.0.0 | verified | verified | verified | verified |
| MySQL 8.4.13 | MariaDB Connector/J 3.5.11 ¹ | verified | verified | verified | verified |
| MariaDB 11.8.10 | MariaDB Connector/J 3.5.11 | verified | verified | verified | verified |
| SQL Server 2022 CU28 (16.00.4325) | mssql-jdbc 13.6.3.jre11 | verified ² | verified ² | verified ² | verified ² |
| H2 2.3.232, embedded ³ | H2 2.3.232 | verified | verified | verified | verified |
| SQLite 3.54.1 ⁴ | sqlite-jdbc 3.54.1.0 | subset | subset | not certified | refused |

1. **MySQL** was verified through MariaDB Connector/J. MySQL Connector/J (licensed GPL-2.0) is not used by the
   project's tests, so a deployment with MySQL Connector/J is not verified.
2. **SQL Server** has no ARM64 container image; it was verified as an x86-64 container running under emulation. Every
   functional test passed; a run on a native x86-64 host has not been recorded.
3. **H2** is supported for development and tests only. It is not a substitute for a production database.
4. **SQLite** is a lightweight subset: STRICT tables only; integers, booleans, finite doubles and strings, with decimals
   mapped as text; decimal and temporal column types are rejected when the sink opens. STAGED and at-least-once
   delivery, lost-acknowledgement reconciliation, replay and rollback are tested. Concurrent submission, session loss
   and cancellation are not (SQLite is a single-writer database: a second writer gets `SQLITE_BUSY` instead of
   waiting), so the idempotent profile is not certified there. The marker-recovery profile is refused on SQLite.

Version requirements stated by the dialects (for example PostgreSQL 12 or later) describe what the dialect code
expects; only the versions in the table were tested.

## The dialect

Select the dialect explicitly with `JdbcOptions.dialect(JdbcDialect.POSTGRESQL)` (also `ORACLE`, `MYSQL`, `MARIADB`,
`H2`, `SQLITE`, `SQLSERVER`); it is still verified against the database product when the sink opens, and a mismatch is
refused. Without it, the dialect is detected from the driver metadata (MariaDB is told from MySQL by its version
string). **An unknown database product is refused**; nothing is ever assumed.

The dialect setting is part of the sink identity: an explicit dialect and a detected one give different identities, so
changing it refuses the resume of an existing checkpoint (`CHECKPOINT_MISMATCH`).

## Delivery profiles

`JdbcOptions` selects one of four `JdbcOptions.Delivery` profiles. They give different guarantees; choose deliberately.

| Profile (`JdbcOptions`) | `Delivery` | Entry point | Transactions | Guarantee |
|---|---|---|---|---|
| `stagedDocument()` (default) | `STAGED_DOCUMENT` | `Pipeline.runTyped` with STAGED | one for the whole document | **Whole-document atomicity**: committed only after complete parsing and validation; any failure, cancellation or disconnection before the commit leaves **zero rows** |
| `atLeastOnceBatches()` | `BATCHES_AT_LEAST_ONCE` | `Pipeline.runTypedBatches` | one per batch | Per-batch atomicity and a durable committed prefix. A batch whose commit acknowledgement was lost may be delivered again; the engine refuses such a resume (`CHECKPOINT_UNCERTAIN`) unless you accept duplicates (`BatchOptions.acceptingDuplicates()`) |
| `idempotentBatches(markerTable)` | `BATCHES_IDEMPOTENT` | `Pipeline.runTypedBatches` | one per batch: data rows **and** a marker row | Per-batch atomicity and **exactly-once** delivery under the ownership assumptions below |
| `markerRecoveryBatches(markerTable)` (opt-in) | `BATCHES_MARKER_RECOVERY` | `Pipeline.runTypedBatches` | one per batch: data rows **and** a marker row | As `idempotentBatches`, with the marker table as the authoritative recovery record. Committed-prefix guarantee, **not** whole-document atomicity |

{: .important }
Only `stagedDocument()` gives whole-document atomicity. The three batch profiles commit a batch at a time: after a
failure the table holds a committed prefix of the document until a resumed run completes it.

The mapping used in the examples below:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JdbcExample.java#plan -->
```java
static final TransformPlan PLAN = Transform.records("/orders/o", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("amount", "amount", FieldType.DECIMAL)
        .field("day", "day", FieldType.DATE)
        .toSink();
static final BatchSchema SCHEMA = TypedMapping.of(PLAN).decimal("amount", 10, 2).build();
```

### Whole document in one transaction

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

The transaction is bounded by `maxRowsPerTransaction` (default 1,000,000); a larger document fails with
`OUTPUT_SIZE_LIMIT` and is rolled back. Use a batch profile for larger documents.

A STAGED run has no reconciliation record: if `Connection.commit()` itself fails, the outcome is reported as
`OUTPUT_COMMIT_UNKNOWN` (`TransformReport.Status.COMMIT_UNKNOWN`) and your application must check the table.

### Exactly-once batches with a marker table

Provision the marker table once, explicitly; the sink only verifies it:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JdbcExample.java#idempotent -->
```java
// provision the marker table once, explicitly (the sink verifies it but never creates anything)
try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
    s.execute(JdbcTypedSink.markerTableDdl(JdbcDialect.H2, null, "orders_batches"));
}
JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders")
        .dialect(JdbcDialect.H2)
        .idempotentBatches("orders_batches")
        .destination("orders-db")          // stable label of this database, part of the sink identity
        .maxRowsPerExecute(1_000));
sink.verify(SCHEMA);                       // every open-time check, before the engine writes a checkpoint
BatchReport report = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, sink,
        PipelineOptions.staged(), BatchOptions.of(4, checkpointDirectory), TypedOptions.defaults());
if (!report.complete()) {
    throw report.failure();                // committed batches stay; rerun the same call to resume
}
```

`JdbcTypedSink.markerTableDdl(dialect, schema, table)` returns the DDL for each dialect. For PostgreSQL:

```sql
CREATE TABLE "xmlith_batches" (
  "batch_key"    text NOT NULL PRIMARY KEY,
  "run_id"       text NOT NULL,
  "run_identity" text NOT NULL,
  "batch_index"  bigint NOT NULL,
  "typed_sha256" text NOT NULL,
  "row_count"    bigint NOT NULL,
  "committed_at" timestamptz NOT NULL
)
```

How it works:

- There is one marker row per committed batch: its key is the engine's idempotency key, with the canonical typed
  digest of the batch and the number of rows inserted. One completion row per run (key `complete:<run identity>`)
  records the number of batches, the digest chain and the committed rows.
- **The marker is claimed first.** When a batch begins, the sink inserts its marker in the batch's transaction before
  any data row; the commit sets the digest and row count and commits rows and marker together. A concurrent submitter
  of the same key waits on the primary key, then gets a duplicate-key error and sends no data row. No upsert is used.
- **Reconciliation** reads the marker on a fresh connection: no marker means not committed, the same digest means
  committed, another digest means `CHECKPOINT_MISMATCH`.
- **Batch keys derive from the run identity** (source SHA-256, plan, mapping, sink identity, batch size), not from
  the checkpoint. Delivering the identical document again, even with a new checkpoint directory, writes no row: every
  batch is found already committed when it begins. The engine has no checkpoint for that run, so its `BatchReport`
  is `COMPLETE` and counts the batches in `batchesCommitted()`; the sink shows what really happened:
  `JdbcTypedSink.rowsWritten()` is 0 and `duplicateGroups()` counts the batches found committed. To load the same
  document again deliberately, delete its rows and its markers (`WHERE run_identity = ...`) together.
- `destination(label)` sets a stable label for the database. It is part of the sink identity and is the only way to
  tell apart two databases with identical schema and table names, because the connection source itself is opaque.

#### Ownership assumptions

Exactly-once delivery is claimed only for the idempotent and marker-recovery profiles on the databases verified for
them, and only while:

1. the rows written under a marker are owned by Xmlith: nothing deletes or changes them, or the marker table, outside
   the documented procedure. The marker **cannot detect** external deletion or modification of data rows;
2. the marker table keeps its primary key on `batch_key` (verified when the sink opens) and uses transactional storage
   (InnoDB is verified on MySQL and MariaDB);
3. the data table has no triggers or rules that write elsewhere or reject rows non-deterministically;
4. the `destination(...)` label, or the schema and table names, distinguish databases that share table names.

### At-least-once batches

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JdbcExample.java#at-least-once -->
```java
JdbcTypedSink sink = new JdbcTypedSink(JdbcOptions.of(dataSource, "orders")
        .dialect(JdbcDialect.H2)
        .atLeastOnceBatches());               // one transaction per batch, no marker table
BatchReport report = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA, sink,
        PipelineOptions.staged(), BatchOptions.of(4, dir.resolve("ck")), TypedOptions.defaults());
// report.guarantee() == BatchSink.Guarantee.AT_LEAST_ONCE
```

Without a marker table, the sink cannot tell whether a batch whose acknowledgement was lost is committed. A resume after
such a loss is refused with `CHECKPOINT_UNCERTAIN` unless the batch options accept duplicates; then the batch is
delivered again. Rerunning a complete checkpoint replays and verifies the digest chain and writes nothing.

## Database-marker recovery (opt-in)

By default, a batch run's recovery record is the local checkpoint file, written durably after every committed batch.
`markerRecoveryBatches(markerTable)` makes the **database's transactional markers** the authoritative recovery record
instead. Nothing else changes: the other profiles keep their behaviour, checkpoint files and guarantees.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JdbcExample.java#marker-recovery -->
```java
try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
    s.execute(JdbcTypedSink.recoveryMarkerTableDdl(JdbcDialect.H2, null, "orders_markers"));
}
JdbcOptions options = JdbcOptions.of(dataSource, "orders")
        .dialect(JdbcDialect.H2)
        .markerRecoveryBatches("orders_markers");   // opt-in: the marker table is the recovery record
BatchReport report = Pipeline.runTypedBatches(engine, PLAN, XmlSource.path(input), SCHEMA,
        new JdbcTypedSink(options), PipelineOptions.staged(),
        BatchOptions.of(4, dir.resolve("run-record")), TypedOptions.defaults());
```

- **Marker table.** `JdbcTypedSink.recoveryMarkerTableDdl(dialect, schema, table)` adds `first_record` and
  `record_count` (the batch's output-record range) and `status` (`PENDING`, `COMMITTED` or `COMPLETE`) to the columns
  above. Provision it explicitly; it is verified when the sink opens (ten columns, primary key exactly `batch_key`).
- **One transaction per batch.** The marker is claimed (`PENDING`), the rows are inserted, the marker is updated to
  `COMMITTED` with digest, record and row counts, and everything commits together.
- **A run record instead of a checkpoint per batch.** The checkpoint directory holds one local run record per run,
  written durably at start and at completion. It binds the directory to the run identity and holds the run lock; it
  never records how many batches are committed. A changed source, plan, variables, mapping, validation, destination or
  batch size is refused against it (`CHECKPOINT_MISMATCH`).
- **Recovery from the database.** Every run reads the committed prefix of its run identity from the marker table in
  one ordered scan on a fresh connection, and refuses (`CHECKPOINT_MISMATCH`, nothing written) a gap, a marker that is
  not `COMMITTED`, a non-contiguous record range, impossible counts, a malformed digest, a completion row describing
  other batches, or more batches than the document produces. The document is then replayed from the start, and the
  replay must reproduce the prefix's digest chain, records and rows. A batch is skipped only when the database holds
  its committed marker and the replay reproduced its digest.
- **Lost run record.** If the checkpoint directory is lost, the identical run resumes from the database and writes
  nothing that is already committed. Not detected: a lost run record together with a changed configuration. The old
  prefix then stays in the table under its own identity; remove it with `DELETE ... WHERE run_identity = ...` on both
  tables.
- **Completion.** Only after the whole document was parsed and validated does the sink re-read every marker, verify
  the chain and counts, and insert the completion row.
- **Supported databases.** PostgreSQL, Oracle, MySQL, MariaDB, H2 and SQL Server (see the table above);
  `JdbcDialect.markerRecoveryVerified()` tells which. The sink refuses the profile on any other dialect, including
  SQLite.
- **Shared marker tables.** The prefix and completion scans select by `run_identity`. When many runs share one marker
  table, add an index on `(run_identity, batch_index)`, or use one marker table per destination. On SQL Server the
  generated DDL already declares that index.

The guarantee is per-batch atomicity, exactly-once delivery of every batch under the ownership assumptions, and a
committed, verified, contiguous prefix after any failure. It is not whole-document atomicity. See also
[Checkpoint and recovery](../guides/checkpoint-recovery.md).

## Rules common to all profiles

- Rows are sent in JDBC batches of `maxRowsPerExecute` (default 1,000). A transaction is bounded by
  `maxRowsPerTransaction` (default 1,000,000; exceeding it is `OUTPUT_SIZE_LIMIT` and rolls back).
- A failure before `Connection.commit()` (insert, constraint, marker, disconnection, a driver's unchecked exception)
  rolls the transaction back: nothing of that batch (or document) remains, including rows already executed. It is
  reported as `SINK_IO_ERROR`.
- A failure inside `Connection.commit()` is `OUTPUT_COMMIT_UNKNOWN`. The sink **never retries** it; only a resumed
  batch run reconciles it.
- Cancellation (`RunControl`) is checked between records: STAGED rolls back, the batch profiles keep the committed
  prefix.
- `statementTimeoutSeconds(n)` bounds every statement. Isolation is READ COMMITTED (SQLite: its serializable default).
- Diagnostics carry the SQLState, its class and the vendor code, never the server message, which may quote row values.
  The driver exception is kept only as the cause.

## Checks before any row is written

When the sink opens, and when you call `JdbcTypedSink.verify(schema)` (the same checks, without a run), it verifies:

| Check | Failure |
|---|---|
| An explicit dialect matches the product; otherwise the product is a known dialect | `SINK_IO_ERROR` |
| Session and database: PostgreSQL UTF8, Oracle AL32UTF8, MySQL and MariaDB strict `sql_mode`, H2 REGULAR mode, SQLite UTF-8 | `SINK_IO_ERROR` |
| The data table exists as a supported kind (for example an InnoDB base table on MySQL and MariaDB, a STRICT table on SQLite) and has every mapped column | `SINK_IO_ERROR` |
| Each column type stores the mapped kind losslessly | `TRANSFORM_UNSUPPORTED` |
| The mapping is representable by the dialect, or the explicit lossy decision was made | `TRANSFORM_UNSUPPORTED` |
| Names are valid for the dialect; renamed columns exist; no two typed columns target one SQL column | `TRANSFORM_UNSUPPORTED` |
| Batch profiles with markers: the marker table exists with the expected columns and primary key, and is not the data table | `SINK_IO_ERROR` |

Call `verify(schema)` before a batch run: it catches a wrong table or mapping before the engine writes a checkpoint.

**Identifiers** (table, schema, marker and column names) are validated and always quoted with the dialect's quote
character, so they are case-sensitive; values are always bound parameters. Names are never parsed from dotted strings:
use `schema(...)` for the schema. `column(batchColumn, sqlColumn)` renames a typed column.

## Type mapping

Lossless column types per dialect (each one round-trips the test corpus):

| Typed kind | Binding | PostgreSQL | Oracle | MySQL / MariaDB | H2 | SQL Server | SQLite |
|---|---|---|---|---|---|---|---|
| `INT32` | `setInt` | integer, bigint | NUMBER(10), NUMBER(19) | INT, BIGINT (signed) | INTEGER, BIGINT | INT, BIGINT | INTEGER |
| `INT64` | `setLong` | bigint | NUMBER(19) | BIGINT (signed) | BIGINT | BIGINT | INTEGER |
| `FLOAT64` | `setDouble` (Oracle: BINARY_DOUBLE) | double precision | BINARY_DOUBLE | DOUBLE | DOUBLE PRECISION | FLOAT(53) | REAL |
| `BOOLEAN` | `setBoolean` | boolean | BOOLEAN, NUMBER(1) | BOOLEAN | BOOLEAN | BIT | INTEGER |
| `DECIMAL(p,s)` | `setBigDecimal` | numeric(P,S) ¹, numeric | NUMBER(P,S) ¹, NUMBER (p ≤ 38) | DECIMAL(P,S) ¹ (up to 65) | NUMERIC(P,S), DECIMAL(P,S) ¹ | DECIMAL(P,S), NUMERIC(P,S) ¹ (p ≤ 38) | none (map as text) |
| `STRING` | `setString` | text, varchar | VARCHAR2(4000 CHAR), NVARCHAR2, CLOB, NCLOB | LONGTEXT utf8mb4 | CHARACTER VARYING, CHARACTER LARGE OBJECT | NVARCHAR(MAX) | TEXT |
| `DATE` | `setObject(LocalDate)` | date | DATE | DATE | DATE | DATE | none |
| `TIMESTAMP_LOCAL` | `setObject(LocalDateTime)` | timestamp, timestamp(6) | TIMESTAMP(6), TIMESTAMP(9) | DATETIME(6) | TIMESTAMP(6), TIMESTAMP(9) | DATETIME2(6), DATETIME2(7) | none |
| `TIMESTAMP_INSTANT` | `setObject(OffsetDateTime)` at UTC | timestamptz, timestamptz(6) | TIMESTAMP(6) WITH TIME ZONE | DATETIME(6) holding UTC, only with `utcInstantsAsLocalTimestamps()` | TIMESTAMP(6) WITH TIME ZONE | DATETIMEOFFSET(6), (7) | none |
| `PRESENCE` | `setShort` | smallint, integer, bigint | NUMBER(1), NUMBER(5) | SMALLINT, TINYINT | SMALLINT, TINYINT | SMALLINT, TINYINT | INTEGER |
| `OFFSET_SECONDS` | `setInt` | integer, bigint | NUMBER(5), NUMBER(10) | INT, BIGINT | INTEGER, BIGINT | INT, BIGINT | INTEGER |

¹ The column must be wide enough: S ≥ s and P − S ≥ p − s.

Refused examples: a numeric column narrower than the mapping; `varchar(n)` or `char(n)` (they would trim or pad);
`real` or `FLOAT`; a time-zone-free timestamp column for an instant or an offset-aware column for a local value
(session time-zone conversion); Oracle `TIMESTAMP WITH LOCAL TIME ZONE`; MySQL `TIMESTAMP` and unsigned integers;
latin1 strings; SQL Server `VARCHAR(MAX)`. Domains, enums, composites, arrays and user-defined types are not
supported. No JVM or session time zone is involved: `java.time` values are bound and read directly, never
`java.sql.Date` or `java.sql.Timestamp`. Timestamps finer than the column are rejected unless
`allowTimestampTruncation()`, in which case the sink floors them itself (a database would round).

### Lossy decisions

Some databases cannot store every value exactly. Each such case needs an explicit decision, which is part of the sink
identity; without it, opening (or `verify`) fails with `TRANSFORM_UNSUPPORTED` before any row.

| Decision | Needed for | Effect |
|---|---|---|
| a presence column (`TypedMapping.presenceColumn`) | Oracle strings, losslessly | `''` is stored as NULL with presence 2 (present and empty), so readers can restore it |
| `allowEmptyStringAsNull()` | Oracle string columns without a presence column | `''` becomes NULL, indistinguishable from missing or nil |
| `allowNegativeZeroAsZero()` | Oracle, MySQL, MariaDB, H2, SQLite | −0.0 reads back as +0.0 |
| `TypedMapping.rejectNonFinite(col)` | MySQL, MariaDB, SQL Server, SQLite | NaN and ±infinity are conversion errors before any output |
| `utcInstantsAsLocalTimestamps()` | MySQL, MariaDB (no offset-aware type) | the instant's UTC wall-clock time in a DATETIME column; keep the offset with `OffsetPolicy.INSTANT_WITH_OFFSET` |
| `allowTimestampTruncation()` | a unit finer than the column (for example nanoseconds on PostgreSQL) | floored to the column's digits |

### Nulls, empty strings and presence

| Source state | Value column | `<col>__presence` (when mapped) |
|---|---|---|
| missing | NULL | 0 |
| nil (`xsi:nil`) | NULL | 1 |
| present and empty | `''` (Oracle: NULL) | 2 |
| present with a value (including declared defaults) | the value | 3 |

## Database-specific behaviour

- **PostgreSQL** keeps NaN, ±infinity and −0.0 in `double precision` exactly.
- **Oracle** stores `''` as NULL (use a presence column or `allowEmptyStringAsNull()`); doubles are bound as
  BINARY_DOUBLE, so NaN and ±infinity are exact, and −0.0 is stored as +0.0.
- **MySQL and MariaDB** need InnoDB tables and a strict `sql_mode` (MyISAM and a non-strict session are refused). They
  reject NaN and ±infinity and store −0.0 as +0.0. Instants are stored as UTC DATETIME only by explicit decision, and
  only within years 1 to 9999 UTC; values outside are refused (`SINK_IO_ERROR`, batch rolled back). Bounded character
  types are refused.
- **SQL Server** rejects NaN and ±infinity. Because mssql-jdbc 13.6.3 stores some pre-Gregorian values shifted, the
  sink refuses instants before 1582-10-15T00:00Z and local dates and timestamps between 1582-10-05 and 1582-10-14
  (`SINK_IO_ERROR`, batch rolled back).
- **SQLite** silently stores NaN as NULL, so `rejectNonFinite` is required for doubles; non-STRICT tables are refused.
- Temporal values at the edges (years 1 and 9999, daylight-saving gaps and overlaps, an unusual JVM time zone) are
  stored exactly or refused with zero rows; no database stored an altered value in the tests.

## Concurrency and connections

- **One sink instance per run.** A sink is driven on one thread and is not thread-safe; never share one.
- Each run holds one connection for its transactions. The idempotent and marker-recovery profiles also open a fresh,
  short-lived connection for each reconciliation or prefix read, so a broken run connection never decides whether a
  batch is committed. Statements and connections are closed on every path.
- Bound concurrent database runs in your application, for example to half of your connection budget. See
  [Parallel execution](../guides/parallel-execution.md#sizing-guidance).

## How the project verifies databases

The module's own tests run against real servers started with Testcontainers (Docker): PostgreSQL by default, H2 and
SQLite embedded, and the full matrix (Oracle, MySQL, MariaDB, SQL Server) in an extended run. Your application does not
need Docker or Testcontainers.

## Related pages

- [Typed batches](../guides/typed-batches.md)
- [Checkpoint and recovery](../guides/checkpoint-recovery.md)
- [Error codes](../reference/error-codes.md)
- [Known limitations](../operations/known-limitations.md)
