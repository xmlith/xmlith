---
title: SAX
parent: Standards interoperability
nav_order: 2
---

# SAX
{: .no_toc }

The `xmlith-sax` module implements SAX2 (`org.xml.sax.XMLReader`) and a JAXP `SAXParserFactory` on the native parser.
Existing `ContentHandler`, `ErrorHandler` and `LexicalHandler` code runs unchanged with Xmlith's secure profile and
limits. Its runtime needs only the JDK and the Xmlith core modules.

1. TOC
{:toc}

## Selecting the parser

The adapter is **opt-in**: create `io.github.xmlith.sax.XmlEngineXMLReader` or `XmlEngineSAXParserFactory`
explicitly. The module registers no service and reads or sets no system property, so `XMLReaderFactory`,
`SAXParserFactory.newInstance()` and `newDefaultInstance()` keep returning the JDK's (or another configured)
implementation.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/SaxExample.java#parser-factory -->
```java
SAXParserFactory factory = new XmlEngineSAXParserFactory(); // explicit object; nothing is registered globally
SAXParser parser = factory.newSAXParser();                  // namespace-aware by default
Handler handler = new Handler();
parser.parse(new ByteArrayInputStream(XML), handler);
// handler.ids == [1, 2]
```

{: .warning }
The static lookup methods inherited from `SAXParserFactory` (`XmlEngineSAXParserFactory.newInstance()`,
`newDefaultInstance()`, `newNSInstance()`, ...) are JAXP's own methods. They return the JDK's or a configured
provider's factory, **not** the Xmlith adapter. Use `new`.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/SaxExample.java#pitfall -->
```java
SAXParserFactory lookedUp = XmlEngineSAXParserFactory.newInstance(); // inherited static lookup:
// returns the JDK's (or a configured provider's) factory, not the Xmlith adapter
```

The `XMLReader` can also be used directly, with lexical events and limits:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/SaxExample.java#reader -->
```java
XMLReader reader = new XmlEngineXMLReader();
Handler lexical = new Handler();
reader.setContentHandler(lexical);
reader.setErrorHandler(lexical);
reader.setProperty("http://xml.org/sax/properties/lexical-handler", lexical);
reader.setFeature("http://xml.org/sax/features/namespace-prefixes", true);   // supported: true or false
reader.setProperty(XmlEngineXMLReader.LIMITS,                                 // "io.github.xmlith.limits"
        XmlLimits.secureDefaults().toBuilder().maxAttributes(64).build());
reader.parse(new InputSource(new ByteArrayInputStream(XML)));                // the stream is closed at the end
// lexical.comments == [" two orders "], lexical.cdataSections == 1
```

## Profile

The adapter runs the secure XML 1.0 profile: namespace-aware, non-validating, **no DTD** (a `DOCTYPE` is a fatal
error) and nothing external is resolved. A secure feature accepts only its secure value; setting that value is a no-op,
so portable hardening code keeps working. Any other value throws `SAXNotSupportedException`, and an unknown name
throws `SAXNotRecognizedException`. Nothing is silently ignored.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/SaxExample.java#secure -->
```java
// portable hardening code keeps working: the secure value is accepted (a no-op)
reader.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
reader.setFeature("http://xml.org/sax/features/external-general-entities", false);
try {
    reader.setFeature("http://xml.org/sax/features/validation", true);
} catch (SAXNotSupportedException e) {
    // any other value is refused, never silently ignored
}
try {
    reader.parse(new InputSource(new ByteArrayInputStream(
            "<!DOCTYPE r [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><r>&x;</r>".getBytes(StandardCharsets.UTF_8))));
} catch (SAXParseException e) {
    // fatal error; e.getException() is the native XmlException (DOCTYPE_PROHIBITED)
}
```

## Features

| Feature | Value | Notes |
|---|---|---|
| `http://xml.org/sax/features/namespaces` | `true` only | always namespace-aware |
| `http://xml.org/sax/features/namespace-prefixes` | `false` (default) or `true` | `true`: `xmlns` attributes are reported in `Attributes`, before the other attributes |
| `http://xml.org/sax/features/xmlns-uris` | `false` (default) or `true` | with `namespace-prefixes`: `true` gives the namespace URI `http://www.w3.org/2000/xmlns/` to `xmlns` attributes |
| `http://xml.org/sax/features/validation` | `false` only | |
| `http://xml.org/sax/features/external-general-entities`, `.../external-parameter-entities` | `false` only | the JDK's default is `true` |
| `http://apache.org/xml/features/nonvalidating/load-external-dtd` | `false` only | |
| `http://apache.org/xml/features/disallow-doctype-decl` | `true` only | a DOCTYPE is always a fatal error (`DOCTYPE_PROHIBITED`) |
| `http://javax.xml.XMLConstants/feature/secure-processing` | `true` only | |
| `http://xml.org/sax/features/use-attributes2`, `.../use-locator2` | `true` only | `Attributes2` and `Locator2` are always provided |
| `http://xml.org/sax/features/string-interning` | `false` only | names are not guaranteed to be interned (the JDK's default is `true`) |
| `http://xml.org/sax/features/lexical-handler/parameter-entities`, `.../unicode-normalization-checking`, `.../xml-1.1` | `false` only | |
| `http://xml.org/sax/features/is-standalone` | read-only | during a parse: whether `standalone='yes'` was declared |

Features and limits cannot be changed during a parse (`SAXNotSupportedException`).

## Properties

| Property | Value | Notes |
|---|---|---|
| `http://xml.org/sax/properties/lexical-handler` | a `LexicalHandler` or null | may change during a parse |
| `http://xml.org/sax/properties/declaration-handler` | a `DeclHandler` or null | stored, **never invoked** (no DTD) |
| `http://xml.org/sax/properties/document-xml-version` | read-only | during a parse: the declared version or `1.0` |
| `http://javax.xml.XMLConstants/property/accessExternalDTD`, `.../accessExternalSchema` | `""` only | anything else is refused |
| `io.github.xmlith.limits` (`XmlEngineXMLReader.LIMITS`) | an `XmlLimits` | default `XmlLimits.secureDefaults()`; exceeding a limit is a fatal error |
| anything else | none | `SAXNotRecognizedException` |

`EntityResolver`, `DTDHandler` and `DeclHandler` are accepted and returned by the getters but never invoked: a DOCTYPE
is rejected before any declaration could be reported, so there is nothing to resolve.

## Callbacks

| Callback | Behaviour |
|---|---|
| `setDocumentLocator` | first, before any input is read |
| `startDocument` | next; also before a fatal error found in the prolog or on empty input (as the JDK) |
| `declaration(version, encoding, standalone)` | after `startDocument`, when the document has an XML declaration |
| `startPrefixMapping`, `endPrefixMapping` | before `startElement` and after `endElement`, in declaration order |
| `startElement`, `endElement` | URI (`""` if none), local name, qName; `Attributes2` with type `CDATA`; the object is reused (valid during the callback only) |
| `characters` | one call per text run or CDATA section (references expanded, line ends normalized); the array is reused |
| `processingInstruction` | also in the prolog and epilog |
| `endDocument` | last, only after a successful parse |
| `ignorableWhitespace`, `skippedEntity` | never |
| `LexicalHandler.comment`, `startCDATA`, `endCDATA` | every comment; around each CDATA section |
| `LexicalHandler.startDTD`, `endDTD`, `startEntity`, `endEntity` | never |

Handlers may be replaced during a parse.

## Errors

| Case | Behaviour |
|---|---|
| Malformed input, encoding error, limit, DOCTYPE, XML 1.1 | `ErrorHandler.fatalError` is called once with a `SAXParseException` (line, column in code points, ids; the native `XmlException` as `getException()`), then that exception is thrown (or the handler's own). No `endDocument` follows. `error` and `warning` are never called. |
| An exception thrown by your callback | propagates **unchanged** and stops the parse; it is not routed to `fatalError`; the reader stays reusable |
| An `IOException` from the input | propagates unchanged |
| `parse` called during a parse | `SAXException` |

The `Locator2` reports the line and column of the **start** of the current event, the error position during
`fatalError`, the XML version and the encoding.

## Input sources

| Form | Behaviour |
|---|---|
| character stream | read directly; the `InputSource` encoding is ignored |
| byte stream | encoding detected (UTF-8, UTF-16 with byte-order mark, documented single-byte charsets). An `InputSource` encoding must name the detected charset, otherwise the parse fails with `ENCODING_MISMATCH`; it never overrides detection |
| system id only | **fail-closed**: opened only for an absolute `file:` URI without authority, query or fragment (as produced by `SAXParser.parse(File, ...)`). Network and other schemes, relative ids and plain paths are refused with a `SAXException` before any callback |
| ownership | the byte or character stream is **closed at the end of the parse**, also after a failure (the SAX `InputSource` contract) |

A system id given together with a stream is used for diagnostics only; nothing is resolved against it.

## The JAXP factory and parser

| Item | Behaviour |
|---|---|
| `isNamespaceAware()` | `true` by default (JAXP's default is `false`); `setNamespaceAware(false)` makes `newSAXParser()` throw `ParserConfigurationException` |
| `setValidating(true)` | `newSAXParser()` throws `ParserConfigurationException` |
| `setXIncludeAware(true)`, `setSchema` | `UnsupportedOperationException` |
| `setFeature`, `getFeature` | the reader's feature rules; settings reach every parser's reader |
| `SAXParser.getXMLReader()` | the `XmlEngineXMLReader` |
| `parse(InputStream / File / String uri / InputSource, DefaultHandler)` | supported, with the input-source rules above |
| SAX1 (`getParser()`, `HandlerBase`) | not supported (`SAXException`) |
| `reset()` | a fresh reader with the factory configuration |

## Related pages

- [StAX](stax.md)
- [Migrating from SAX](../migration/from-sax.md)
- [Native parser](../guides/native-parser.md)
- [Resource limits](../operations/resource-limits.md)
