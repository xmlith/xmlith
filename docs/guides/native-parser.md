---
title: Native parser
parent: Guides
nav_order: 1
---

# Native parser
{: .no_toc }

The native parser in `xmlith-core` is a pull cursor over XML 1.0 with namespaces. It reads one event at a time with
bounded memory, checks well-formedness on every byte (including content you skip), converts values exactly and rejects
DOCTYPEs by default. It depends only on the JDK.

1. TOC
{:toc}

## When to use it

- You need full control over a stream of events, with constant memory for documents of any size.
- You are building your own processing on top of the engine.

For common tasks there are higher-level APIs on the same parser: [record transforms](transformations.md) for
extracting fields to JSON, CSV or XML, [generated binding](generated-binding.md) for Java objects,
[queries](queries.md) for path selection, and [nonblocking parsing](async-parsing.md) when bytes arrive in chunks.
Existing StAX and SAX code can run on the native parser through the [StAX](../interop/stax.md) and
[SAX](../interop/sax.md) adapters.

## Parse a document

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#cursor -->
```java
XmlEngine engine = XmlEngine.secure();
byte[] xml = """
        <orders xmlns="urn:example:orders">
          <order id="1"><total>9.50</total><placed>2026-12-06</placed></order>
          <order id="2"><total>3.00</total><placed>2026-12-07</placed></order>
        </orders>
        """.getBytes(StandardCharsets.UTF_8);

List<String> totals = new ArrayList<>();
try (XmlCursor cursor = engine.open(XmlSource.bytes(xml))) {
    String id = null;
    for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) {
        if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("order")) {
            id = cursor.attributeValue(cursor.attributeIndex("", "id")).asString();
        } else if (e == XmlEvent.START_ELEMENT && cursor.localName().equals("total")) {
            cursor.next();                                  // the TEXT event inside <total>
            BigDecimal total = cursor.text().asDecimal();   // exact, no binary floating point
            totals.add(id + "=" + total);
        }
    }
}
```

- `XmlEngine` holds configuration only. It is immutable and thread-safe: create it once and share it.
  `XmlEngine.secure()` uses the secure default limits.
- `open` returns an `XmlCursor` for one document. A cursor is used by one thread at a time and is closed with
  try-with-resources. Closing is idempotent.
- The first `next()` returns `START_DOCUMENT`. The document is known to be well-formed only once `next()` has
  returned `END_DOCUMENT`; events before that are provisional, so an error later in the document can still occur.
- After a failure or `close()`, every method other than `close()` throws `IllegalStateException`.

| Event | Data available |
|---|---|
| `START_DOCUMENT` | location |
| `START_ELEMENT` | `name()`, `localName()`, `namespaceUri()`, `prefix()`, attributes, namespace declarations, `depth()` |
| `TEXT` | `text()`: one run of character data, references expanded and line ends normalized |
| `CDATA` | `text()`: the content of one CDATA section |
| `COMMENT` | `text()` |
| `PROCESSING_INSTRUCTION` | `piTarget()`, `text()` |
| `END_ELEMENT` | names, `depth()` |
| `END_DOCUMENT` | location |

An empty element `<a/>` produces `START_ELEMENT` followed by `END_ELEMENT`. Whitespace between elements inside the
document element is reported as `TEXT`; whitespace outside it is not reported. Calling an accessor for an event that
does not carry the data (for example `localName()` on `TEXT`) throws `IllegalStateException`.

## Read typed values

Attribute values and text are `ValueView` objects with exact conversions. Given this input:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#typed-values-input -->
```java
byte[] values = "<v count=' 42 ' flag='1' day='2026-12-06' ratio='INF'>1.0</v>".getBytes(StandardCharsets.UTF_8);
```

and a cursor `c` opened on it with `engine.open(XmlSource.bytes(values))`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#typed-values -->
```java
c.next();                                               // START_DOCUMENT
c.next();                                               // START_ELEMENT <v>
long count = c.attributeValue(c.attributeIndex("", "count")).asLong();          // 42: XML whitespace trimmed
boolean flag = c.attributeValue(c.attributeIndex("", "flag")).asBoolean();      // true
LocalDate day = c.attributeValue(c.attributeIndex("", "day")).asLocalDate();    // 2026-12-06
double ratio = c.attributeValue(c.attributeIndex("", "ratio")).asDouble();      // Infinity
c.next();                                               // TEXT "1.0"
XmlErrorCode notAnInt;
try {
    c.text().asInt();                                   // "1.0" is not an integer: no implicit coercion
    notAnInt = null;
} catch (XmlException e) {
    notAnInt = e.code();                                // INVALID_LEXICAL_VALUE; the cursor stays usable
}
BigDecimal asDecimal = c.text().asDecimal();            // 1.0 (scale 1)
```

| Method | Accepted form |
|---|---|
| `asString()`, `copyUtf8()` | The logical value as an owned copy. |
| `asInt()`, `asLong()` | Optional sign and ASCII digits; no grouping or exponent. Out of range: `NUMERIC_OVERFLOW`. |
| `asBigInteger()` | `xs:integer`, unbounded. |
| `asDecimal()` | `xs:decimal` as an exact `BigDecimal`; the scale is the number of fraction digits written. No exponent, `NaN` or `INF`. |
| `asDouble()`, `asFloat()` | `xs:double` / `xs:float`, including `INF`, `-INF` and `NaN`, correctly rounded. Overflow to infinity or underflow to zero: `NUMERIC_OVERFLOW`. |
| `asBoolean()` | `true`, `false`, `1` or `0` (case-sensitive). |
| `asLocalDate()` | `xs:date` without a time zone, years 0001 to 9999. |
| `asLocalDateTime()` | `xs:dateTime` without a time zone, up to nine fraction digits. |
| `asOffsetDateTime()` | `xs:dateTime` with a required `Z` or `±hh:mm`. |

Leading and trailing XML whitespace is trimmed before conversion; nothing else is coerced. A failed conversion throws
an `XmlException` in category `CONVERSION_ERROR` (`INVALID_LEXICAL_VALUE` or `NUMERIC_OVERFLOW`) and leaves the cursor
usable. Error messages never contain the value.

## Namespaces

Names are resolved while the start tag is read. Compare elements and attributes by namespace URI and local name, not
by prefix:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#namespaces-input -->
```java
byte[] ns = "<p:doc xmlns:p='urn:example:p' xmlns='urn:example:default'><item p:code='A'/></p:doc>"
        .getBytes(StandardCharsets.UTF_8);
```

With a cursor `c` opened on `ns`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#namespaces -->
```java
c.next();
c.next();                                               // <p:doc>
String docUri = c.namespaceUri();                       // urn:example:p
String docPrefix = c.prefix();                          // p
int declarations = c.namespaceDeclarationCount();       // 2 (namespace declarations are not attributes)
int attributes = c.attributeCount();                    // 0
c.next();                                               // <item>
String itemUri = c.namespaceUri();                      // urn:example:default
String code = c.attributeValue(c.attributeIndex("urn:example:p", "code")).asString();   // A
```

`namespaceUri()` and `prefix()` return the empty string for no namespace and no prefix. Namespace declarations are
reported separately (`namespaceDeclarationCount()`, `namespaceDeclarationPrefix(i)`, `namespaceDeclarationUri(i)`)
and are never counted as attributes. `namespaceUriForPrefix(prefix)` resolves a prefix in the current scope.

## Value views are borrowed

A `ValueView` is valid only until the cursor moves. Copy what you keep. With a cursor `c` opened on `<a>first</a>`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#views -->
```java
c.next();
c.next();
c.next();                                               // TEXT "first"
ValueView view = c.text();                              // borrowed: valid until the cursor moves
String kept = view.asString();                          // an owned copy survives the view
c.next();                                               // END_ELEMENT: the view is now stale
boolean stale;
try {
    view.asString();
    stale = false;
} catch (StaleViewException e) {
    stale = true;                                       // never returns data of a later event
}
```

A stale view throws `StaleViewException`; it never returns data from a later event. `text().readUtf8(sink)` delivers
the normalized UTF-8 bytes without copying; the array passed to the sink is valid only during the callback.
`contentEquals(CharSequence)` compares a value without creating a string.

## Skip subtrees

`skipSubtree()`, called on `START_ELEMENT`, consumes the element's content and leaves the cursor on the matching
`END_ELEMENT`. Skipped content is still fully checked for well-formedness and encoding errors.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#skip -->
```java
byte[] doc = "<root><skip><deep><deeper/></deep></skip><keep>yes</keep></root>".getBytes(StandardCharsets.UTF_8);
String keep = null;
try (XmlCursor c = engine.open(XmlSource.bytes(doc))) {
    for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
        if (e == XmlEvent.START_ELEMENT && c.localName().equals("skip")) {
            c.skipSubtree();                                // consumed with full well-formedness checks
        } else if (e == XmlEvent.START_ELEMENT && c.localName().equals("keep")) {
            c.next();
            keep = c.text().asString();
        }
    }
}
```

## Choose a source

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#sources -->
```java
Path dir = Files.createTempDirectory("xmlith-native-parser");
Path file = dir.resolve("orders.xml");
Files.write(file, xml);
Path gz = dir.resolve("orders.xml.gz");
try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(gz))) {
    out.write(xml);
}

int fromPath = countElements(engine, XmlSource.path(file));                     // opened and closed by the cursor
int fromStream = countElements(engine, XmlSource.inputStream(Files.newInputStream(file), true));  // closed with the cursor
int fromGzip = countElements(engine, XmlSource.gzip(XmlSource.path(gz), GzipLimits.secureDefaults()));
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#count-elements -->
```java
static int countElements(XmlEngine engine, XmlSource source) {
    int elements = 0;
    try (XmlCursor c = engine.open(source)) {
        for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
            if (e == XmlEvent.START_ELEMENT) {
                elements++;
            }
        }
    }
    return elements;
}
```

| Factory | Notes |
|---|---|
| `XmlSource.bytes(data)`, `bytes(data, offset, length)` | Borrowed: do not modify the array while the cursor uses it. UTF-8 input is parsed in place. |
| `XmlSource.byteBuffer(buffer)` | Reads the remaining bytes without changing the buffer's position. |
| `XmlSource.path(path)` | Opened and closed by the cursor. |
| `XmlSource.inputStream(in, closeWithCursor)`, `XmlSource.channel(channel, closeWithCursor)` | `closeWithCursor` decides whether closing the cursor closes the stream or channel. |
| `XmlSource.reader(reader, closeWithCursor)` | Character input. Byte offsets in locations are -1 and `maxInputBytes` counts characters. |
| `XmlSource.gzip(compressed, GzipLimits)` | Gzip-compressed bytes, path, stream or channel, decompressed under size and expansion-ratio limits. |

If opening fails, a source the cursor owns is closed exactly once; a borrowed stream or channel is never closed.

Byte sources are detected as UTF-8, UTF-16 (with a byte order mark, or declared UTF-16LE/UTF-16BE), US-ASCII,
ISO-8859-1 to -9, -13, -15 and -16, or windows-1250 to windows-1258. Other encodings, including UTF-32, are rejected
with `UNSUPPORTED_ENCODING`, and a declaration that contradicts the bytes is `ENCODING_MISMATCH`.

## Parse many small documents

An `XmlSession` reuses one bounded parser workspace across documents, with the same semantics and limits as
`XmlEngine.open`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#session -->
```java
List<String> messages = List.of("<m>1</m>", "<m>2</m>", "<m>3</m>");
long sum = 0;
try (XmlSession session = engine.newSession()) {             // not shared; one open cursor at a time
    for (String message : messages) {
        try (XmlCursor c = session.open(XmlSource.bytes(message.getBytes(StandardCharsets.UTF_8)))) {
            c.next();
            c.next();
            c.next();
            sum += c.text().asLong();
        }
    }
}
```

A session is not shared between callers and has at most one open cursor; every document starts from a fully reset state.

## Security and limits

The parser implements a secure XML 1.0 profile. It cannot be relaxed:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#secure -->
```java
XmlErrorCode doctype = parseFailure(engine, "<!DOCTYPE a [<!ENTITY x 'y'>]><a>&x;</a>");   // DOCTYPE_PROHIBITED
XmlErrorCode entity = parseFailure(engine, "<a>&x;</a>");                                // UNDECLARED_ENTITY
XmlErrorCode trailing = parseFailure(engine, "<a/><b/>");                                // MULTIPLE_ROOTS
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#parse-failure -->
```java
static XmlErrorCode parseFailure(XmlEngine engine, String text) {
    try (XmlCursor c = engine.open(XmlSource.bytes(text.getBytes(StandardCharsets.UTF_8)))) {
        while (c.next() != XmlEvent.END_DOCUMENT) {
            // consume
        }
        return null;
    } catch (XmlException e) {
        return e.code();
    }
}
```

- Any DOCTYPE is rejected with `DOCTYPE_PROHIBITED`, so there are no DTDs, external entities or entity expansion.
  Only the five predefined entities and character references are recognized.
- XML 1.1 documents are rejected with `UNSUPPORTED_XML_VERSION`.
- Every resource is bounded: input size, working memory, depth, attributes per element, name length, attribute value
  and text length, distinct names, and output size. Exceeding a limit fails with category `LIMIT_EXCEEDED` and the
  configured value in `XmlException.limit()`.

Limits are set on the engine:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#limits -->
```java
XmlEngine strict = XmlEngine.builder()
        .limits(XmlLimits.secureDefaults().toBuilder().maxDepth(3).build())
        .build();
XmlException failure = null;
try (XmlCursor c = strict.open(XmlSource.bytes("<a><b><c><d/></c></b></a>".getBytes(StandardCharsets.UTF_8)))) {
    while (c.next() != XmlEvent.END_DOCUMENT) {
        // consume
    }
} catch (XmlException e) {
    failure = e;
}
XmlErrorCode code = failure.code();                         // DEPTH_LIMIT
XmlErrorCategory category = failure.category();             // LIMIT_EXCEEDED
long limit = failure.limit();                               // 3, the configured value
long column = failure.location().column();                  // where the limit was crossed
```

`XmlLimits.secureDefaults()` is the default; `XmlLimits.largeFeed()` raises the byte budgets for large inputs while
keeping the syntax limits. Default values and every option are listed in the
[configuration reference](../reference/configuration.md); guidance is in [Resource limits](../operations/resource-limits.md).

## Errors and locations

Every failure is an `XmlException` (unchecked) with:

- `code()`: a stable `XmlErrorCode`, and `category()`: its `XmlErrorCategory`;
- `location()`: byte offset (including any byte order mark), line and column (in code points), each -1 when
  unavailable;
- `limit()`: the configured limit for `LIMIT_EXCEEDED` errors, otherwise -1.

A failure is terminal for the cursor. `cursor.location()` gives the position of the current event while parsing. The
full list of codes is in [Error codes](../reference/error-codes.md).

## Extract records without a loop

`RecordPlan` (also in `xmlith-core`) compiles a record path, typed fields and an optional filter once, and reads
matching records with a `RecordReader`:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/NativeParserExample.java#projection -->
```java
RecordPlan plan = RecordPlan.builder(Namespaces.of("o", "urn:example:orders"))
        .records("/o:orders/o:order")
        .field(Field.of("id", "@id", FieldType.LONG).required())
        .field(Field.of("total", "o:total", FieldType.DECIMAL).required())
        .field(Field.of("placed", "o:placed", FieldType.DATE))
        .filter(Filter.gt("total", new BigDecimal("5.00")))
        .build();

List<String> selected = new ArrayList<>();
try (RecordReader reader = plan.open(engine, XmlSource.bytes(xml))) {
    while (reader.next()) {
        selected.add(reader.record().getLong(0) + " " + reader.record().getDecimal(1) + " " + reader.record().getDate(2));
    }
}
```

Unselected content is skipped with full checking, required fields and cardinality are checked on every record
(including records the filter rejects), and the document is always read to the end. A `RecordPlan` is immutable and
can be shared; each `RecordReader` is used by one caller. To write the records as NDJSON, JSON, CSV or XML with
publication guarantees, use [transformations](transformations.md).

## Thread safety

| Object | Contract |
|---|---|
| `XmlEngine`, `XmlLimits`, `RecordPlan` | Immutable; share freely. |
| `XmlCursor`, `XmlSession`, `RecordReader` | Not shared; used by one thread at a time. |
| `ValueView` | Borrowed until the cursor moves. |

## Related pages

- [Native writer](native-writer.md)
- [Nonblocking parsing](async-parsing.md)
- [Configuration reference](../reference/configuration.md), [Error codes](../reference/error-codes.md),
  [API reference](../reference/api.md)
- [Resource limits](../operations/resource-limits.md), [Security](../operations/security.md) and
  [Thread safety](../operations/thread-safety.md)
