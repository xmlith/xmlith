---
title: XSD validation
parent: Guides
nav_order: 4
---

# XSD validation
{: .no_toc }

`xmlith-validate` validates documents against XML Schema 1.0 in two ways:

- **`RecordSchema`**: a native validator compiled from a declared XSD subset. It runs in the same single pass as
  parsing, inside the engine's memory budget, for whole documents or for each record of a large feed.
- **`DocumentValidator`**: full XSD 1.0 through the JDK's built-in validator, secured and fed by the native parser.

Neither route changes the data you read: schema defaults are never inserted into parsed or bound values.

1. TOC
{:toc}

## When to use which

| Need | Use |
|---|---|
| Validate large feeds record by record, quarantine bad records, bounded memory | `RecordSchema` |
| Validate and bind to Java objects in one pass | `RecordSchema` with `ValidatingBinder` |
| Validate during a transformation | `RecordSchema` in `PipelineOptions.validate(...)`; see [transformations](transformations.md#validate-while-transforming) |
| `xs:pattern`, `xs:key`/`xs:unique`, `ID`/`IDREF`, wildcards, `xsi:type` substitution, other constructs outside the native subset | `DocumentValidator` |

The native compiler never ignores a construct it does not implement: it refuses the schema with a located
diagnostic, and you then choose `DocumentValidator` explicitly. Nothing falls back silently.

## Compile a schema

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#schema -->
```java
static final String XSD = """
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:example:catalog"
                   xmlns="urn:example:catalog" elementFormDefault="qualified">
          <xs:element name="catalog">
            <xs:complexType>
              <xs:sequence>
                <xs:element ref="book" maxOccurs="unbounded"/>
              </xs:sequence>
            </xs:complexType>
          </xs:element>
          <xs:element name="book">
            <xs:complexType>
              <xs:sequence>
                <xs:element name="title" type="xs:string"/>
                <xs:element name="price" type="Money"/>
              </xs:sequence>
              <xs:attribute name="isbn" type="xs:string" use="required"/>
            </xs:complexType>
          </xs:element>
          <xs:simpleType name="Money">
            <xs:restriction base="xs:decimal">
              <xs:minInclusive value="0"/>
              <xs:fractionDigits value="2"/>
            </xs:restriction>
          </xs:simpleType>
        </xs:schema>
        """;
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#compile -->
```java
XmlEngine engine = XmlEngine.secure();
RecordSchema schema = RecordSchema.compile(SchemaSource.bytes(XSD.getBytes(StandardCharsets.UTF_8), "catalog.xsd"));
```

A compiled `RecordSchema` is immutable and thread-safe; compile it once and reuse it. `RecordSchema.compile(source)`
denies every `xs:include` and `xs:import` and uses `SchemaLimits.defaults()`. A schema that cannot be compiled throws
`SchemaException`, whose `diagnostics()` lists every problem with its code, schema document, line, column and
component.

## Validate a document

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#document -->
```java
ValidationReport report = schema.validate(engine, XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
        RecordSelection.document(), ValidationOptions.collect(10));

ValidationReport.Status status = report.status();                     // INVALID
List<String> problems = new ArrayList<>();
for (ValidationError e : report.errors()) {
    problems.add(e.code() + " " + e.path() + " line " + e.location().line());
}
```

`CATALOG` is this document, in which book 2 has three fraction digits and book 3 is negative:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#catalog -->
```java
static final String CATALOG = """
        <catalog xmlns="urn:example:catalog">
          <book isbn="1"><title>XML basics</title><price>12.50</price></book>
          <book isbn="2"><title>Streaming</title><price>9.999</price></book>
          <book isbn="3"><title>Schemas</title><price>-1</price></book>
        </catalog>
        """;
```

`problems` is `[VALUE_DIGITS /catalog/book/price line 3, VALUE_RANGE /catalog/book/price line 4]`.

A `ValidationReport` contains:

| Accessor | Meaning |
|---|---|
| `status()` | `VALID`, `VALID_WITH_REJECTS` (record quarantine only), `INVALID` or `FAILED`. |
| `documentValidation()` | `VALID`, `INVALID`, `INCOMPLETE` (stopped early) or `NOT_ASSESSED` (only records were validated). |
| `errors()` | `ValidationError`s: `code()`, `recordOrdinal()`, `path()`, `location()`, `constraint()`, `diagnostic()`. |
| `recordsSeen()`, `recordsValid()`, `recordsQuarantined()` | Record counts for record selections. |
| `failure()` | The `XmlException` that ended a `FAILED` run, otherwise `null`. |
| `isValid()`, `requireValid()` | `requireValid()` throws `ValidationException` (carrying the report) unless the status is `VALID`. |

`VALID` means the document was well-formed through its end and had no validation error. Diagnostics never contain
instance values, so reports can be logged safely.

## Error policies

| `ValidationOptions` | Behaviour |
|---|---|
| `failFast()` | Stop at the first validation error. |
| `collect(maxErrors)` | Record up to `maxErrors` errors; the next error stops validation (`errorLimitReached()` is true and `requireValid()` throws with code `VALIDATION_ERROR_LIMIT`). |
| `quarantine(maxErrors)` | Record selections only: exclude invalid records and continue, bounded by `maxErrors` and `withMaxQuarantinedRecords(n)` (default 10,000). |

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#require-valid -->
```java
XmlErrorCode thrown;
try {
    schema.validate(engine, XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
            RecordSelection.document(), ValidationOptions.failFast()).requireValid();
    thrown = null;
} catch (ValidationException e) {
    thrown = e.code();                                                // DOCUMENT_INVALID; e.report() has the details
}
```

Malformed XML is never reported as merely invalid. Whatever the policy, a parse, encoding, security or limit error
ends the run with status `FAILED`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#malformed -->
```java
ValidationReport broken = schema.validate(engine,
        XmlSource.bytes("<catalog xmlns='urn:example:catalog'><book>".getBytes(StandardCharsets.UTF_8)),
        RecordSelection.document(), ValidationOptions.collect(10));
ValidationReport.Status brokenStatus = broken.status();               // FAILED, never INVALID
XmlErrorCode cause = broken.failure().code();                         // UNCLOSED_ELEMENT
```

## Validate each record of a feed

`RecordSelection.records(ancestors, record)` validates every `record` element whose ancestors are exactly
`ancestors` against the schema's global declaration of that element. Content outside the records is parsed with full
well-formedness checks but not schema-validated:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#records -->
```java
RecordSelection books = RecordSelection.records(
        List.of(new XmlName("urn:example:catalog", "catalog", "")),
        new XmlName("urn:example:catalog", "book", ""));
ValidationReport perRecord = schema.validate(engine, XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
        books, ValidationOptions.quarantine(100));

ValidationReport.Status recordStatus = perRecord.status();            // VALID_WITH_REJECTS
long seen = perRecord.recordsSeen();                                  // 3
long valid = perRecord.recordsValid();                                // 1
long quarantined = perRecord.recordsQuarantined();                    // 2
long firstBadRecord = perRecord.errors().get(0).recordOrdinal();      // 2 (1-based)
```

`RecordSelection.document()` validates the document element and everything below it.

## Validate and bind in one pass

`ValidatingBinder` (module `xmlith-validate-binding`) validates and binds with [generated codecs](generated-binding.md)
in a single traversal. It never returns a partially validated object. The model:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/binding/CatalogBook.java#model -->
```java
@XmlBound(namespace = "urn:example:catalog")
@XmlRoot(name = "book")
public record CatalogBook(@XmlAttr(required = true) String isbn,
                          @XmlChild(required = true) String title,
                          @XmlChild(required = true) BigDecimal price) {
}
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#bind -->
```java
ValidatingBinder binder = ValidatingBinder.of(engine, CodecRegistry.load(XsdValidationExample.class.getClassLoader()), schema);

CatalogBook book = binder.read(XmlSource.bytes(
        "<book xmlns='urn:example:catalog' isbn='7'><title>T</title><price>1.25</price></book>".getBytes(StandardCharsets.UTF_8)),
        CatalogBook.class);

List<String> accepted = new ArrayList<>();
ValidationReport streamReport;
try (ValidatedRecordStream<CatalogBook> stream = binder.stream(XmlSource.bytes(CATALOG.getBytes(StandardCharsets.UTF_8)),
        CatalogBook.class, List.of(new XmlName("urn:example:catalog", "catalog", "")), ValidationOptions.quarantine(100))) {
    while (stream.hasNext()) {
        accepted.add(stream.next().isbn());                           // validated and fully constructed
    }
    streamReport = stream.report();                                   // VALID_WITH_REJECTS: books 2 and 3 excluded
}
```

- `read` validates the whole document fail-fast and throws `ValidationException` (code `DOCUMENT_INVALID`, with the
  report) when it is invalid; binding errors throw their own `XmlException`.
- `stream` accepts `failFast()` or `quarantine(n)`. Under quarantine, invalid or unbindable records are excluded and
  reported in `report()`. Records are provisional until the stream is complete (`isComplete()`).

## Full XSD 1.0 with the JDK provider

When the native compiler refuses a schema, `DocumentValidator` validates it with the JDK's XSD 1.0 implementation:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#refusal -->
```java
String withPattern = """
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
          <xs:element name="code">
            <xs:simpleType>
              <xs:restriction base="xs:string"><xs:pattern value="[A-Z]{3}"/></xs:restriction>
            </xs:simpleType>
          </xs:element>
        </xs:schema>
        """;
SchemaSource source = SchemaSource.bytes(withPattern.getBytes(StandardCharsets.UTF_8), "code.xsd");
XmlErrorCode refused;
try {
    RecordSchema.compile(source);
    refused = null;
} catch (SchemaException e) {
    refused = e.code();                                               // SCHEMA_UNSUPPORTED: xs:pattern is not native
}

DocumentValidator full = DocumentValidator.compile(source);           // JDK XSD 1.0 provider, secured
ValidationReport ok = full.validate(engine, XmlSource.bytes("<code>ABC</code>".getBytes(StandardCharsets.UTF_8)),
        ValidationOptions.collect(10));
ValidationReport bad = full.validate(engine, XmlSource.bytes("<code>abc</code>".getBytes(StandardCharsets.UTF_8)),
        ValidationOptions.collect(10));
```

- `validate(engine, source, options)` parses with the native secure parser (all engine limits apply) and feeds the
  provider. `validateWithProvider(source, options)` lets the provider parse the input itself, bounded by
  `maxInputBytes`.
- Provider errors have code `PROVIDER_CONSTRAINT`; `constraint()` holds the provider's constraint id.
- Policies are `failFast()` and `collect(n)`; `quarantine(n)` is rejected with `IllegalArgumentException` because
  record quarantine is native-only.
- Network access is never allowed; external DTD and schema access are disabled; DOCTYPEs in schemas and instances
  are rejected; `xsi:schemaLocation` hints are ignored.
- Memory and CPU used inside the provider are not bounded by the engine. For untrusted input with strict resource
  guarantees, prefer the native route.
- Only the JDK built-in provider (`ProviderSelection.jdk()`, the default) is qualified. Another `SchemaFactory` can be
  selected with `ProviderSelection.of(className, loader)`; it must accept every mandatory security setting or
  compilation fails with `SCHEMA_PROVIDER_INSECURE`.

`ValidationRouting.plan(source, resolver, limits, allowProviderRoute)` compiles natively when possible and otherwise
returns a `DOCUMENT_PROVIDER` plan; `plan.explain()` lists the reasons.

## Schemas that include other schemas

References from a schema (`xs:include`, `xs:import`) are resolved only through a `SchemaResolver`. The default denies
every reference:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XsdValidationExample.java#resolver -->
```java
Path schemas = Files.createTempDirectory("xmlith-schemas");
Files.writeString(schemas.resolve("types.xsd"), """
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
          <xs:simpleType name="Sku"><xs:restriction base="xs:string"><xs:maxLength value="8"/></xs:restriction></xs:simpleType>
        </xs:schema>
        """);
Path main = schemas.resolve("item.xsd");
Files.writeString(main, """
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
          <xs:include schemaLocation="types.xsd"/>
          <xs:element name="sku" type="Sku"/>
        </xs:schema>
        """);

XmlErrorCode denied;
try {
    RecordSchema.compile(SchemaSource.path(main));                    // default: every reference is denied
    denied = null;
} catch (SchemaException e) {
    denied = e.code();                                                // SCHEMA_RESOLUTION_DENIED
}

SchemaResolver resolver = SchemaResolver.offline().approvedRoot(schemas).build();
RecordSchema items = RecordSchema.compile(SchemaSource.path(main), resolver, SchemaLimits.defaults());
```

`SchemaResolver.offline()` builds an offline resolver: `approvedRoot(dir)` allows files below a directory (paths that
escape it, also through symbolic links, are denied), `namespace(uri, file)` and `location(schemaLocation, file)` map
references to local files, and `allowCycles(true)` permits include cycles. `SchemaLimits` bounds the number and size
of schema documents, resolution depth and the size of compiled content models. See the
[configuration reference](../reference/configuration.md#schemalimits).

## Native profile

The native validator supports a declared subset of XSD 1.0:

| Area | Supported natively |
|---|---|
| Schema documents | `targetNamespace`, `elementFormDefault`, `attributeFormDefault`; `xs:include` (same namespace) and `xs:import` through a resolver; annotations are ignored |
| Elements | global and local declarations, `ref`, `minOccurs`/`maxOccurs` (large or `unbounded` bounds are counters, never expanded), `nillable`, `default`, `fixed`, `form` |
| Complex types | `sequence`, `choice`, `all`, named groups, attributes and attribute groups, empty and mixed content, `simpleContent` extension, `complexContent` extension of a named type |
| Simple types | restrictions of built-in or named simple types, with chains |
| Built-in types | string types (`string`, `normalizedString`, `token`, `language`, `Name`, `NCName`, `NMTOKEN`), `boolean`, `decimal`, `integer` and its derived types, `float`, `double`, `date`, `dateTime`, `time`, `anySimpleType` |
| Facets | `length`, `minLength`, `maxLength` (in code points), `enumeration`, `whiteSpace`, `min`/`maxInclusive`, `min`/`maxExclusive`, `totalDigits`, `fractionDigits` |
| Instances | `xsi:nil`, `xsi:type` naming exactly the declared type; `xsi:schemaLocation` hints are ignored |

Refused natively (use `DocumentValidator`):

- document-wide constraints: `xs:key`, `xs:keyref`, `xs:unique`, and `ID`, `IDREF`, `IDREFS`, `ENTITY`, `ENTITIES`,
  `NOTATION` (`SCHEMA_NATIVE_REQUIRES_DOCUMENT`);
- the `pattern` facet, `xs:list`, `xs:union`, wildcards (`xs:any`, `xs:anyAttribute`), `xs:redefine`, substitution
  groups, `abstract`, `block`/`final`, restriction of complex types, and the built-in types `anyURI`, `QName`,
  `NMTOKENS`, `duration`, the `g*` date types, `hexBinary` and `base64Binary` (`SCHEMA_UNSUPPORTED`);
- content models that are not deterministic (`SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC`).

For schemas it accepts, native validity matches the JDK validator's verdict. Where the JDK deviates from XSD 1.0 (for
example, it counts string length in UTF-16 units), the native validator reports `VALUE_OUT_OF_NATIVE_RANGE` instead of
a verdict. Engine limits that are stricter than the JDK's (such as 1,024 attributes per element) stop the run with the
limit error; raise the limit explicitly if your documents need it.

Validation error codes (`ValidationCode`) include `ROOT_NOT_DECLARED`, `ELEMENT_UNEXPECTED`, `ELEMENT_INCOMPLETE`,
`TEXT_NOT_ALLOWED`, `ATTRIBUTE_MISSING`, `ATTRIBUTE_UNEXPECTED`, `VALUE_LEXICAL`, `VALUE_ENUMERATION`, `VALUE_RANGE`,
`VALUE_LENGTH`, `VALUE_DIGITS`, `FIXED_MISMATCH`, `NIL_NOT_ALLOWED`, `NIL_HAS_CONTENT` and `PROVIDER_CONSTRAINT`. See
[Error codes](../reference/error-codes.md#validationcode).

## Related pages

- [Generated binding](generated-binding.md) and [transformations](transformations.md)
- [Configuration reference](../reference/configuration.md) and [Error codes](../reference/error-codes.md)
- [Feature matrix](../reference/feature-matrix.md)
