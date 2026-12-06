---
title: Known limitations
parent: Operating Xmlith
nav_order: 4
---

# Known limitations
{: .no_toc }

This page lists what Xmlith does not do, does only partially, or has not verified. Most items are deliberate design
decisions; others are open verification work. Unsupported features are rejected explicitly with a stable error code or
the standard API's own signal, never approximated silently.

1. TOC
{:toc}

## XML profile

- **No DTD processing.** Any document type declaration is rejected (`DOCTYPE_PROHIBITED`). There are no internal or
  external DTD subsets, no entity declarations, no attribute defaults from DTDs and no DTD validation. Documents that
  depend on a DOCTYPE cannot be read; this also applies to the W3C conformance tests that require one.
- **Only the five predefined entities** (`lt`, `gt`, `amp`, `apos`, `quot`) and character references.
- **XML 1.1 is rejected** (`UNSUPPORTED_XML_VERSION`).
- **Encodings:** UTF-8, UTF-16 (with byte order mark, or LE/BE with a matching declaration), US-ASCII and a fixed set of
  ISO-8859 and windows-125x single-byte charsets. UTF-32, EBCDIC and multi-byte legacy charsets (for example Shift_JIS,
  EUC or GB encodings) are rejected (`UNSUPPORTED_ENCODING`). The writer produces UTF-8 and UTF-16 only.
- **No XInclude, XML catalogs or external resolution** of any kind in the native parser.
- **Non-validating parser.** Validation is a separate, explicit step (see below).

## Queries, transformations and standards

- **PathExpr is not XPath.** The native query language is an XPath-like path language with its own documented subset.
  Valid XPath outside it is rejected (`QUERY_UNSUPPORTED`), never reinterpreted. Full XPath and XSLT are available only
  through the provider bridges.
- **No native XPath, XSLT or XQuery.** XPath 1.0 and XSLT 1.0 (JDK) and XPath 3.1 and XSLT 3.0 (Saxon-HE) run as
  materialized, delegated providers. Streaming XSLT, schema-aware processing, XQuery, `xsl:result-document`, extension
  functions and external resource access are not provided.
- **Provider resources are not fully bounded.** Memory used inside a provider (DOM, Saxon trees, compiled stylesheets)
  is outside Xmlith's native budget, and CPU time is not bounded on any provider route. Use the native routes or
  process isolation where strict limits matter.
- **Stylesheet modules** can be resolved only from one approved directory; documents, text resources and collections
  cannot be approved. On file systems without POSIX attributes (Windows) the ancestor-directory trust check does not
  exist, and on every platform the checks are not race-free against the process user or root.
- **The structural index** handles sources up to 2<sup>31</sup> − 17 bytes and does not index comments or processing
  instructions.
- **The StAX and SAX adapters** support the documented subset of properties and features only. `XMLEventAllocator`,
  `DeclHandler`, DTD events, the SAX1 `Parser` interface and `validation=true` are rejected.

## Validation

- **Native XSD validation covers a subset of XSD 1.0.** Not supported natively include: wildcards (`xs:any`,
  `xs:anyAttribute`), substitution groups, abstract elements and types, `xs:list` and `xs:union`, restriction of complex
  types, `xs:redefine`, `xs:notation`, the `pattern` facet, ordering facets on date and time types, and the types
  `anyURI`, `QName`, `NMTOKENS`, `duration`, the `g*` types, `hexBinary` and `base64Binary`.
- **Document-wide constraints** (`xs:key`, `xs:keyref`, `xs:unique`, `ID`/`IDREF`) are never checked by native record
  validation; such schemas need the document route (`SCHEMA_NATIVE_REQUIRES_DOCUMENT`).
- **XSD 1.1 is not supported** on any route. Schema location hints in instances are ignored.
- **Augmentation:** validation does not change the data seen by later steps (no post-schema-validation infoset).
- The native profile **refuses** some inputs it cannot judge reliably (`UNSUPPORTED_INSTANCE_FEATURE`,
  `VALUE_OUT_OF_NATIVE_RANGE`); a refusal is not a validity verdict.

## Data binding

- Generated codecs support native annotations and a **declared subset of Jakarta XML Binding** annotations;
  annotations outside the subset are compile-time errors. `xsi:type` polymorphism is not supported by native binding
  (`BIND_UNSUPPORTED`).
- The full JAXB reference implementation is available only through the explicit, materializing `xmlith-jaxb-jakarta`
  bridge. Legacy `javax.xml.bind` is not supported, and there is no silent fallback between native codecs and the RI.
- XSD-to-Java code generation covers a documented XSD subset; facets other than enumerations are reported as warnings
  and not enforced by generated code.

## Typed outputs and databases

- **Parquet support is experimental.** `xmlith-parquet` is built on the Hardwood writer 1.1.0.CR1, a candidate release.
  Its API and output may change.
- **Flat schemas only.** Repeated and nested columns are rejected by the typed-batch mapping.
- **Arrow** needs `--add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED` in applications that use
  `xmlith-arrow`; Xmlith never sets JVM flags globally.
- **JDBC tables must exist.** The sink never creates or alters schemas.
- **Exactly-once JDBC delivery rests on assumptions:** nothing outside Xmlith deletes or modifies the rows written under
  a marker, or the marker table; the marker table keeps its primary key and is transactional; the data table has no
  triggers that write elsewhere or reject rows non-deterministically; and the `destination` label distinguishes
  databases with identical table names. Marker recovery cannot detect external deletion or mutation of data rows, nor a
  lost local run record combined with a changed configuration.
- **Database-marker recovery** is refused on SQLite. Large shared marker tables need an index for marker scans (created
  automatically on SQL Server). With the checkpoint-mode idempotent profile, runs on SQL Server that share a marker
  table can wait behind each other.
- Some databases cannot store every value losslessly (for example NaN or −0.0, empty strings on Oracle, offset-aware
  timestamps on MySQL and MariaDB); such mappings are rejected unless an explicit lossy option is chosen.
- **Hadoop, Spark and Kafka** are not supported and never will be dependencies of Xmlith.

## Resources and concurrency

- **Limits are per execution.** There is no process-wide memory or thread governor; the application bounds concurrency
  (see [Memory and resource management](resource-limits.md)).
- The secure default `maxInputBytes` is 256 MiB; larger inputs need explicitly raised limits.
- A small process-wide writer name cache has a fixed capacity (at most 225,296 bytes) outside the per-execution budgets.

## Platforms and tooling

- **Java 21 is the minimum.** Java 25 is verified.
- **Windows has not been verified.** No Windows verification run has been performed; a Windows launcher and verification
  commands exist. macOS (arm64) and Linux (container builds on JDK 21 and 25) are verified.
- **The CLI** has no GraalVM native image and no platform-specific binaries, and does not expose rewrite transforms or
  BATCH publication. See [CLI](../reference/cli.md).

## Performance

- **Formal performance qualification has not been run** (the 0.9.0 preview is released without it; it is planned
  before 1.0). Every published number is a screening result from a development laptop; see [Release qualification](../performance/qualification.md).
- **Two targets were not met in screening:** selective extraction reached 1.402–1.428× the fastest hand-written
  StAX extractor against a target of 1.50×, and fused transformation reached 1.466–1.470× the fastest third-party
  pipeline against 1.50×.
- **Near threshold:** the XSD provider bridge (1.061× the JDK provider alone, lower bound 0.711) and repeated indexed
  queries (1.709×, lower bound 0.87) have lower bounds below their targets in a single run.
- **The original JDBC comparison failed:** checkpointed JDBC delivery reached 0.479 of a direct JDBC loop that keeps no
  recovery evidence (target 0.90). Comparisons with matched durability work reached 0.931 and 0.967 in screening, but
  have not been qualified, and their direct comparators do not provide equivalent recovery.
- **Small documents:** on a 1 KiB message raw parsing reached 0.608 of Aalto, and on three of seven larger documents
  Aalto was slightly faster. Xmlith is not the fastest parser for every workload.

## API stability

- Before version 1.0, incompatible API changes can happen when a defect or a reviewed design decision requires them;
  every such change is reported.
- Enums such as `XmlErrorCode`, `JdbcOptions.Delivery` and `TypedBatchSink.Capability` can gain constants in later
  versions. Adding a constant is binary compatible, but an exhaustive `switch` expression over the enum stops compiling
  until it handles the new constant. Include a `default` branch where that matters.
