---
title: Getting started
nav_order: 2
---

# Getting started
{: .no_toc }

This page takes you from an empty project to parsing and writing XML with Xmlith in a few minutes.

1. TOC
{:toc}

## Requirements

- Java 21 or later (Xmlith is also verified on Java 25).
- Maven 3.9 or later, or any build tool that can consume Maven artifacts.

## Add Xmlith to your build

{: .note }
Xmlith is not yet published to Maven Central. The coordinates below are the planned ones for the first public
preview. Until it is released, build and install Xmlith locally and use the version `0.9.0-SNAPSHOT`, as described in
[Installation and modules](installation.md#build-and-install-from-source).

Parsing and writing need only `xmlith-core` (which brings in `xmlith-api`). Both depend on nothing but the JDK.

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.xmlith</groupId>
      <artifactId>xmlith-bom</artifactId>
      <version>0.9.0</version> <!-- planned -->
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

## Parse a document

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GettingStartedExample.java#parse -->
```java
XmlEngine engine = XmlEngine.secure();                     // immutable and thread-safe: create once, share

byte[] xml = """
        <cart>
          <item sku="A-1"><price>9.50</price></item>
          <item sku="B-7"><price>0.99</price></item>
        </cart>
        """.getBytes(StandardCharsets.UTF_8);

BigDecimal sum = BigDecimal.ZERO;
int items = 0;
try (XmlCursor cursor = engine.open(XmlSource.bytes(xml))) {   // one cursor per document, one thread
    for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
        if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("item")) {
            items++;
        } else if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("price")) {
            cursor.next();                                 // the TEXT event
            sum = sum.add(cursor.text().asDecimal());      // exact decimal arithmetic
        }
    }
}
```

`items` is 2 and `sum` is exactly `10.49`. Three things to notice:

- `XmlEngine.secure()` creates an engine with secure defaults: DOCTYPEs are rejected, so external entities and entity
  expansion attacks are impossible, and input size, depth, text length and memory are bounded.
- The cursor is a pull parser: you call `next()` and read the current event's data. The document is well-formed only
  once `next()` returned `END_DOCUMENT`.
- `asDecimal()` returns an exact `BigDecimal`; numeric values never pass through `double` unless you ask for one.

## Write a document

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GettingStartedExample.java#write -->
```java
ByteArrayOutputStream out = new ByteArrayOutputStream();
try (XmlWriter w = engine.newWriter(out)) {
    w.writeStartElement("summary");
    w.writeAttribute("items", Integer.toString(items));
    w.writeText(sum.toPlainString());
    w.writeEndDocument();
}
String summary = out.toString(StandardCharsets.UTF_8);    // <summary items="2">10.49</summary>
```

The writer escapes text and attribute values and refuses anything that would not be well-formed XML.

## Handle errors

Every problem is reported as an unchecked `XmlException` with a stable code and a location:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GettingStartedExample.java#errors -->
```java
XmlException failure = null;
try (XmlCursor cursor = engine.open(XmlSource.bytes("<!DOCTYPE cart><cart/>".getBytes(StandardCharsets.UTF_8)))) {
    while (cursor.next() != XmlEvent.END_DOCUMENT) {
        // a document is well-formed only once END_DOCUMENT is reached
    }
} catch (XmlException e) {
    failure = e;
}
XmlErrorCode code = failure.code();                       // DOCTYPE_PROHIBITED
String where = failure.location().toString();             // [offset 0, line 1, column 1]
```

`XmlException.category()` groups codes into families such as `MALFORMED_XML`, `SECURITY_POLICY` and
`LIMIT_EXCEEDED`. See [Error codes](reference/error-codes.md).

## Where to go next

| You want to | Read |
|---|---|
| Stream through events, read typed values, set limits | [Native parser](guides/native-parser.md) |
| Generate XML safely | [Native writer](guides/native-writer.md) |
| Read and write Java objects without reflection | [Generated binding](guides/generated-binding.md) |
| Validate against an XSD | [XSD validation](guides/xsd-validation.md) |
| Select values by path, or index a document for many queries | [Queries and structural indexing](guides/queries.md) |
| Convert XML records to NDJSON, JSON, CSV or XML | [Transformations](guides/transformations.md) |
| Parse bytes that arrive in chunks without blocking | [Nonblocking parsing](guides/async-parsing.md) |
| Use multiple cores for one large document | [Parallel execution](guides/parallel-execution.md) |
| Keep using StAX, SAX, DOM, XPath, XSLT or JAXB | [Standards interoperability](interop/index.md) and [Migration guides](migration/index.md) |
| Write Arrow, Parquet or database tables | [Integrations](integrations/index.md) |
| Choose modules for your build | [Installation and modules](installation.md) |
