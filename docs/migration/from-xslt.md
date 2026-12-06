---
title: From XSLT and Transformer
parent: Migration guides
nav_order: 6
---

# Migrating from XSLT and `Transformer`
{: .no_toc }

`TransformerFactory.newInstance()` returns whichever implementation discovery finds, and every hardening setting is
the caller's responsibility. With Xmlith you choose the XSLT provider in code and get a fail-closed, bounded bridge;
for record-shaped output, a native record transform can replace the stylesheet entirely.

1. TOC
{:toc}

## Before

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromXsltExample.java#before -->
```java
TransformerFactory tf = TransformerFactory.newInstance();           // whichever factory discovery finds
tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
Transformer t = tf.newTransformer(new StreamSource(new ByteArrayInputStream(XSL)));
t.setParameter("sep", ";");
ByteArrayOutputStream before = new ByteArrayOutputStream();
t.transform(new StreamSource(new ByteArrayInputStream(XML)), new StreamResult(before));
```

## Option 1: an explicit provider

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromXsltExample.java#after -->
```java
// once per application: the provider and the compiled stylesheet are thread-safe
XmlProvider jdk = JdkProvider.create(ProviderPolicy.secureDefaults()); // chosen in code, no discovery
CompiledStylesheet stylesheet = jdk.compileStylesheet(XmlSource.bytes(XSL));
ByteArrayOutputStream after = new ByteArrayOutputStream();
stylesheet.transform(jdk.load(XmlSource.bytes(XML)), Params.none().with("sep", ";"),
        io.github.xmlith.jaxp.OutputTarget.stream(after));            // "1,9.50;2,3.00;"
```

- **Choose the provider in code:** `JdkProvider` (XPath 1.0 and XSLT 1.0, module `xmlith-jaxp`, JDK only) or
  `SaxonProvider` (XPath 3.1 and XSLT 3.0, non-streaming, optional module `xmlith-saxon` with Saxon HE). There is no
  discovery, no global factory and no fallback: an XSLT 3.0 stylesheet on the JDK provider fails with `XSLT_INVALID`.
- **Inputs** (document and stylesheet) are parsed by Xmlith's secure parser and then materialized for the provider.
- **Compile once.** Providers and compiled stylesheets are thread-safe; parameters are typed (`Params.with`).
- **Output** goes to `OutputTarget.stream` (staged in memory, copied after success) or `OutputTarget.file` (staged
  beside the target and published atomically; never replaces an existing file unless requested).
- **External access is denied:** `document()`, imports and includes (unless you approve a trusted module directory),
  `unparsed-text`, extension functions and secondary result documents fail with codes such as `RESOLUTION_DENIED` and
  `EXTENSION_DENIED`.
- Provider memory is outside Xmlith's budget, as before.

Details: [XPath and XSLT providers](../interop/xpath-xslt.md). From the command line:
`xmlith transform --xslt stylesheet.xsl --provider jdk` (see the [CLI reference](../reference/cli.md)).

## Option 2: a native record transform

Many stylesheets only extract records into text, CSV or JSON. A native record transform does that in one streaming pass
with bounded memory and STAGED publication:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/FromXsltExample.java#native -->
```java
ByteArrayOutputStream csv = new ByteArrayOutputStream();
Pipeline.run(XmlEngine.secure(), Transform.records("/orders/order", Namespaces.none())
                .required("id", "@id", FieldType.LONG)
                .field("total", "total", FieldType.DECIMAL)
                .toCsv(CsvOptions.rfc4180()),
        XmlSource.bytes(XML), OutputTarget.stream(csv), PipelineOptions.staged()); // streaming, constant memory
```

The Transform DSL is not XSLT: it selects records and typed fields, filters and derives values, and rewrites documents,
but it has no templates. See [Transformations](../guides/transformations.md).

## Next steps

- [XPath and XSLT providers](../interop/xpath-xslt.md)
- [Migrating from DOM and XPath](from-dom-xpath.md)
