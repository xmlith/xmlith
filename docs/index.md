---
title: Home
nav_order: 1
permalink: /
---

# Xmlith

Xmlith is an embeddable, high-performance XML engine for Java 21 and newer: a secure streaming parser and writer,
compile-time generated object binding, schema validation, queries, transformations and parallel processing of very large
documents, with optional typed outputs to Apache Arrow, Parquet and JDBC.

{: .note }
Xmlith is a public preview (0.9.0, planned). Artifacts are not yet on Maven Central; build from source as described in
[Installation and modules](installation.md). Published performance figures are screening results; formal qualification
has not yet been run.

## Start here

| If you want to | Read |
|---|---|
| Parse and write your first document | [Getting started](getting-started.md) |
| Choose the modules you need | [Installation and modules](installation.md) |
| Map XML to Java records and classes | [Generated binding](guides/generated-binding.md) |
| Validate against a schema | [XSD validation](guides/xsd-validation.md) |
| Extract, query or transform data | [Queries](guides/queries.md), [Transformations](guides/transformations.md) |
| Process very large files | [Parallel execution](guides/parallel-execution.md), [Checkpoint and recovery](guides/checkpoint-recovery.md) |
| Write Arrow, Parquet or database rows | [Typed batches](guides/typed-batches.md), [Integrations](integrations/index.md) |
| Keep using StAX, SAX, JAXP or JAXB APIs | [Standards interoperability](interop/index.md), [Migration guides](migration/index.md) |
| Run Xmlith from the command line | [CLI reference](reference/cli.md) |
| Operate it safely | [Security](operations/security.md), [Memory and resource management](operations/resource-limits.md), [Thread safety](operations/thread-safety.md) |
| Understand performance claims | [Benchmark report](performance/benchmark-report.md), [Methodology](performance/methodology.md) |
| Know what is not supported | [Known limitations](operations/known-limitations.md), [Supported feature matrix](reference/feature-matrix.md) |

## Principles

- **Secure by default:** DOCTYPE declarations and external resources are rejected; every input is bounded by explicit
  resource limits.
- **No reflection at run time:** binding codecs are generated at compile time.
- **Streaming first:** extraction, validation, queries and transformations run in one pass where the work allows it.
- **Explicit concurrency:** work runs on the calling thread unless you ask for bounded parallel workers.
- **Optional dependencies stay optional:** the core needs only the JDK; Apache Hadoop is never used.

## Project

Source code, issues and releases: <https://github.com/xmlith/xmlith>. Xmlith is licensed under the Apache License,
Version 2.0, and is not an Apache Software Foundation project.
