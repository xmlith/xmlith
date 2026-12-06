---
title: Installation and modules
nav_order: 3
---

# Installation and modules
{: .no_toc }

Xmlith is a set of small Maven modules. The core parser and writer depend only on the JDK; everything else is added
module by module, only when you need it.

1. TOC
{:toc}

## Requirements

| Requirement | Version |
|---|---|
| Java | 21 or later. Xmlith is also verified on Java 25. |
| Maven (to build from source) | 3.9 or later. The Maven Wrapper (`mvnw`, `mvnw.cmd`) is included and downloads a suitable Maven. |

The library uses no `Unsafe`, native code, incubator or preview features in its core modules, and needs no JVM flags
except where a specific optional module says so (see [JVM flags](#jvm-flags)).

## Maven coordinates (planned)

{: .warning }
Xmlith is **not yet published to Maven Central**. The coordinates below are planned for the first public preview,
`0.9.0`. Until then, [build and install from source](#build-and-install-from-source) and use the version
`0.9.0-SNAPSHOT`.

- Group id: `io.github.xmlith`
- Artifact ids: `xmlith-*` (see the [module inventory](#module-inventory))
- Java packages: `io.github.xmlith.*`; every jar declares an `Automatic-Module-Name` such as `io.github.xmlith.core`.

Import the BOM once, then declare only the modules you use, without versions:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.xmlith</groupId>
      <artifactId>xmlith-bom</artifactId>
      <version>0.9.0</version> <!-- planned; use 0.9.0-SNAPSHOT for a local build -->
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>io.github.xmlith</groupId>
    <artifactId>xmlith-core</artifactId>
  </dependency>
  <!-- add further modules as needed, for example: -->
  <dependency>
    <groupId>io.github.xmlith</groupId>
    <artifactId>xmlith-pipeline</artifactId>
  </dependency>
</dependencies>
```

The BOM only aligns versions: importing it adds no dependency, and optional modules stay optional.

## Build and install from source

```bash
git clone https://github.com/xmlith/xmlith.git
cd xmlith
./mvnw -B install -DskipTests
```

On Windows, use `mvnw.cmd -B install -DskipTests`. This installs every library module with version `0.9.0-SNAPSHOT`
into your local Maven repository (`~/.m2/repository`), where your projects can use it. Internal modules (tests,
examples, conformance and benchmarks) are built but not meant to be used as dependencies.

To build and run the full test suite instead, use `./mvnw -B verify`.

## Choose your modules

| You want to | Add |
|---|---|
| Parse and write XML | `xmlith-core` |
| Bind XML to Java records and classes | `xmlith-binding`, plus `xmlith-binding-processor` at compile time |
| Generate Java types from an XSD | `xmlith-schema-codegen` (build-time tool) |
| Validate against an XSD | `xmlith-validate`; add `xmlith-validate-binding` to validate and bind in one pass |
| Query documents by path, build a structural index | `xmlith-query` |
| Transform records to NDJSON, JSON, CSV or XML; parallel and checkpointed runs; typed batches | `xmlith-pipeline` (brings `xmlith-transform`, `xmlith-query`, `xmlith-validate` and `xmlith-binding`) |
| Keep StAX or SAX code, on the native parser | `xmlith-stax` or `xmlith-sax` |
| DOM, XPath 1.0 and XSLT 1.0 through the JDK, with the secure parser | `xmlith-jaxp` |
| XPath 3.1 and XSLT 3.0 | `xmlith-saxon` (optional, Saxon HE) |
| Run unchanged JAXB models through the JAXB reference implementation | `xmlith-jaxb-jakarta` (optional) |
| Write Apache Arrow, Apache Parquet or database tables | `xmlith-arrow`, `xmlith-parquet` or `xmlith-jdbc` (optional); see [Arrow](integrations/arrow.md), [Parquet](integrations/parquet.md), [JDBC](integrations/jdbc.md) |
| Use Xmlith from the command line | `xmlith-cli`; see the [CLI reference](reference/cli.md) |

### Annotation processing for generated binding

`xmlith-binding-processor` is needed only by the compiler. Add it with `provided` scope and enable annotation
processing explicitly, because recent JDKs no longer run processors found on the class path by default:

```xml
<dependency>
  <groupId>io.github.xmlith</groupId>
  <artifactId>xmlith-binding-processor</artifactId>
  <scope>provided</scope>
</dependency>
```

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration>
    <proc>full</proc>
  </configuration>
</plugin>
```

See [Generated binding](guides/generated-binding.md).

## Module inventory

Every module of the build. "Runtime dependencies" lists Xmlith modules and third-party libraries; the JDK is always
required and not listed.

| Module | What it is | Runtime dependencies | Use |
|---|---|---|---|
| `xmlith-bom` | Bill of materials: aligned versions of every library module. | none | Library (import scope) |
| `xmlith-api` | Public contracts: events, names, locations, errors, limits, sources, cursor and writer interfaces. | none (JDK only) | Library (core) |
| `xmlith-core` | Native parser and writer, parser sessions, nonblocking feeder, record projection. | `xmlith-api` | Library (core) |
| `xmlith-stax` | Opt-in StAX `XMLInputFactory`/`XMLOutputFactory` and event reader/writer on the native parser and writer. Not registered as a service provider: instantiate the factories explicitly. | `xmlith-core` | Library |
| `xmlith-sax` | Opt-in SAX2 `XMLReader` and `SAXParserFactory` on the native parser. Not registered as a service provider. | `xmlith-core` | Library |
| `xmlith-binding` | Binding runtime: annotations, `XmlBinder`, `CodecRegistry`, `Nillable`, codec interfaces. No Jakarta dependency. | `xmlith-core` | Library |
| `xmlith-binding-processor` | Annotation processor that generates codecs from native or Jakarta XML Binding annotations. | `xmlith-binding` | Build time (`provided`) |
| `xmlith-schema-codegen` | Deterministic XSD-to-Java generator (command line and API) for a documented XSD subset. | `xmlith-binding` | Build-time tool |
| `xmlith-validate` | Native compiled XSD validation (`RecordSchema`) and the secured JDK XSD 1.0 bridge (`DocumentValidator`). | `xmlith-core` | Library |
| `xmlith-validate-binding` | Validation and binding in one pass (`ValidatingBinder`). | `xmlith-validate`, `xmlith-binding` | Library |
| `xmlith-query` | PathExpr compiler, streaming queries and the structural index (`XmlIndex`). | `xmlith-core` | Library |
| `xmlith-transform` | Transform language and NDJSON, JSON, CSV and XML writers. | `xmlith-core`, `xmlith-query` | Library |
| `xmlith-pipeline` | Execution with publication guarantees, fused validation, parallel execution, checkpointed batches and typed batches. | `xmlith-core`, `xmlith-query`, `xmlith-transform`, `xmlith-validate`, `xmlith-binding` | Library |
| `xmlith-jaxp` | Explicit, fail-closed bridges to the JDK's XPath 1.0, XSLT 1.0 and DOM, fed by the native secure parser. | `xmlith-core` | Library |
| `xmlith-saxon` | Optional XPath 3.1 and XSLT 3.0 provider over Saxon HE (non-streaming, non-schema-aware). | `xmlith-jaxp`, Saxon HE 12.9 (MPL-2.0) | Optional integration |
| `xmlith-jaxb-jakarta` | Optional route through the Jakarta XML Binding 4 reference implementation, over the native parser and writer. | `xmlith-stax`, Jakarta XML Binding API 4.0.5, JAXB runtime 4.0.9 | Optional integration |
| `xmlith-arrow` | Optional Apache Arrow IPC writer for typed batches. | `xmlith-pipeline`, Apache Arrow Java 20.0.0 (`arrow-vector`, `arrow-memory-core`, `arrow-memory-unsafe`) | Optional integration |
| `xmlith-parquet` | Experimental optional Apache Parquet writer for typed batches, using the Hadoop-free Hardwood writer. | `xmlith-pipeline`, `dev.hardwood:hardwood-core` 1.1.0.CR1 | Optional integration (experimental) |
| `xmlith-jdbc` | Optional JDBC writer for typed batches, using `java.sql` only. Your application supplies the JDBC driver. | `xmlith-pipeline` | Optional integration |
| `xmlith-cli` | Command-line tool: validate, select, transform, convert, inspect, explain. Discovers `xmlith-arrow` and `xmlith-parquet` on the class path when present. | `xmlith-core`, `xmlith-query`, `xmlith-transform`, `xmlith-validate`, `xmlith-pipeline`, `xmlith-jaxp` | Tool |
| `xmlith-simd` | Experimental Vector API (`jdk.incubator.vector`) scanning, isolated from the core and not used by it. Not part of the BOM. Needs `--add-modules jdk.incubator.vector`. | none | Experimental |
| `xmlith-testkit` | Test utilities: semantic digest, StAX event adapter, fixture generator. | `xmlith-api` | Internal, not published |
| `xmlith-binding-tests` | Binding test models and tests. | — | Internal, not published |
| `xmlith-examples` | Runnable examples, including every code sample in this documentation. | — | Internal, not published |
| `xmlith-conformance` | W3C conformance runner, differential and fuzz tests. | — | Internal, not published |
| `xmlith-benchmarks` | Benchmarks. Never a dependency of the library. | — | Internal, not published |

Transitive dependencies of the third-party libraries (for example the Jackson and FlatBuffers libraries used by Arrow)
are not listed.

## Dependency rules

- **The core is JDK-only.** `xmlith-api` and `xmlith-core` depend on nothing but the JDK; the build enforces this.
  `xmlith-binding`, `xmlith-validate`, `xmlith-query`, `xmlith-transform`, `xmlith-pipeline`, `xmlith-jaxp`,
  `xmlith-stax` and `xmlith-sax` add only other Xmlith modules (and the JDK's `java.xml` where they bridge to it).
- **Integrations are opt-in.** Saxon, the JAXB reference implementation, Arrow, Parquet and JDBC live in their own
  modules. No core or engine module depends on them, and nothing switches to them automatically: you select them in
  code.
- **No Apache Hadoop.** Hadoop is never a dependency of any Xmlith module, directly, transitively, shaded or
  relocated. Parquet support uses a Hadoop-free writer; the build fails if a Hadoop artifact appears.
- **Generated binding has no runtime processor.** `xmlith-binding-processor` and `xmlith-schema-codegen` are only
  needed while compiling.

## JVM flags

No flags are needed for the core or the engine modules. Specific optional modules need:

| Module | Flag | Why |
|---|---|---|
| `xmlith-arrow` | `--add-opens=java.base/java.nio=org.apache.arrow.memory.core,ALL-UNNAMED` | Required by Apache Arrow's memory module. Apply it only to applications that use Arrow. See [Arrow](integrations/arrow.md). |
| `xmlith-simd` | `--add-modules jdk.incubator.vector` | Experimental module using the incubating Vector API. |

## Related pages

- [Getting started](getting-started.md)
- [Integrations](integrations/index.md) and [Standards interoperability](interop/index.md)
- [Configuration reference](reference/configuration.md)
