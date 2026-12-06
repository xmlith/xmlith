---
title: Architecture decisions
parent: Architecture
nav_order: 2
---

# Architecture decisions

This page gives curated summaries of the architecture decision records (ADRs) behind Xmlith. Each entry keeps the
original record number, so the numbering has gaps. Records that only govern the internal development process or
benchmark methodology are omitted, and where a record has been superseded, the entry that replaced it says so. The
summaries focus on what each decision means for users of the library: behaviour, defaults, guarantees and limits.

## Platform and identity

### ADR-001: Java 21 baseline, JDK 25 tested

Xmlith compiles with `--release 21` and requires Java 21 or later; the same sources are also tested on JDK 25. The core
is pure Java with optimized scalar loops and uses no Vector API, Foreign Function and Memory API, JNI, `sun.misc.Unsafe`,
incubator modules or preview features. The result is a portable jar that needs no JVM flags. Any SIMD or native
acceleration has to live in a separate optional module and show a measured benefit before it is considered (see
ADR-023).

### ADR-003: Single semantic core, optional providers labelled

One native kernel in `xmlith-core` produces every event that Xmlith's own APIs expose, so parsing, validation,
projection, binding and transformation share one grammar and one set of limits. Other XML implementations, such as the
JDK's built-in processors, Saxon or the JAXB reference implementation, never appear in the runtime dependency graph of
`xmlith-api` or `xmlith-core`, and the build enforces this with Maven Enforcer rules. Where Xmlith offers standards
providers, they live in optional modules and are always labelled as providers (see ADR-069 and ADR-071).

### ADR-064: Hadoop is permanently prohibited

Xmlith never depends on Apache Hadoop, directly or transitively, in any scope, module, optional adapter or build
profile. The prohibition covers every `org.apache.hadoop` artifact, any artifact whose name starts with `hadoop-`,
libraries that need Hadoop at run time (notably `parquet-hadoop`), and shaded, relocated or substitute Hadoop classes;
Spark and Kafka are likewise excluded as engine dependencies. The build fails on any such dependency, and packaged
archives are scanned for Hadoop classes under any package prefix. Parquet support is not an exception: if no
Hadoop-free backend were available, Parquet would not be offered (see ADR-067).

### ADR-077: Release identity

The product is named Xmlith: Java packages use the base package `io.github.xmlith`, the Maven groupId is
`io.github.xmlith`, every artifact and module uses the `xmlith-` prefix (for example `xmlith-api`, `xmlith-core` and
`xmlith-bom`), and the current development version is `0.9.0-SNAPSHOT`. Xmlith code is licensed under Apache-2.0,
third-party notices are preserved, and contributions are accepted under the Developer Certificate of Origin 1.1
(`git commit -s`) with no contributor licence agreement. Runtime identifiers follow the name, for example worker
threads named `xmlith-worker-*`, the `io.github.xmlith.limits` adapter property and the `xmlith:/…` synthetic system ids,
while public class names such as `XmlEngine` are unchanged. Persisted format identifiers (checkpoint and batch-manifest format names, the canonical
identity domain separator and the run lock file name) are deliberately kept unchanged, so data written by earlier
builds is never silently reinterpreted; no persisted format stores a Java package or class name. This record
supersedes the earlier provisional-identity record.


### ADR-078: 0.9.0 preview without formal performance qualification

The 0.9.0 public preview is released without formal performance qualification, which requires a dedicated bare-metal
Linux x86-64 host. Functional correctness was verified as usual. Every published performance figure remains a
screening result from a development workstation, and the shortfalls stay documented. Formal qualification is
planned before 1.0, with the same protocols, thresholds and tooling.
## Parsing, writing and security

### ADR-002: Secure DTD-free XML 1.0 profile

The native parser implements XML 1.0 Fifth Edition with Namespaces 1.0 under a fixed secure profile,
`SECURE_XML10`. Any `<!DOCTYPE` declaration is rejected with `DOCTYPE_PROHIBITED`, so there is no internal subset, no
entity declaration and no external entity resolution. Only the five predefined entities and character references are
recognized, and any other entity reference is `UNDECLARED_ENTITY`. As a consequence, Xmlith is not a fully conforming
XML 1.0 processor: valid documents that carry a DTD are rejected by policy, and a profile that trusts internal DTDs
would need its own decision and threat model.

### ADR-013: Token-restartable scanner

The scanner works one token at a time, and a token has no externally visible effect until it is complete and
committed. Namespace scopes, the element stack and depth change only at commit points, and name interning is
idempotent. This lets the non-blocking feeder (ADR-058) rewind to the start of an incomplete token and retry when more
bytes arrive, using the same parser and grammar as blocking input. A very large token may be rescanned on retry; that
cost is bounded by the token limits and the memory budget, and ADR-058 keeps the total work linear in the token
length.

### ADR-014: XML version handling

A document with `version="1.0"` is processed normally. `version="1.1"` is rejected with `UNSUPPORTED_XML_VERSION`,
because XML 1.1 has different character, name and line-end rules and processing it as 1.0 would silently downgrade the
requested standard. Any other `1.x` version is processed as XML 1.0, as the XML 1.0 specification requires, and a
value that is not a valid version number is `INVALID_XML_DECLARATION`. This is a documented, deliberate deviation for
exactly one value, `1.1`.

### ADR-015: Word-at-a-time scanning in pure Java

To find markup and special characters quickly, the scanner examines eight bytes at a time with SWAR bit masks over a
standard, bounds-checked `VarHandle` view of the input array. No `Unsafe`, Vector API, preview or incubator feature is
involved. The masks only nominate candidate bytes: the scalar grammar still classifies every candidate, and the ends
of buffers fall back to the scalar loop, so behaviour is identical to byte-at-a-time scanning. The speed-up is
available on any Java 21+ JVM without flags.

### ADR-016: Eager normalization of dirty values

While the scanner validates a text run or attribute value, it also writes the normalized form of "dirty" values (those
containing references, carriage returns, or tabs and line feeds inside attributes) into an engine-owned buffer in the
same pass. Clean values remain zero-copy views of the input. CDATA sections, comments and processing instructions keep
lazy normalization, because carriage returns are rare there. The buffer is charged to the working-memory budget and
bounded by the text and attribute limits.

### ADR-019: Every value is validated, even if it is never read

Validation stays inside the scan: every value is checked for correct encoding, legal XML characters, references and
limits whether or not the application reads it, including content skipped with `skipSubtree` or left out of a
projection. Eager normalization of dirty values (ADR-016) is kept, because measurement showed that lazy normalization
would save almost nothing on structure-only work and cost significantly when values are read. Materialization beyond
that happens only on request: Java `String`s, typed conversions, and normalization of CDATA, comments and processing
instructions. Consequently, a malformed value in a part of the document the application ignores still fails the
parse.

### ADR-020: Encodings are transcoded strictly into one UTF-8 core

Encoding detection follows XML 1.0 Appendix F: byte order mark, `<?` signature, then the declared encoding. UTF-8
input is parsed in place without copying, while UTF-16 (LE and BE), US-ASCII, the documented ISO-8859 charsets,
windows-1250 to windows-1258 (with common aliases) and `Reader` input are transcoded into UTF-8 and parsed by the same
kernel, so results are identical across encodings. Decoding is strict: malformed or unmappable input and unpaired
surrogates are `INVALID_ENCODED_CHARACTER` at the exact original offset and are never replaced. Unsupported encodings,
including UTF-32 and EBCDIC, are `UNSUPPORTED_ENCODING`, and a byte order mark or signature that contradicts the
declaration is `ENCODING_MISMATCH`. Line and column are exact for every encoding, `maxInputBytes` counts original
bytes (characters for a `Reader`), and the writer produces UTF-8 (the default), UTF-16, UTF-16BE or UTF-16LE.

### ADR-023: Vector API (SIMD) scanning evaluated and not adopted

A separate experimental module, `xmlith-simd`, implemented the text scan with the incubating Vector API. On the
measured hardware it did not beat the core's eight-byte word scan, because candidate bytes in real XML are too dense
for wider vectors to pay off. The core therefore keeps its pure-Java scanner, and `xmlith-simd` remains an isolated
experiment: neither the core nor the adapters depend on it, and it is off unless selected with the `xmlith.simd`
system property. Because `jdk.incubator.vector` is still an incubator module, it can never become part of
`xmlith-core`.

### ADR-031: Writer fast paths

The XML writer used by generated codecs has fast paths: indexed loops instead of iterators, a direct path for ASCII
characters in escaping and name output, escaping straight from `char[]` input, and a compact path for leaf elements.
Output bytes are identical to the general path for every input, and the `maxOutputBytes` limit remains exact to the
byte. Validated element names are cached process-wide by identity in 512 slots, but only names of at most 64 UTF-16
characters are cached, so the cache retains at most about 220 KiB per process regardless of input; longer names are
validated on every use and never retained. This fixed capacity is not charged to any execution's working-memory
budget, and namespace URIs use a small per-writer cache that is released with the writer.

## Memory and execution

### ADR-004: Cursor views are ephemeral; owned copies are explicit

`ValueView` objects are cheap flyweights tied to the cursor's current event. Using a view after `next()` or `close()`
throws `StaleViewException`; it never returns reused data. Zero-copy access is offered through
`ValueView.readUtf8(Utf8Sink)`, whose borrowed segments are valid only during the callback, while `asString()`,
`copyUtf8()` and typed conversions return values that belong to the caller. Keeping a borrowed array after the
callback is documented misuse, comparable to the StAX `getTextCharacters()` contract.

### ADR-007: Structural authority, engine-owned source snapshot and index lifetime

The sequential secure parser is the only component that decides well-formedness, encoding, namespace bindings,
normalized values, limits and record boundaries; every derived structure (structural index, record buffers, transform
output, parallel record data) is built from the events of one complete parse and is valid only if that parse reached
the end of the document. Building an `XmlIndex` is a full parse, so a malformed or over-limit tail fails the build and
no index exists. An index reads only an engine-owned copy of its source taken with `IndexSource.copyOf` or
`IndexSource.file`; a file whose size, modification time or file key changes during the read fails with
`INDEX_SOURCE_CHANGED`, but a consistent point-in-time copy cannot be proven for a file that is written concurrently,
so files must not be modified while they are indexed. Indexes are immutable and safe for concurrent readers, every
access after `close()` fails with `INDEX_CLOSED`, node ids from another index fail with `INDEX_FOREIGN_NODE`, and
`Reader` input cannot be indexed. Compiled query and transform plans hold no reference to any input, index or output,
so they can be shared freely and outlive any source.

### ADR-017: Working-memory reservation contract

Every engine-owned array is reserved against the working-memory budget (`maxWorkingMemoryBytes`) before it is
allocated, and growth reserves the new capacity while the old array is still live, so the reported high-water mark is
a true peak of managed engine memory. Because a streaming window briefly holds its old and new arrays while it grows,
the largest single token a budget can hold is about one third of it; in-memory sources are unaffected. The
distinct-name quota counts only names the document introduces, so `maxDistinctNames(N)` admits exactly N names and
fails on the next with `DISTINCT_NAMES_LIMIT`. Reservations are released exactly once on completion, failure or close,
and the cursor then drops its references to document arrays and to the caller's input. One budget per run is shared
by the parser, projection, validation, query and transform state and the engine writers' buffers; caller objects,
provider memory, JVM heap overhead, GC and RSS are reported separately and are never described as managed memory.

### ADR-018: Explicit reusable parser sessions

`XmlEngine.newSession()` returns an `XmlSession` that reuses parser workspace across documents, which reduces setup
cost and allocation for small documents. A session is not thread-safe and allows one open cursor at a time; opening
another while the previous cursor is still open is an `IllegalStateException`. Every open fully resets document
state, including symbol tables and the distinct-name quota, and only capacity (plus a bounded cache that maps name
bytes to equal `String` instances) carries over, so nothing from a previous document is observable. Retained buffers
are capped, and a workspace whose previous use ended with an unexpected exception is discarded rather than reused.
There is no hidden pooling and no `ThreadLocal`; `XmlEngine.open` keeps creating fresh state.

### ADR-024: Projection memory, record-size limit and exact filter constants

Projection storage shares the run's working-memory budget with the parser, and parser, projection and combined
high-water marks are reported separately. `XmlLimits.maxRecordBytes` (default 16 MiB) bounds each record from the
first byte of its start tag to the last byte of its end tag and fails with `RECORD_SIZE_LIMIT` at a point that does
not depend on how the input is chunked. Filter constants must be exactly representable in the field's type, otherwise
plan compilation fails; decimal comparisons are exact and scale-insensitive, doubles follow IEEE rules, and strings
compare in Unicode code point order. Plan compilation enforces limits on expression size, path steps, filter depth
and node count, and configuration strings containing unpaired surrogates are rejected instead of being silently
replaced. Values returned by getters belong to the caller, while list views and records are valid only until the
reader advances.

## Binding

### ADR-005: Generated codecs and an explicit registry

Data binding is based on codecs that the `xmlith-binding-processor` annotation processor generates at build time as
ordinary Java source, one `XmlCodec<T>` per bound type. Generated code calls constructors, record constructors,
setters, getters and public fields directly, with no reflection, method handles, `Unsafe` or runtime bytecode
generation. Codecs are immutable, stateless and thread-safe, and `CodecRegistry` is an explicit immutable registry
built with `CodecRegistry.builder()` or `CodecRegistry.load(ClassLoader)` using only the given class loader; there is
no global registry, so dropping a registry and its class loader lets both be collected. A codec either returns a
complete object or throws `XmlException`, and partially built objects are never returned. Each codec exposes a
deterministic `mappingDescription()`, and a version check makes a codec fail at class initialization on an
incompatible runtime instead of binding incorrectly.

### ADR-027: Binding module structure

Binding ships as three modules: `xmlith-binding` (annotations, runtime and the codec SPI, with no third-party
dependencies), `xmlith-binding-processor` (the annotation processor) and `xmlith-schema-codegen` (which generates
annotated Java types from a subset of XSD). Jakarta XML Binding is never a dependency of `xmlith-binding` or of
generated code: the processor reads `jakarta.xml.bind.annotation` annotations by name, so only models that carry
Jakarta annotations need the Jakarta API on their own classpath. Legacy `javax.xml.bind` annotations are reported as
unsupported. The core modules never depend on any binding module. (The separate, optional `xmlith-jaxb-jakarta` bridge
to the JAXB reference implementation was added later as a standards provider; see ADR-069.)

### ADR-028: Binding execution, memory and limits

Generated codecs read through `BindingReader`, a small SPI over the parser cursor, so every byte is parsed by the same
parser with the same checks, limits and error locations, and unknown subtrees are skipped with full well-formedness
checking. Names are matched by integer symbol ids, simple content is converted with the same lexical rules as
projection, and no intermediate DOM or map is built. Nesting depth is capped by `BindingOptions` (default 256, never
above the parser's `maxDepth`) and list sizes by `maxListSize` (default 1,048,576), and `BIND_DEPTH_LIMIT` is raised
before any risk to the Java stack. `XmlBinder.read` binds the root element and then checks the rest of the document
before returning, while `XmlBinder.stream` returns each record only after its end tag has been consumed and the object
built; records already returned stay with the caller if a later part of the document fails. Engine scratch memory is
charged to the working-memory budget, and returned objects never reference engine buffers.

### ADR-029: Binding mapping model

The processor builds one validated mapping model per type from either native Xmlith annotations (`@XmlBound`,
`@XmlRoot`, `@XmlChild`, `@XmlWrapper`, `@XmlAttr`, `@XmlText`, `@XmlIgnore`, `@XmlEnumName`) or a documented subset
of Jakarta XML Binding annotations, never both on one type. Any mapping annotation the processor does not support is a
compile-time error, and so is a public field or property without a mapping annotation, so no data is silently
dropped. Supported simple types are strings, primitives and their wrappers, `BigInteger`, `BigDecimal`, `LocalDate`,
`LocalDateTime`, `OffsetDateTime` and enums, with strict lexical rules (for example, `"1.0"` is not an `int`);
repetition uses `List<T>`, while inheritance, maps, arrays and `Optional` are rejected. Absent, empty and nil stay
distinct: `xsi:nil` requires a nillable member of type `Nillable<T>`, missing required members raise `BIND_REQUIRED`,
duplicates raise `BIND_DUPLICATE`, and `xsi:type` is rejected rather than used to look up classes. For the Jakarta
subset, reading follows the reference implementation's semantics where they are declared, but Xmlith is stricter for
duplicates, `required = true` and malformed values, and makes no full JAXB compatibility claim.

## Validation

### ADR-033: Public validation API

`xmlith-validate` offers two separate capabilities that never substitute for each other: `DocumentValidator` provides
full XSD 1.0 validation through a qualified, secured JAXP provider, and `RecordSchema` provides a restricted, compiled
native profile with bounded memory. Both share one result model (`ValidationReport`, `ValidationOptions`,
`ValidationPolicy`), and choosing between them is explicit through `ValidationRouting`. Compiled validators are
immutable and thread-safe, and each `validate` call has its own execution state. Validation errors are returned in the
report (`requireValid()` throws `ValidationException`), whereas malformed XML, encoding, security, limit and I/O
failures are terminal and give status `FAILED`, never "valid". `xmlith-validate` depends only on the core modules and
the JDK, and validate-and-bind fusion is a separate, opt-in module (ADR-044).

### ADR-034: Schema compilation and reuse

Schemas are compiled once and completely before any instance is validated, and the compiled result is immutable and
can be shared. Every schema document is read through `SchemaResolver` and checked by Xmlith's secure parser before the
native compiler or a provider sees it. Compilation is deterministic, and `SchemaLimits` bounds the number of schema
documents (64 by default), bytes per document and in total, resolution depth, components, particles, automaton
transitions, enumeration values and nesting; exceeding any limit is `SCHEMA_LIMIT`, never truncation. Occurrence
bounds such as `maxOccurs` are stored as counters rather than expanded, so compile cost does not grow with their
numeric values.

### ADR-035: Validation provider isolation

`ProviderSelection.jdk()`, the default and qualified choice, uses the JDK's built-in schema factory through
`newDefaultInstance()`, so system properties, `jaxp.properties` and `ServiceLoader` cannot substitute another
implementation; another factory can be selected explicitly with `ProviderSelection.of(...)` and is reported as
unqualified. Secure processing is enabled, external DTD and schema access is disabled, and schema resolution is
delegated to the deny-by-default `SchemaResolver`; a provider that does not accept these settings fails at compile
time with `SCHEMA_PROVIDER_INSECURE`. Instance hints such as `xsi:schemaLocation` never load schemas. A document-level
outcome is reported only after the provider has processed the end of the document, so identity constraints and IDREFs
are resolved first. Provider internals are outside Xmlith's memory budget, and strict resource guarantees require the
native profile or process isolation.

### ADR-036: Offline schema resolution

`SchemaResolver.denyAll()` is the default and rejects every `xs:include`, `xs:import` and `xs:redefine` with
`SCHEMA_RESOLUTION_DENIED`; there is no network access in any mode. `SchemaResolver.offline()` allows approved root
directories and explicit catalog entries, and every candidate is resolved through its real path, following symbolic
links, so `..` escapes and links that point outside a root are denied. Include and import cycles fail with
`SCHEMA_RESOLUTION_CYCLE` by default and can be accepted explicitly with `allowCycles(true)`, which still loads each
document once. Diagnostics identify resolved documents with opaque `schema:/...` system ids, never absolute local
paths.

### ADR-037: Native schema representation and content-model automata

The native compiler reads XSD with a whitelist: any construct outside the supported profile is `SCHEMA_UNSUPPORTED`
with its name and location, never ignored. Content models compile to counter automata with one position per element
particle, so occurrence bounds are counted rather than unrolled. Models must be strongly deterministic, which implies
the XSD Unique Particle Attribution constraint; models outside that rule are rejected with
`SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC` even where a full UPA check might accept them. `xs:all` is supported for up
to 64 children, Element Declarations Consistent is enforced, and matching a child element at run time needs no
allocation.

### ADR-038: Validation execution state

Each `validate` call, or each fused stream, gets its own validator state created from the immutable compiled schema,
confined to one thread and never pooled implicitly. The state is one frame per open element plus reusable counter,
attribute and text buffers, so after warm-up there is no allocation per element or per valid record. Depth is bounded
by the parser's `maxDepth`, simple content by `maxTextLength`, and every growth is reserved in the working-memory
budget. Validation is a single streaming pass that never builds a tree, and rejected, quarantined or unselected
content is still parsed to the end of the document with full well-formedness checks.

### ADR-039: Shared memory accounting for validation

Native validation memory (frames, stacks, text buffer and error records) is reserved in the same working-memory budget
as the parser before it is allocated, and a refused reservation fails with `WORKING_MEMORY_LIMIT`; there is no
unbudgeted fallback. Fused validate-and-bind draws parser, binding and validation memory from one
`maxWorkingMemoryBytes` limit. Compiled schemas are shared immutable data bounded by `SchemaLimits` and are not
charged per execution. Provider-internal memory is not accounted and reports label provider runs accordingly, and
managed high-water figures are reported separately from heap, GC and RSS and are never presented as an RSS cap.

### ADR-040: Validation errors and reporting

Each `ValidationError` carries a stable code, the record ordinal, an XML path, a location, the schema constraint or
type that failed, and a diagnostic message. Diagnostics are redacted: native messages never contain instance values
(they state the value's length instead), quoted fragments are removed from provider messages, and messages are
truncated at 256 characters by default. The policies are `FAIL_FAST`, `COLLECT_BOUNDED` (record up to `maxErrors`,
default 100, then stop as invalid) and `RECORD_QUARANTINE` (record selections only: invalid records are reported and
excluded while processing continues, up to 10,000 quarantined records by default). Report status is `VALID`,
`VALID_WITH_REJECTS`, `INVALID` or `FAILED`; collecting errors never turns an invalid document into a valid one, and
well-formedness checking cannot be disabled.

### ADR-041: Record validity versus document validity

Record validity means that a selected element is valid against its global declaration under the native profile; it
says nothing about content outside the record. Document validity is full XSD validity of the whole document, reported
by `DocumentValidator` or by `RecordSchema` with `RecordSelection.document()`. Schemas with document-wide constraints
(`xs:key`, `xs:keyref`, `xs:unique`, ID and IDREF types, `ENTITY` and `NOTATION`) are refused by the native compiler
with `SCHEMA_NATIVE_REQUIRES_DOCUMENT`, and `ValidationRouting` sends them to `DocumentValidator` only when the caller
explicitly permits it; there is no silent fallback in either direction. Records delivered while a document is still
being read are provisional, because malformed input later in the document can still fail it.

### ADR-042: Schema defaults, fixed values and nil

In the native profile, `default` and `fixed` literals must be valid for their type at compile time, and invalid
combinations (both on one declaration, a default on a required attribute, or either on complex content) are rejected.
A present attribute or simple-content element with a `fixed` value must equal it in the type's value space, otherwise
`FIXED_MISMATCH`, and prohibited attributes are errors when present. `xsi:nil="true"` requires a nillable declaration,
no content and no fixed value. Value-space equality compares decimals numerically, floating-point values by IEEE
value, strings after whitespace normalization, and booleans with `1` equal to `true`. Defaults are used only to judge
validity and are never added to delivered data (ADR-043).

### ADR-043: Raw versus augmented data

Validation in Xmlith is non-augmenting: neither `RecordSchema` nor `DocumentValidator` changes what consumers see.
Events, projected fields and bound objects always reflect the raw document, and schema defaults and fixed values are
used only to judge validity. With fused validate-and-bind, an absent attribute that has a schema default binds as
absent, exactly as without validation, so missing, empty, null, nil, default and fixed remain distinguishable.
Defaults are visible as schema metadata through `RecordSchema.describe()`, and an augmenting mode would be a future,
separately labelled feature.

### ADR-044: Validate-and-bind fusion

`ValidatingBinder` in `xmlith-validate-binding` parses, validates and builds objects in a single pass, with no second
parse, DOM or intermediate maps. It hooks into `BindingReader` through an optional `EventTap`; content the codec skips
is still walked event by event so that it is validated, and without a tap the cost is one null check per event. A
record is returned only after its end tag has been validated and its object built, so an invalid value never reaches
a converter and an invalid record is never returned. The first failure in document order wins, a validation error
takes precedence over a binding error at the same event, and a schema-valid document can still fail binding under
the codec's conversion rules. Under `RECORD_QUARANTINE` a failing record is discarded and processing continues, and
the fused result is tested to equal validating first and binding afterwards.

## Query, transform and plans

### ADR-006: PathExpr v2 and the transform DSL, distinct from XPath and XSLT

The query language is PathExpr v2 with a typed expression language; it is never called XPath, and no API claims XPath
or XSLT conformance. It supports child, descendant and attribute steps, name tests with namespace wildcards,
predicates with comparisons and `and`/`or`/`not`, exact decimal arithmetic, and a fixed set of functions (`exists`,
`isNull`, `startsWith`, `endsWith`, `contains`, `length`, `round` and `divide`). Valid XPath outside this grammar,
such as other axes, positional predicates, unions or arbitrary function calls, is rejected with `QUERY_UNSUPPORTED`
naming the construct and its position, and is never reinterpreted. Every projection `PathExpr` remains valid with the
same meaning, the transform DSL is a builder API over these paths and expressions with no extension functions, and
compile limits (64 KiB of text, 128 path steps, expression depth 128, 4,096 nodes, 1,000 decimal digits) are checked
without recursion. Applications that need XPath or XSLT use an explicit standards provider instead (ADR-052).

### ADR-008: Publication modes: staged, provisional and batch

Each run chooses its publication mode explicitly, and no mode allows silent partial success. `STAGED`, the default
for document outputs, writes to a staging area and publishes only after the whole input has been parsed, every
validation obligation has passed, the writer has finished and the sink has accepted the commit; file targets are
published atomically (without overwriting by default, or replacing with `OutputTarget.path(p).replaceExisting()`), and
a file system that cannot do this fails the run with `OUTPUT_ATOMIC_UNAVAILABLE` instead of writing non-atomically.
Stream targets are staged in memory or in a private temporary file and copied only on commit; a failure during that
copy is reported as `OUTPUT_COMMIT_INCOMPLETE`, and all-or-nothing delivery to a stream requires a
`TransactionalSink`. `PROVISIONAL` writes immediately and labels the output as provisional in the API, the report and
callbacks until the run ends as `COMMITTED` or `FAILED` (a failed JSON array is left unterminated so it cannot be
mistaken for a complete one), and `BATCH` is described in ADR-060. Output that aliases the input is rejected with
`OUTPUT_ALIASES_INPUT`, in-place output is not supported, every staging resource is cleaned up on every path, and
`TransformReport` gives the status, counts, bytes and memory high-water mark.

### ADR-021: Compiled record projection

`RecordPlan` (immutable, thread-safe, compiled once) and `RecordReader` (sequential, with bounded state) extract typed
fields from repeated records using `PathExpr`, a small path language that is not XPath: absolute record paths,
relative field paths, `*`, a terminal `@attr`, and namespaces bound explicitly through `Namespaces`. Fields are typed
(string, integer, decimal, double, boolean and date and time types) with cardinality rules, `xsi:nil` is accepted only
on nillable fields, and mixed content is rejected unless the field explicitly concatenates its text. Filters support
typed comparisons, `exists`, `isNull` and boolean logic, and missing or nil values make comparisons false.
Unprojected subtrees are skipped with full well-formedness checking, the reader always reads to the end of the
document, and `explain()` describes the compiled plan.

### ADR-047: Immutable execution plans, streamability and explain

`QueryPlan` and `TransformPlan` are immutable, thread-safe and compiled once; they hold no input, output, index or
cursor references, and per-run state is bounded. Each plan reports one strategy chosen by deterministic rules:
`STREAMABLE` (one pass with state bounded by the plan), `RECORD_BUFFERED` (one pass that holds data-dependent
candidate results inside a record, up to the record buffer limit), `INDEX_REQUIRED` (runs only against an
`XmlIndex`; streaming execution refuses with `QUERY_REQUIRES_INDEX`) or `UNSUPPORTED` (a compile error with a
location). Sorting, grouping across records, global reordering and joins are unsupported, and nothing is ever silently
buffered or spilled to disk. Runtime limits in `QueryLimits` fail with `QUERY_LIMIT` or `TRANSFORM_LIMIT`, and every
run structure is reserved in the working-memory budget. `explain()` returns deterministic text covering the strategy
and its reasons, paths, predicate evaluation points, validation obligations, publication mode, lossy rules and limits,
and `cacheKey()` gives a canonical key for caching plans in the application; there is no global plan cache.

### ADR-048: Structural index

`XmlIndex` stores one compact entry per element and text node in document order, in chunked primitive arrays with no
Java object per node, plus an attribute table and per-element namespace declarations; comments and processing
instructions are not indexed. Values are either spans into the engine-owned source copy or a normalized copy in a
value arena, so they are exactly the parser's values and are never parsed again. For sources that are not UTF-8,
offsets are internal UTF-8 offsets and are labelled `TRANSCODED_UTF8`. Every chunk is reserved in the index's own
budget, so a source that does not fit fails the build with `INDEX_MEMORY_LIMIT` and no partial index, and `memory()`
reports the breakdown. Indexed queries run any supported PathExpr v2 plan and allow navigation by node id and
concurrent queries, while joins, reverse or sibling axes, sorting, grouping and updates are not supported.

### ADR-049: Typed expression semantics

Variables are declared with a type at compile time, and the bindings must supply exactly the declared variables with
matching Java types before any input is read, otherwise `QUERY_VARIABLE`. Prefixes resolve only through the plan's
namespace bindings, never through those of the document. A comparison is numeric and exact when either side is a
decimal (so `1.0 = 1.00`), otherwise it compares strings by code point with no case folding or normalization, and
comparisons over multi-valued paths are existential. Comparisons on missing or nil values are false (so `not(x > 5)`
is true when `x` is missing), type mismatches are counted and become `QUERY_TYPE_ERROR` under
`QueryOptions.strictTypes()`, and arithmetic is exact decimal with no binary floating point, changing scale only
through `round` and `divide` and capped at 1,000 digits. Streaming and indexed execution share one evaluator, so their
results and errors are identical.

### ADR-050: Transform operators, output formats and conversion profiles

Record transforms (`Transform.records`) select records and build typed output with filters, typed fields with
cardinality, nested groups, derived values and constants, while XML rewrites (`Transform.rewrite`) stream a
tree-preserving copy with renaming, removal, record filtering and removal of comments or processing instructions.
Output formats are JSON and NDJSON (RFC 8259; decimals keep their exact scale, and non-finite doubles are an error
unless `JsonOptions.nonFiniteAsString()` is set), CSV (RFC 4180; null is an empty unquoted field while the empty
string is `""`, and formula neutralization happens only with `CsvOptions.neutralizeFormulas()`) and XML records.
Shapes a format cannot represent are refused at compile time: repeated values in CSV need an explicit join rule or the
lossy first-value rule, and nested groups need an explicit explode. Mixed content is an error unless a field selects
`concatText()`, missing optional fields follow an explicit policy, and conversion errors either fail the run (the
default) or reject the record. Output is deterministic, with one record per accepted input record in document order,
and every lossy or explicit conversion is listed by `explain()`.

### ADR-051: Validation obligations in plans

Well-formedness is always part of a plan, and the parse always runs to the end of the document. Native schema
validation can be fused into a transform, and provider document validation runs as an explicit pre-pass over an
engine-owned snapshot of the input, with `STAGED` publication only. Selection never reduces coverage: filtered-out,
rejected and unselected records are validated too, a record that fails a filter is counted as filtered while a
schema-invalid record is counted as rejected, and filters never stand in for XSD validity. No pushdown may skip
validation or change error semantics, and within a record errors follow a fixed precedence: well-formedness and
limits, then schema errors, then the output contract, then the filter, then conversions. A fused transform produces
the same output and validation report as validating first and transforming afterwards.

### ADR-055: Execution interfaces for parallel, batch and columnar output

Compiled transform plans are split into immutable, shareable pieces: `OutputShape`, the ordered and typed description
of output fields used by every writer and adapter, and a pure per-record operator program, while per-record state
belongs to a single execution. Each emitted record carries its input ordinal, its source offset and whether it was
accepted, filtered or rejected. Caller output goes through the `RecordSink` SPI (`open`, `accept`, `finish`,
`abort`), whose `RecordView` gives typed, columnar-friendly access by field index and is valid only during `accept`;
`TransactionalSink` adds `prepare`, `commit` and `rollback` for atomic delivery. Reports carry records seen,
selected, filtered, rejected and emitted, bytes in and out, the managed high-water mark and optional phase timings.

## Standards providers

### ADR-022: Opt-in StAX adapter

`xmlith-stax` provides `XmlEngineInputFactory` and `XmlEngineOutputFactory` for the StAX API, backed by the native
parser. There is no service registration: applications opt in by instantiating the factories, and the JDK default
factory is never replaced. The secure profile is fixed (namespace-aware, non-validating, no DTD, no external
entities), and attempting to change those properties throws instead of being ignored. The adapter follows JDK
conventions for absent prefixes and namespace URIs, reports whitespace between elements as `CHARACTERS`, and never
closes caller streams.

### ADR-025: StAX explicit-encoding byte sources

When a caller passes an encoding to `createXMLStreamReader(InputStream, encoding)`, it must be one that Xmlith
supports for byte input, otherwise `UNSUPPORTED_ENCODING`. `maxInputBytes` limits the raw bytes read, including any
byte order mark, and fails with `INPUT_SIZE_LIMIT`. A byte order mark must agree with the given encoding, decoding is
strict, and a declaration naming a different charset is `ENCODING_MISMATCH`; because the caller's encoding is
external information, a Latin-1 document without a declaration is decoded as Latin-1. Text assembled by the adapter,
such as the result of `getElementText()`, is bounded by `maxTextLength`.

### ADR-052: Explicit standards-provider interoperability

XPath and XSLT are available only through explicitly named providers: the JDK's built-in implementation, or Saxon-HE
supplied by the application. There is no `ServiceLoader` discovery, no global JAXP property change and no fallback
between native execution and a provider, or between providers. Results follow the provider's standard and are
labelled with the provider's name and version, and a native PathExpr is never routed to a provider implicitly.
Provider routes parse the source with Xmlith's secure parser and materialize it for the provider under explicit size
and node limits, with provider memory reported separately. No provider is bundled or downloaded automatically:
Saxon-HE (MPL-2.0) is an optional dependency that the application adds itself.

### ADR-069: Provider selection, lifecycle and isolation

Providers (JAXP XPath, XSLT and DOM in `xmlith-jaxp`, Saxon-HE in `xmlith-saxon`, the JAXB reference implementation
bridge in `xmlith-jaxb-jakarta`, and the opt-in StAX and SAX factories in `xmlith-stax` and `xmlith-sax`) are chosen by
the application in code, never through `ServiceLoader`, `jaxp.properties`, system properties or the context class
loader. Xmlith ships no `META-INF/services` entries for `javax.xml` factories and never calls `System.setProperty`, so
adding an Xmlith jar changes no other code's XML behaviour. A requested provider that is missing, unqualified for the
feature, or rejects a required setting fails with a diagnostic instead of falling back to another route. Each provider
reports its name, version, implemented standards (XPath 1.0 and XSLT 1.0 for the JDK; XPath 3.1 and XSLT 3.0,
non-streaming and non-schema-aware, for Saxon-HE) and restrictions, and compiled expressions and stylesheets are
immutable and thread-safe with separate state per run. Providers live in optional modules that the native modules
never depend on, and Saxon-HE is the only Saxon edition integrated.

### ADR-070: Provider security configuration

Every provider route starts with all external access denied: external DTDs and entities, `xsl:import` and
`xsl:include`, `document()` and `doc()`, `unparsed-text()`, collections, secondary result documents, extension
functions and any network or file access by URI. Required security settings are verified on each factory instance,
and a provider that does not accept one fails closed. Documents given to providers are first parsed by the native
secure parser; inputs, expressions, parameters, node counts and output are bounded per run, and strings with unpaired
surrogates or non-XML characters are rejected rather than replaced. The one approved offline exception is
`ProviderPolicy.Builder.stylesheetModules(root)`, which lets stylesheet modules be read from a single directory checked
on its real path; that directory, the directories between it and each module, and every ancestor must belong to the
process user or root and must not be group- or world-writable (sticky directories such as `/tmp` excepted), so a root
created under a permissive umask is refused. Diagnostics never contain credentials, provider error text is redacted
and capped, and `xsl:message` output, which the stylesheet controls, is bounded and returned as document data.

### ADR-071: Execution boundaries and resource handling

Every operation runs in one of three reported execution classes: native streaming, native indexed (`XmlIndex`), or
materialized provider (JAXP, Saxon, DOM, JAXB reference implementation), and the APIs and the CLI's `explain` output
say which one ran. Materialization happens only in provider routes, after the native secure parse and under node and
byte limits; native routes never materialize implicitly. Provider trees, compiled stylesheets and evaluation state
are outside Xmlith's native budgets, so strict memory isolation requires the native path or a separate process. Whoever
opens a resource closes it: adapters do not close caller-supplied streams except where the standard API requires it
(for example, a SAX parser closes the `InputSource` stream at the end of `parse`). A `ProviderDocument` can be used
only by the provider instance that loaded it; any other instance refuses it with `DOCUMENT_MISMATCH`.

## Batch, parallel and adapters

### ADR-058: Non-blocking feeder over the same parser

`XmlEngine.openAsync()` returns an `AsyncXmlFeeder` that uses the same parser, grammar, limits and error codes as the
blocking cursor, with no background thread, so events, values, locations and errors are identical for any chunking of
the input. The caller feeds bytes while `needsInput()` is true and calls `poll()`, which reports an event,
`NEED_INPUT`, the end of the document or an error. `feed` copies the accepted bytes before it returns, so the caller
may reuse its buffer immediately, and buffering is bounded by the token limits and the budget, with larger chunks
accepted piecewise. Retries of incomplete tokens are spaced so the total scanning work stays linear in the token
length, `cancel()` makes the next `poll()` report `CANCELLED`, and every supported encoding is transcoded
incrementally.

### ADR-059: Parallel record execution

A single coordinator thread runs the ordinary blocking parser over the whole document, and record boundaries come only
from its events, never from splitting bytes. Each completed record is copied, with its ordinal, offset, location and
in-scope namespaces, into a private buffer and handed to a fixed pool of workers, each with its own parser session,
validator and writer, so values, errors and locations equal those of a sequential run. Parallel execution applies only
to eligible plans (record transforms with record-relative fields, local or no validation, NDJSON, JSON array or CSV
output, and UTF-8 input); everything else runs sequentially, and `explain` and the report say why. Output is ordered by
default through a bounded reorder buffer (unordered output is opt-in), all queues and worker partitions share one
configured memory budget that is checked before any input is read, and the first failure in document order wins.
Results are published only after the coordinator has reached the end of the document and every record has been
merged. Very small records are not detected automatically, so a parallel run over them can be slower than a
sequential one.

### ADR-060: Batch publication and checkpoints

`BATCH` publication groups records into batches by ordinal and commits each through a `BatchSink` with a stable
idempotency key, so committed batches survive later failures; the output remains provisional with respect to
whole-document validity until the final manifest marks the run complete. A sink declares whether it is idempotent or
at-least-once, and exactly-once is claimed only for an idempotent sink that can answer whether a batch was committed.
The built-in `FileBatchSink` writes immutable, fsynced part files that are published without overwriting, records
their SHA-256 digests and lists them in a final manifest, which consumers should require before trusting a directory.
After each committed batch a versioned, checksummed JSON checkpoint (never Java serialization) is written atomically,
and a resume re-verifies the source digest and every identity field and then replays the document from the start,
re-validating everything and skipping the output of committed batches. Checkpointing requires an immutable file or
byte source; generic streams cannot be resumed.

### ADR-061: Gzip input

`XmlSource.gzip(source, GzipLimits)` reads gzip input with a strict RFC 1952 reader built on the JDK `Inflater`:
header flags, CRC-32 and length are verified for every member, concatenated members are accepted, and trailing garbage
or truncation is `COMPRESSED_INPUT_INVALID`, never a silently short document. Compressed size, decompressed size (by
default the engine's `maxInputBytes`) and expansion ratio (200:1 by default) are limited while reading, before the
bytes reach the parser, and fail with `COMPRESSED_INPUT_LIMIT`. Reports carry compressed and decompressed byte counts,
and event offsets are decompressed offsets. Gzip input is sequential: it can be resumed only as a verified immutable
file, and in parallel runs the coordinator decompresses it.

### ADR-063: Batch hardening: source snapshot, verified recovery, bounded batches, canonical identity, run locks

A `BATCH` run first takes an engine-owned snapshot of its source, held in memory for small inputs or spooled to a
private file bounded by `maxSourceSpoolBytes` (1 GiB by default), and processes only that snapshot; a file that
changes during acquisition fails with `SOURCE_CHANGED`, so producers should publish source files immutably (write, then
rename), and after a process kill a private `xmlith-snapshot-*.spool` file may remain that can be deleted when no run
is active. On resume, every committed batch is serialized again and verified against the destination by content
digest, and completion is decided by verifying the destination's final manifest; any inconsistency is
`CHECKPOINT_MISMATCH`, and durable output is never silently overwritten or recreated. Batches are streamed to the sink
under a per-batch bound (`maxBatchBytes`, 64 MiB by default) and a cumulative output bound, an oversized record fails
with `OUTPUT_SIZE_LIMIT` without committing its batch, and the engine never holds a whole batch in memory. The run
identity uses a canonical, length-prefixed encoding that covers the source, parser limits, plan, variables, schema,
validation policy, sink and batch size. An operating-system file lock allows one active run per checkpoint or output
directory (`RUN_IN_PROGRESS` otherwise), and a failed or cancelled run keeps its committed batches, while
whole-document completion is reported separately.

### ADR-065: Native typed batches

Typed batches are produced from a record transform's output and keep all of its obligations: required fields, nil
rules, strict conversions, filters and validation. Each cell has one of four presence states (missing, nil,
present-empty or present with a value), stored as bitmaps rather than objects. `TypedMapping` is lossless by default:
decimals need an explicit precision and scale (up to 76 digits) or a text mapping, offset date-times need an explicit
offset policy, and a column that can be both missing and nil needs a presence column or an explicit, recorded lossy
collapse, otherwise building the mapping fails before any output. Conversions are exact (decimals never pass through
`double`, timestamps default to microseconds with truncation of finer fractions only on request, and no time zone is
applied anywhere), batch memory is reserved before every allocation (64 MiB by default), and the `TypedBatchSink` SPI
declares staged, provisional, durable-batch and idempotent capabilities. `TypedDigest`, a canonical digest of
destination-visible values, is independent of chunking and format, so native, Arrow, Parquet and JDBC output can be
compared, and a changed mapping makes a resume fail with `CHECKPOINT_MISMATCH`.

### ADR-066: Optional Apache Arrow adapter

`xmlith-arrow` is an optional module, which nothing else depends on, that writes typed batches as Arrow IPC with
Apache Arrow Java pinned at version 20.0.0. Arrow needs the JVM flag
`--add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED` on JDK 21 and 25; applications that use the
adapter add it themselves, and Xmlith never applies it globally. `ArrowTypedSink` offers an IPC file (staged and
published atomically), an IPC stream (provisional) and durable, idempotent part files with a manifest, all using a
fixed lossless type mapping that produces byte-identical files for equal input. Each sink has its own Arrow allocator
with an explicit limit (64 MiB by default), Arrow out-of-memory errors are reported as `WORKING_MEMORY_LIMIT`,
committed parts are reconciled by reading them back and comparing canonical digests, and `ArrowTypedReader` converts
IPC data back to canonical form. IPC compression, dictionary encoding and nested types are not supported.

### ADR-067: Hadoop-free Parquet backend (experimental)

`xmlith-parquet` writes typed batches to Parquet through the pure-Java Hardwood library (`dev.hardwood:hardwood-core`,
pinned at 1.1.0.CR1), and Hardwood types do not appear in the module's public API. parquet-java was rejected
permanently because its writer needs Hadoop classes at run time (ADR-064). Xmlith keeps control of publication: each
file, including its footer, is finished in a private staging area and published without overwriting, and any failure
publishes nothing. The type mapping is exact (including decimals up to 76 digits and timestamps with explicit units),
writer memory is bounded, conversion buffers are reserved in the run's batch memory, and committed parts are reconciled
by reading their content back. The adapter remains experimental until a final Hardwood release is adopted and verified
again; only the UNCOMPRESSED and GZIP codecs are offered, and on JDK 22 and later Hardwood may probe for a native
deflate library, which can print a restricted-method warning.

### ADR-068: Optional JDBC adapter

`xmlith-jdbc` provides one `JdbcTypedSink` with small dialects for PostgreSQL, Oracle, MySQL, MariaDB, H2, SQLite and
SQL Server; it uses only `java.sql`, the application supplies the driver, and an unknown database product is refused
rather than guessed. Mappings are lossless by default: a column type that would round, trim, pad or convert through a
session time zone is refused at `open` with `TRANSFORM_UNSUPPORTED` unless the matching explicit `JdbcOptions` decision
is made (for example `allowEmptyStringAsNull` for Oracle, or `utcInstantsAsLocalTimestamps` for MySQL and MariaDB).
Delivery is staged (one transaction per document), at-least-once batches, or idempotent batches in which a marker row
committed in the same transaction as the data makes re-delivery a no-op; a failure inside the database commit is
`OUTPUT_COMMIT_UNKNOWN` and is never retried blindly. Exactly-once is claimed only for idempotent batches, and only
while nothing but Xmlith writes to the data rows and the marker table, because markers cannot detect external deletion
or modification. Update counts are verified, so a trigger or rule that suppresses or multiplies rows makes the batch
fail and roll back, and diagnostics carry SQLState and vendor codes but never row values.

### ADR-075: Database-marker recovery profile (opt-in)

`JdbcOptions.markerRecoveryBatches(markerTable)` is an opt-in delivery in which transactional marker rows, committed
with each batch's data, are the authoritative recovery record; the default staged delivery and the other batch
profiles are unchanged. Instead of a durable local checkpoint per batch, the engine writes one local run record per
run, which binds the checkpoint directory to the run identity and holds the run lock. On resume the sink reads the
run's committed batches in one streamed query and refuses any gap, inconsistency or conflicting digest with
`CHECKPOINT_MISMATCH`; the document is then replayed from the start, committed batches are verified by content digest,
and only the remaining batches are written. The marker table is created from `JdbcTypedSink.recoveryMarkerTableDdl(...)`
and verified at open, and the profile is refused on dialects not listed by `JdbcDialect.markerRecoveryVerified()`. It
guarantees per-batch atomicity, a verified contiguous sequence of committed batches and exactly-once delivery per
batch, under the same assumption that only Xmlith writes the data rows and markers, but not whole-document atomicity,
which remains the role of staged delivery.

## API policy

### ADR-011: XmlException is unchecked

`XmlException` extends `RuntimeException` but is still declared in `throws` clauses for documentation. It carries a
stable `XmlErrorCode` with its `XmlErrorCategory`, an `XmlLocation` and, for limit failures, the configured limit.
Messages are generated by the engine and never contain input content. API misuse, such as calling a method in the
wrong state or an accessor for the wrong event, is an `IllegalStateException`, and stale views raise
`StaleViewException`.

### ADR-056: Additive error codes and categories

Query, transform and publication errors use three additional categories, `QUERY_ERROR`, `TRANSFORM_ERROR` and
`OUTPUT_PUBLICATION`, with codes such as `QUERY_UNSUPPORTED`, `INDEX_CLOSED`, `TRANSFORM_CONVERSION` and
`OUTPUT_ATOMIC_UNAVAILABLE`. Limit violations use the `LIMIT_EXCEEDED` category, and constructs outside a language use
`UNSUPPORTED_FEATURE`. Changes to `XmlErrorCode` are additive only: existing codes are never renamed or moved to
another category, so error handling based on codes keeps working. Validation codes were added under the same rule
(ADR-040).

### ADR-072: API compatibility policy

The public API is every public or protected type and member outside the `internal` packages of the published modules;
`io.github.xmlith.*.internal` packages are implementation details even though they are public for use across modules.
Before 1.0, source- or binary-incompatible changes are allowed when a defect or a reviewed decision requires them, but
every one is reported, so there are no silent API breaks. Compatibility reports produced with japicmp, a build tool
that is never a runtime dependency, list the changes between versions, and semantic changes that such a tool cannot
detect are listed explicitly. From 1.0 on, Xmlith follows semantic versioning.

### ADR-073: Unsupported-feature diagnostics

Unsupported features are rejected explicitly and as early as possible, using the standard API's own signal where one
exists. In StAX, unknown properties throw `IllegalArgumentException` and unsupported operations throw
`UnsupportedOperationException`; SAX uses `SAXNotRecognizedException` and `SAXNotSupportedException`; JAXP and Saxon
providers raise a provider exception with a stable code; and binding annotations outside the supported subset are
compile-time errors. The CLI reports unsupported option combinations as usage errors (exit code 2) and names any
missing optional module. Messages name the feature, the route and the supported alternative without quoting document
values, and the feature matrices that list every feature as supported, supported with restrictions or rejected are
the contract, so no request quietly runs with weaker semantics.
