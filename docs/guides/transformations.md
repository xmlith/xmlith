---
title: Transformations
parent: Guides
nav_order: 6
---

# Transformations
{: .no_toc }

Xmlith's native transforms turn XML into NDJSON, JSON, CSV or XML records, or rewrite an XML tree, in one streaming
pass. `Pipeline` runs them with an explicit publication mode, so a failed run never leaves output that looks complete.
The transform language is built on [PathExpr](queries.md); it is not XSLT.

| Module | Contents |
|---|---|
| `xmlith-transform` | `Transform`, `TransformPlan`, field specifications, JSON/CSV/XML options |
| `xmlith-pipeline` | `Pipeline`, `OutputTarget`, `PipelineOptions`, `TransformReport` |

1. TOC
{:toc}

## When to use it

- Extract records from large XML feeds into NDJSON, a JSON array, CSV or XML with bounded memory.
- Rename or remove elements and attributes while copying everything else unchanged.
- Validate records against an XSD in the same pass.

For XSLT stylesheets, use the provider bridges in [XPath and XSLT providers](../interop/xpath-xslt.md). The same
transforms also run [in parallel](parallel-execution.md), as [checkpointed batches](checkpoint-recovery.md) and into
[typed batches](typed-batches.md) for Arrow, Parquet or JDBC.

## Extract records as NDJSON

The examples on this page use this input:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#input -->
```java
static final byte[] ORDERS = """
        <o:orders xmlns:o="urn:example:orders" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <o:order id="1" currency="EUR">
            <o:customer>Ada</o:customer>
            <o:line sku="A-1" qty="2"><o:price>9.50</o:price></o:line>
            <o:line sku="B-7" qty="1"><o:price>0.99</o:price><o:discount xsi:nil="true"/></o:line>
          </o:order>
          <o:order id="2" currency="USD">
            <o:customer>Grace</o:customer>
            <o:line sku="C-3" qty="3"><o:price>120.00</o:price><o:discount>10.00</o:discount></o:line>
          </o:order>
        </o:orders>
        """.getBytes(StandardCharsets.UTF_8);
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#ndjson -->
```java
XmlEngine engine = XmlEngine.secure();
Namespaces ns = Namespaces.of("o", "urn:example:orders");

TransformPlan plan = Transform.records("/o:orders/o:order", ns)
        .filter("@currency = 'EUR' or @currency = 'USD'")
        .required("id", "@id", FieldType.LONG)
        .required("customer", "o:customer", FieldType.STRING)
        .field("currency", "@currency", FieldType.STRING)
        .toNdjson();

ByteArrayOutputStream out = new ByteArrayOutputStream();
TransformReport report = Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.stream(out), PipelineOptions.staged());
```

`out` contains:

```json
{"id":1,"customer":"Ada","currency":"EUR"}
{"id":2,"customer":"Grace","currency":"USD"}
```

- `Transform.records(recordPath, namespaces)` selects the record elements with an absolute path.
- `required(name, path, type)` and `field(name, path, type)` declare output fields in order. Paths are relative to the
  record: `child`, `child/grandchild`, `@attribute`, `text()` or `.`.
- `filter(expression)` keeps records for which a PathExpr expression is true; see the
  [language reference](queries.md#language-reference).
- Field types (`FieldType`): `STRING`, `INT`, `LONG`, `BIG_INTEGER`, `DECIMAL`, `DOUBLE`, `BOOLEAN`, `DATE`,
  `DATE_TIME`, `OFFSET_DATE_TIME`.
- A `TransformPlan` is immutable and thread-safe; compile it once and run it many times.

`Pipeline.run` reports data, validation and I/O failures in the returned `TransformReport` (status `FAILED`, with
`failure()`) rather than throwing them. Always check `report.committed()`. Invalid arguments and guarantees that cannot
be met (such as writing over an existing file) are thrown as exceptions before any input is read. The report also
counts `recordsSeen()`, `filtered()`, `rejected()` and `emitted()`.

## Nested groups and derived values

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#groups -->
```java
TransformPlan nested = Transform.records("/o:orders/o:order", ns)
        .required("id", "@id", FieldType.LONG)
        .group("lines", "o:line", 1, 100, line -> line
                .required("sku", "@sku", FieldType.STRING)
                .required("qty", "@qty", FieldType.INT)
                .required("price", "o:price", FieldType.DECIMAL)
                .field(FieldSpec.of("discount", "o:discount", FieldType.DECIMAL).nillable())
                .derive("total", "@qty * o:price", FieldType.DECIMAL))
        .toJson(JsonOptions.jsonArray());

ByteArrayOutputStream json = new ByteArrayOutputStream();
Pipeline.run(engine, nested, XmlSource.bytes(ORDERS), OutputTarget.stream(json), PipelineOptions.staged());
```

```json
[{"id":1,"lines":[{"sku":"A-1","qty":2,"price":9.50,"discount":null,"total":19.00},{"sku":"B-7","qty":1,"price":0.99,"discount":null,"total":0.99}]},{"id":2,"lines":[{"sku":"C-3","qty":3,"price":120.00,"discount":10.00,"total":360.00}]}]
```

- `group(name, path, min, max, body)` collects repeated child structures; the cardinality is checked.
- `derive(name, expression, type)` computes a value with exact decimal arithmetic (`+`, `-`, `*`, `round`,
  `divide`). `constant(name, value)` adds a fixed value.
- `FieldSpec.of(name, path, type)` gives full control: `required()`, `many(max)`, `nillable()`,
  `missing(MissingPolicy.OMIT)`, `defaultValue(lexical)`, `concatText()`, `join(separator)`, `first()`.
- `JsonOptions.ndjson()` writes one object per line, `JsonOptions.jsonArray()` one array;
  `withNonFiniteAsString()` writes `NaN` and infinities of `DOUBLE` fields as strings.

## CSV

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#csv -->
```java
TransformPlan csv = Transform.records("/o:orders/o:order", ns)
        .required("id", "@id", FieldType.LONG)
        .group("lines", "o:line", 1, 100, line -> line
                .required("sku", "@sku", FieldType.STRING)
                .required("price", "o:price", FieldType.DECIMAL))
        .explode("lines")                                          // one CSV row per line item
        .toCsv(CsvOptions.rfc4180());

ByteArrayOutputStream rows = new ByteArrayOutputStream();
Pipeline.run(engine, csv, XmlSource.bytes(ORDERS), OutputTarget.stream(rows), PipelineOptions.staged());
```

```text
id,sku,price
1,A-1,9.50
1,B-7,0.99
2,C-3,120.00
```

`CsvOptions.rfc4180()` writes a header and CRLF line ends; `withDelimiter`, `withLineSeparator`, `withoutHeader` and
`withFormulaNeutralization` (opt-in protection for spreadsheet formulas) adjust it. CSV has no nesting, so:

- a group must be flattened with `explode(groupName)` (one row per item);
- a repeated field needs `join(separator)`, or `first()` together with `lossy()` on the transform;
- a missing value is an empty unquoted field and an empty string is `""`.

## XML records

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#xml -->
```java
TransformPlan asXml = Transform.records("/o:orders/o:order", ns)
        .required("id", "@id", FieldType.LONG)
        .required("customer", "o:customer", FieldType.STRING)
        .toXml(XmlRecordOptions.of("customers", "customer"));

ByteArrayOutputStream xmlOut = new ByteArrayOutputStream();
Pipeline.run(engine, asXml, XmlSource.bytes(ORDERS), OutputTarget.stream(xmlOut), PipelineOptions.staged());
```

```xml
<?xml version="1.0" encoding="UTF-8"?><customers><customer><id>1</id><customer>Ada</customer></customer><customer><id>2</id><customer>Grace</customer></customer></customers>
```

`XmlRecordOptions.of(rootName, recordName)` names the output elements; the record constructor
`new XmlRecordOptions(rootName, recordName, namespaceUri, prefix)` puts them in a namespace.

## Rewrite a document

A rewrite copies the document in order and applies rules to matching elements and attributes:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#rewrite -->
```java
TransformPlan rewrite = Transform.rewrite(ns)
        .rename("/o:orders/o:order", "o:purchase")
        .remove("//o:discount")
        .removeAttribute("/o:orders/o:order", "currency")
        .compile();

ByteArrayOutputStream rewritten = new ByteArrayOutputStream();
Pipeline.run(engine, rewrite, XmlSource.bytes(ORDERS), OutputTarget.stream(rewritten), PipelineOptions.staged());
```

The output keeps the original whitespace, namespace declarations and content; the `o:order` elements become
`o:purchase`, the `o:discount` elements and the `currency` attributes are gone.

| Rule | Effect |
|---|---|
| `rename(path, qname)`, `remove(path)` | Rename or drop matching elements (with their content). |
| `renameAttribute(path, attribute, qname)`, `removeAttribute(path, attribute)` | Rename or drop an attribute of matching elements. |
| `filterRecords(path, predicate)` | Keep only matching elements for which the predicate is true. Only attribute predicates are allowed; a predicate on child values is `TRANSFORM_UNSUPPORTED` (use a record transform). |
| `dropComments()`, `dropProcessingInstructions()` | Remove comments or processing instructions. |

Everything else is copied: text including whitespace and mixed content, CDATA sections as CDATA, comments, processing
instructions and namespace declarations.

## Output rules

| Topic | Rule |
|---|---|
| Field order | Declaration order; a duplicate name is rejected when the plan is built (`TRANSFORM_INVALID`). |
| Decimals | Exact, written with `BigDecimal.toPlainString()`, scale kept (`9.50` stays `9.50`). |
| Integers, booleans, dates | Plain digits; `true`/`false`; ISO-8601. |
| JSON strings | `"` and `\` escaped, control characters escaped, U+2028 and U+2029 escaped. |
| `DOUBLE` NaN or infinity | `TRANSFORM_VALUE`, unless `JsonOptions.withNonFiniteAsString()`. |
| Missing optional field | `null` in JSON (`MissingPolicy.NULL`, the default), key omitted (`OMIT`), or the `defaultValue`. |
| `xsi:nil="true"` | `null` for `nillable()` fields, otherwise `TRANSFORM_NIL`. |
| Several values for a single-valued field | `TRANSFORM_CARDINALITY`; declare `many(n)`. |
| Element children inside a value | `TRANSFORM_MIXED_CONTENT`, unless `concatText()` (the subtree's text in document order). |
| Contract checks | Required fields, cardinality, nil and mixed content are checked for every record, filtered or not. |

## Publication modes and output targets

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#staged-file -->
```java
Path dir = Files.createTempDirectory("xmlith-transformations");
Path target = dir.resolve("orders.ndjson");
TransformReport first = Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.path(target), PipelineOptions.staged());

byte[] truncated = "<o:orders xmlns:o='urn:example:orders'><o:order id='3'><o:customer>X</o:customer></o:order>"
        .getBytes(StandardCharsets.UTF_8);
Path other = dir.resolve("broken.ndjson");
TransformReport failed = Pipeline.run(engine, plan, XmlSource.bytes(truncated), OutputTarget.path(other), PipelineOptions.staged());
boolean nothingPublished = Files.notExists(other);                // STAGED: all or nothing

XmlErrorCode exists;
try {
    Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.path(target), PipelineOptions.staged());
    exists = null;
} catch (XmlException e) {
    exists = e.code();                                            // OUTPUT_EXISTS, thrown before any input is read
}
TransformReport replaced = Pipeline.run(engine, plan, XmlSource.bytes(ORDERS), OutputTarget.path(target).replaceExisting(),
        PipelineOptions.staged());
```

| Target | `PipelineOptions.staged()` | `PipelineOptions.provisional()` |
|---|---|---|
| `OutputTarget.path(file)` | Written to a staging file beside the target and moved into place atomically after complete success; on failure the target is untouched. An existing file is refused with `OUTPUT_EXISTS` unless `replaceExisting()`. If an atomic move is not available, the run fails with `OUTPUT_ATOMIC_UNAVAILABLE` rather than writing in place. | Written directly; incomplete if the run fails. |
| `OutputTarget.stream(out)` | Held in bounded memory (`withMaxStagedBytes`) or a staging directory (`withStagingDirectory`); nothing reaches `out` before the commit. | Written directly. |
| `OutputTarget.sink(recordSink)` | Requires a `TransactionalSink` (prepare, commit, rollback). | Records are delivered as they are produced. |

With `staged()`, nothing is committed after malformed XML (including trailing content or a truncated document), an
encoding or limit error, a validation failure under `failFast()` or `collect(n)`, a conversion or contract error under
`OnError.FAIL`, or any write, staging or commit failure. Provisional output is only final when the report says
`COMMITTED`.

## Handle bad records

By default (`OnError.FAIL`) the first record that breaks the output contract ends the run with a located error.
`OnError.REJECT_RECORD` excludes such records, counts them and keeps the first error:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#on-error -->
```java
byte[] mixed = """
        <o:orders xmlns:o="urn:example:orders">
          <o:order id="1"><o:customer>Ada</o:customer></o:order>
          <o:order id="two"><o:customer>Grace</o:customer></o:order>
        </o:orders>
        """.getBytes(StandardCharsets.UTF_8);
TransformPlan lenient = Transform.records("/o:orders/o:order", ns)
        .onError(OnError.REJECT_RECORD)                                // count and skip records that fail conversion
        .required("id", "@id", FieldType.LONG)
        .required("customer", "o:customer", FieldType.STRING)
        .toNdjson();
ByteArrayOutputStream kept = new ByteArrayOutputStream();
TransformReport partial = Pipeline.run(engine, lenient, XmlSource.bytes(mixed), OutputTarget.stream(kept), PipelineOptions.staged());
long rejected = partial.rejected();                                // 1
XmlErrorCode firstRejection = partial.firstRejection().code();
```

Only `{"id":1,"customer":"Ada"}` is written; `firstRejection` is `TRANSFORM_CONVERSION` (`"two"` is not a `LONG`).

## Validate while transforming

Native XSD validation runs in the same pass, on every record including filtered ones:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/TransformationsExample.java#validate -->
```java
RecordSchema schema = RecordSchema.compile(SchemaSource.bytes("""
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:example:orders"
                   xmlns="urn:example:orders" elementFormDefault="qualified">
          <xs:element name="order">
            <xs:complexType>
              <xs:sequence><xs:element name="customer" type="xs:string"/></xs:sequence>
              <xs:attribute name="id" type="xs:long" use="required"/>
            </xs:complexType>
          </xs:element>
        </xs:schema>
        """.getBytes(StandardCharsets.UTF_8), "order.xsd"));
TransformPlan simple = Transform.records("/o:orders/o:order", ns)
        .required("customer", "o:customer", FieldType.STRING)
        .toNdjson();
ByteArrayOutputStream valid = new ByteArrayOutputStream();
TransformReport validated = Pipeline.run(engine, simple, XmlSource.bytes(mixed), OutputTarget.stream(valid),
        PipelineOptions.staged().validate(schema, ValidationOptions.quarantine(10)));
```

`validated.validation()` is the `ValidationReport`. With `quarantine(n)` the run commits with invalid records excluded
(`VALID_WITH_REJECTS`), so only `{"customer":"Ada"}` is written. With `failFast()` or `collect(n)`, any invalid record
prevents a staged commit. Full XSD validation with the JDK provider runs as a separate pre-pass with
`PipelineOptions.validateDocument(documentValidator)`; it requires `staged()` and a source that can be read twice
(bytes, a buffer or a file). See [XSD validation](xsd-validation.md).

## Other pipeline options

| `PipelineOptions` method | Purpose |
|---|---|
| `withBindings(Bindings)` | Values for `$variables` declared with `RecordTransform.variables(...)`. |
| `withMaxOutputBytes(long)`, `withMaxStagedBytes(long)`, `withStagingDirectory(Path)` | Output and staging bounds. |
| `parallel(ParallelOptions)` | Record-parallel execution; see [Parallel execution](parallel-execution.md). |
| `withControl(RunControl)` | Cooperative cancellation from another thread. |

All options are listed in the [configuration reference](../reference/configuration.md#pipelineoptions).

## Related pages

- [Queries and structural indexing](queries.md): the path and expression language.
- [Parallel execution](parallel-execution.md), [checkpoint and recovery](checkpoint-recovery.md),
  [typed batches](typed-batches.md).
- [Error codes](../reference/error-codes.md)
