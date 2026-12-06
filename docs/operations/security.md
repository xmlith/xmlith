---
title: Security
parent: Operating Xmlith
nav_order: 1
---

# Security
{: .no_toc }

Xmlith is designed to parse hostile XML safely without any configuration. There is no insecure mode to switch off:
the parsing profile is fixed, every resource is bounded by default, and features that commonly lead to XML
vulnerabilities do not exist in the native engine.

1. TOC
{:toc}

## Threat model

Xmlith treats every input document, schema and stylesheet as hostile. Code that the application supplies (sinks,
callbacks, codecs, the classes on its class path) is trusted.

| Asset | Protection |
|---|---|
| Confidentiality | No file or network access other than the source the caller hands over; no input payload in diagnostics |
| Integrity | No malformed input is accepted, nothing is silently changed or skipped without validation, output is published atomically or not at all |
| Availability | CPU and memory per input byte are bounded; every size, count and depth has a limit |

## Secure-by-default parsing

The native parser implements one fixed profile, `SECURE_XML10` (`XmlEngine.PROFILE`): XML 1.0 (Fifth Edition) with
Namespaces 1.0, non-validating, without DTDs.

| Threat | Control |
|---|---|
| XML external entities (XXE), external DTDs, entity-expansion ("billion laughs") attacks | Any `<!DOCTYPE` fails with `DOCTYPE_PROHIBITED`. There are no entity declarations, only the five predefined entities and character references. There is no entity resolver and no I/O beyond the given source. |
| Encoding confusion | Encodings are detected from the byte order mark, the encoding signature and the declaration, and must agree (`ENCODING_MISMATCH` otherwise). Decoding is strict: malformed or unmappable bytes are errors, never replaced. UTF-32, EBCDIC and unknown encodings are rejected. |
| Invalid characters and references | The XML `Char` production is enforced on literal and referenced characters (NUL, control characters, surrogates, U+FFFE and U+FFFF are rejected). |
| Silent version downgrade | XML 1.1 documents are rejected (`UNSUPPORTED_XML_VERSION`) instead of being processed as 1.0. |
| Deep nesting | Parsing never recurses on input depth: an explicit stack bounded by `maxDepth` (default 256). |
| Attribute floods and hash collisions | `maxAttributes` (default 1,024), linear duplicate detection, seeded hash tables kept at most half full. |
| Oversized names, values and texts | `maxNameLength`, `maxAttributeValueLength`, `maxTextLength`, `maxDistinctNames`, checked on the logical size and during streaming refills, so splitting a token across reads cannot bypass them. |
| Memory exhaustion by one huge token | The input window can grow only within `maxWorkingMemoryBytes`. |
| Input size | `maxInputBytes` is enforced exactly. |
| Compression bombs | Gzip input is decompressed under `GzipLimits`: compressed and decompressed size, an expansion-ratio limit (default 200:1), member count and header-field size. |
| Skipped content | Content that is skipped (unselected subtrees, unprojected fields) is fully validated by the same scanner. Nothing is skipped without being checked. |
| Parser crashes and hangs | Only `XmlException` escapes for hostile input. The parser is fuzz-tested and differential-tested against other parsers. |
| Stale data exposure | Value views are invalidated (`StaleViewException`) when the cursor advances; all document state is dropped on completion, failure or close. |

See [Configuration reference](../reference/configuration.md) for every limit and its default, and
[Memory and resource management](resource-limits.md) for how memory is accounted.

The opt-in StAX and SAX adapters (`xmlith-stax`, `xmlith-sax`) use the same profile. They accept DTD-related standard
features and properties only with their secure values (for example `disallow-doctype-decl` stays `true` and
`external-general-entities` stays `false`); asking for anything else fails. The SAX reader opens a system id only if it
is an absolute `file:` URI; network and other schemes are refused before any callback.

## Diagnostics and redaction

- `XmlException` messages contain codes, limits, offsets and engine-generated descriptions only, never raw input
  payload.
- Validation diagnostics are bounded in length (`ValidationOptions.maxDiagnosticLength`, default 256 characters).
- Provider bridge diagnostics are redacted: quoted provider text becomes `'…'`, URIs and paths become `<uri>`, and
  relative references resolve against opaque `xmlith:/…` base URIs, never against the working directory.
- Failures are classified by stable codes, never by parsing provider message text (except the JDK's stable XPath
  limit message ids), so classification does not depend on the JVM's locale.

## Writing XML

The native writer validates names, escapes text and attribute values (including CR, TAB and LF in attributes as
character references), enforces the content rules of comments, processing instructions and CDATA sections, and refuses
to produce output that is not well formed. CSV output can neutralize spreadsheet formulas on request
(`CsvOptions.withFormulaNeutralization()`); it is off by default because it changes values.

## Schema validation

- **Offline resolution, deny by default.** `SchemaResolver.denyAll()` refuses every `xs:include`, `xs:import` and
  `xs:redefine` location. `SchemaResolver.offline()` approves explicit root directories and catalog entries; candidates
  are resolved to their real path (symbolic links followed) and must stay inside an approved root. There is no network
  resolution in any mode.
- **Instance hints are ignored.** `xsi:schemaLocation` and `xsi:noNamespaceSchemaLocation` never load schemas.
- **Bounded compilation.** `SchemaLimits` bounds documents, bytes, resolution depth, components and automaton size;
  content models are compiled without expanding `maxOccurs`.
- **Fail-closed provider.** Full-document validation through a JAXP schema provider sets secure processing,
  `ACCESS_EXTERNAL_DTD=""`, `ACCESS_EXTERNAL_SCHEMA=""` and a resolver that delegates to `SchemaResolver`. A provider
  that does not support one of these settings is rejected (`SCHEMA_PROVIDER_INSECURE`); no setting is silently ignored.
- **No regular expressions.** The native validator does not implement the XSD `pattern` facet (a bounded-time XSD
  regular-expression engine is not available) and rejects such schemas instead of approximating them.

## XPath, XSLT and DOM providers

The standards bridges in `xmlith-jaxp` (JDK XPath 1.0, XSLT 1.0, DOM) and `xmlith-saxon` (Saxon-HE XPath 3.1,
XSLT 3.0) are selected explicitly by the application. Xmlith performs no service discovery, no fallback between
providers and no change to global JAXP settings.

- **Inputs go through the native secure parser.** Every document and stylesheet is parsed by Xmlith under its limits
  before the provider sees it; caller-supplied DOM trees are screened and copied.
- **Fail closed, set and read back.** Every mandatory security setting is applied and then read back on each provider
  object; a provider that refuses or ignores a setting fails with `PROVIDER_INSECURE` already at `create()`.
- **No external resources.** `xsl:import`/`xsl:include`, `document()`, `doc()`, `unparsed-text()`, `collection()`,
  `xsl:source-document`, serialization parameter documents and URI sources are denied by deny-all resolvers
  (`RESOLUTION_DENIED`). A run that recorded any denial fails even if the provider swallowed the error (for example
  `doc-available()` returning false).
- **No extension functions or Java calls.** Extension functions, Java-binding namespaces and collation URIs that name
  Java classes are refused (`EXTENSION_DENIED`). On the XPath API the bridge installs its own deny-all function resolver,
  because JDK releases differ: JDK 21 refuses explicitly registered functions under secure processing, JDK 25 invokes
  them. The bridge denies them on both.
- **No secondary output.** `xsl:result-document` and redirect-style extensions are refused (`SECONDARY_OUTPUT_DENIED`).
- **Bounded inputs and outputs.** `ProviderPolicy` bounds materialized nodes and characters, expression and stylesheet
  size, output bytes, result items, messages and parameters.
- **Optional stylesheet modules.** `ProviderPolicy.builder().stylesheetModules(root)` approves `xsl:import` and
  `xsl:include` of files inside one directory only. On POSIX file systems the root, every directory a module is read
  from, and every ancestor of the root must be owned by the process user or root and not writable by group or others
  (sticky directories such as `/tmp` are allowed as ancestors); otherwise the policy is refused. These checks are not
  race-free against the process user or root itself, and on file systems without POSIX attributes only the root and the
  directories below it are checked. Never resolve stylesheet modules from a directory tree that an untrusted principal
  can modify.

**What the bridges cannot bound.** Memory used inside a provider (DOM, Saxon trees, compiled stylesheets, evaluation
state) is outside Xmlith's native budget, and CPU time is not bounded on any provider route (for example regular
expressions or exponential path evaluation). Where strict resource isolation is required, use the native PathExpr
queries (`xmlith-query`) and the native Transform DSL (`xmlith-transform`), or run the provider in a separate process
with its own heap limit.

## Output publication

- STAGED output is written to a staging file beside the target (created with permissions for the current user only on
  POSIX file systems), forced to disk, and published by an atomic rename or an atomic hard link; on failure the staging
  file is deleted and an existing target is left untouched. There is no non-atomic fallback.
- File targets are no-clobber unless replacement is requested. Directories, symbolic links and missing parents are
  rejected as provider output targets.
- An output that is, or becomes, the input file is rejected before anything is opened or truncated
  (`OUTPUT_ALIASES_INPUT`).
- Checkpoints of BATCH runs are bound to the source, plan, bindings, schema, sink and format; a mismatch or a corrupt
  checkpoint fails with `CHECKPOINT_MISMATCH`, and an exclusive lock prevents two runs from sharing a checkpoint.

## Supply chain

- `xmlith-api` and `xmlith-core` depend on the JDK only; the build enforces this.
- Xmlith's own code uses no `sun.misc.Unsafe`, no `jdk.internal` APIs, no native code and no preview or incubator
  features. Third-party native or Unsafe code is confined to the optional adapter modules that need it.
- Third-party dependencies are pinned to exact versions; release builds produce a CycloneDX SBOM.
- Hadoop and Hadoop-dependent libraries are excluded from every module, and the build fails if one appears.

## Reporting a vulnerability

Please report security vulnerabilities privately through GitHub private vulnerability reporting on the
[Xmlith repository](https://github.com/xmlith/xmlith/security), as described in the `SECURITY.md` file in the
repository root. Do not open a public issue for a suspected vulnerability.
