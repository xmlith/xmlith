---
title: Engine architecture
parent: Architecture
nav_order: 1
---

# Engine architecture
{: .no_toc }

Xmlith is built around one native kernel: a strict, non-recursive XML 1.0 scanner with a pull cursor and a writer.
Every other capability (projection, binding, validation, query, transformation, typed outputs and the standard API
adapters) is a layer over the same kernel, so all of them share one grammar, one set of limits, one memory-accounting
model and one set of error codes.

1. TOC
{:toc}

## Module layers

| Layer | Modules | Dependencies |
|---|---|---|
| Public contracts | `xmlith-api` | JDK only |
| Kernel | `xmlith-core` (cursor, writer, sessions, nonblocking feeder, record projection) | JDK and `xmlith-api` only |
| Native engine | `xmlith-binding`, `xmlith-binding-processor`, `xmlith-schema-codegen`, `xmlith-validate`, `xmlith-validate-binding`, `xmlith-query`, `xmlith-transform`, `xmlith-pipeline` | Xmlith modules (the binding processor and schema generator are build-time tools) |
| Standard API adapters | `xmlith-stax`, `xmlith-sax` (native); `xmlith-jaxp`, `xmlith-saxon`, `xmlith-jaxb-jakarta` (delegated providers) | Native engine; Saxon-HE and the JAXB RI only in their own optional modules |
| Optional typed-output adapters | `xmlith-arrow`, `xmlith-parquet` (experimental), `xmlith-jdbc` | Pinned third-party libraries, declared and never bundled |
| Tools | `xmlith-cli`, `xmlith-bom` | The modules above |

Dependency rules, enforced by the build:

- `xmlith-api` and `xmlith-core` depend on the JDK only.
- Core and native modules never depend on the optional adapters; using the native XML APIs pulls in none of the
  adapters' dependencies.
- No mandatory JVM flags, native libraries or external services. Adapter-specific JVM flags are documented per adapter
  and never applied globally.
- No `sun.misc.Unsafe`, `jdk.internal`, preview or incubator APIs in Xmlith's own code. Third-party native or Unsafe code
  is allowed only inside optional adapters.
- Hadoop, Hadoop-dependent libraries (including shaded or relocated forms), Spark and Kafka are never dependencies.
- Exact pinned versions; adapters are separate artifacts, never fat or shaded jars.

## Kernel components

| Concern | How it works |
|---|---|
| Input and buffer handling | `byte[]` sources are borrowed and parsed in place (zero copy). Streams, channels, files and `ByteBuffer`s are read through a sliding window. Responsibility for closing is explicit: a source opened by Xmlith, or handed over with `closeWithCursor`, is closed exactly once; a borrowed source is never closed. |
| Window management | The window is compacted to the start of the current token and grows, within the memory budget, only for tokens that do not fit. All index shifting after a refill happens in one place. |
| Byte scanning | Word-at-a-time (8-byte SWAR) candidate masks find bytes of interest; per-byte class tables and the grammar decide every candidate. Implemented with `VarHandle` byte-array views, without Unsafe. |
| UTF-8 decoding | Strict validation (no overlong forms, surrogates or values above U+10FFFF) with an inline fast path for 2- and 3-byte sequences and a `Char` production check. |
| Other encodings | Detected from the byte order mark, the encoding signature and the declaration, then transcoded strictly to UTF-8 before the scanner. The kernel always works on UTF-8. |
| Grammar | A non-recursive state machine with an explicit element stack: one token per call, no recursion on input depth. |
| Namespaces | Constant-time prefix-to-URI lookup with an undo log unwound at each element end. |
| Names and symbols | Per-document intern tables with a seeded hash, byte-exact equality and a bounded count (`maxDistinctNames`); qualified names are split once. |
| Event representation | Values are spans into the window plus flags. Values that need normalization (references, line ends, attribute whitespace) are normalized eagerly during the scan into a separate buffer. |
| Resource accounting | Every engine array is reserved against the working-memory budget before allocation, including the transient old and new arrays of a resize. |
| Public cursor | `XmlCursor` with explicit lifecycle and accessor preconditions; `ValueView`s are stamped with a 64-bit generation and fail with `StaleViewException` once the cursor moves on. |
| Serialization | `XmlWriter` enforces the grammar, escapes content, optionally repairs namespaces and counts every output byte against a budget. |
| Errors and locations | Stable `XmlErrorCode`s; line and column are computed lazily and linearly, without per-byte line counting in hot loops. |

The kernel validates everything it scans, including content it skips: `skipSubtree()` and unselected record content go
through the same scanner, so nothing passes without being checked.

## Document states

| State | Accepts | Moves to |
|---|---|---|
| Initial | Byte order mark and encoding signature check, optional XML declaration | Prolog (START_DOCUMENT) |
| Prolog | Whitespace, comments, processing instructions | Content at the document element's start tag; failure on a DOCTYPE (`DOCTYPE_PROHIBITED`), text, or end of input (`NO_ROOT_ELEMENT`) |
| Content | Start and end tags, text, CDATA, comments, processing instructions | Epilog after the document element's end tag; failure on a mismatched tag, end of input (`UNCLOSED_ELEMENT`) or any malformed token |
| Epilog | Whitespace, comments, processing instructions | Done at end of input (END_DOCUMENT); failure on a second element (`MULTIPLE_ROOTS`), text or CDATA |
| Done / Failed | Nothing | Terminal |

A document is well-formed only once `next()` has returned END_DOCUMENT; earlier events are provisional. A failure is
terminal, and the first error is preserved as the cause of later state errors.

## Invariants

1. Scanning a token has no observable side effects before the token is committed. This makes tokens restartable, which
   is what the nonblocking feeder builds on.
2. A START_ELEMENT event carries complete, resolved attributes and namespace declarations; an empty element yields a
   start and an end event; namespace scopes are unwound when the end event is delivered.
3. A value view fails with `StaleViewException` once its cursor's generation changes (advance, failure or close).
   Generations are strictly increasing 64-bit counters that are never reused, and a view is bound to its cursor's
   identity, so it can never match another document. Inside a zero-copy callback the borrowed bytes stay valid, and the
   cursor rejects `next()`, `skipSubtree()` and `close()` until the callback returns.
4. Limits are checked on logical (normalized) sizes, and streaming refills check text and attribute limits before the
   window grows.
5. Engine memory is reserved before allocation and released exactly once on completion, failure or close; caller-owned
   arrays are not counted.
6. Completion, failure and close drop all document state (window or caller array, normalized values, scratch,
   attribute, namespace and stack arrays, name tables). Only the final location, depth and counters remain.
7. Opening is transactional: if initialization fails, a source opened by Xmlith or handed over is closed exactly once,
   and a borrowed source is never closed.
8. Locations are linear over the document even when requested on every event.

## Reuse, sessions and nonblocking input

- `XmlEngine` is immutable and thread-safe; it holds only limits. Each `open` creates a fresh, bounded workspace.
- `XmlSession` reuses one bounded workspace across documents with a full reset in between; there is no hidden pooling.
- `AsyncXmlFeeder` drives the same parser from pushed chunks. Fed bytes are copied, an incomplete token is replayed
  from a state snapshot when more input arrives, and rescanning stays linear in the input size. No thread is created.

## Layers over the kernel

| Layer | Design |
|---|---|
| Record projection (`io.github.xmlith.project`) | A compiled, immutable `RecordPlan` matches records by symbol id over a path subset, converts typed fields exactly and evaluates filters while the record streams. Its state lives in a separate partition of the same memory budget. |
| Binding (`xmlith-binding`) | Codecs are generated at build time by an annotation processor (no reflection at run time) and registered explicitly. They read from the kernel cursor through a narrow interface, so binding shares the kernel's grammar, limits and error locations. |
| Validation (`xmlith-validate`) | Schemas are compiled once into immutable models; content models become deterministic counter automata without expanding `maxOccurs`. Validation state is per call, bounded and accounted in the shared budget, and native validation runs fused into the same traversal as projection or transformation. Full XSD goes through an explicit, fail-closed JDK provider route. |
| Query (`xmlith-query`) | PathExpr expressions compile to immutable plans with a strategy chosen by fixed rules: streamable, record-buffered, or index-required. The structural index stores an immutable source snapshot and compact columns within a fixed memory budget. |
| Transform and pipeline (`xmlith-transform`, `xmlith-pipeline`) | Record transforms and rewrites compile to plans that run as one fused traversal: parse, validate, filter, convert and write in a single pass, with explicit publication (STAGED, PROVISIONAL, BATCH) and checkpointed recovery. |
| Parallel execution | The calling thread parses and seals record boundaries; a fixed number of workers process whole records with their own parsers; output is merged in document order under byte credits. Ineligible plans fall back to the sequential path and say why. |
| Typed batches | Records become columnar typed batches with explicit presence states and exact decimals and temporals; adapters (Arrow, Parquet, JDBC) consume them through one sink interface. |

## Execution classes

Every operation reports which class it ran in:

- **Native streaming**: kernel cursor, StAX and SAX adapters, projection, streaming queries, transforms, native
  validation, typed batches. Bounded by Xmlith's limits.
- **Native indexed**: `XmlIndex` and indexed queries, bounded by the index's own budget.
- **Materialized provider**: JAXP DOM, XPath and XSLT, Saxon, the JAXB RI bridge. The document is materialized after
  the native secure parse; provider-internal memory is outside Xmlith's budget.

A provider route is never presented as native XPath, XSLT or JAXB, and provider timings are never reported as native
speedups.

## Evaluated and not adopted

A Vector API (SIMD) scanner was evaluated against the scalar word-at-a-time scanner and showed no gain for the kernel.
It is not used; the experimental `xmlith-simd` module is kept separate from the core and is not part of the library
artifacts.

For the reasoning behind these choices, see [Architecture decisions](decisions.md).
