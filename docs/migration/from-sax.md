---
title: From SAX
parent: Migration guides
nav_order: 2
---

# Migrating from SAX
{: .no_toc }

SAX handlers can run unchanged on Xmlith's SAX2 adapter. When you want to leave callbacks behind, the native cursor
pulls the same events.

1. TOC
{:toc}

## Before

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromSaxExample.java#before -->
```java
static List<String> ids(SAXParserFactory factory, byte[] xml) throws Exception {
    factory.setNamespaceAware(true);
    List<String> ids = new ArrayList<>();
    XMLReader reader = factory.newSAXParser().getXMLReader();
    reader.setContentHandler(new DefaultHandler() {
        @Override
        public void startElement(String uri, String local, String qName, Attributes atts) {
            if (local.equals("order")) {
                ids.add(atts.getValue("id"));
            }
        }
    });
    reader.parse(new InputSource(new ByteArrayInputStream(xml)));
    return ids;
}
```

## Step 1: swap the factory

Add `xmlith-sax` and create `XmlEngineSAXParserFactory` (or `XmlEngineXMLReader`) instead of
`SAXParserFactory.newInstance()`. The `ContentHandler`, `ErrorHandler` and `LexicalHandler` code does not change:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromSaxExample.java#swap-factory -->
```java
List<String> before = ids(SAXParserFactory.newDefaultInstance(), XML); // the JDK's SAX parser
List<String> after = ids(new XmlEngineSAXParserFactory(), XML);        // the only change: the factory
```

The adapter is never registered globally and reads no system property, so other code in the JVM keeps its SAX
implementation. Use `new`: the inherited static `XmlEngineSAXParserFactory.newInstance()` returns the JDK's factory.

What changes for your code:

- **Secure profile.** A DOCTYPE is a fatal error (`DOCTYPE_PROHIBITED`); external entities, external DTDs and
  validation are refused. Requesting an insecure feature value throws `SAXNotSupportedException`; setting the secure
  value (for example `disallow-doctype-decl` to `true`) is accepted, so hardening code keeps working.
- **Namespace-aware by default.** The factory is namespace-aware unless you set it otherwise, and
  `setNamespaceAware(false)` makes `newSAXParser()` fail.
- **Never called:** `ignorableWhitespace`, `skippedEntity`, `startDTD`, `startEntity`, and the `EntityResolver`,
  `DTDHandler` and `DeclHandler` you install.
- **Errors are fatal.** `fatalError` is called once and the exception is thrown; `error` and `warning` are never
  called. An exception thrown by your callback propagates unchanged.
- **System ids.** An `InputSource` with only a system id is opened only for an absolute `file:` URI; network URIs are
  refused before any callback.
- **Limits** apply; set `XmlEngineXMLReader.LIMITS` (`io.github.xmlith.limits`) to change them.

The full feature, property and callback matrix is in [SAX](../interop/sax.md).

## Step 2: pull events with the native cursor

Callbacks invert control. The native cursor lets your code ask for the next event instead:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromSaxExample.java#cursor -->
```java
List<String> ids = new ArrayList<>();
try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(XML))) {
    for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
        if (e == XmlEvent.START_ELEMENT && c.localName().equals("order")) {
            int id = c.attributeIndex("", "id");
            ids.add(c.attributeValue(id).asString());
        }
    }
}
```

Attribute and text values are views valid until the next event; `asString()` copies them. For record-shaped
extraction, a declared record transform replaces both the handler and the loop; see
[Migrating from StAX](from-stax.md#step-3-declare-the-extraction).

## Next steps

- [Native parser](../guides/native-parser.md)
- [Large files](large-files.md)
