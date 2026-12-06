---
title: From JAXB
parent: Migration guides
nav_order: 3
---

# Migrating from JAXB
{: .no_toc }

Keep your Jakarta-annotated model. Xmlith can bind it with codecs generated at compile time, or run the JAXB
reference implementation itself on Xmlith's secure parser. You choose the route in code; neither falls back to the
other.

1. TOC
{:toc}

## Before

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromJaxbExample.java#before -->
```java
JAXBContext context = JAXBContext.newInstance(Book.class);
Book before = (Book) context.createUnmarshaller().unmarshal(new ByteArrayInputStream(XML));
```

## Option 1: generated codecs

1. Add `xmlith-binding` as a dependency.
2. Add `xmlith-binding-processor` to the annotation-processor path of the module that contains the model.
3. Read and write through `XmlBinder`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromJaxbExample.java#after -->
```java
// once per application: the binder is immutable and thread-safe
XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Book.class.getClassLoader()));
Book after = binder.read(XML, Book.class);
```

Compiling the model with the processor doubles as a migration report: every annotation outside the supported subset
(for example `@XmlAnyElement`, `@XmlJavaTypeAdapter`, `@XmlElementRef`, inheritance) is a located compile-time
error. Rewrite such a construct to a supported one, or keep that model on the RI bridge. The subset is listed in
[JAXB interoperability](../interop/jaxb.md#supported-annotations).

What changes for your code:

- No reflection at run time and no `JAXBContext` to create; the binder is immutable and thread-safe.
- Stricter reading: a duplicated single-valued element, a missing `required` element and a malformed value are errors
  instead of silent defaults.
- The secure profile rejects DTDs and entities.

## Option 2: the JAXB RI bridge

For models that use annotations outside the subset, add `xmlith-jaxb-jakarta` and wrap your existing `JAXBContext`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromJaxbExample.java#bridge -->
```java
Book viaBridge = JaxbRiBridge.of(context).read(XML, Book.class); // the RI itself, on the native secure parser
```

The RI's own semantics apply (or `strict()` fails on every RI validation event), while input is parsed by Xmlith's
secure parser with its limits and output is written by Xmlith's writer. The object graph and the RI's internals are
outside Xmlith's memory budget.

## Next steps

- [Validating and binding in one pass](validate-and-bind.md)
- [JAXB interoperability](../interop/jaxb.md)
