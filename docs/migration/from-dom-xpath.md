---
title: From DOM and XPath
parent: Migration guides
nav_order: 5
---

# Migrating from DOM and XPath
{: .no_toc }

Code that builds a DOM and evaluates XPath expressions holds the whole document in memory. Xmlith offers two ways
forward: native PathExpr queries, which stream in one pass or run over a bounded index, and the XPath provider bridge
when you need XPath semantics.

1. TOC
{:toc}

## Before

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromDomXpathExample.java#before -->
```java
DocumentBuilderFactory dbf = DocumentBuilderFactory.newDefaultInstance();
dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
Document dom = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(XML));   // the whole tree in memory
NodeList nodes = (NodeList) XPathFactory.newDefaultInstance().newXPath()
        .evaluate("/lib/book/title", dom, XPathConstants.NODESET);
List<String> before = new ArrayList<>();
for (int i = 0; i < nodes.getLength(); i++) {
    before.add(nodes.item(i).getTextContent());
}
```

## Option 1: native PathExpr, streaming

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromDomXpathExample.java#streaming -->
```java
XmlEngine engine = XmlEngine.secure();
QueryPlan plan = Query.compile("/lib/book/title", Namespaces.none()); // PathExpr, not XPath
// plan.strategy() == Strategy.STREAMABLE
List<String> streamed = new ArrayList<>();
plan.stream(engine, XmlSource.bytes(XML), Bindings.none(), v -> streamed.add(text(v)));
```

`Query.compile` plans the query once. `plan.strategy()` tells how it runs: `STREAMABLE` (one forward pass, bounded
state), `RECORD_BUFFERED` (one pass, holding results until a predicate is resolved, bounded by limits) or
`INDEX_REQUIRED` (needs random access). `plan.explain()` gives the reasons.

## Option 2: native PathExpr over an index

To run several queries against one document, or a query that needs random access, build a bounded structural index
once:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromDomXpathExample.java#index -->
```java
List<String> indexed = new ArrayList<>();
try (XmlIndex index = XmlIndex.build(engine, IndexSource.copyOf(XML))) { // bounded structural index
    plan.run(index, Bindings.none(), v -> indexed.add(text(v)));            // run many queries against it
}
```

A built index is safe for concurrent queries. Close it when done.

{: .note }
PathExpr is Xmlith's own path language, not XPath. It covers child and descendant paths, attribute and value
predicates, and a small set of functions; anything outside its grammar is refused. Some results differ from XPath on
purpose; for example each text and CDATA node is reported as parsed, where XPath merges them. See
[Queries](../guides/queries.md).

## Option 3: keep XPath, through a provider

When you need XPath 1.0 or 3.1 semantics (axes, positions, the full function library), use the provider bridge. The
input is parsed by Xmlith's secure parser and then materialized for the JDK or Saxon processor:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#xpath -->
```java
XmlProvider jdk = JdkProvider.create(ProviderPolicy.secureDefaults());   // XPath 1.0, XSLT 1.0
ProviderDocument doc = jdk.load(XmlSource.bytes(XML));                   // native secure parse, then a DOM
CompiledXPath sum = jdk.compileXPath("sum(//t:order[@currency = $c]/t:total)", XPathOptions.builder()
        .namespaces(Namespaces.of("t", "urn:example:orders"))
        .variable("c", ParamType.STRING)
        .build());                                                       // immutable, thread-safe, reusable
double usd = sum.evaluateNumber(doc, Params.none().with("c", "USD"));   // 21.75
```

The provider's tree is outside Xmlith's memory budget, as the DOM was before. Details:
[XPath and XSLT providers](../interop/xpath-xslt.md).

## What changes

| Before | After |
|---|---|
| `DocumentBuilderFactory` with hardening features you must remember | the native secure profile: no DTD, no external entities, bounded input |
| the whole document in memory, for every query | streaming in one pass, or a bounded index reused for many queries |
| `XPathExpression` objects that are not thread-safe | immutable, thread-safe `QueryPlan` and `CompiledXPath` |

## Next steps

- [Queries](../guides/queries.md)
- [Migrating from XSLT](from-xslt.md)
