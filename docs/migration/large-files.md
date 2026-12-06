---
title: Large files
parent: Migration guides
nav_order: 7
---

# Migrating hand-written large-file processing
{: .no_toc }

Hand-written code for large feeds usually combines a `GZIPInputStream`, a streaming parser loop and a writer that
appends to the output file as it goes. If the job fails half-way, a truncated output file is left behind, and nothing
bounds how much a compressed input may expand. Xmlith replaces that with one call.

1. TOC
{:toc}

## After

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/LargeFilesExample.java#after -->
```java
XmlEngine engine = XmlEngine.secure();
TransformPlan plan = Transform.records("/feed/r", Namespaces.none())
        .required("id", "@id", FieldType.LONG)
        .field("v", "v", FieldType.STRING)
        .toNdjson();
Path output = dir.resolve("feed.ndjson");
TransformReport report = Pipeline.run(engine, plan,
        XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()), // bounded size and expansion ratio
        OutputTarget.path(output),                                          // staged beside the target
        PipelineOptions.staged());                                          // published once, after success
if (!report.committed()) {
    throw report.failure();                                                 // output.ndjson does not exist
}
```

- **Bounded decompression.** `XmlSource.gzip(source, GzipLimits)` bounds the compressed size, the decompressed size and
  the expansion ratio; a corrupt stream fails with `COMPRESSED_INPUT_INVALID`, an exceeded bound with
  `COMPRESSED_INPUT_LIMIT`.
- **Constant memory.** Records are parsed, converted and written one at a time; memory does not grow with the file.
- **Published once.** With `PipelineOptions.staged()` and `OutputTarget.path`, the output is written to a private
  staging file beside the target and published atomically only after the whole document parsed and converted
  successfully. A failure leaves no output file.
- **Never replaced by accident.** An existing output file is refused before any input is read:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/LargeFilesExample.java#no-clobber -->
```java
try {
    Pipeline.run(engine, plan, XmlSource.gzip(XmlSource.path(feed), GzipLimits.secureDefaults()),
            OutputTarget.path(output), PipelineOptions.staged());
} catch (XmlException e) {
    // e.code() == XmlErrorCode.OUTPUT_EXISTS: refused before any input is read;
    // OutputTarget.path(output).replaceExisting() opts in to an atomic replacement
}
```

## Limits for large feeds

The secure defaults are sized for untrusted documents. For trusted large feeds, start from the `largeFeed()` profile
and override individual limits as needed:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/LargeFilesExample.java#limits -->
```java
XmlEngine largeFeeds = XmlEngine.builder()
        .limits(XmlLimits.largeFeed())   // much larger input, output and working-memory bounds
        .build();
```

See [Resource limits](../operations/resource-limits.md) and the [configuration reference](../reference/configuration.md).

## When one pass is not enough

- **Restartable jobs.** If redoing a long load after a failure is too expensive, use checkpointed batches; see
  [Restartable jobs](restartable-jobs.md).
- **Very large documents and many cores.** Parallel record execution can use several workers on one document; see
  [Thread-per-stream parsing](async-and-parallel.md).
- **Typed destinations.** Arrow, Parquet and database tables: see [Typed outputs](typed-outputs.md).

From the command line, `xmlith transform` and `xmlith convert` run the same pipeline with gzip detection and
no-clobber STAGED output; see the [CLI reference](../reference/cli.md).
