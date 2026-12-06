---
title: Thread-per-stream parsing
parent: Migration guides
nav_order: 8
---

# Migrating thread-per-stream parsing
{: .no_toc }

A blocking parser needs a thread for every stream it reads, and code that wants more throughput on one large document
often splits it by hand and manages its own thread pool. Xmlith covers both cases without an application framework:
a non-blocking feeder for streamed input, explicit parallel record execution for large documents, and ordinary
synchronous calls that work on virtual threads.

1. TOC
{:toc}

## Input that arrives in chunks

Instead of blocking a thread on `InputStream.read`, push bytes into an `AsyncXmlFeeder` when they arrive (for example
from a non-blocking channel or a network callback) and pull events when it has them:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#feeder -->
```java
int pos = 0;
int elements = 0;
try (AsyncXmlFeeder feeder = ENGINE.openAsync()) {
    boolean done = false;
    while (!done) {
        switch (feeder.poll()) {
            case EVENT -> {
                if (feeder.cursor().event() == XmlEvent.START_ELEMENT) {
                    elements++;
                }
            }
            case NEED_INPUT -> {
                if (pos == xml.length) {
                    feeder.endOfInput();
                } else {                 // bytes arrive in arbitrary chunks, e.g. from a network callback
                    int chunk = Math.min(37, xml.length - pos);
                    pos += feeder.feed(xml, pos, chunk); // copies the accepted bytes
                }
            }
            case END -> done = true;
            case ERROR -> throw feeder.failure();
        }
    }
}
```

The feeder starts no thread and never blocks. The results (events, values, locations, errors) are the same as
parsing the concatenated bytes, however the input is split.

## One large document, several cores

Replace hand-made splitting with explicit parallel record execution. The calling thread parses and cuts records;
Xmlith runs them on exactly the number of workers you ask for and merges the output in document order:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#parallel -->
```java
ByteArrayOutputStream parallelOut = new ByteArrayOutputStream();
TransformReport parallel = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
        OutputTarget.stream(parallelOut),
        PipelineOptions.staged().parallel(ParallelOptions.workers(4)));
if (!parallel.committed()) {
    throw parallel.failure();
}
// parallel.execution() describes the parallel configuration that ran;
// the ordered output is byte-for-byte the sequential output
```

The ordered output is byte-for-byte the sequential output. Queues and in-flight bytes are bounded, failures are
reported in document order, cancellation is cooperative, and every worker is joined before the call returns.

## Many documents at once

Keep the Xmlith calls synchronous and let your application decide how many run at once. Virtual threads work without
any special API:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/ParallelExecutionExample.java#virtual-threads -->
```java
long total = 0;
Semaphore inFlight = new Semaphore(8);            // the application bounds its own concurrency
List<Future<Long>> results = new ArrayList<>();
try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
    for (int i = 0; i < 64; i++) {
        byte[] document = orders(500, i);
        results.add(executor.submit(() -> {
            inFlight.acquire();
            try {                                 // an ordinary, sequential Xmlith call per task
                TransformReport r = Pipeline.run(ENGINE, ORDERS, XmlSource.bytes(document),
                        OutputTarget.stream(new ByteArrayOutputStream()), PipelineOptions.staged());
                if (!r.committed()) {
                    throw r.failure();
                }
                return r.emitted();
            } finally {
                inFlight.release();
            }
        }));
    }
    for (Future<Long> f : results) {
        total += f.get();                         // a task's failure surfaces here
    }
}
```

Share the immutable engine, plans, binders and schemas; give every task its own cursor, session, writer, sink and
`RunControl`.

## What to remove from your code

| Before | After |
|---|---|
| a thread blocked per stream | `AsyncXmlFeeder`, driven by your own I/O callbacks |
| hand-made splitting of a document into chunks for a thread pool | `PipelineOptions.parallel(ParallelOptions.workers(n))` |
| an executor passed into the parsing library | none: Xmlith accepts no executor and creates threads only for an explicit parallel run |
| custom ordering and error collection across threads | ordered merge and first-failure-in-document-order reporting |

The concurrency model, eligibility rules, tuning and sizing advice are in
[Parallel execution](../guides/parallel-execution.md).
