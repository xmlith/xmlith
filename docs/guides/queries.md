---
title: Queries and structural indexing
parent: Guides
nav_order: 5
---

# Queries and structural indexing
{: .no_toc }

`xmlith-query` selects values with PathExpr, Xmlith's own path language. A query is compiled once into a `QueryPlan`
and then either streamed over a document in one forward pass, or run against an `XmlIndex`, an in-memory structural
index that serves any number of queries. PathExpr is not XPath: constructs outside the language are refused at
compile time, never reinterpreted.

1. TOC
{:toc}

## When to use it

- Select element, attribute or text values by path and predicate, in one streaming pass with bounded memory.
- Run many queries against the same document, or queries that need random access, with a structural index.

For standard XPath 1.0 or 3.1 semantics, use the provider bridges described in
[XPath and XSLT providers](../interop/xpath-xslt.md). To turn selected records into JSON, CSV or XML, use
[transformations](transformations.md).

## Stream a query

The examples on this page query this document:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#input -->
```java
static final byte[] XML = """
        <lib:library xmlns:lib="urn:example:library" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <lib:shelf floor="1">
            <lib:book lang="en"><lib:title>XML in practice</lib:title><lib:price>39.90</lib:price></lib:book>
            <lib:book lang="de"><lib:title>XML im Alltag</lib:title><lib:price>24.00</lib:price></lib:book>
          </lib:shelf>
          <lib:shelf floor="2">
            <lib:book lang="en"><lib:title>Streaming data</lib:title><lib:price>18.50</lib:price></lib:book>
            <lib:book lang="en"><lib:title>Unpriced</lib:title><lib:price xsi:nil="true"/></lib:book>
          </lib:shelf>
        </lib:library>
        """.getBytes(StandardCharsets.UTF_8);
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#stream -->
```java
XmlEngine engine = XmlEngine.secure();
Namespaces ns = Namespaces.of("l", "urn:example:library");

QueryPlan english = Query.compile("/l:library/l:shelf/l:book[@lang = 'en']/l:title", ns);
List<String> titles = new ArrayList<>();
QueryReport report = english.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> titles.add(v.asString()));

Strategy strategy = english.strategy();                       // STREAMABLE
long results = report.results();                              // 3
```

`titles` is `[XML in practice, Streaming data, Unpriced]`.

- Prefixes in a query are bound with `Namespaces.of(prefix, uri, ...)`; names match by namespace URI and local name.
  `Namespaces.none()` is for documents without namespaces.
- `stream` parses the whole document, even after the last result, so a malformed document always fails. Subtrees that
  no step or predicate can use are skipped by the parser with full well-formedness checking.
- Results arrive in document order, one `QuerySink.accept` call each. The returned `QueryReport` has the number of
  results, the strategy and memory high-water marks.
- A `QueryPlan` is immutable and thread-safe; compile it once and reuse it. `stream(cursor, bindings, sink)` runs on a
  cursor you opened yourself.

## Predicates and strategies

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#predicates -->
```java
QueryPlan cheap = Query.compile("/l:library/l:shelf/l:book[l:price < 30.00 and startsWith(l:title, 'XML')]/l:title", ns);
List<String> cheapTitles = new ArrayList<>();
cheap.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> cheapTitles.add(v.asString()));

Strategy buffered = cheap.strategy();                         // RECORD_BUFFERED: titles wait for the price
String explain = cheap.explain();                             // human-readable plan, rules and limits
```

`cheapTitles` is `[XML im Alltag]`. The compiler chooses a strategy with deterministic rules:

| Strategy | Runs on | When |
|---|---|---|
| `STREAMABLE` | stream or index | Name steps and attribute-only predicates; nothing has to wait. |
| `RECORD_BUFFERED` | stream or index | A predicate reads child values (or `//` results may nest), so results wait until the predicate is decided. Only those results are held, never the whole record. |
| `INDEX_REQUIRED` | index only | A `//` step after a predicated step: a result can be reached through several predicated ancestors. |

`explain()` prints the plan: steps, predicates and when they are evaluated, the strategy and the rule that chose it,
and the limits that apply. `QueryLimits` bounds compilation and buffering; see the
[configuration reference](../reference/configuration.md#querylimits).

## Variables

Declare variables at compile time and bind them for each run:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#variables -->
```java
QueryPlan underBudget = Query.compile("/l:library/l:shelf/l:book[l:price <= $max]/@lang", ns,
        QueryOptions.defaults().withVariables(Variables.none().decimal("max")));
List<String> langs = new ArrayList<>();
underBudget.stream(engine, XmlSource.bytes(XML), Bindings.none().with("max", new BigDecimal("25.00")),
        v -> langs.add(v.asString()));
```

`langs` is `[de, en]`. `Variables` declares `string`, `decimal` or `bool` variables; `Bindings.with(name, value)`
accepts a `String`, `BigDecimal`, `long` or `boolean`. Missing, extra or mistyped bindings are rejected with
`QUERY_VARIABLE` before any input is read.

## Result values

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#values -->
```java
QueryPlan prices = Query.compile("//l:book/l:price", ns);
List<String> seen = new ArrayList<>();
prices.stream(engine, XmlSource.bytes(XML), Bindings.none(), (QueryValue v) ->
        seen.add(v.isNil() ? "nil" : v.asString()));          // QueryValue is borrowed: copy what you keep
```

`seen` is `[39.90, 24.00, 18.50, nil]`. A `QueryValue` is borrowed: it is valid only during `accept`; copy it with
`asString()` or `copyUtf8()`.

| Accessor | Meaning |
|---|---|
| `kind()` | `ELEMENT`, `ATTRIBUTE` or `TEXT`. |
| `asString()`, `copyUtf8()`, `utf8Array()`/`utf8Offset()`/`utf8Length()` | The normalized value. |
| `isNil()` | The element has `xsi:nil="true"`; its value is empty. |
| `isComplex()` | The element has element children; it has no simple value. |
| `ordinal()` | 0-based position of the result in document order. |

## Build a structural index

An `XmlIndex` parses the document once into compact columns and runs any plan, including `INDEX_REQUIRED` ones:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#index -->
```java
QueryPlan floorOne = Query.compile("/l:library/l:shelf[@floor = '1']//l:title", ns);
Strategy needsIndex = floorOne.strategy();                    // INDEX_REQUIRED

List<String> fromIndex = new ArrayList<>();
List<String> again = new ArrayList<>();
try (XmlIndex index = XmlIndex.build(engine, IndexSource.copyOf(XML))) {
    floorOne.run(index, Bindings.none(), v -> fromIndex.add(v.asString()));
    english.run(index, Bindings.none(), v -> again.add(v.asString()));   // any plan runs on an index, as often as needed
}
```

`fromIndex` is `[XML in practice, XML im Alltag]`. Streaming an `INDEX_REQUIRED` plan is refused:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#requires-index -->
```java
XmlErrorCode streamed;
try {
    floorOne.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> { });
    streamed = null;
} catch (XmlException e) {
    streamed = e.code();                                      // QUERY_REQUIRES_INDEX, before any input is read
}
```

- `IndexSource.copyOf(bytes)` copies the array into the index; `IndexSource.file(path)` reads a regular file once
  (symbolic links are not followed) and fails with `INDEX_SOURCE_CHANGED` if the file changes during the read.
  Character (`Reader`) input cannot be indexed.
- Building reserves every allocation in the index budget first: `IndexOptions` bounds memory, source size, nodes,
  attributes and the value arena. Exceeding it fails with `INDEX_MEMORY_LIMIT`, and a failed build leaves no partial
  index. A malformed document never produces an index.
- An index is thread-safe for concurrent queries once built. `close()` releases it; later use fails with
  `INDEX_CLOSED`.

The index can also be navigated directly from a result:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#navigate -->
```java
List<String> described = new ArrayList<>();
long memory;
try (XmlIndex index = XmlIndex.build(engine, IndexSource.copyOf(XML))) {
    english.run(index, Bindings.none(), v -> {
        int title = index.node(v);                            // index node of an element result
        int book = index.parent(title);
        described.add(index.attribute(book, "", "lang") + ":" + index.value(title));
    });
    memory = index.memory().total();                          // bytes reserved by this index
}
```

`described` is `[en:XML in practice, en:Streaming data, en:Unpriced]`. Navigation methods take node ids: `root()`,
`parent`, `firstChild`, `nextSibling`, `subtreeEnd`, `isElement`, `localName`, `namespaceUri`, `attributeCount`,
`attribute(node, namespaceUri, localName)`, `value` and `location`. A node id from another index fails with
`INDEX_FOREIGN_NODE`.

## Language reference

A query is an absolute path:

- It starts with `/` (child) or `//` (descendant).
- Each step is a qualified name, `p:*` or `*`, followed by any number of predicates `[expr]`.
- The path may end with `/@name` (attribute values) or `/text()` (each text or CDATA node as the parser reports it).

Inside predicates:

| Construct | Notes |
|---|---|
| Relative value paths | `b`, `b/c`, `@k`, `b/@k`, `.`, `text()` |
| `and`, `or`, `not(...)` | Three-valued: a predicate is decided as soon as possible, at the latest at the end tag. |
| `=`, `!=`, `<`, `<=`, `>`, `>=` | Numeric when either side is a decimal, otherwise string order by code point. Over several values, true if any value matches. |
| `+`, `-`, `*`, `round(x, scale, MODE)`, `divide(a, b, scale, MODE)` | Exact decimal arithmetic with an explicit `RoundingMode` name such as `HALF_UP`; no binary floating point. |
| `exists(p)`, `isNull(p)` | `exists` tests presence; `isNull` is true for an `xsi:nil` element. An empty element is the empty string, not null. |
| `startsWith`, `endsWith`, `contains`, `length` | On code points. |
| Literals and variables | `'text'`, `12.50`, `$name` |

Refused at compile time:

| Construct | Code |
|---|---|
| Other axes (`..`, `parent::`, `ancestor::`, `following-sibling::` and so on) | `QUERY_UNSUPPORTED` |
| Positional predicates, `last()`, `position()`, `count()` and other functions | `QUERY_UNSUPPORTED` |
| Path unions, `div`, `mod`, exponent literals such as `1e1`, comments | `QUERY_UNSUPPORTED` |
| `//` inside predicates, nested predicates, absolute paths in predicates | `QUERY_UNSUPPORTED` |
| Attribute wildcards, `//@a`, `//text()` | `QUERY_UNSUPPORTED` |
| A bare path as a predicate, such as `[b]` (write `[exists(b)]`) | `QUERY_INVALID` |
| A relative top-level path | `QUERY_INVALID` |

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#refused -->
```java
XmlErrorCode positional = compileFailure("/l:library/l:shelf/l:book[1]", ns);        // QUERY_UNSUPPORTED
XmlErrorCode parentAxis = compileFailure("/l:library/l:shelf/l:book/..", ns);       // QUERY_UNSUPPORTED
XmlErrorCode barePath = compileFailure("/l:library/l:shelf/l:book[l:price]", ns);   // QUERY_INVALID: use exists(l:price)
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/QueriesExample.java#compile-failure -->
```java
static XmlErrorCode compileFailure(String path, Namespaces ns) {
    try {
        Query.compile(path, ns);
        return null;
    } catch (XmlException e) {
        return e.code();
    }
}
```

By default, a value whose type does not fit a comparison makes the comparison false and is counted in
`QueryReport.typeMismatches()`. `QueryOptions.defaults().strictTypes()` turns such mismatches into
`QUERY_TYPE_ERROR`; `outermostOnly()` selects only the outermost of nested matching elements.

## Related pages

- [Transformations](transformations.md): the same paths and expressions drive record transforms.
- [Native parser](native-parser.md)
- [Configuration reference](../reference/configuration.md) and [Error codes](../reference/error-codes.md)
