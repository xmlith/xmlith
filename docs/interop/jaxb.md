---
title: JAXB interoperability
parent: Standards interoperability
nav_order: 4
---

# JAXB interoperability
{: .no_toc }

Xmlith reads and writes Jakarta XML Binding (JAXB 4) annotated models in two ways, which you choose explicitly in
code. They never fall back to each other.

1. TOC
{:toc}

## Two routes

| Route | API | Execution | Coverage |
|---|---|---|---|
| Generated codecs (primary) | `XmlBinder` with `xmlith-binding-processor` | **native** streaming; code generated at compile time, no reflection | a declared subset of the Jakarta annotations (below) |
| JAXB RI bridge (optional module `xmlith-jaxb-jakarta`) | `JaxbRiBridge.of(JAXBContext)` | **delegated**: the JAXB reference implementation unmarshals from the native secure parser and marshals through the native writer | everything the RI (jaxb-runtime 4.0.9) supports on your model |

Xmlith is not a JAXB provider and makes no JAXB TCK or full-compatibility claim.

## Generated codecs

Keep your Jakarta-annotated model. Add `xmlith-binding` at run time and `xmlith-binding-processor` to the
annotation-processor path; the processor reads the `jakarta.xml.bind.annotation` annotations by name and generates a
codec for each model class. Neither the processor nor the generated code depends on the Jakarta API at run time (your
model classes do, because they carry the annotations).

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JaxbExample.java#codecs -->
```java
// Book carries ordinary jakarta.xml.bind annotations; xmlith-binding-processor generated its codec at compile time
XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(Book.class.getClassLoader()));
Book book = binder.read(XML, Book.class);
byte[] written = binder.writeBytes(book, Book.class);
```

### Supported annotations

| Annotation | Status | Notes |
|---|---|---|
| `@XmlRootElement(name, namespace)` | supported | defaults: decapitalized class name; namespace of the package's `@XmlSchema` |
| `@XmlType(propOrder, name, namespace)` | supported | `propOrder` must list exactly the element properties; `factoryClass` and `factoryMethod` are errors |
| `@XmlElement(name, namespace, required, nillable)` | supported | `defaultValue` and `type` are errors |
| `@XmlAttribute(name, namespace, required)` | supported | |
| `@XmlValue` | supported | simple and enum types |
| `@XmlTransient` on a member | supported | on a type it is an error (no inheritance) |
| `@XmlElementWrapper(name, namespace, required)` | supported | `nillable = true` is an error |
| `@XmlEnum(String.class)`, `@XmlEnumValue` | supported | other `@XmlEnum` value classes are errors |
| `@XmlAccessorType` (FIELD, PUBLIC_MEMBER, PROPERTY, NONE; class or package) | supported | members the codec cannot reach without reflection (private fields without accessors) are errors |
| package `@XmlSchema(namespace, elementFormDefault, attributeFormDefault)` | supported | `xmlns` prefixes are not reproduced; the writer chooses prefixes deterministically |
| `@XmlAnyElement`, `@XmlAnyAttribute`, `@XmlMixed`, `@XmlElementRef(s)`, `@XmlElements`, `@XmlJavaTypeAdapter`, `@XmlID`, `@XmlIDREF`, `@XmlSeeAlso`, `@XmlList`, `@XmlSchemaType`, `@XmlInlineBinaryData`, `@XmlMimeType`, `@XmlAttachmentRef`, `@XmlRegistry`, `@XmlElementDecl`, `@XmlAccessorOrder`, `@XmlNs` outside `@XmlSchema`, `JAXBElement` | **unsupported** | compile-time error at the element |
| Inheritance, records with Jakarta annotations, implicit binding of unannotated referenced classes | **unsupported** | referenced classes need `@XmlType` or `@XmlRootElement` |
| Legacy `javax.xml.bind.*` | **unsupported** | compile-time error |
| `java.time` types | supported | the RI needs an `XmlJavaTypeAdapter` for them |

Every unsupported construct is reported as a located compile-time error, so compiling your models with the processor
is also a migration report: rewrite the construct to a supported one, or keep that model on the RI bridge.

### Reading semantics

As with the RI: elements may come in any order; unknown elements and attributes are skipped (but still fully parsed and
checked); absent elements leave the object's initialized value; list items are added to the existing list (created if
null); a nil element reads as `null`, and `null` writes `xsi:nil` for nillable elements.

Deliberate differences (stricter than the RI):

- a duplicated single-valued element is an error (`BIND_DUPLICATE`; the RI keeps the last one);
- `required = true` is enforced when reading (`BIND_REQUIRED`);
- a malformed lexical value is an error (`INVALID_LEXICAL_VALUE`; the RI reports a validation event and uses a
  default);
- non-whitespace text in element-only content is an error;
- documents that are not well-formed under the secure profile (DTDs, entities) are rejected.

## The JAXB RI bridge

For models outside the supported subset, `xmlith-jaxb-jakarta` runs the JAXB reference implementation on Xmlith's
parser and writer. You create the `JAXBContext` yourself and choose the bridge in code.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JaxbExample.java#bridge -->
```java
JAXBContext context = JAXBContext.newInstance(Book.class);
JaxbRiBridge bridge = JaxbRiBridge.of(context);     // the JAXB RI, fed by the native secure parser
Book viaRi = bridge.read(XML, Book.class);
ByteArrayOutputStream out = new ByteArrayOutputStream();
bridge.write(viaRi, out);                           // marshalled through the native writer; out stays open
JaxbRiBridge strict = bridge.strict();              // every RI validation event fails the call
```

- **Reading.** The document is parsed by the native secure parser and handed to the RI's `Unmarshaller` as an
  `XMLStreamReader`; the RI never parses input itself. Native limits apply (`withLimits(XmlLimits)`). Trailing content
  after the root element is checked and fails the call.
- **Writing.** The RI's `Marshaller` writes through the native writer, which checks well-formedness and escaping, as
  UTF-8 bounded by `maxOutputBytes`. Your stream is never closed.
- **Lenient or strict.** By default the RI's own semantics apply (unknown content skipped, unconvertible values left
  unset). `strict()` turns every RI validation event into a failure.
- **Errors.** Native parse and limit errors keep their codes. RI rejections become `BIND_INVALID_VALUE` with the
  location only; RI messages are withheld because they may quote document values.
- **Memory.** The object graph and RI internals are outside Xmlith's native memory budget; only the input is bounded by
  the native limits.
- **Thread safety.** A `JaxbRiBridge` is thread-safe; unmarshallers and marshallers are created per call.

The module depends on `jakarta.xml.bind-api` 4.0.5 and `jaxb-runtime` 4.0.9 (with their own dependencies). Legacy
`javax.xml.bind` is not provided.

## Secure by construction

Both routes parse with the native secure profile, so a document with a DOCTYPE or an external entity is rejected
before a codec or the RI sees any event:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/JaxbExample.java#secure -->
```java
byte[] xxe = "<!DOCTYPE book [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><book id='1'><title>&x;</title></book>"
        .getBytes(StandardCharsets.UTF_8);
try {
    bridge.read(xxe, Book.class);
} catch (XmlException e) {
    // e.code().category() == XmlErrorCategory.SECURITY_POLICY: rejected before the RI sees an event
}
```

## Related pages

- [Migrating from JAXB](../migration/from-jaxb.md)
- [Validating and binding in one pass](../migration/validate-and-bind.md)
- [StAX](stax.md)
- [Known limitations](../operations/known-limitations.md)
