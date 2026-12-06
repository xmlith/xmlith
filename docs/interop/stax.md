---
title: StAX
parent: Standards interoperability
nav_order: 1
---

# StAX
{: .no_toc }

The `xmlith-stax` module implements the StAX API (`javax.xml.stream`) on the native parser and writer: the cursor
API (`XMLStreamReader`, `XMLStreamWriter`) and the event API (`XMLEventReader`, `XMLEventWriter`). Existing StAX
code runs unchanged with Xmlith's secure profile and limits. Its runtime needs only the JDK and the Xmlith core
modules.

1. TOC
{:toc}

## Selecting the factory

The adapter is **opt-in**: create `io.github.xmlith.stax.XmlEngineInputFactory` and `XmlEngineOutputFactory`
explicitly. The module registers no service (`META-INF/services`) and sets no system property, so
`XMLInputFactory.newFactory()` and every other lookup in your application keep returning the JDK's (or another
configured) implementation. Nothing changes globally when the jar is on the class path.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/StaxExample.java#reader -->
```java
XMLInputFactory factory = new XmlEngineInputFactory();      // explicit object; nothing is registered globally
factory.setProperty(XMLInputFactory.IS_COALESCING, true);  // supported: true or false
factory.setProperty(XmlEngineInputFactory.LIMITS,          // "io.github.xmlith.limits"
        XmlLimits.secureDefaults().toBuilder().maxDepth(64).build());

List<String> totals = new ArrayList<>();
XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(XML));
while (reader.hasNext()) {
    if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals("total")) {
        totals.add(reader.getElementText());
    }
}
reader.close();                                             // the caller's stream is not closed
```

{: .warning }
The static lookup methods inherited from the JAXP classes (`XmlEngineInputFactory.newInstance()`, `newFactory()`,
`newDefaultFactory()`, and the same on `XmlEngineOutputFactory`) are `XMLInputFactory`'s and `XMLOutputFactory`'s own
methods. They return the JDK's or a registered provider's factory, **not** the Xmlith adapter. Use `new`.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/StaxExample.java#pitfall -->
```java
XMLInputFactory lookedUp = XmlEngineInputFactory.newFactory(); // inherited static lookup:
// returns the JDK's (or a registered provider's) factory, not the Xmlith adapter
```

## Profile

The adapter runs the secure XML 1.0 profile: namespace-aware, non-validating, **no DTD** (any `DOCTYPE` is an error),
no external entities, and only the five predefined entities plus character references. Hardening code written for other
StAX implementations keeps working, because setting a secure value is accepted; setting an insecure one is refused.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/StaxExample.java#secure -->
```java
try {
    XMLStreamReader r = factory.createXMLStreamReader(new ByteArrayInputStream(
            "<!DOCTYPE r [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><r>&x;</r>".getBytes(StandardCharsets.UTF_8)));
    while (r.hasNext()) {
        r.next();
    }
} catch (XMLStreamException e) {
    // DOCTYPE_PROHIBITED: no DTD is read and no entity is resolved
}
try {
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
} catch (IllegalArgumentException e) {
    // only the secure value (false) is accepted
}
```

Every malformed-input, limit or encoding error is an `XMLStreamException` with a location and the native
`XmlException` as its cause. Errors are terminal.

## XMLInputFactory properties

| Property | Supported values | Notes |
|---|---|---|
| `javax.xml.stream.isNamespaceAware` | `true` only | `false` is refused |
| `javax.xml.stream.isValidating` | `false` only | |
| `javax.xml.stream.supportDTD` | `false` only | any DOCTYPE is an `XMLStreamException` |
| `javax.xml.stream.isSupportingExternalEntities` | `false` only | |
| `javax.xml.stream.isReplacingEntityReferences` | `true` only | only predefined entities and character references exist |
| `javax.xml.stream.isCoalescing` | `true` or `false` (default `false`) | also decides whether CDATA sections are separate events |
| `io.github.xmlith.limits` (`XmlEngineInputFactory.LIMITS`) | an `XmlLimits` | default `XmlLimits.secureDefaults()` |
| `javax.xml.stream.resolver`, `javax.xml.stream.reporter` | any | stored but **never invoked** (there is nothing to resolve) |
| `javax.xml.stream.allocator` and any other property | none | `IllegalArgumentException`; `setEventAllocator` throws `UnsupportedOperationException` |

An unsupported property or value throws `IllegalArgumentException`; nothing is silently ignored. The properties apply
to event readers too.

## Creating readers

| Method | Behaviour |
|---|---|
| `createXMLStreamReader(InputStream)`, `(String systemId, InputStream)` | encoding detected from the byte-order mark or declaration: UTF-8, UTF-16, ISO-8859-1, ISO-8859-15, windows-1252, US-ASCII |
| `createXMLStreamReader(InputStream, String encoding)` | supported encodings only; the byte-order mark and the declared encoding must agree; strict decoding |
| `createXMLStreamReader(Reader)`, `(String, Reader)` | character input; `maxInputBytes` then limits characters |
| `createXMLStreamReader(Source)` | a `StreamSource` with a stream or reader; a system-id-only source is refused (no resource loading) |
| `createXMLEventReader(...)` (same forms) | wraps the stream reader of the same form, with the same rules |
| `createXMLEventReader(XMLStreamReader)` | any namespace-aware reader, starting at its current event |
| `createFilteredReader(XMLStreamReader, StreamFilter)`, `createFilteredReader(XMLEventReader, EventFilter)` | supported, with JDK semantics |

Caller streams and readers are **never closed** by the adapter (the StAX contract); `close()` releases the parser's
resources.

## XMLStreamReader

| Area | Behaviour |
|---|---|
| Events | START_DOCUMENT, START_ELEMENT, END_ELEMENT, CHARACTERS, CDATA (CHARACTERS when coalescing), COMMENT, PROCESSING_INSTRUCTION, END_DOCUMENT. Never SPACE, DTD, ENTITY_REFERENCE, ATTRIBUTE, NAMESPACE or declaration events. Whitespace in element content is CHARACTERS (`isWhiteSpace()` true). |
| Names | `getNamespaceURI()` is null without a namespace; `getPrefix()` is `""` without a prefix |
| Attributes | type always `CDATA`; `isAttributeSpecified` always true (no DTD defaults); `getAttributeValue(null, local)` matches any namespace |
| Namespaces | per-element declarations, `getNamespaceURI(prefix)` and a `getNamespaceContext()` snapshot, on START_ELEMENT and END_ELEMENT |
| Text | `getText`, `getTextCharacters` (both forms), `getTextStart`, `getTextLength`, `hasText`, `isWhiteSpace` |
| Convenience | `nextTag`, `getElementText` (bounded by `maxTextLength`, else `TEXT_LENGTH_LIMIT`), `require`, `hasNext`, `hasName` |
| Document | `getVersion`, `getCharacterEncodingScheme` (declared), `getEncoding` (detected; null for character input), `isStandalone`, `standaloneSet` |
| Location | line and column in code points; `getCharacterOffset` is the **byte** offset (−1 when unavailable, for example for transcoded input) |

## XMLEventReader

Events are the adapter's own immutable objects. Every value is copied when the event is created, so events stay valid
after the reader advances or closes. Attributes keep **document order**.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/StaxExample.java#events -->
```java
XMLEventReader events = factory.createXMLEventReader(new ByteArrayInputStream(XML));
ByteArrayOutputStream copy = new ByteArrayOutputStream();
XMLEventWriter writer = new XmlEngineOutputFactory().createXMLEventWriter(copy, "UTF-8");
int elements = 0;
while (events.hasNext()) {
    XMLEvent e = events.nextEvent();      // immutable: stays valid after the reader advances
    if (e.isStartElement()) {
        elements++;
    }
    writer.add(e);                        // written through the native, well-formedness-checking writer
}
writer.close();
events.close();
```

| Area | Behaviour |
|---|---|
| StartDocument | declared version, else `1.0`; declared encoding name as written, else the detected encoding, else `UTF-8` |
| StartElement | attributes in document order; namespace declarations in order; `getNamespaceContext` is a snapshot of the bindings in scope |
| Characters | non-coalescing: each CDATA section is a `CDATA` event with `isCData()` true; coalescing: one `CHARACTERS` event per text run. `isIgnorableWhiteSpace` is always false (no DTD). |
| `peek`, `hasNext` | `hasNext` never advances; `peek` returns `null` at the end |
| `nextTag`, `getElementText` | as the stream reader; an offending event is not consumed, so the reader stays usable |
| Iterator | `next()` is `nextEvent()`; a read failure is a `NoSuchElementException` whose cause is the `XMLStreamException`; `remove()` is unsupported |
| Errors | terminal: afterwards `hasNext()` is false and reads rethrow the same exception |

Compared with the JDK's event reader, the adapter keeps attribute order, reports CDATA sections as such, does not split
text at references and reports the namespaces going out of scope on EndElement.

## XMLOutputFactory and the writers

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/StaxExample.java#writer -->
```java
ByteArrayOutputStream out = new ByteArrayOutputStream();
XMLOutputFactory outputs = new XmlEngineOutputFactory();
XMLStreamWriter w = outputs.createXMLStreamWriter(out, "UTF-8");
w.writeStartDocument("UTF-8", "1.0");
w.writeStartElement("order");
w.writeAttribute("id", "3");
w.writeCharacters("a < b & c");                         // escaped by the native writer
w.writeEndElement();
w.writeEndDocument();
w.close();                                               // flushes; the target stream stays open
```

| Item | Behaviour |
|---|---|
| `javax.xml.stream.isRepairingNamespaces` | supported, default `false`; any other property is refused |
| `createXMLStreamWriter(OutputStream[, encoding])` | UTF-8, UTF-16 (with byte-order mark), UTF-16BE, UTF-16LE |
| `createXMLStreamWriter(Writer)`, `(Result)` | a `Writer` or a `StreamResult` with a stream or writer |
| `createXMLEventWriter(...)` (same forms) | wraps the stream writer of the same target |
| Well-formedness | enforced by the native writer (names, characters, nesting, single root, unique attributes, namespace consistency); a violation is an `XMLStreamException` |
| Non-repairing mode | a prefix must be bound (`setPrefix`, `writeNamespace` or a `NamespaceContext`) before it is used |
| `writeDTD` | refused (`XMLStreamException`) |
| `writeEntityRef(name)` | only `amp`, `lt`, `gt`, `quot`, `apos`, written as the escaped character |
| `writeStartDocument(encoding, version)` | version 1.0 only; the encoding must match the output encoding |
| `close()` | flushes and releases; the target stream or writer is **not** closed |

The event writer accepts events from any implementation (this adapter, the JDK's reader, any `XMLEventFactory`). The
XML declaration it writes names the writer's actual output encoding, and `standalone` is not written. DTD, entity
declaration and notation events are refused.

## Related pages

- [SAX](sax.md)
- [Migrating from StAX](../migration/from-stax.md)
- [Native parser](../guides/native-parser.md)
- [Resource limits](../operations/resource-limits.md)
