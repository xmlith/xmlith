---
title: XPath and XSLT providers
parent: Standards interoperability
nav_order: 3
---

# XPath and XSLT providers
{: .no_toc }

Xmlith does **not** implement XPath or XSLT itself. Standard XPath and XSLT run in an established processor (the
JDK's built-in one, or the optional Saxon HE), which Xmlith wraps in an explicit, fail-closed bridge. What Xmlith adds
is the secure, bounded parsing of every input, explicit provider selection, typed parameters, bounded results and
staged, atomic output.

1. TOC
{:toc}

## Native or delegated

| Task | Runs | Module |
|---|---|---|
| Parsing of every document and stylesheet given to a provider | **natively** (secure profile, `XmlLimits`) | `xmlith-jaxp` |
| XPath 1.0 and XSLT 1.0 evaluation | **delegated** to the JDK (XSLTC) | `xmlith-jaxp` |
| XPath 3.1 and XSLT 3.0 evaluation (non-streaming, non-schema-aware) | **delegated** to Saxon HE 12.9 | `xmlith-saxon` (optional) |
| PathExpr queries (Xmlith's own path language, not XPath) | **natively**, streaming or over a bounded index | `xmlith-query` |
| Record extraction and rewriting with the Transform DSL (not XSLT) | **natively**, streaming | `xmlith-transform`, `xmlith-pipeline` |

Provider execution is always **materialized**: the whole document is built as a provider tree (a W3C DOM for the JDK,
a TinyTree for Saxon) and evaluated by the provider. `ProviderCapabilities.execution()` always answers
`MATERIALIZED_PROVIDER`. The bridge is not a native XPath or XSLT engine, not a speed-up of the native engine, not
XSLT 3.0 streaming and not schema-aware processing.

## Choosing a provider

A provider exists only when you create it in code:

| Provider | Create with | XPath | XSLT | Tree |
|---|---|---|---|---|
| JDK (`jdk`) | `JdkProvider.create(ProviderPolicy.secureDefaults())` | 1.0 | 1.0 (XSLTC) | W3C DOM |
| Saxon HE (`saxon-he`) | `SaxonProvider.create(ProviderPolicy.secureDefaults())` | 3.1 (optional 1.0 compatibility mode) | 3.0, non-streaming, non-schema-aware | TinyTree |

The bridge never uses `ServiceLoader` or factory discovery, never registers itself, never falls back from one
provider to another, never calls `System.setProperty`, never reads `jaxp.properties` and never replaces the JDK's
default factories. JDK factories are the JDK's built-ins (`TransformerFactory.newDefaultInstance()`,
`XPathFactory.newDefaultInstance()`), secured afresh for every compilation. A `SaxonProvider` owns one Saxon
`Processor`; any edition other than non-schema-aware HE is rejected.

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#capabilities -->
```java
ProviderCapabilities caps = jdk.capabilities();
// caps.name() == "jdk", caps.xpathVersion() == "1.0", caps.xsltVersion() == "1.0"
// caps.execution() == ProviderCapabilities.MATERIALIZED_PROVIDER (always: never a native path)
```

No fallback means an XSLT 3.0 stylesheet on the JDK provider fails; it is never moved to Saxon:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#no-fallback -->
```java
try {
    jdk.compileStylesheet(XmlSource.bytes(XSLT3)).transform(doc, Params.none(), OutputTarget.stream(out));
} catch (ProviderException e) {
    // e.code() == ProviderErrorCode.XSLT_INVALID: the JDK provider never hands the work to Saxon
}
```

A document belongs to the provider that loaded it; using it with another provider is `DOCUMENT_MISMATCH`.

### Installation

`xmlith-jaxp` (the JDK route) needs only the JDK's `java.xml` module and Xmlith core. `xmlith-saxon` adds
`net.sf.saxon:Saxon-HE:12.9` (MPL-2.0) and `org.xmlresolver:xmlresolver:5.3.3` (Apache-2.0; present as a Saxon
dependency, unused because resolution is denied). Saxon HE is used as the unmodified jar.

## XPath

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

- `XmlProvider.load(XmlSource)` parses with the native secure parser and materializes the provider tree.
  `load(org.w3c.dom.Node)` accepts your own DOM after screening it and copying it, so later changes to your DOM are
  invisible. It must be namespace-aware, a Document or Element, free of DocumentType, Entity, EntityReference and
  Notation nodes, and within the policy's depth, node and character bounds. `JdkProvider.toDom(XmlSource)` returns a
  new DOM for your own use.
- `compileXPath(expression, XPathOptions)` returns a reusable, thread-safe `CompiledXPath`.
  `XPathOptions.builder()` declares namespace bindings, typed variables (`ParamType.STRING`, `NUMBER`, `INTEGER`,
  `BOOLEAN`) and, for Saxon, `xpath10Compatibility(true)`.
- Evaluate with `evaluateBoolean`, `evaluateNumber`, `evaluateString` or `evaluateNodes` (owned `NodeValue` objects:
  kind, namespace, local name, value), passing `Params` with the variable values.
- On the JDK, XPath 1.0 has one number type: `NUMBER` and `INTEGER` both arrive as a double. Saxon sees `xs:string`,
  `xs:double`, `xs:integer` and `xs:boolean`.

## XSLT

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#xslt -->
```java
CompiledStylesheet stylesheet = jdk.compileStylesheet(XmlSource.bytes(XSLT1)); // immutable, thread-safe
ByteArrayOutputStream out = new ByteArrayOutputStream();
stylesheet.transform(doc, Params.none().with("currency", "USD"), OutputTarget.stream(out)); // "1;3;"

Path file = dir.resolve("usd.txt");
TransformResult result = stylesheet.transform(doc, Params.none().with("currency", "USD"),
        OutputTarget.file(file));   // staged beside the target, published atomically, never replaced
```

- `compileStylesheet(XmlSource)` parses the stylesheet with the native secure parser (bounded by
  `maxStylesheetBytes`) and returns a reusable, thread-safe `CompiledStylesheet`. Each transformation uses a new
  provider transformer.
- `transform(document, params, target)` returns a `TransformResult`: bytes written, the published file, and the
  `xsl:message` texts kept within the policy's bounds. Message text is written by the stylesheet and may quote input
  values; treat it as document data.
- **Output targets** (`io.github.xmlith.jaxp.OutputTarget`):
  - `stream(out)`: output is staged in memory (bounded by `maxOutputBytes`) and copied to your stream only after
    success. The stream is flushed, never closed.
  - `file(path)`: staged in an owner-only file beside the target, synced, and published by an atomic hard link that
    never replaces an existing file (`OUTPUT_EXISTS`). `file(path, true)` publishes by atomic rename and replaces.
    Directories, symbolic links and missing parents are refused. Every failure deletes the staging file.
- The provider never receives a file name or URI.

With Saxon HE:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#saxon -->
```java
XmlProvider saxon = SaxonProvider.create(ProviderPolicy.secureDefaults()); // XPath 3.1, XSLT 3.0 (optional module)
ProviderDocument saxonDoc = saxon.load(XmlSource.bytes(XML));             // documents belong to one provider
ByteArrayOutputStream out3 = new ByteArrayOutputStream();
saxon.compileStylesheet(XmlSource.bytes(XSLT3))
        .transform(saxonDoc, Params.none(), OutputTarget.stream(out3));    // "1=9.50,2=3.00,3=12.25"
```

## Security: denied by default

Every input passes the native secure profile first: there is no DTD, so a DOCTYPE fails with `INPUT_REJECTED` or
`STYLESHEET_REJECTED` (`nativeCode()` is `DOCTYPE_PROHIBITED`). Inside the providers, every way to reach outside the
document is denied:

| Restriction | JDK route | Saxon route |
|---|---|---|
| Extension functions and Java calls | secure processing, extension functions disabled, and the bridge's own deny-all XPath function resolver | external functions disabled; Java namespaces screened |
| External DTDs and entities | none: the native parser has no DTD | none; Saxon's own parser (used only for `parse-xml()` and similar) refuses DOCTYPE |
| `xsl:import`, `xsl:include` | denied, unless approved (below) | denied, unless approved |
| `document()`, `doc()`, `doc-available()` | denied | denied |
| `unparsed-text()`, `json-doc()`, `collection()`, `xsl:source-document`, `fn:transform` | not in XSLT 1.0 | denied |
| Secondary result documents (`xsl:result-document`, `redirect:write`) | refused | refused |
| `system-property()` of Java properties | refused at run time | empty |
| Java classes named by a collation URI | not applicable | refused (`EXTENSION_DENIED`) |

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#denied -->
```java
byte[] reads = ("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
        + "<xsl:template match='/'><xsl:copy-of select=\"document('file:///etc/hosts')\"/></xsl:template>"
        + "</xsl:stylesheet>").getBytes(StandardCharsets.UTF_8);
try {
    jdk.compileStylesheet(XmlSource.bytes(reads)).transform(doc, Params.none(), OutputTarget.stream(out));
} catch (ProviderException e) {
    // e.code() == ProviderErrorCode.RESOLUTION_DENIED; nothing was read or published
}
```

- **Fail closed.** If a factory or processor refuses a mandatory security setting, or reads back a different value,
  the provider fails with `PROVIDER_INSECURE`, already at `create()`.
- **Swallowed denials still fail.** A run that recorded any denial fails with that code, even if the provider swallowed
  the error (for example `doc-available()` returning false), and publishes nothing.
- **Redacted diagnostics.** Quoted provider text, URIs and paths are removed from messages.
- **Approved stylesheet modules.** `ProviderPolicy.builder().stylesheetModules(root)` allows `xsl:import` and
  `xsl:include` of files inside `root` only. The root, every directory a module is read from and every ancestor of the
  root must be owned by the process user or root and not writable by group or others (a sticky directory such as
  `/tmp` is allowed as an ancestor); otherwise the policy is refused (`IllegalArgumentException`) or the resolution
  fails (`RESOLUTION_DENIED`). Module count and size are bounded. No other resource kind can be approved.

## Bounds and resources

| `ProviderPolicy` bound | Default | Applies to |
|---|---|---|
| `inputLimits` | `XmlLimits.secureDefaults()` | native parse of inputs |
| `maxStylesheetBytes` | 1 MiB | native parse of stylesheets |
| `maxNodes` / `maxChars` | 5,000,000 / 64 Mi | the materialized document or stylesheet |
| `maxDomDepth` | 256 | a caller DOM |
| `maxExpressionChars` / `maxExpressionNesting` | 16,384 / 64 | XPath expressions |
| `xpathGroupLimit` / `xpathOperatorLimit` / `xpathTotalOperatorLimit` | 10 / 100 / 10,000 | JDK only |
| `maxOutputBytes` | 64 MiB | serialized output, and in-memory staging for stream targets |
| `maxResultItems` / `maxResultChars` | 100,000 / 16 Mi | XPath results |
| `maxMessages`, `maxMessageChars`, `maxRetainedMessageChars` | 64, 8,192, 65,536 | `xsl:message` texts kept |
| `maxParameters` / `maxParameterChars` | 1,024 / 4 Mi | parameters per evaluation or transformation |

Runaway recursion becomes `EXECUTION_LIMIT` on both providers. Saxon has no operator or group limit.

{: .important }
Provider memory (the DOM or TinyTree, compiled stylesheets, evaluation state) is **outside** Xmlith's native memory
budget and is not hard-limited, and CPU time is not bounded on either provider. The bridge bounds what it controls:
native parse limits, node and character counts before materialization, expression and stylesheet size, output and
result size. Where strict resource isolation is required, use the native PathExpr and Transform DSL, or run the
provider in a separate process.

## Thread safety

Providers, `CompiledXPath` and `CompiledStylesheet` are thread-safe. A JDK provider document (a W3C DOM, which is not
thread-safe even for reads) is evaluated by one thread at a time; concurrent use of one document is serialized. Saxon
documents are immutable.

## The native alternatives

For record-shaped extraction, the native PathExpr language and the Transform DSL stream in one pass with bounded
memory, without building a tree:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/XpathXsltExample.java#native -->
```java
QueryPlan plan = Query.compile("/t:orders/t:order[@currency = 'USD']/t:total", Namespaces.of("t", "urn:example:orders"));
// plan.strategy() == Strategy.STREAMABLE: one forward pass, no tree is built
List<String> totals = new ArrayList<>();
plan.stream(XmlEngine.secure(), XmlSource.bytes(XML), Bindings.none(),
        v -> totals.add(new String(v.utf8Array(), v.utf8Offset(), v.utf8Length(), StandardCharsets.UTF_8)));
// totals == [9.50, 12.25]
```

PathExpr is not XPath: it covers child and descendant paths, attribute and value predicates, and a small set of
functions such as `exists`, `startsWith`, `contains` and `length`, and it refuses anything outside its grammar. Queries the planner cannot stream need a bounded
`XmlIndex`. Axes, positions, general XPath functions and XSLT are available only through the providers.

## Error codes

`ProviderException.code()` returns a stable `ProviderErrorCode`:

| Group | Codes |
|---|---|
| Security | `PROVIDER_INSECURE`, `RESOLUTION_DENIED`, `EXTENSION_DENIED`, `SECONDARY_OUTPUT_DENIED`, `OUTPUT_REJECTED` |
| Publication | `OUTPUT_EXISTS`, `OUTPUT_FAILED` |
| Input | `INPUT_REJECTED`, `STYLESHEET_REJECTED` (with `nativeCode()`), `INPUT_LIMIT`, `STYLESHEET_LIMIT` |
| Limits | `EXPRESSION_LIMIT`, `OUTPUT_LIMIT`, `RESULT_LIMIT`, `EXECUTION_LIMIT` |
| Static and dynamic errors | `XPATH_INVALID`, `XPATH_DYNAMIC`, `XSLT_INVALID`, `XSLT_DYNAMIC` |
| Usage | `PARAMETER_INVALID`, `RESULT_TYPE`, `DOCUMENT_MISMATCH`, `UNSUPPORTED` |

An undeclared variable is `PARAMETER_INVALID` at compile time on Saxon and at evaluation on the JDK.

## Known differences between providers

- `sum()` and comparisons over a value such as `1e3`: XPath 1.0 has no exponent syntax (NaN on the JDK); Saxon's 1.0
  compatibility mode converts it with `xs:double` rules (1000).
- Attribute-node order is implementation-dependent: the JDK DOM orders attributes by name, Saxon keeps document order.
- Without compatibility mode, Saxon applies XPath 3.1 rules, for example to number formatting by `string()` and to
  type errors where XPath 1.0 converts.

## Related pages

- [Migrating from XSLT and Transformer code](../migration/from-xslt.md)
- [Migrating from DOM and XPath](../migration/from-dom-xpath.md)
- [CLI reference](../reference/cli.md) (`xmlith transform --xslt`)
- [Known limitations](../operations/known-limitations.md)
