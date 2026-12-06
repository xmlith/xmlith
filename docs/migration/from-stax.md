---
title: From StAX
parent: Migration guides
nav_order: 1
---

# Migrating from StAX
{: .no_toc }

Existing StAX code can move to Xmlith in three steps. Each step is useful on its own: the first changes one line, the
last replaces the hand-written loop with a declaration.

1. TOC
{:toc}

## Before

A typical StAX extraction loop:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromStaxExample.java#before -->
```java
static List<String> totals(XMLInputFactory factory, byte[] xml) throws Exception {
    List<String> totals = new ArrayList<>();
    XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream(xml));
    while (r.hasNext()) {
        if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("total")) {
            totals.add(r.getElementText());
        }
    }
    r.close();
    return totals;
}
```

## Step 1: swap the factory

Add `xmlith-stax` and create `XmlEngineInputFactory` instead of calling `XMLInputFactory.newFactory()`. The loop
does not change:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromStaxExample.java#swap-factory -->
```java
List<String> before = totals(XMLInputFactory.newDefaultFactory(), XML); // the JDK's StAX
List<String> after = totals(new XmlEngineInputFactory(), XML);          // the only change: the factory
```

The adapter is an explicit object; it is never registered globally, so other code in the same JVM keeps its StAX
implementation. Use `new`: the inherited static `XmlEngineInputFactory.newFactory()` returns the JDK's factory.

What changes for your code:

- **Secure profile.** A DOCTYPE is an error, external entities are never resolved and only the predefined entities
  exist. `supportDTD`, `isValidating` and similar properties accept only their secure value.
- **Limits.** Input size, depth, names, attributes and text are bounded by `XmlLimits.secureDefaults()`; set the
  `io.github.xmlith.limits` property to change them.
- **Unsupported properties are refused** with `IllegalArgumentException` instead of being ignored, and an event
  allocator is not supported.
- **Locations.** `getCharacterOffset()` is a byte offset, and columns count code points.

The full property and method matrix is in [StAX](../interop/stax.md).

## Step 2: use the native cursor

The native `XmlCursor` is a pull parser like `XMLStreamReader`, with values exposed as views instead of strings:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromStaxExample.java#cursor -->
```java
XmlEngine engine = XmlEngine.secure();   // immutable; create once and share
List<String> totals = new ArrayList<>();
try (XmlCursor c = engine.open(XmlSource.bytes(XML))) {
    boolean inTotal = false;
    for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
        switch (e) {
            case START_ELEMENT -> inTotal = c.localName().equals("total");
            case TEXT -> {
                if (inTotal) {
                    totals.add(c.text().asString()); // a view: copy (asString) to keep it
                }
            }
            case END_ELEMENT -> inTotal = false;
            default -> {
            }
        }
    }
}
```

- `XmlEngine` is immutable and thread-safe; create it once. A cursor belongs to one thread and is closed with
  try-with-resources.
- Values (`text()`, `attributeValue(i)`) are views that are valid until the next event; call `asString()` (or copy)
  to keep them.
- The document is known to be well-formed only once `next()` has returned `END_DOCUMENT`.

See the [native parser guide](../guides/native-parser.md).

## Step 3: declare the extraction

Most extraction loops become a record transform that selects records and typed fields, and writes NDJSON, JSON, CSV,
XML records or typed batches:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromStaxExample.java#declarative -->
```java
TransformPlan plan = Transform.records("/orders/order", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("total", "total", FieldType.DECIMAL)
        .toNdjson();                     // compile once, run many times
ByteArrayOutputStream out = new ByteArrayOutputStream();
TransformReport report = Pipeline.run(engine, plan, XmlSource.bytes(XML), OutputTarget.stream(out),
        PipelineOptions.staged());
// {"id":1,"total":9.50}
// {"id":2,"total":3.00}
```

The plan is compiled once and reused; values are converted to their declared types (`LONG`, `DECIMAL`, ...) and a
record that violates its contract fails the run or is rejected, as you choose. With STAGED publication the output is
published only when the whole document succeeded.

## Next steps

- [Large files](large-files.md): gzip input, limits and atomic file output.
- [Typed outputs](typed-outputs.md): Arrow, Parquet and JDBC instead of hand-written writers.
- [Migrating from SAX](from-sax.md).
