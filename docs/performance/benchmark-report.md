---
title: Benchmark report
parent: Performance
nav_order: 1
---

# Benchmark report
{: .no_toc }

{: .warning }
> **All results on this page are screening results, not certified performance.** They were measured once, in quick
> mode, on a development laptop that the benchmark tools classify as unsuitable for qualification. Formal qualification
> (protocols P1 to P10 on a dedicated bare-metal Linux host, see [Release qualification](qualification.md)) has **not
> been run**. Two protocol targets (P3 and P5) were not met even in screening, and the original JDBC comparison (P10-v1
> J1) failed. Xmlith is not universally the fastest XML library; the per-workload tables below show where it is slower.

1. TOC
{:toc}

## Tested revision

The results come from the engineering candidates prior to the public import. The final engineering candidate prior to
the public import has production code identical to the published code except for package and artifact names (the
`io.github.xmlith` / `xmlith-*` rename, recorded as mechanical). Most headline results (raw parsing, binding,
validation, parallel execution, the 100 GiB run) were measured on the performance-hardening candidate that preceded the
final one. The final candidate changed only a writer name cache, the stylesheet-directory trust check and the opt-in
JDBC database-marker recovery; A/B screening between the two recorded raw parsing at 1.003 of the earlier candidate and
writer throughput at 0.996–0.997, with identical allocation. The P3, P5 and JDBC values in the shortfall section were
measured on the final development line. Nothing was re-measured after the package rename.

## Test environment

| Item | Value |
|---|---|
| Hardware | Apple M5 Pro laptop: 15 cores (5 "Super" + 10 "Performance" cores, no SMT), 24 GiB RAM |
| Operating system | macOS (Darwin 25.5), arm64 |
| Host classification | Screening only: a shared development machine with background load, not an isolated 8-physical-core Linux x86-64 host |
| Java | OpenJDK 21.0.10 (Homebrew build), HotSpot Server VM |
| JMH | 1.37, average-time mode, 1 thread, `gc` and CPU profilers |
| JMH settings used | **Quick mode**: 1 fork, 2 × 1 s warm-up, 3 × 1 s measurement (the frozen protocols prescribe 3 forks, 5 × 2 s warm-up, 8 × 2 s measurement) |
| JVM flags of benchmark forks | `-Xms2g -Xmx2g -XX:+UseParallelGC` (P8 parallel runs: `-Xms6g -Xmx6g -XX:+UseParallelGC`; 100 GiB run: `-Xmx512m`) |
| Corpus | The versioned, deterministically generated benchmark corpus; every document is verified against its SHA-256 before use |
| Build backend | Scalar Java code only (no Vector API, no native code) |

## Comparators

| Comparator | Version | Used for |
|---|---|---|
| JDK built-in StAX (`XMLInputFactory`) | JDK 21.0.10 | Raw parsing |
| Woodstox | 7.3.0 | Raw parsing; hand-written binding contender; JAXB over StAX |
| Aalto XML | 1.4.0 | Raw parsing; hand-written binding contender; asynchronous parsing |
| Jakarta XML Binding reference implementation (JAXB RI) | `jaxb-runtime` 4.0.9, API 4.0.5 | Binding |
| Jackson XML | 2.23.0 | Binding |
| JDK `javax.xml.validation` (XSD 1.0) | JDK 21.0.10 | Validation |
| JDK XPath over DOM, Saxon-HE, VTD-XML | JDK 21.0.10, Saxon-HE 12.9 | Indexed queries (P6) |
| PostgreSQL | 17.6 (container, `fsync=on`, `synchronous_commit=on`) | JDBC rows |

All parsers run namespace-aware, without DTD processing or external entities, and without coalescing. Every
comparison is same-run, same JVM flags and same input bytes.

## Summary

| Area | Workload | Result (screening) | Comparator |
|---|---|---|---|
| Raw parsing | Full event consumption of 7 documents, 100 KiB to 100 MiB | **2.19×** JDK StAX, **1.53×** Woodstox, **1.09×** Aalto (geometric means) | JDK 21.0.10 StAX, Woodstox 7.3.0, Aalto 1.4.0 |
| XML reading (binding) | Whole-document unmarshalling to Java objects, 4 cells | **4.96× to 5.17×** the JAXB RI reference per cell | JAXB RI 4.0.9 |
| XML writing (binding) | Whole-document marshalling, 4 cells | **2.24× to 2.98×** the JAXB RI reference per cell | JAXB RI 4.0.9 |
| Binding, read and write combined | Geometric mean of the 8 cells | **3.614×** JAXB RI; **1.186×** the fastest contender (hand-written Aalto or Woodstox code) | JAXB RI, Jackson XML, hand-written StAX |
| Native XSD validation | Local constraints, 6 valid documents | **2.49×** the faster JDK validation route (geometric mean) | JDK 21.0.10 `javax.xml.validation` |
| Parallel execution | Validate, filter and convert 1 GiB to NDJSON | **4.40×** with 8 workers versus Xmlith with 1 worker | Xmlith itself |
| 100 GiB file | One sequential pass over 100 GiB to NDJSON | 484.3 s, 211.4 MiB/s, managed memory high-water 92,590 bytes, peak RSS 433 MB | none (absolute) |
| Low-allocation streaming | Full raw parse | 12–20 KB allocated per complete parse for 100 KiB to 100 MiB documents | JDK StAX allocates about 16.7 MB parsing the 100 MiB document |

The sections below give the workload definitions, raw numbers and uncertainty for each row.

## Raw parsing

**Workload.** `B01RawEvents.rawEvents`: construct the parser and consume every event of a document held in memory.
The consumer reads every name, attribute value, text, CDATA, comment and processing-instruction code unit exactly once
and folds them into a checksum, so every parser does the same work. Before every trial (untimed) the parser's output
is checked against a canonical event digest computed from the fixture generator's model.

**Input.** The P1 set: C02-100K and C02-1M (mixed content, comments, processing instructions, CDATA), C03-10M and
C03-100M (repeated 20-field transaction records), C04-100M (attribute-heavy rows), C05-100M (namespace declarations and
rebinding), C06-100M (non-ASCII text, CRLF, character references, CDATA).

**Throughput** (geometric mean over the P1 set):

| Parser | MiB/s |
|---|---:|
| JDK StAX | 309.3 |
| Woodstox | 442.2 |
| Aalto | 619.1 |
| Xmlith | 677.3 |

Geometric mean of per-document ratios: Xmlith / JDK **2.190**, Xmlith / Woodstox **1.532**, Xmlith / Aalto **1.094**.

**Per document versus the fastest competitor (Aalto on every document):**

| Document | Xmlith / Aalto | Approximate propagated range |
|---|---:|---|
| C02-100K | 0.991 | 0.882–1.101 |
| C02-1M | 0.938 | 0.785–1.090 |
| C03-10M | 1.328 | 1.260–1.396 |
| C03-100M | 1.324 | 1.203–1.444 |
| C04-100M | 1.101 | 0.957–1.244 |
| C05-100M | 1.107 | 0.909–1.305 |
| C06-100M | 0.942 | 0.887–0.998 |
| C01-10K (latency, outside the set) | 1.026 | 0.995–1.057 |
| C01-1K (latency, outside the set) | **0.608** | 0.533–0.682 |

Xmlith is slower than Aalto on three of the seven documents and much slower on the smallest (1 KiB) message, where
per-parse setup dominates.

**Allocation** (bytes allocated per input byte, C03-100M): Xmlith 0.000 (19,004 bytes per 100 MiB parse), JDK 0.159,
Woodstox 0.253, Aalto 1.151.

**Memory** (separate single-shot run on C03-100M, 100 MiB input held in memory): peak RSS Xmlith 113.8 MB, JDK 93.9 MB,
Woodstox 114.1 MB, Aalto 194.6 MB; Xmlith peak heap 65.8 MB and engine-managed working memory high-water 81,132 bytes.

**Uncertainty.** JMH 99.9 % confidence intervals per row (for example Xmlith C03-100M ±2.1 %, JDK C03-100M ±9.5 %);
per-document ratio ranges propagated from them (above). No interval is computed for the geometric means. One run,
one fork. The benchmark tool's screening verdict for this run is "near threshold (revise/rerun)".

## Data binding: reading and writing XML

**Workload.** `B05BindRead.read`: a byte array to a complete object graph (whole document materialized). `B05BindWrite.write`:
a prebuilt object graph to a complete UTF-8 document. Unmarshaller, reader and writer creation is inside the timed
operation; contexts and codec registries are created once outside it. Xmlith uses codecs generated at build time from
the same Jakarta XML Binding annotations, so every binder fills the same Java classes.

**Input.** C03-1M and C03-10M (transaction model: 3 attributes, 20 child elements, nested object, wrapped list,
optional field; strings, `long`, `int`, `boolean`, `BigDecimal`) and ORD-1M and ORD-10M (orders model with nesting,
lists, nil values and enums; generated deterministically with frozen SHA-256).

**Equivalent output.** Reading: every binder's object graph must have the same digest as the hand-written reference
(null distinct from empty, nil distinct from absent, list order). Writing: every output is parsed back by two
independent readers and must reproduce the source graph's digest. DTDs are disallowed for every reader.

**JAXB RI reference.** For each cell, the faster of the JAXB RI configurations (RI defaults, or RI over Woodstox StAX).
**Fastest contender:** the fastest non-Xmlith row among JAXB RI, Jackson XML and optimized hand-written StAX binders
over Woodstox, Aalto and the JDK; in this run it was the hand-written Aalto binder in all eight cells.

| Direction | Data | Xmlith MiB/s | JAXB RI reference MiB/s | Xmlith / JAXB RI | Xmlith / fastest contender | Allocation, Xmlith / JAXB RI (MB/op) |
|---|---|---:|---:|---:|---:|---|
| Read | C03-1M | 733.0 | 141.7 | **5.172** | 1.309 | 1.65 / 4.86 |
| Read | C03-10M | 745.0 | 144.2 | **5.167** | 1.261 | 16.31 / 48.21 |
| Read | ORD-1M | 619.5 | 124.6 | **4.971** | 1.362 | 1.69 / 6.12 |
| Read | ORD-10M | 627.7 | 126.5 | **4.961** | 1.286 | 16.78 / 60.86 |
| Write | C03-1M | 1621.5 | 553.7 | **2.929** | 1.150 | 0.44 / 1.83 |
| Write | C03-10M | 1540.9 | 516.9 | **2.981** | 1.120 | 4.32 / 18.32 |
| Write | ORD-1M | 927.5 | 413.2 | **2.244** | 1.065 | 0.84 / 3.02 |
| Write | ORD-10M | 938.2 | 416.7 | **2.252** | **0.991** | 7.84 / 30.13 |

Geometric means over all 8 cells: **3.614×** the JAXB RI reference (propagated lower bound 3.025) and **1.186×** the
fastest contender (propagated lower bound 0.918). The benchmark tool rates both geometric means "near threshold" and the
run "not met" (screening: quick mode, one run without a bootstrap interval, and host samples showing other processes
using up to 66.9 % of the CPU, against a 25 % limit for a dedicated host). Allocation is at most 0.340 of the JAXB RI reference on every cell (the reference is the lower-allocating JAXB RI configuration).
On the ORD-10M write cell, a hand-written Aalto serializer is faster than Xmlith. Peak heap was not recorded for this run.

## Native XSD validation

**Workload.** Validate a complete document against an XSD with local constraints only. Xmlith uses its native compiled
schema (`RecordSchema`). The reference is the faster of two JDK routes: the JDK `Validator` over a secure JDK SAX reader,
and a hand-written `Validator.validate(StreamSource)` with secure processing.

**Input.** C03-1M, C03-10M, ORD-1M, ORD-10M, ATTR-1M (attribute-heavy), NEST-1M (deep nesting), plus invalid variants
reported separately.

**Equivalent output.** Every route returns the same verdict on every document; on invalid documents the set of line
numbers carrying errors is identical across routes.

| Document | Xmlith / faster JDK route | Lower bound |
|---|---:|---:|
| C03-1M | 2.594 | 1.181 |
| C03-10M | 2.538 | 1.533 |
| ORD-1M | 2.567 | **0.410** |
| ORD-10M | 2.515 | **0.893** |
| ATTR-1M | 2.677 | 1.658 |
| NEST-1M | 2.107 | 1.450 |

Geometric mean **2.493** (lower bound 1.081). Throughput on C03-10M: Xmlith 486.1 MiB/s, JDK stream route 191.5 MiB/s,
JDK validator over SAX 167.1 MiB/s. Allocation per validation on C03-10M: Xmlith 20,680 bytes; JDK routes 41.2 MB and
69.7 MB. Heap and RSS were not recorded for this run. The benchmark tool's verdict for the validation part as a whole
is "not met (screening)" because of the bridge result below. This result covers only the native XSD
subset; full XSD 1.0 validation runs through the JDK provider, and Xmlith's bridge to it measured 1.061× the JDK
provider alone (lower bound 0.711), which the tool rated "near threshold". No broad XSD speed claim is made.

## Parallel execution

**Workload (W1).** C08-1G (1,073,742,504 bytes of record-oriented XML): native record validation against an XSD
(fail-fast), a filter, and NDJSON output of all 24 fields with typed conversion, written to a SHA-256 hashing stream.
Speedup is throughput with *n* workers divided by throughput with 1 worker of the same build and contract. Five runs per
configuration; the median is reported.

| Configuration | Median time | MiB/s | Speedup |
|---|---:|---:|---:|
| Coordinator only (scan ceiling, no workers) | 1,405.3 ms | 728.7 | n/a |
| 1 worker | 7,524.0 ms | 136.1 | 1.00 |
| 2 workers | 4,206.0 ms | 243.5 | 1.79 |
| 4 workers | 2,301.8 ms | 444.9 | 3.27 |
| 8 workers, ordered | 1,708.3 ms | 599.4 | **4.40** |
| 8 workers, unordered | 1,824.3 ms | 561.3 | 4.12 |

**Equivalent output.** Every ordered run produces the same output digest as the 1-worker run. Run spread: 1 worker
7,514–7,567 ms; 8 workers 1,666–1,742 ms. The laptop has 15 cores of two kinds; the protocol requires an 8-physical-core
host, which was not available. Allocation and memory were not recorded for this workload.

The speedup depends on the workload: a scanner-bound CSV projection (W2, C03-100M) reaches only **1.86×** with 8
workers because the single parsing coordinator is the bottleneck, and the 100 GiB workload below reaches 2.67×.

## 100 GiB processing run

**Workload.** C08-100G: 107,374,182,995 bytes, 159,909,195 records, generated deterministically. The W1 contract
without validation (records to NDJSON, 24 fields) into a SHA-256 and counting stream, with `-Xmx512m`, 256 MiB engine
working memory, and the input and output byte limits raised for the run. One pass, development laptop, JDK 21.0.10.

| Measurement | Result |
|---|---|
| Sequential pass | 484.3 s, **211.4 MiB/s** (0.97 of the 1 GiB rate) |
| Records | 159,909,195 seen, equal to the generator's count; 111,937,343 emitted; 55,291,842,072 bytes of output hashed |
| Engine-managed working memory high-water | **92,590 bytes** |
| Java heap peak | 107.7 MB (limit `-Xmx512m`); 4,753 garbage collections |
| 8 workers, ordered | 181.4 s, 564.4 MiB/s, output digest identical to the sequential pass |
| Byte offsets | Offsets beyond 4 GiB reported exactly (maximum 107,374,182,316), equal to the generator |
| Nonblocking feeder, 64 KiB chunks | Record count equal to the generator |
| Peak RSS (whole four-pass check) | 433 MB (413 MiB); limit of the protocol 1 GiB |

This run met every property of the P7 protocol (managed memory ≤ 256 MiB, RSS ≤ 1 GiB, no lost or duplicated
records), but only as screening: the formal P7 verdict requires two runs on the qualification host and is **not run**.

## Low-allocation streaming

| Measurement | Result |
|---|---|
| Raw parse, allocation per complete parse | 12,561 bytes (C02-100K), 18,203 bytes (C03-10M), 19,004 bytes (C03-100M), 19,897 bytes (C05-100M): flat, independent of document size |
| Raw parse, the same 100 MiB document with other parsers | JDK 0.159, Woodstox 0.253, Aalto 1.151 bytes per input byte (about 16.7 MB, 26.5 MB and 120.7 MB) |
| Raw parse, 1 KiB message | Xmlith 9.67 bytes per input byte, more than Woodstox (4.22) and Aalto (4.04); JDK 19.16 |
| Native validation, C03-10M | 20,680 bytes per validation (JDK routes 41.2 MB and 69.7 MB) |
| Selective extraction (3 of 20 fields) | 0.33 MB per 10 MiB document and 2.89 MB per 100 MiB document: 0.026 and 0.022 of Aalto's allocation |
| 100 GiB run | 92,590 bytes engine-managed high-water |

Allocation is measured with the JMH `gc` profiler (`gc.alloc.rate.norm`). Engine-managed memory is Xmlith's own
reservation accounting; it does not include the JVM heap used by application objects.

## Other screening results and shortfalls

| Protocol | Target | Screening result | Status |
|---|---|---|---|
| P1 raw parsing versus the fastest competitor | ≥ 1.05 | 1.094 (geometric mean; three documents below 1.0) | Point estimate above target; tool verdict near threshold |
| P2 binding | ≥ 1.50× JAXB RI, ≥ 1.00× fastest, allocation ≤ 0.70 | 3.614 / 1.186 / at most 0.340 (allocation ratio per cell) | Point estimates above target; tool verdict near threshold (lower bounds 3.025 and 0.918), run not met |
| **P3** selective extraction, 3 of 20 fields | ≥ 1.50× the fastest hand-written StAX extractor | **1.414**; three later rotated runs **1.407, 1.402, 1.428** | **Not met** (allocation target met) |
| P4 native validation / provider bridge | ≥ 1.00 / ≥ 0.80 | 2.493 / 1.061 (lower bounds 1.081 / 0.711) | Native above target; bridge near threshold |
| **P5** fused transformation | ≥ 1.50× the fastest third-party multi-step pipeline | **1.487**; three later runs **1.469, 1.470, 1.466** | **Not met**; weakest cell nested JSON (0.96–1.03) |
| P6 repeated indexed queries | ≥ 1.00× the fastest of JDK XPath over DOM, Saxon-HE, VTD-XML | 1.709 (one-run lower bound 0.87) | Near threshold |
| P8 parallel | ≥ 3.0× at 8 physical cores | 4.40× | Point estimate above target; host did not have 8 physical cores of one kind |
| P9 nonblocking parsing versus Aalto async | ≥ 1.00 at 4 KiB and 64 KiB chunks | 1.31 / 1.36 (C03-100M) | Point estimate above target |
| P10 Arrow (A1), Parquet uncompressed (Q1), Parquet gzip (Q2) | ≥ 0.90 versus hand-written direct writers | 0.947 / 0.986 / 0.984 | Point estimates above target |
| **P10-v1 J1** JDBC | ≥ 0.90 versus a direct JDBC loop | **0.479** | **Not met** (historical, permanent) |

P3 runs at about 87 % of the raw native scan speed; the projection's own work is about 13 %. The remaining gap of
about 6 % would need changes to the scanner, and the one targeted optimization that was tried was rejected because it
measured no gain. For P5, no candidate change could close the remaining gap of about 2 % without semantic risk.
Both targets stay at 1.50 for formal qualification; they are not waived.

## JDBC comparisons

**P10-v1 J1 (historical failure).** J1 writes XML-derived typed batches into PostgreSQL through `xmlith-jdbc` with
1,000 rows per transaction and a durable file-system checkpoint after every transaction, so a failed run can resume.
Its baseline J1B is a direct prepared-statement loop that commits every 1,000 rows and writes no recovery evidence at
all. J1 reached **0.479** of J1B: **not met**. The comparison has unequal guarantees, but the result stands as recorded
and will be reported alongside every future qualification. Earlier screening runs gave 0.493, 0.458 and 0.491.

**P10-v2 (prospective).** For formal qualification, the P10 JDBC contract was revised to compare equivalent timed
durability work, after the screening results above were known. It makes two rows mandatory at the unchanged threshold
0.90:

| Row | Xmlith path | Direct JDBC comparator | Screening value |
|---|---|---|---|
| J4 / J4B | Database-marker recovery (`JdbcOptions.markerRecoveryBatches`) | Rows plus a marker row committed in one transaction, durable run record at start and end | 0.967 (worst cross-pair 0.86; no lower bound established) |
| J1 / J3B | J1 as above | Direct JDBC plus an equally durable local checkpoint per transaction | 0.931 |

These screening values do not satisfy P10-v2; only measurements taken under it on the qualification host count, and
none have been taken.

**Limited recovery equivalence.** The direct comparators match the timed durability operations per 1,000-row
transaction (with `fsync` and synchronous commit enabled on both sides), not the recovery functionality. J4B has no
start-of-run prefix read, no resume path and no replay verification; J3B's checkpoint holds only the committed row and
transaction counts. The benchmarks never exercise or verify the comparators' recovery. The ratios therefore compare
Xmlith, with its complete recovery path, against baselines that do the same timed durable work with less recovery
functionality. They are not evidence that the implementations are equally recoverable. Xmlith's own resume, replay
verification and exactly-once marker recovery are verified by functional tests, not by these benchmarks.

## What these results do not show

- They are not a formal qualification. Formal results need the dedicated host, the frozen JMH settings, rotated
  confirmation runs and the uncertainty rules described in [Benchmark methodology](methodology.md).
- They do not show that Xmlith is the fastest XML library in general. Aalto parses some documents faster, a hand-written
  Aalto serializer writes one binding cell faster, and small messages are latency-dominated.
- Linux x86-64 and other JDK versions were not measured for performance.
- Delegated routes (XPath, XSLT, DOM, the JAXB RI bridge) are never presented as native speedups.

## Published measurement records

The records behind the figures above are published in `docs/performance/evidence/` of the repository: JMH result files,
reports, environment and host-load records, run logs and summaries. They are copies of the original records; only local
identifying details (home and temporary directory paths, host and user names, names of unrelated local tools in the
host-load samples) were replaced, as listed in `docs/performance/evidence/REDACTIONS.md`. Every measured value, verdict,
timing and load figure is unchanged.

| Directory | Contents |
|---|---|
| `p1-raw-parsing/` | Raw parsing: JMH results, report, environment, host load during the run |
| `p2-binding/` | Binding read and write: JMH results, report, summary |
| `p3-extraction/` | Selective extraction: report, verdict, host load |
| `p4-validation/` | Native validation and provider bridge: JMH results, report, summary |
| `p7-100gib/` | The 100 GiB run: generation, check output, timing, host records |
| `p8-parallel/` | Parallel execution: per-run results and summary |
| `macro-memory/` | Process memory (RSS, heap) during large-document parsing |
