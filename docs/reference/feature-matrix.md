---
title: Supported feature matrix
parent: Reference
nav_order: 4
---

# Supported feature matrix
{: .no_toc }

This matrix is the contract for what Xmlith supports. Every row is **supported**, **supported with a stated
restriction**, or **rejected explicitly** with the standard API's own error signal. Xmlith never silently approximates
an unsupported feature.

Two execution kinds appear below:

- **Native**: executed by the Xmlith kernel and its native modules, within Xmlith's limits and memory budgets.
- **Delegated**: executed by the JDK or a third-party provider through an explicit bridge. Xmlith parses the input with
  its own secure parser and bounds inputs and outputs, but the provider's internal memory and CPU use are outside
  Xmlith's native budget. See [Security](../operations/security.md) and
  [Memory and resource management](../operations/resource-limits.md).

1. TOC
{:toc}

## XML parsing profile

| Feature | Status | Notes |
|---|---|---|
| XML 1.0 (Fifth Edition) + Namespaces in XML 1.0 | Supported (native) | Non-validating, namespace-aware; strict well-formedness, including every value that is skipped |
| XML declaration `version="1.0"` | Supported | Any other `1.x` version except 1.1 is processed as 1.0, as XML 1.0 requires |
| XML 1.1 | Not supported | Rejected with `UNSUPPORTED_XML_VERSION` (processing it as 1.0 would be a silent downgrade) |
| Document type declarations (DOCTYPE), internal or external DTD subsets | Not supported | Rejected with `DOCTYPE_PROHIBITED`; the secure profile has no DTD processing |
| Entity references | Restricted | The five predefined entities and character references only; anything else is `UNDECLARED_ENTITY` |
| External entities, XInclude, external resource resolution | Not supported | No resolver exists; the parser reads only the source it is given |
| UTF-8 | Supported | Zero-copy fast path; strict validation |
| UTF-16, UTF-16LE, UTF-16BE | Supported | With a byte order mark, or LE/BE with a matching declaration; transcoded strictly to the internal UTF-8 form |
| Single-byte charsets | Supported | US-ASCII, ISO-8859-1 to -9, -13, -15, -16, windows-1250 to -1258 |
| UTF-32, EBCDIC, multi-byte legacy charsets, unknown names | Not supported | Rejected with `UNSUPPORTED_ENCODING` |
| Character input (`Reader`) | Supported | Unpaired surrogates are errors |
| Gzip-compressed input | Supported (native) | RFC 1952, concatenated members, decompressed by the JDK `Inflater` under `GzipLimits` |
| Nonblocking (push) parsing | Supported (native) | `AsyncXmlFeeder`; no thread is created and no call blocks |
| W3C XML Conformance Test Suite | Passing | All 321 applicable tests pass; all 1,644 tests that need a DOCTYPE are rejected, as the profile requires |

## Standard Java APIs

| Surface | Module | Execution | Supported | Rejected explicitly |
|---|---|---|---|---|
| StAX `XMLStreamReader` | `xmlith-stax` | Native streaming | Cursor API over the secure profile; explicit encoding | DTD and external entities; properties outside the documented set |
| StAX `XMLStreamWriter` | `xmlith-stax` | Native | Writing through the native writer, namespace repairing | Event-writer semantics beyond the documented set |
| StAX `XMLEventReader` (with `peek`, `nextTag`, `getElementText`, filters) | `xmlith-stax` | Native streaming (events built from the stream reader) | All event types the kernel reports; namespace context; locations | DTD and entity-declaration events, `XMLEventAllocator` |
| StAX `XMLEventWriter`, event factory | `xmlith-stax` | Native | Events written through the native writer, attribute order kept | DTD events, writing `standalone` |
| SAX2 `XMLReader`, JAXP `SAXParserFactory` | `xmlith-sax` | Native streaming | `ContentHandler`, `ErrorHandler`, `Locator`, prefix mappings, `Attributes`, characters, processing instructions; `LexicalHandler` comments | DTD processing, external entities, `validation=true`, `DeclHandler`, unknown features and properties, system ids other than absolute `file:` URIs, SAX1 `Parser` |
| JAXP DOM | `xmlith-jaxp` | Delegated (native secure parse, then JDK DOM) | Bounded materialization; caller DOM accepted as a screened copy | DTDs, entity references, provider parsing of untrusted input |
| XPath 1.0 | `xmlith-jaxp` (JDK provider) | Delegated | Compiled reusable expressions, namespace bindings, typed variables, boolean / number / string / node results | Extension functions, external documents |
| XPath 3.1 | `xmlith-saxon` (optional, Saxon-HE 12.9) | Delegated | As XPath 1.0, plus XPath 3.1 types (not schema-aware) | `doc()`, `unparsed-text()`, `collection()`, external functions |
| XSLT 1.0 | `xmlith-jaxp` (JDK provider) | Delegated | Compiled reusable stylesheets, parameters, bounded output, staged file output | `xsl:import`/`xsl:include` outside an approved stylesheet directory (by default all are denied), `document()`, extension functions, secondary results |
| XSLT 3.0 | `xmlith-saxon` (optional) | Delegated (not streaming, not schema-aware) | As the XSLT 1.0 route | Streaming, schema awareness, `xsl:result-document`, external functions, commercial Saxon editions |
| Jakarta XML Binding 4 (JAXB RI) bridge | `xmlith-jaxb-jakarta` | Delegated (RI unmarshals from native events and marshals to the native writer) | The full RI on caller models, selected explicitly | Silent fallback between native codecs and the RI; legacy `javax.xml.bind` |

The StAX and SAX factories are opt-in: they are not registered as service providers, so the static
`XMLInputFactory.newInstance()` and `SAXParserFactory.newInstance()` lookups keep returning the JDK's (or another
registered) implementation. Instantiate the Xmlith classes explicitly.

## Native engine features

| Feature | Module | Execution | Profile | Rejected explicitly |
|---|---|---|---|---|
| Pull cursor and writer | `xmlith-core` | Native streaming | Secure XML 1.0 profile above; zero-copy value views | See parsing profile |
| Compiled record projection | `xmlith-core` (`io.github.xmlith.project`) | Native streaming | Path subset, typed fields, cardinality, nil and mixed-content policies, filters, `explain()` | Paths outside the subset |
| PathExpr native queries | `xmlith-query` | Native streaming or native indexed | PathExpr (an XPath-like path language, not XPath) with typed expressions | Anything outside PathExpr (`QUERY_UNSUPPORTED`; never reinterpreted) |
| Structural index | `xmlith-query` | Native indexed | Elements, text and CDATA (mixed content included), attributes, namespace declarations; sources up to 2<sup>31</sup> − 17 bytes | Comments and processing instructions are not indexed |
| Transform DSL (records to JSON, NDJSON, CSV, XML; rewrites) | `xmlith-transform`, `xmlith-pipeline` | Native streaming | Records, rewrite rules, STAGED / PROVISIONAL / BATCH publication | XSLT semantics |
| Parallel record execution | `xmlith-transform`, `xmlith-pipeline` | Native, Xmlith-managed workers | Explicit opt-in, ordered or unordered output | Ineligible plans fall back to sequential execution and say so |
| Generated codecs from annotations | `xmlith-binding`, `xmlith-binding-processor` | Native | Native annotations and a declared subset of Jakarta XML Binding annotations | Annotations outside the subset (compile-time errors) |
| Code generation from XSD | `xmlith-schema-codegen` | Build time | A documented XSD subset to records or POJOs; deterministic output | Constructs outside the subset (diagnostics) |
| XSD 1.0 validation, native | `xmlith-validate` | Native streaming | A documented subset of XSD 1.0 (see below), record or document selection | Constructs outside the subset (`SCHEMA_UNSUPPORTED`) |
| XSD 1.0 validation, provider | `xmlith-validate` | Delegated (JDK XSD 1.0 provider, fail-closed security settings) | Full XSD 1.0 as implemented by the JDK | XSD 1.1, schema location hints |
| Validate-and-bind in one pass | `xmlith-validate-binding` | Native streaming | Native validation fused with generated codecs | As the native validation subset |
| Command-line tool | `xmlith-cli` | Uses the routes above | `validate`, `select`, `transform`, `convert`, `inspect`, `explain`; stable exit codes; JSON diagnostics; no-clobber STAGED output; cancellation | GraalVM native image, platform binaries, rewrite and BATCH mode |

### Native XSD validation subset

| Area | Supported natively | Not supported natively |
|---|---|---|
| Schema documents | `targetNamespace`, element/attribute form defaults, `xs:include` (same namespace) and `xs:import` through the offline resolver | `blockDefault`, `finalDefault`, chameleon includes, `xs:redefine`, `xs:notation`, XSD 1.1 |
| Declarations | Global and local elements and attributes (`ref`, occurrence bounds, `nillable`, `default`, `fixed`, `form`), named model groups, attribute groups | Untyped elements, `abstract`, substitution groups, `block`, `final`, wildcards (`xs:any`, `xs:anyAttribute`) |
| Types | Complex types with `sequence`, `choice`, `all`, mixed and empty content; `simpleContent` extension; `complexContent` extension of named types; simple-type restriction chains | `complexContent`/`simpleContent` restriction, `xs:list`, `xs:union` |
| Built-in types | String family, `boolean`, `decimal` and integer types (arbitrary precision), `float`, `double`, `date`, `dateTime`, `time`, `anySimpleType` | `anyURI`, `QName`, `NMTOKENS`, `duration`, the `g*` types, `hexBinary`, `base64Binary`, the `pattern` facet |
| Document-wide constraints | Not native: `xs:key`, `xs:keyref`, `xs:unique`, `ID`/`IDREF` and related types need document validation (`SCHEMA_NATIVE_REQUIRES_DOCUMENT`) | |
| Content models | Deterministic models compiled to counter automata, without expanding `maxOccurs` | Models that are not provably deterministic (`SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC`) |

For anything outside the native subset, use the provider route (`DocumentValidator` with `ProviderSelection.jdk()`),
or `ValidationRouting` to choose explicitly.

## Typed outputs

| Adapter | Module | Status | Notes |
|---|---|---|---|
| Apache Arrow IPC (file, stream, durable parts) | `xmlith-arrow` | Supported | Arrow Java 20.0.0; lossless mapping; module-local JVM flag documented per adapter |
| Apache Parquet | `xmlith-parquet` | **Experimental** | Hardwood 1.1.0.CR1 writer, Hadoop-free; STAGED and BATCH publication |
| JDBC | `xmlith-jdbc` | Supported | PostgreSQL, Oracle, MySQL, MariaDB, SQL Server, H2 and SQLite dialects; STAGED, at-least-once, idempotent and opt-in database-marker recovery delivery (marker recovery is refused on SQLite) |
| Hadoop, Spark, Kafka | none | Not supported | Hadoop is permanently excluded from every module |

Repeated and nested columns are not supported by the typed-batch mapping (flat profile).

## Platforms

| Platform | Status |
|---|---|
| Java 21 | Minimum supported version |
| Java 25 | Verified |
| macOS (arm64) | Verified |
| Linux (container builds, JDK 21 and 25) | Verified |
| Windows | **Not verified**: no Windows verification run has been performed; a launcher (`xmlith.cmd`) and verification commands exist |

See [Known limitations](../operations/known-limitations.md) for the complete list of restrictions.
