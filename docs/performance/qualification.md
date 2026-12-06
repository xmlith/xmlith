---
title: Release qualification
parent: Performance
nav_order: 3
---

# Release qualification
{: .no_toc }

{: .important }
> **Status: not run.** The 0.9.0 preview is released without formal performance qualification; it is planned before
> 1.0. Qualification requires a dedicated bare-metal Linux x86-64 host (virtual machines, including virtual private
> servers and cloud instances, do not qualify). Every published number is a screening result (see the
> [Benchmark report](benchmark-report.md)). No screening result counts towards qualification.

Formal qualification runs ten frozen performance protocols, P1 to P10, on a dedicated host, with the frozen JMH
settings, rotated confirmation runs and each protocol's uncertainty rule. A target is met only when its point estimate
and its lower bounds clear the threshold on that host. This page summarizes what the protocols measure, what the host
must provide and how the campaign is run.

1. TOC
{:toc}

## The protocols

| Protocol | Measures | Target |
|---|---|---|
| **P1** Raw parsing | Full event consumption of the C02 to C06 documents, versus the fastest of JDK StAX, Woodstox and Aalto per document | Geometric mean ≥ 1.05× |
| **P2** Data binding | Whole-document read and write of two models (four datasets) | ≥ 1.50× JAXB RI and ≥ 1.00× the fastest equivalent Java binding contender (geometric means); allocation ≤ 0.70× JAXB RI on every workload |
| **P3** Selective extraction | 3 of 20 fields with a filter from C03-10M and C03-100M, versus optimized hand-written StAX extractors | ≥ 1.50×; allocation ≤ 0.50×; extracting all 20 fields shows no material regression |
| **P4** Validation | Native XSD validation (local constraints) versus the faster JDK validation route; Xmlith's bridge to the JDK provider versus the provider alone | Native ≥ 1.00×; bridge within 20 % (≥ 0.80×) |
| **P5** Fused transformation | Five transformations (filter to NDJSON, projection to CSV, XML rewrite, nested JSON, validate-filter-NDJSON) versus the fastest equivalent third-party multi-step Java pipeline; output checksum exact | Geometric mean ≥ 1.50× |
| **P6** Repeated indexed queries | Index build plus repeated queries versus the fastest of JDK XPath over DOM, Saxon-HE and VTD-XML | Geometric mean ≥ 1.00× |
| **P7** Large file | One 100 GiB document to NDJSON, `-Xmx512m`, run twice | Engine-managed memory ≤ 256 MiB, RSS ≤ 1 GiB, no lost or duplicated records, byte offsets beyond 4 GiB exact, sequential, parallel and nonblocking digests equal |
| **P8** Parallel execution | A CPU-heavy record workload (validate, filter, NDJSON) with 8 workers versus 1 worker of the same build | ≥ 3.0× on 8 physical cores; scanner-bound workloads reported as exceptions |
| **P9** Nonblocking parsing | Chunked parsing of C03 versus Aalto's asynchronous parser at 4 KiB and 64 KiB chunks | ≥ 1.00× median in each cell; no memory leak |
| **P10** Typed outputs | Arrow, Parquet (uncompressed and gzip) and JDBC paths versus hand-written direct writers with the same output | ≥ 0.90× (at most 10 % slower) per mandatory row |

P10 is judged under **P10-v2**: the Arrow and Parquet rows as before, and two mandatory JDBC rows that compare
equivalent timed durability work (database-marker recovery versus a direct JDBC loop writing the same marker rows;
checkpointed batches versus a direct JDBC loop with an equally durable local checkpoint). The original J1 row, which
compares a resumable run against a direct loop without any recovery evidence, is still run and reported as historical;
its screening result **0.479 (not met)** is permanent. P10-v2 was adopted after the screening results were known and
applies only to measurements taken on the qualification host. Its direct JDBC comparators match the timed durable work
but not the recovery functionality (no resume path), so the reports state that boundary and never describe the two sides
as equally recoverable.

The thresholds of P3 and P5, which screening did not meet, stay at 1.50. A confirmed shortfall of any protocol remains
a failed result and is reported as such.

## Host requirements

| Requirement | Value |
|---|---|
| Machine | Bare-metal Linux x86-64; `systemd-detect-virt` must print `none` |
| CPU | At least 8 physical cores; SMT and turbo state recorded; `performance` governor on every CPU |
| Isolation | No other workload; swap off or unused; other processes are monitored during every run and must stay below the interference limit |
| Memory | At least 32 GiB RAM |
| Disk | At least 250 GiB free on the data volume (100 GiB input, outputs, spool) |
| Software | Temurin JDK 21 (JDK 25 only for an optional compatibility spot check), git, python3, GNU time, procps, `sha256sum`, Docker (PostgreSQL for the JDBC rows) |
| Declaration | `XMLITH_QUALIFICATION_HOST=1` set by the operator |

## Procedure

Run the steps in order from a clean checkout of the release candidate (git metadata is required for provenance; an
uncommitted change other than the benchmark outputs makes the results unqualifiable).

**1. Preflight and candidate verification.**

```sh
export XMLITH_QUALIFICATION_HOST=1
export BENCH_JAR=xmlith-benchmarks/target/benchmarks.jar   # used by tools/benchmark.sh and the drivers that call it
tools/qualification-preflight.sh          # must end with PREFLIGHT PASS
./mvnw -B verify                          # full functional test suite
tools/generate-fixtures.sh                # deterministic corpus, verified against the manifest
tools/test-qualification-tooling.sh       # self-test of the qualification tools (no benchmarks)
```

**2. Frozen protocols** (fixed labels, read later by the scorecard). P4 to P9 are wrapped by
`tools/with-host-evidence.sh <output-directory> <command>`, which records host snapshots and samples while the command
runs.

| Protocol | Command |
|---|---|
| P1 | `tools/confirm.sh q-p1 'B01RawEvents.rawEvents' 3 1.05` (three rotated frozen runs at the frozen threshold) |
| P2 | `tools/p2.sh q-p2 3 frozen` |
| P3 | `tools/p3.sh q-p3 3 frozen` |
| P4 | `tools/p4.sh q-p4 3 frozen`, plus `tools/p4-macro.sh q-p4-macro 5` (informational memory rows) |
| P5 | `tools/p5.sh q-p5-<n> frozen`, three times in fresh JVMs |
| P6 | `tools/p6.sh q-p6 frozen` (needs the VTD-XML comparator harness, which is GPL-licensed, kept isolated and not part of the repository) |
| P8 | `io.github.xmlith.bench.P8Run` from `xmlith-benchmarks/target/benchmarks.jar`, workloads W1 (C08-1G) and W2 (C03-100M), 5 runs each, `-Xms6g -Xmx6g -XX:+UseParallelGC` |
| P9 | `tools/benchmark.sh q-p9 'B09Async' frozen` |
| P10 | `tools/p10.sh` (Arrow and Parquet rows at 100K and 1M records, historical J1), `tools/p10s.sh q-p10-jdbc 5` (mandatory JDBC rows), then `io.github.xmlith.bench.P10Qualification` to judge P10-v2 |

**3. P7, the 100 GiB workload, twice.** Generate C08-100G with `io.github.xmlith.bench.C08Feed`, then run
`io.github.xmlith.bench.LargeFileRun check` on it twice under `/usr/bin/time -v` with `-Xmx512m -XX:+UseParallelGC`.
Both runs must meet every P7 criterion. The generated file is deleted afterwards and never kept.

**4. Confirmation and scorecard.**

```sh
tools/qualification-preflight.sh          # end-of-campaign host check
tools/qualification-scorecard.sh <results-directory>
```

The scorecard collects every report's verdict and host-evidence class and marks missing reports as incomplete; it
never re-judges a result. Qualification is complete only when every row is present, formal and judged. The raw evidence
(JMH JSON, logs, provenance, host snapshots, every repeated or interrupted attempt) is archived with a checksum after the
scorecard.

## Rules that keep the campaign honest

- A step whose host monitor shows interference is repeated as a whole, and the interfered attempt is archived, never
  deleted. A failed or interrupted step is handled the same way.
- A completed, valid step is never repeated because its result is unfavourable.
- Production code is frozen for the campaign; fixes to the qualification tools are committed separately and recorded.
- Reports give point estimates, uncertainty, host classification and confirmation separately.
- No development-machine, shared-server or virtual-machine campaign substitutes for this run.

## Current state

| Item | State |
|---|---|
| Formal P1 to P10 | Not run (no dedicated host) |
| Formal 100 GiB P7 runs | Not run; one screening pass on a development laptop met every P7 property |
| Screening shortfalls | P3 (1.402–1.428) and P5 (1.466–1.470) below 1.50; P10-v1 J1 0.479 |
| Screening results near threshold | P4 provider bridge (lower bound 0.711), P6 (lower bound 0.87) |
| Windows | Functional verification not run (`tools/windows-verify.cmd` is prepared); performance qualification is defined for Linux x86-64 only |
