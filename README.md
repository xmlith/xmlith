# Xmlith

Xmlith is an embeddable, high-performance XML engine for Java 21 and newer: a secure streaming parser and writer,
compile-time generated object binding, schema validation, queries, transformations and parallel processing of very large
documents, with optional typed outputs to Apache Arrow, Parquet and JDBC.

> **Status: public preview (0.9.0, planned).** Artifacts are not yet on Maven Central; build from source as shown
> below. Published performance figures are screening results; formal qualification has not yet been run.

## Why Xmlith

Most Java applications combine several XML stacks: StAX or SAX for streaming, JAXB for objects, DOM with XPath or XSLT
for queries and transforms, plus custom code for large files and data pipelines. Each has different security defaults,
memory behaviour and error handling. Xmlith provides one engine for these tasks:

- **One native kernel**: a single strict UTF-8 XML 1.0 parser and writer underneath every API.
- **Secure by default**: DOCTYPEs and external resources are rejected, and every input is bounded by explicit limits.
- **No reflection at run time**: object binding uses codecs generated at compile time.
- **Streaming first**: extraction, validation, queries and transformations run in a single pass where possible.
- **Scales out explicitly**: bounded parallel workers, typed batches, checkpoints and durable recovery for very large
  inputs.
- **No mandatory dependencies**: the core needs only the JDK. Optional adapters are added only when you need them, and
  Apache Hadoop is never used.

## Requirements

- Java 21 or newer. The project is verified on Java 21 and Java 25.
- Maven 3.9 or newer, or the included Maven Wrapper.

## Capabilities

| Area | What you get |
|---|---|
| Parsing and writing | Pull cursor, non-blocking feeder for asynchronous input, streaming writer, explicit resource limits |
| Object binding | Annotation processor generating codecs for records and POJOs; XSD-to-Java code generation; Jakarta XML Binding interoperability |
| Validation | Native compiled record schemas from an XSD subset; document validation through explicit providers |
| Queries | PathExpr v2 queries, streamed or over an optional structural index |
| Transformations | Record extraction and transforms to NDJSON, JSON, CSV and XML |
| Large inputs | Staged, atomic publication; bounded parallel execution; typed batches; checkpoints and recovery |
| Typed outputs (optional) | Apache Arrow IPC, Parquet without Hadoop (experimental), JDBC with an opt-in recovery profile |
| Interoperability | StAX and SAX adapters; XPath, XSLT and DOM provider bridges (JDK or optional Saxon HE); `xmlith` CLI |

## Installation

Xmlith is not yet published. Build and install it into your local Maven repository:

```sh
git clone https://github.com/xmlith/xmlith.git
cd xmlith
./mvnw -B install -DskipTests
```

Then depend on the modules you need. The coordinates below are **planned**; they work against your local repository
today and will work against Maven Central once the first release is published.

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.xmlith</groupId>
      <artifactId>xmlith-bom</artifactId>
      <version>0.9.0-SNAPSHOT</version>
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
</dependencies>
```

The [module guide](docs/installation.md) lists every module, its dependencies and which ones are optional.

## Quick start: native parsing

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#parse -->
```java
XmlEngine engine = XmlEngine.secure(); // secure defaults: no DTDs or external entities, explicit resource limits
List<Long> ids = new ArrayList<>();
try (XmlCursor cursor = engine.open(XmlSource.bytes(xml))) {
    for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
        if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("order")) {
            ids.add(cursor.attributeValue(cursor.attributeIndex("", "id")).asLong());
        }
    }
}
```

Writing uses the same engine:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#write -->
```java
ByteArrayOutputStream out = new ByteArrayOutputStream();
try (XmlWriter w = engine.newWriter(out)) {
    w.writeStartElement("order");
    w.writeAttribute("id", "3");
    w.writeStartElement("total");
    w.writeText("12.00");
    w.writeEndElement();
    w.writeEndElement();
    w.writeEndDocument();
}
```

## Generated object binding

Annotate a record or POJO. The annotation processor in `xmlith-binding-processor` generates its codec at compile time.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/Order.java#binding-model -->
```java
import io.github.xmlith.binding.annotation.XmlAttr;
import io.github.xmlith.binding.annotation.XmlBound;
import io.github.xmlith.binding.annotation.XmlChild;
import io.github.xmlith.binding.annotation.XmlRoot;
import java.math.BigDecimal;

@XmlBound
@XmlRoot(name = "order")
public record Order(@XmlAttr(name = "id", required = true) long id,
                    @XmlChild(name = "customer", required = true) String customer,
                    @XmlChild(name = "total") BigDecimal total) {
}
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#binding -->
```java
XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Order.class.getClassLoader()));
Order order = binder.read("<order id='7'><customer>Ada</customer><total>12.50</total></order>"
        .getBytes(StandardCharsets.UTF_8), Order.class);
byte[] xml = binder.writeBytes(order, Order.class); // generated codec: no reflection at run time
```

Missing, nil, empty and present values are kept distinct, and so are numeric zero and boolean `false`. Decimals are
exact `BigDecimal` values. See [generated binding](docs/guides/generated-binding.md).

## Streaming extraction

Extract records in a single pass, without building a document tree:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#extract -->
```java
TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("customer", "customer", FieldType.STRING)
        .field("total", "total", FieldType.DECIMAL)
        .toNdjson();
ByteArrayOutputStream out = new ByteArrayOutputStream();
Pipeline.run(XmlEngine.secure(), plan, XmlSource.bytes(ORDERS), OutputTarget.stream(out), PipelineOptions.provisional());
// out: {"id":1,"customer":"Ada","total":9.50}
//      {"id":2,"customer":"Linus","total":3.00}
```

## Schema validation

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#validate -->
```java
RecordSchema schema = RecordSchema.compile(SchemaSource.bytes("""
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
          <xs:element name="total">
            <xs:simpleType>
              <xs:restriction base="xs:decimal"><xs:fractionDigits value="2"/></xs:restriction>
            </xs:simpleType>
          </xs:element>
        </xs:schema>""".getBytes(StandardCharsets.UTF_8), "total.xsd"));
ValidationReport ok = schema.validate(XmlEngine.secure(), XmlSource.bytes("<total>9.50</total>".getBytes(StandardCharsets.UTF_8)),
        RecordSelection.document(), ValidationOptions.collect(10));
ValidationReport bad = schema.validate(XmlEngine.secure(), XmlSource.bytes("<total>9.505</total>".getBytes(StandardCharsets.UTF_8)),
        RecordSelection.document(), ValidationOptions.collect(10));
// ok.isValid() == true, bad.isValid() == false (three fraction digits)
```

## Queries and transformations

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#query -->
```java
QueryPlan totals = Query.compile("/orders/order/total", Namespaces.none());
List<String> values = new ArrayList<>();
totals.stream(XmlEngine.secure(), XmlSource.bytes(ORDERS), Bindings.none(), v -> values.add(v.asString()));
// values: [9.50, 3.00]; totals.strategy() == STREAMABLE (single pass, no document tree)
```

The same query can run over a structural index (`XmlIndex`) for repeated lookups. Transformations produce NDJSON, JSON,
CSV or XML; see [queries](docs/guides/queries.md) and [transformations](docs/guides/transformations.md).

## Large files and parallel execution

By default, work runs synchronously on the calling thread. Parallel execution uses Xmlith-managed bounded workers only
when you ask for it. Staged publication writes the output atomically only after the whole document has succeeded.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#parallel -->
```java
TransformReport report = Pipeline.run(XmlEngine.secure(), plan, XmlSource.path(input), OutputTarget.path(output),
        PipelineOptions.staged().parallel(ParallelOptions.workers(4))); // bounded workers; output order preserved
// report.committed() == true: output.ndjson was published atomically after the whole document succeeded
```

Checkpoints and durable committed prefixes let long runs resume after a failure; see
[parallel execution](docs/guides/parallel-execution.md) and [checkpoint and recovery](docs/guides/checkpoint-recovery.md).

## Optional Arrow, Parquet and JDBC outputs

Typed batches go to Apache Arrow (`xmlith-arrow`), Parquet (`xmlith-parquet`, experimental, Hadoop-free) or a database
(`xmlith-jdbc`, with a driver you supply). Add only the module you need.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/readme/ReadmeExamples.java#arrow -->
```java
TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("total", "total", FieldType.DECIMAL)
        .toSink();
BatchSchema schema = TypedMapping.of(plan).decimal("total", 10, 2).build();
TypedReport report = Pipeline.runTyped(XmlEngine.secure(), plan, XmlSource.bytes(ORDERS), schema,
        ArrowTypedSink.file(dir.resolve("orders.arrow"), ArrowOptions.defaults()),
        PipelineOptions.staged(), TypedOptions.defaults());
```

Apache Arrow requires the JVM flag `--add-opens=java.base/java.nio=ALL-UNNAMED`. See [Arrow](docs/integrations/arrow.md),
[Parquet](docs/integrations/parquet.md) and [JDBC](docs/integrations/jdbc.md).

## Standards interoperability

Existing code can move gradually:

- **StAX and SAX:** opt-in factories backed by the native kernel. They are not registered globally; you instantiate
  them explicitly.
- **XPath, XSLT and DOM:** explicit provider bridges to the JDK, or to Saxon HE through `xmlith-saxon`.
- **Jakarta XML Binding:** an optional bridge to the JAXB reference implementation.

See [interoperability](docs/interop/index.md) and the [migration guides](docs/migration/index.md).

## Performance

Screening measurements on a development workstation (JMH, Java 21.0.10) showed, among other results:

| Workload | Result (screening) |
|---|---|
| Raw parsing vs JDK StAX | 2.19× throughput (geometric mean, 7 documents) |
| Raw parsing vs Woodstox | 1.53× throughput |
| Object reading vs JAXB RI | 4.96× to 5.17× throughput per workload |
| Object writing vs JAXB RI | 2.24× to 2.98× throughput per workload |
| Binding, read and write combined | 3.61× JAXB RI; 1.19× the fastest other contender |
| Native XSD validation vs the JDK validation route | 2.49× throughput |
| Parallel execution, 8 workers vs 1 | 4.40× speedup |
| 100 GiB document, one pass to NDJSON | 484 s (211 MiB/s), 92,590 bytes of engine-managed memory at peak |

These figures are **not** formally certified, and some targets were not met; the
[benchmark report](docs/performance/benchmark-report.md) covers both. Formal qualification on dedicated bare-metal Linux
hardware ([release qualification](docs/performance/qualification.md)) has not yet been run. Results depend on hardware,
JVM and workload.

## Security and resource limits

`XmlEngine.secure()` rejects DOCTYPE declarations, never fetches external resources and enforces limits on depth, sizes,
counts and expansion. Provider bridges (XPath, XSLT, DOM, JAXB) are hardened and selected explicitly. See
[security](docs/operations/security.md) and [memory and resource management](docs/operations/resource-limits.md). Report
vulnerabilities privately as described in [SECURITY.md](SECURITY.md).

## Known limitations

Xmlith is a preview.
- Only a documented subset of XSD is compiled natively.
- The Parquet adapter is experimental.
- Windows verification is still pending.
- Some performance targets were not met in screening.

See [known limitations](docs/operations/known-limitations.md) for the complete list.

## Documentation

- Documentation site: <https://xmlith.github.io/xmlith/> (planned), also browsable in [`docs/`](docs/index.md).
- [Getting started](docs/getting-started.md), [guides](docs/guides/index.md), [reference](docs/reference/index.md)
  (CLI, configuration, error codes, feature matrix, API), [architecture](docs/architecture/index.md).

## Contributing and license

Contributions are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). Commits must be signed off under the
[Developer Certificate of Origin](DCO) (`git commit -s`). By participating you agree to the
[Code of Conduct](CODE_OF_CONDUCT.md).

Xmlith is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components used by optional modules are
listed in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md). Xmlith is not an Apache Software Foundation project.
