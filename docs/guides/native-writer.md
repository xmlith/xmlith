---
title: Native writer
parent: Guides
nav_order: 2
---

# Native writer
{: .no_toc }

`XmlWriter` is a streaming writer that only produces well-formed XML. It validates names and characters, escapes text
and attribute values, enforces the order of calls and bounds the output size. It is part of `xmlith-core` and depends
only on the JDK.

1. TOC
{:toc}

## When to use it

- You generate XML from your own data and want guarantees that the output parses.
- You copy or filter documents event by event together with the [native parser](native-parser.md).

To write Java objects, [generated binding](generated-binding.md) uses this writer for you. To turn input records into
XML, JSON or CSV, see [transformations](transformations.md).

## Write a document

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#basic -->
```java
XmlEngine engine = XmlEngine.secure();
ByteArrayOutputStream out = new ByteArrayOutputStream();
try (XmlWriter w = engine.newWriter(out)) {
    w.writeXmlDeclaration();
    w.writeStartElement("order");
    w.writeAttribute("id", "42");
    w.writeAttribute("note", "tabs\tand \"quotes\"");
    w.writeStartElement("item");
    w.writeText("a < b & c");
    w.writeEndElement();
    w.writeStartElement("empty");
    w.writeEndElement();
    w.writeComment(" generated ");
    w.writeEndDocument();                       // closes open elements, checks a root was written
}
String xml = out.toString(StandardCharsets.UTF_8);
```

`xml` is:

```xml
<?xml version="1.0" encoding="UTF-8"?><order id="42" note="tabs&#9;and &quot;quotes&quot;"><item>a &lt; b &amp; c</item><empty/><!-- generated --></order>
```

- `engine.newWriter(out)` writes UTF-8 with the default options and the engine's output limit. It does not close
  `out`; `newWriter(out, options, true)` makes `close()` close the stream as well.
- `writeXmlDeclaration()` is optional. `writeEndDocument()` closes every open element and fails if no document
  element was written.
- Text and attribute values are escaped. Carriage returns, and tabs and newlines in attribute values, are written as
  character references so that parsing the output returns the same value.
- The writer never indents, trims or reorders content.
- `bytesWritten()` reports the bytes produced so far; `flush()` pushes buffered bytes to the stream.

## Namespaces

By default, every prefix must be declared, either in an enclosing element or with `writeNamespace` on the current
start tag:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#namespaces -->
```java
ByteArrayOutputStream nsOut = new ByteArrayOutputStream();
try (XmlWriter w = engine.newWriter(nsOut)) {
    w.writeStartElement("urn:example:orders", "orders", "o");
    w.writeNamespace("o", "urn:example:orders");   // explicit declaration (namespace repair is off by default)
    w.writeStartElement("urn:example:orders", "order", "o");
    w.writeAttribute("urn:example:meta", "source", "m", "web");
    w.writeNamespace("m", "urn:example:meta");
    w.writeEndDocument();
}
```

```xml
<o:orders xmlns:o="urn:example:orders"><o:order xmlns:m="urn:example:meta" m:source="web"/></o:orders>
```

Namespace declarations are written before the attributes of a start tag. A namespaced attribute needs a non-empty
prefix; `writeStartElement(uri, localName, "")` uses the default namespace.

With namespace repair enabled, missing declarations are added for you:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#repair -->
```java
XmlWriterOptions repairing = XmlWriterOptions.defaults().withRepairNamespaces(true);
ByteArrayOutputStream repaired = new ByteArrayOutputStream();
try (XmlWriter w = engine.newWriter(repaired, repairing, false)) {
    w.writeStartElement("urn:example:orders", "orders", "");      // xmlns="urn:example:orders" is added
    w.writeAttribute("urn:example:meta", "source", "m", "web");   // xmlns:m="urn:example:meta" is added
    w.writeEndDocument();
}
```

```xml
<orders xmlns="urn:example:orders" xmlns:m="urn:example:meta" m:source="web"/>
```

When the writer has to invent a prefix, it generates deterministic ones (`ns0`, `ns1`, ...).

## Options

`XmlWriterOptions` is an immutable record; each `with...` method returns a copy:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#options -->
```java
XmlWriterOptions options = XmlWriterOptions.defaults()
        .withSelfClosingEmpty(false)          // <a></a> instead of <a/>
        .withSplitCData(true)                 // "]]>" inside CDATA is split instead of rejected
        .withEncoding("UTF-16")               // UTF-8 (default), UTF-16, UTF-16BE or UTF-16LE
        .withMaxOutputBytes(1024 * 1024);     // output budget
ByteArrayOutputStream utf16 = new ByteArrayOutputStream();
try (XmlWriter w = engine.newWriter(utf16, options, false)) {
    w.writeXmlDeclaration();
    w.writeStartElement("a");
    w.writeCData("x ]]> y");
    w.writeStartElement("b");
    w.writeEndDocument();
}
```

The output starts with a byte order mark, then:

```xml
<?xml version="1.0" encoding="UTF-16"?><a><![CDATA[x ]]]]><![CDATA[> y]]><b></b></a>
```

| Option | Default | Effect |
|---|---|---|
| `withRepairNamespaces(boolean)` | `false` | Declare missing namespace bindings automatically. |
| `withSelfClosingEmpty(boolean)` | `true` | Write empty elements as `<a/>` rather than `<a></a>`. |
| `withSplitCData(boolean)` | `false` | Split CDATA content containing `]]>` into adjacent sections instead of rejecting it. |
| `withEncoding(String)` | `UTF-8` | `UTF-8`, `UTF-16` (big-endian with a byte order mark), `UTF-16BE` or `UTF-16LE` (no byte order mark). The XML declaration names the encoding. |
| `withMaxOutputBytes(long)` | the secure default output limit | Exceeding it fails with `OUTPUT_SIZE_LIMIT`. |

## Errors

Invalid calls fail immediately with an `XmlException` in category `WRITER_ERROR`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#errors -->
```java
XmlErrorCode badCharacter = writeFailure(engine, w -> w.writeText("bell \u0007"));
XmlErrorCode badName = writeFailure(engine, w -> w.writeStartElement("1st"));
XmlErrorCode unbound = writeFailure(engine, w -> w.writeStartElement("urn:x", "a", "x"));
XmlErrorCode lateAttribute = writeFailure(engine, w -> {
    w.writeText("text");
    w.writeAttribute("late", "no");
});
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#write-failure -->
```java
static XmlErrorCode writeFailure(XmlEngine engine, WriterAction action) {
    try (XmlWriter w = engine.newWriter(new ByteArrayOutputStream())) {
        w.writeStartElement("root");
        action.accept(w);
        w.writeEndDocument();
        return null;
    } catch (XmlException e) {
        return e.code();
    }
}
```

| Code | Cause |
|---|---|
| `WRITER_INVALID_CHARACTER` | A character XML 1.0 does not allow (for example U+0007) or an unpaired surrogate. |
| `WRITER_INVALID_NAME` | An element, attribute or processing-instruction name that is not a valid XML name. |
| `WRITER_NAMESPACE` | An undeclared prefix (without namespace repair) or an invalid binding. |
| `WRITER_STATE` | A call out of order: an attribute after content, an unmatched end element, a second document element. |
| `WRITER_DUPLICATE_ATTRIBUTE` | The same expanded attribute name twice on one element. |
| `WRITER_INVALID_CONTENT` | Content that cannot be written, such as `]]>` in CDATA without `withSplitCData(true)`. |

A writer failure is terminal: discard the writer and its partial output. See [Error codes](../reference/error-codes.md).

## Copy events from a cursor

The writer accepts `ValueView`s directly, so a filter or copy loop does not need intermediate strings:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeWriterExample.java#copy -->
```java
byte[] input = "<doc><p>Grüße &amp; welcome</p><!-- note --><p><![CDATA[<raw>]]></p></doc>".getBytes(StandardCharsets.UTF_8);
ByteArrayOutputStream copy = new ByteArrayOutputStream();
try (XmlCursor c = engine.open(XmlSource.bytes(input)); XmlWriter w = engine.newWriter(copy)) {
    for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
        switch (e) {
            case START_ELEMENT -> {
                w.writeStartElement(c.localName());
                for (int i = 0; i < c.attributeCount(); i++) {
                    w.writeAttribute(c.attributeLocalName(i), c.attributeValue(i).asString());
                }
            }
            case TEXT -> w.writeText(c.text());              // value view: no intermediate String
            case CDATA -> w.writeCData(c.text().asString());
            case COMMENT -> w.writeComment(c.text().asString());
            case END_ELEMENT -> w.writeEndElement();
            default -> { }
        }
    }
    w.writeEndDocument();
}
```

The copy is `<doc><p>Grüße &amp; welcome</p><!-- note --><p><![CDATA[<raw>]]></p></doc>`. This loop drops
namespaces for brevity; copy `namespaceUri()`, `prefix()` and the namespace declarations as well when the input uses
namespaces.

## Thread safety

An `XmlWriter` is not shared: use it from one thread at a time. `XmlWriterOptions` is immutable and can be
shared.

## Related pages

- [Native parser](native-parser.md)
- [Generated binding](generated-binding.md)
- [Configuration reference](../reference/configuration.md) and [Error codes](../reference/error-codes.md)
