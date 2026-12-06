# Changelog

All notable changes to Xmlith are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/);
before 1.0, minor versions may contain incompatible API changes, each listed here.

## [Unreleased]

### Planned: 0.9.0 — first public preview

First open-source release of Xmlith under the Apache License, Version 2.0.

- Native streaming XML 1.0 parser (cursor and event APIs) and writer, secure by default, with explicit resource limits.
- Compile-time generated object binding (annotation processor), XSD-subset-to-Java code generation, and a bridge for
  Jakarta XML Binding (JAXB RI) interoperability.
- Native record validation and XSD validation through explicit providers.
- PathExpr v2 queries with an optional structural index; native transformations and publication to XML, JSON and other
  formats.
- Asynchronous (non-blocking feeder) parsing, Xmlith-managed bounded parallel execution for large inputs, typed batches,
  checkpoints and durable recovery.
- Optional typed-output adapters: Apache Arrow, Hadoop-free Parquet (experimental) and JDBC (with an opt-in
  database-marker recovery profile).
- Standard API interoperability: StAX and SAX adapters, XPath/XSLT/DOM provider bridges (JDK and optional Saxon HE).
- `xmlith` command-line tool.

Coordinates: groupId `io.github.xmlith`, artifacts `xmlith-*`, Java packages `io.github.xmlith.*` (namespace verified on Maven Central;
published with the release). Formal performance qualification is not part of this preview (planned before 1.0); published benchmark
figures are screening results.
