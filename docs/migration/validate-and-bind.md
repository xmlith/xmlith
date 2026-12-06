---
title: Validate and bind in one pass
parent: Migration guides
nav_order: 4
---

# Validating and binding in one pass
{: .no_toc }

A common pattern validates a document against an XSD and then unmarshals it: two passes over the input, and two
places where things can go wrong. Xmlith validates and binds in a single pass and returns either a fully validated
object or an exception, never a partially validated object.

1. TOC
{:toc}

## Before

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ValidateAndBindExample.java#before -->
```java
SchemaFactory schemas = SchemaFactory.newDefaultInstance();
schemas.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
Schema xsd = schemas.newSchema(new StreamSource(new ByteArrayInputStream(XSD)));
xsd.newValidator().validate(new StreamSource(new ByteArrayInputStream(VALID)));          // pass 1
Book before = (Book) JAXBContext.newInstance(Book.class).createUnmarshaller()
        .unmarshal(new ByteArrayInputStream(VALID));                                       // pass 2
```

## After

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ValidateAndBindExample.java#after -->
```java
// once per application: compiled schema and binder are immutable and thread-safe
RecordSchema schema = RecordSchema.compile(SchemaSource.bytes(XSD, "book.xsd"));
ValidatingBinder binder = ValidatingBinder.of(XmlEngine.secure(),
        CodecRegistry.load(Book.class.getClassLoader()), schema);
Book book = binder.read(XmlSource.bytes(VALID), Book.class);   // one pass: valid object, or an exception
try {
    binder.read(XmlSource.bytes(INVALID), Book.class);         // price has three fraction digits
} catch (XmlException e) {
    // e.code().category() == XmlErrorCategory.DOCUMENT_VALIDATION; no object is returned
}
```

- `RecordSchema.compile` compiles the XSD into Xmlith's native validation profile once; the compiled schema and the
  `ValidatingBinder` are immutable and thread-safe.
- `read` validates while it binds. An invalid document throws an `XmlException` in the `DOCUMENT_VALIDATION` category,
  with located diagnostics, and returns no object.
- The model uses the generated codecs (see [Migrating from JAXB](from-jaxb.md)).
- A schema outside the native validation profile is refused with located diagnostics when it is compiled; it is never
  silently handed to another validator. See [XSD validation](../guides/xsd-validation.md) for the profile and for the
  JDK validator route.

## Next steps

- [XSD validation](../guides/xsd-validation.md)
- [JAXB interoperability](../interop/jaxb.md)
