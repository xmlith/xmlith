---
title: Generated binding
parent: Guides
nav_order: 3
---

# Generated binding
{: .no_toc }

Map XML to Java records and classes with codecs that an annotation processor generates at compile time. Reading and
writing run on the native parser and writer, so the secure profile and every resource limit apply, and no reflection
is used at run time.

1. TOC
{:toc}

## When to use it

- You want typed Java objects for whole documents or for repeated records in a large feed.
- You are replacing JAXB for models inside the supported annotation subset (see
  [Jakarta XML Binding models](#jakarta-xml-binding-models)).
- You have an XSD and want Java types for it (see [Generate Java from XSD](#generate-java-from-xsd)).

For field extraction without an object model, a [record transform](transformations.md) or a
[query](queries.md) is usually simpler.

## Set up the build

| Module | Needed at | Purpose |
|---|---|---|
| `xmlith-binding` | compile and run time | annotations, `XmlBinder`, `CodecRegistry`, `Nillable` |
| `xmlith-binding-processor` | compile time only | generates one `<Type>XmlCodec` per bound type |

Add the processor with `provided` scope and enable annotation processing explicitly (recent JDKs no longer run
processors found on the class path by default):

```xml
<dependency>
  <groupId>io.github.xmlith</groupId>
  <artifactId>xmlith-binding</artifactId>
</dependency>
<dependency>
  <groupId>io.github.xmlith</groupId>
  <artifactId>xmlith-binding-processor</artifactId>
  <scope>provided</scope>
</dependency>
```

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration>
    <proc>full</proc>
  </configuration>
</plugin>
```

Versions come from the BOM; see [Installation and modules](../installation.md). For each package the processor also
generates an `XmlEngineCodecs` provider and registers it in `META-INF/services`, so
`CodecRegistry.load(classLoader)` finds every generated codec. `CodecRegistry.of(...)` builds a registry from codec
instances explicitly.

## Define a model

Records and POJOs are bound with the annotations in `io.github.xmlith.binding.annotation`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/binding/PurchaseOrder.java#model -->
```java
@XmlBound(namespace = "urn:example:shop")
@XmlRoot(name = "order")
public record PurchaseOrder(
        @XmlAttr(required = true) String id,
        @XmlChild(required = true) BigDecimal total,
        Integer quantity,
        Boolean gift,
        @XmlChild(defaultValue = "1") int priority,
        @XmlChild(nillable = true) Nillable<BigDecimal> discount,
        String note,
        LocalDate placed,
        LocalDateTime updated,
        OffsetDateTime paid,
        Status status,
        @XmlChild(name = "tag") List<String> tags) {

    public enum Status {
        @XmlEnumName("open") OPEN,
        @XmlEnumName("shipped") SHIPPED
    }
}
```

| Annotation | Meaning |
|---|---|
| `@XmlBound` | Marks the type as bindable. `namespace` is the default namespace of its child elements; `order` is `SEQUENCE` (declared order, the default) or `ANY`; `unknownElements` and `unknownAttributes` are `REJECT` (default) or `SKIP`. |
| `@XmlRoot` | The global element of the type: document root, root dispatch and streamed records. Default name: the simple class name. |
| `@XmlChild` | A child element, named after the member by default. Unannotated record components are child elements. Options: `name`, `namespace`, `required`, `nillable`, `defaultValue`, and `minOccurs`/`maxOccurs` for lists. |
| `@XmlAttr` | An attribute (no namespace unless `namespace` is set): `name`, `required`, `defaultValue`. |
| `@XmlText` | The simple content of the element; only attributes may accompany it. |
| `@XmlWrapper` | A wrapper element around the items of a `List<T>`. |
| `@XmlEnumName` | The lexical form of an enum constant (default: the constant name, matched exactly). |
| `@XmlIgnore` | Not mapped; a record component receives `null`, zero or `false`. |

A `List<T>` member without `@XmlWrapper` maps repeated elements that appear directly in the parent, as `tag` does above.

{: .note }
Declare bound types as top-level types, or nest them inside another `@XmlBound` type. A bound type nested in a
class that is not itself `@XmlBound` is rejected at compile time.

## Read and write

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#read-write -->
```java
XmlBinder binder = XmlBinder.of(XmlEngine.secure(), CodecRegistry.load(GeneratedBindingExample.class.getClassLoader()));

byte[] xml = """
        <order xmlns="urn:example:shop" id="o-1">
          <total>12.50</total>
          <quantity>3</quantity>
          <note>Leave at the door</note>
          <placed>2026-12-06</placed>
          <status>open</status>
          <tag>new</tag>
          <tag>gift-wrap</tag>
        </order>
        """.getBytes(StandardCharsets.UTF_8);
PurchaseOrder order = binder.read(xml, PurchaseOrder.class);

byte[] written = binder.writeBytes(order, PurchaseOrder.class);
```

`written` is the following document (on one line). Members are written in declared order with canonical lexical
forms; `null` members are omitted, primitives are always written, and `xsi` is declared on the root element because
the model has a nillable member. The writer never indents.

```xml
<?xml version="1.0" encoding="UTF-8"?><order xmlns="urn:example:shop" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" id="o-1"><total>12.50</total><quantity>3</quantity><priority>1</priority><note>Leave at the door</note><placed>2026-12-06</placed><status>open</status><tag>new</tag><tag>gift-wrap</tag></order>
```

`XmlBinder` is immutable and thread-safe: build it once and share it. Each call uses its own cursor or writer.

| Method | Purpose |
|---|---|
| `read(byte[] xml, Class<T>)`, `read(XmlSource, Class<T>)` | Read the document element as `T`, then check the rest of the document (trailing content is an error). |
| `read(XmlSource)` | Root dispatch: pick the codec registered for the document element's name. |
| `read(XmlSession, XmlSource, Class<T>)` | As `read`, reusing a parser session for many small documents. |
| `writeBytes(value, Class<T>)`, `write(value, Class<T>, OutputStream[, XmlWriterOptions])` | Write a complete document (UTF-8 unless the options choose UTF-16). |
| `stream(XmlSource, Class<T>, List<XmlName> ancestors)` | Bind repeated records one at a time; see [Stream records](#stream-records). |

`BindingOptions` limits nesting depth (default 256) and list size (default 1,048,576 items); every other limit is the
engine's `XmlLimits`. See the [configuration reference](../reference/configuration.md).

## Missing, empty, nil, zero and false

Absent elements, empty elements, `xsi:nil`, zero and `false` are all distinct, and none is silently converted into
another:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#presence -->
```java
Function<String, PurchaseOrder> read = body -> binder.read(("<order xmlns='urn:example:shop' id='o-2'"
        + " xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'><total>0</total>" + body + "</order>")
        .getBytes(StandardCharsets.UTF_8), PurchaseOrder.class);

PurchaseOrder absent = read.apply("");
PurchaseOrder zeroAndFalse = read.apply("<quantity>0</quantity><gift>false</gift>");
PurchaseOrder nil = read.apply("<discount xsi:nil='true'/>");
PurchaseOrder zeroDiscount = read.apply("<discount>0.00</discount>");
PurchaseOrder emptyNote = read.apply("<note/>");
PurchaseOrder spacedNote = read.apply("<note>  two  spaces  </note>");
```

| XML | `Integer`, `Boolean`, `BigDecimal`, dates | `String` | primitive (`int priority`) | `Nillable<BigDecimal>` (`nillable = true`) |
|---|---|---|---|---|
| element absent | `null` | `null` | its `defaultValue` (or `required = true`) | `null` |
| `<quantity>0</quantity>`, `<gift>false</gift>` | `0`, `false` | `"0"`, `"false"` | `0`, `false` | `Nillable.of(0)` |
| empty `<x/>` | error `INVALID_LEXICAL_VALUE` | `""` | error `INVALID_LEXICAL_VALUE` | error `INVALID_LEXICAL_VALUE` |
| `xsi:nil="true"` | error `BIND_NIL` | error `BIND_NIL` | error `BIND_NIL` | `Nillable.nil()` |
| `xsi:nil="true"` with content | error `BIND_NIL` | error `BIND_NIL` | error `BIND_NIL` | error `BIND_NIL` |

Further rules:

- An empty element is never zero, `false` or nil for a typed member: use a wrapper type (`Integer`) when a value may
  be absent, and `Nillable<T>` when nil must be distinguishable from absent.
- A primitive member must be `required = true` or have a `defaultValue`; otherwise compilation fails (an absent value
  is not `0` or `false`). Defaults are validated at compile time.
- `String` content is delivered exactly, including leading and trailing spaces (`"  two  spaces  "` above). Numbers,
  booleans and dates have surrounding XML whitespace trimmed (`<quantity> 7 </quantity>` is `7`); no other coercion
  happens (`"1.0"` is not an `int`, `"yes"` is not a boolean).
- A `List<T>` without a wrapper is empty when no item is present. With `@XmlWrapper`, an absent wrapper gives `null`
  and an empty wrapper gives an empty list (subject to `minOccurs`).

The corresponding errors:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#presence-errors -->
```java
Function<String, XmlErrorCode> failure = body -> {
    try {
        read.apply(body);
        return null;
    } catch (XmlException e) {
        return e.code();
    }
};
XmlErrorCode emptyNumber = failure.apply("<quantity/>");
XmlErrorCode emptyDecimal = failure.apply("<discount/>");
XmlErrorCode nilNotAllowed = failure.apply("<note xsi:nil='true'/>");
XmlErrorCode nilWithContent = failure.apply("<discount xsi:nil='true'>1</discount>");
XmlErrorCode notABoolean = failure.apply("<gift>yes</gift>");
```

Writing keeps the same distinctions: `null` is omitted, `Nillable.nil()` is written as `xsi:nil`, and zero, `false`
and the empty string are written as values.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#presence-write -->
```java
String absentXml = new String(binder.writeBytes(absent, PurchaseOrder.class), StandardCharsets.UTF_8);
String zeroXml = new String(binder.writeBytes(zeroAndFalse, PurchaseOrder.class), StandardCharsets.UTF_8);
String nilXml = new String(binder.writeBytes(nil, PurchaseOrder.class), StandardCharsets.UTF_8);
String emptyNoteXml = new String(binder.writeBytes(emptyNote, PurchaseOrder.class), StandardCharsets.UTF_8);
```

| Object | Written |
|---|---|
| `absent` | `<total>0</total><priority>1</priority>` (no `quantity`, `gift`, `discount` or `note`) |
| `zeroAndFalse` | `<quantity>0</quantity><gift>false</gift>` |
| `nil` | `<discount xsi:nil="true"/>` |
| `emptyNote` | `<note/>` |

A `null` required member, a `null` list item or a value that cannot be represented is rejected with
`BIND_INVALID_VALUE` when writing.

## Exact decimals

`BigDecimal` members use the `xs:decimal` lexical space and are exact end to end: no value passes through `double`.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#decimals -->
```java
PurchaseOrder precise = read.apply("<discount>12345678901234567890.123456789000</discount>");
BigDecimal discount = precise.discount().value();

XmlErrorCode exponent = failure.apply("<discount>1.5E3</discount>");

PurchaseOrder fromCode = new PurchaseOrder("o-3", new BigDecimal("1E+3"), null, null, 1, null, null, null, null, null, null, List.of());
String plain = new String(binder.writeBytes(fromCode, PurchaseOrder.class), StandardCharsets.UTF_8);
```

- Precision is unlimited and the scale is the number of fraction digits written: `12.50` stays `12.50`,
  `12345678901234567890.123456789000` keeps all 12 fraction digits.
- Exponent notation (`1.5E3`), `NaN` and `INF` are not decimals: `INVALID_LEXICAL_VALUE`.
- Values are written with `BigDecimal.toPlainString()`: `new BigDecimal("1E+3")` is written as `1000`.
- `BigInteger` follows `xs:integer` (unbounded). `byte`, `short`, `int` and `long` reject out-of-range values with
  `NUMERIC_OVERFLOW`.
- `float` and `double` follow `xs:float` and `xs:double`, including `INF`, `-INF` and `NaN`; values that overflow to
  infinity or underflow to zero are `NUMERIC_OVERFLOW`. Use `BigDecimal` for amounts.

## Dates and times

| Java type | XML form | Rules |
|---|---|---|
| `LocalDate` | `xs:date` without time zone: `2026-12-06` | A time zone (`2026-12-06Z`) is `INVALID_LEXICAL_VALUE`. |
| `LocalDateTime` | `xs:dateTime` without time zone: `2026-12-06T10:15:30` | Up to 9 fraction digits (more is an error, never truncated); a time zone or `24:00:00` is `INVALID_LEXICAL_VALUE`. |
| `OffsetDateTime` | `xs:dateTime` with `Z` or `±hh:mm` | A missing zone is `INVALID_LEXICAL_VALUE`; writing an offset with seconds is `BIND_INVALID_VALUE`. |

Years must be between 0001 and 9999 on reading and writing. Values are written in ISO-8601 form with seconds always
present and fraction digits only when non-zero. `java.time.Instant`, `ZonedDateTime`, `LocalTime` and `Duration` are
not supported.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#temporal -->
```java
PurchaseOrder dated = read.apply("<placed>2026-12-06</placed><updated>2026-12-06T10:15:30</updated>"
        + "<paid>2026-12-06T10:15:30.5+01:00</paid>");
String datedXml = new String(binder.writeBytes(dated, PurchaseOrder.class), StandardCharsets.UTF_8);

XmlErrorCode zoneOnLocal = failure.apply("<updated>2026-12-06T10:15:30Z</updated>");
XmlErrorCode missingZone = failure.apply("<paid>2026-12-06T10:15:30</paid>");

PurchaseOrder farFuture = new PurchaseOrder("o-4", BigDecimal.ONE, null, null, 1, null, null, LocalDate.of(10_000, 1, 1), null, null, null, List.of());
XmlErrorCode yearOutOfRange;
try {
    binder.writeBytes(farFuture, PurchaseOrder.class);
    yearOutOfRange = null;
} catch (XmlException e) {
    yearOutOfRange = e.code();
}
```

`datedXml` contains `<placed>2026-12-06</placed><updated>2026-12-06T10:15:30</updated><paid>2026-12-06T10:15:30.5+01:00</paid>`.

## Unicode and special characters

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#unicode -->
```java
String text = "Grüße 😀 café \"quoted\" <tag> & line1\r\nline2";
PurchaseOrder unicode = new PurchaseOrder("o-5", BigDecimal.ONE, null, null, 1, null, text, null, null, null, null, List.of());
byte[] unicodeXml = binder.writeBytes(unicode, PurchaseOrder.class);
PurchaseOrder back = binder.read(unicodeXml, PurchaseOrder.class);

PurchaseOrder fromReference = read.apply("<note>&#x1F600;&#233;</note>");

ByteArrayOutputStream utf16 = new ByteArrayOutputStream();
binder.write(unicode, PurchaseOrder.class, utf16, XmlWriterOptions.defaults().withEncoding("UTF-16"));
PurchaseOrder fromUtf16 = binder.read(utf16.toByteArray(), PurchaseOrder.class);

PurchaseOrder control = new PurchaseOrder("o-6", BigDecimal.ONE, null, null, 1, null, "bell \u0007", null, null, null, null, List.of());
XmlErrorCode notXmlCharacter;
try {
    binder.writeBytes(control, PurchaseOrder.class);
    notXmlCharacter = null;
} catch (XmlException e) {
    notXmlCharacter = e.code();
}
```

- Text is the XML logical value: character and entity references are expanded (`&#x1F600;` is `😀`) and markup
  characters are escaped on writing (`&lt;tag&gt; &amp;`).
- Supplementary characters round-trip unchanged. No Unicode normalization is applied: `e` followed by a combining
  accent stays two code points.
- A carriage return is written as `&#13;`, so `"\r\n"` survives a round trip. A literal CR LF in the input is
  normalized to LF, as XML 1.0 requires.
- Characters that XML 1.0 does not allow (control characters such as U+0007, unpaired surrogates) are rejected when
  writing with `WRITER_INVALID_CHARACTER`; the parser rejects them in input.
- Input may be UTF-8, UTF-16 or another supported encoding; output is UTF-8 unless `XmlWriterOptions.withEncoding`
  selects UTF-16.

## Stream records

`stream` binds one record at a time, so memory stays bounded by the record, not the document:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#streaming -->
```java
byte[] feed = """
        <feed>
          <batch>
            <order xmlns="urn:example:shop" id="a"><total>1.00</total></order>
            <order xmlns="urn:example:shop" id="b"><total>2.00</total></order>
          </batch>
        </feed>
        """.getBytes(StandardCharsets.UTF_8);
List<String> ids = new ArrayList<>();
try (RecordStream<PurchaseOrder> records = binder.stream(XmlSource.bytes(feed), PurchaseOrder.class,
        List.of(XmlName.local("feed"), XmlName.local("batch")))) {
    while (records.hasNext()) {
        ids.add(records.next().id());
    }
}
```

- `ancestors` is the exact element path above each record, document element first. `XmlName.local("")` matches any
  element at that level.
- Content outside the records is parsed and checked, then skipped. A record is returned only after its end tag was
  read and the object is fully constructed.
- Each record is limited by `XmlLimits.maxRecordBytes`. A failure ends the stream; the failing record is never
  returned. Close the stream (try-with-resources) or read it to the end.

To validate each record against an XSD while binding it, use `ValidatingBinder`; see
[XSD validation](xsd-validation.md#validate-and-bind-in-one-pass).

## Strict reading

By default, reading is strict:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/GeneratedBindingExample.java#strict -->
```java
XmlErrorCode unknownElement = failure.apply("<colour>red</colour>");
XmlErrorCode outOfOrder = failure.apply("<note>n</note><quantity>1</quantity>");
XmlErrorCode duplicate = failure.apply("<note>a</note><note>b</note>");
XmlErrorCode polymorphic = failure.apply("<note xsi:type='other'>n</note>");
```

- Unknown elements and attributes are `BIND_UNKNOWN_ELEMENT` and `BIND_UNKNOWN_ATTRIBUTE` unless the type sets
  `unknownElements = Unknown.SKIP` or `unknownAttributes = Unknown.SKIP`. Skipped content is still fully parsed and
  checked for well-formedness.
- With `order = Order.SEQUENCE` (default) elements must follow the declared order and repeated items must be
  contiguous (`BIND_ORDER`). `Order.ANY` accepts any order.
- A single-valued element that appears twice is `BIND_DUPLICATE`; list sizes outside `minOccurs`/`maxOccurs` are
  `BIND_CARDINALITY`.
- `xsi:type` is never used to choose a class (`BIND_UNSUPPORTED`). `xsi:schemaLocation` hints are ignored and never
  resolved.
- Text in element-only content is `BIND_UNEXPECTED_TEXT`; a child element inside simple content is
  `BIND_UNEXPECTED_CHILD`.

Every error is an `XmlException` with a stable code and the location of the offending event. See
[Error codes](../reference/error-codes.md).

## Supported Java types

| Java type | Element | Attribute | `@XmlText` | List item |
|---|---|---|---|---|
| `String` | yes | yes | yes | yes |
| `boolean`, `byte`, `short`, `int`, `long`, `float`, `double` | yes (required or with a default) | yes (required or with a default) | yes | no (use the wrapper type) |
| `Boolean`, `Byte`, `Short`, `Integer`, `Long`, `Float`, `Double` | yes | yes | yes | yes |
| `BigInteger`, `BigDecimal` | yes | yes | yes | yes |
| `LocalDate`, `LocalDateTime`, `OffsetDateTime` | yes | yes | yes | yes |
| enums | yes | yes | yes | yes |
| another `@XmlBound` record or class | yes | no | no | yes |
| `List<T>` | yes (repeated elements, optional `@XmlWrapper`) | no | no | no |
| `Nillable<T>` | yes, with `nillable = true` | no | no | no |

Bound types: records (canonical constructor) and non-abstract classes with a non-private no-argument constructor,
mapped through non-private, non-final fields or getter and setter pairs. In a class, every public field must carry a
mapping annotation or `@XmlIgnore`; an unannotated public field is a compile-time error. Package-private model types
are supported.

Not supported, each reported as a compile-time error at the offending member or type:

- `char`, arrays (including `byte[]`), `Map`, `Set` and other collections except `List<T>`, `Optional`, `Object`,
  `UUID`, raw or wildcard generics, `List<Nillable<T>>`;
- `Instant`, `ZonedDateTime`, `LocalTime`, `Duration` and other temporal types not listed above; binary content
  (base64, hex);
- inheritance from a class other than `Object`, abstract classes, interfaces, generic types, inner (non-static),
  local and anonymous classes;
- mixed content and polymorphism (`xsi:type`).

## Jakarta XML Binding models

The processor also reads a declared subset of `jakarta.xml.bind.annotation` on existing JAXB classes
(`@XmlRootElement`, `@XmlType`, `@XmlElement`, `@XmlAttribute`, `@XmlValue`, `@XmlTransient`,
`@XmlElementWrapper`, `@XmlEnum`/`@XmlEnumValue`, `@XmlAccessorType` and package `@XmlSchema`). Neither the processor
nor the generated codecs depend on the Jakarta API at run time. Annotations outside the subset, Jakarta-annotated
records and inheritance are compile-time errors; such models can use the explicit JAXB reference-implementation
bridge in `xmlith-jaxb-jakarta` instead. Reading is stricter than JAXB in documented ways: duplicates, missing
required values and malformed values are errors. See [From JAXB](../migration/from-jaxb.md) and
[JAXB interoperability](../interop/jaxb.md).

## Generate Java from XSD

`xmlith-schema-codegen` generates annotated records (default) or POJOs from an XSD; compile them with
`xmlith-binding-processor` to get codecs. It is a build-time tool and is not needed at run time.

Given this schema, `order.xsd`:

```xml
<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:example:shop"
           xmlns="urn:example:shop" elementFormDefault="qualified">
  <xs:element name="order">
    <xs:complexType>
      <xs:sequence>
        <xs:element name="total" type="xs:decimal"/>
        <xs:element name="placed" type="xs:date" minOccurs="0"/>
        <xs:element name="discount" type="xs:decimal" nillable="true" minOccurs="0"/>
        <xs:element name="status" type="Status" minOccurs="0"/>
        <xs:element name="tag" type="xs:string" minOccurs="0" maxOccurs="unbounded"/>
      </xs:sequence>
      <xs:attribute name="id" type="xs:string" use="required"/>
    </xs:complexType>
  </xs:element>
  <xs:simpleType name="Status">
    <xs:restriction base="xs:string">
      <xs:enumeration value="open"/>
      <xs:enumeration value="shipped"/>
    </xs:restriction>
  </xs:simpleType>
</xs:schema>
```

run the generator with `xmlith-schema-codegen`, `xmlith-binding`, `xmlith-core` and `xmlith-api` on the class path:

```bash
java -cp "$CODEGEN_CLASSPATH" io.github.xmlith.schema.codegen.SchemaCodegen \
    --package com.example.shop --out target/generated-sources/xsd order.xsd
```

It prints the generated files (`com/example/shop/Order.java`, `com/example/shop/Status.java`). `Order.java`:

```java
// Generated by xmlith-schema-codegen from order.xsd (SHA-256 c857ce5f94763b04d5584eb515b59f0107130e727a077481faf8a3b42c519c11). Do not edit: regenerate.
package com.example.shop;

@io.github.xmlith.binding.annotation.XmlBound(namespace = "urn:example:shop")
@io.github.xmlith.binding.annotation.XmlRoot(name = "order", namespace = "urn:example:shop")
public record Order(
        @io.github.xmlith.binding.annotation.XmlChild(name = "total", required = true) java.math.BigDecimal total,
        @io.github.xmlith.binding.annotation.XmlChild(name = "placed") java.time.LocalDate placed,
        @io.github.xmlith.binding.annotation.XmlChild(name = "discount", nillable = true) io.github.xmlith.binding.Nillable<java.math.BigDecimal> discount,
        @io.github.xmlith.binding.annotation.XmlChild(name = "status") Status status,
        @io.github.xmlith.binding.annotation.XmlChild(name = "tag") java.util.List<java.lang.String> tag,
        @io.github.xmlith.binding.annotation.XmlAttr(name = "id", required = true) java.lang.String id) {
}
```

| Option | Effect |
|---|---|
| `--package <name>` | Java package of the generated types (required). |
| `--out <dir>` | Output directory (required). Files are written only below it. |
| `--pojo` | Generate classes with public fields instead of records. |
| `--offset-datetime` | Map `xs:dateTime` to `OffsetDateTime` instead of `LocalDateTime`. |

The same is available in code: `SchemaCodegen.generate(Path xsd, Path outDir, SchemaCodegen.Options)` returns a
`Result` with `ok()` and located `diagnostics()`; `SchemaCodegen.Options.records(packageName)` or
`new SchemaCodegen.Options(packageName, pojos, offsetDateTime)` selects the output.

Type mapping:

| XSD | Java |
|---|---|
| `xs:string`, `xs:normalizedString`, `xs:token`, `xs:anyURI` | `String` |
| `xs:boolean`, `xs:byte`, `xs:short`, `xs:int`, `xs:long`, `xs:float`, `xs:double` | primitive when required or defaulted, otherwise the wrapper type |
| `xs:integer` and its unbounded derivations | `BigInteger` |
| `xs:decimal` | `BigDecimal` |
| `xs:date` | `LocalDate` |
| `xs:dateTime` | `LocalDateTime` (`OffsetDateTime` with `--offset-datetime`) |
| `xs:enumeration` restriction of a string type | Java enum with `@XmlEnumName` lexical forms |
| `nillable="true"` | `Nillable<T>` with `nillable = true` |
| `maxOccurs` greater than 1 | `List<T>` with `minOccurs`/`maxOccurs` |
| `xs:sequence` / `xs:all` | `order = SEQUENCE` / `order = ANY` |
| `xs:simpleContent` extension | `@XmlText value` plus attributes |

Things to know:

- Generation is deterministic: the output depends only on the schema bytes and the options, and the header carries
  the schema's SHA-256. Existing files are overwritten only if they carry the generator's header.
- Constructs outside the supported subset are located errors and nothing is generated: for example `xs:choice`,
  `xs:any`, `xs:group`, `xs:attributeGroup`, `xs:complexContent` (inheritance), mixed content, `xs:list`,
  `xs:union`, `xs:import`/`xs:include`, and built-in types such as `xs:duration`, `xs:time`, `xs:QName` and binary
  types. The tool exits with status 1.
- Facets (`pattern`, `maxLength`, ranges), `fixed` values and identity constraints are reported as warnings: the
  generated binding does not enforce them. Validate documents with [XSD validation](xsd-validation.md) when those
  constraints matter.
- Schemas are read with the secure parser: DOCTYPEs are rejected and `schemaLocation` hints are never followed.

## Related pages

- [XSD validation](xsd-validation.md): validate and bind in one pass.
- [Native parser](native-parser.md) and [native writer](native-writer.md): the layers the codecs run on.
- [Configuration reference](../reference/configuration.md) and [Error codes](../reference/error-codes.md).
- [API reference](../reference/api.md).
