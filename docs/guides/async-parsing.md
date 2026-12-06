---
title: Nonblocking parsing
parent: Guides
nav_order: 7
---

# Nonblocking parsing
{: .no_toc }

`AsyncXmlFeeder` parses XML from bytes that you push in chunks, for example from a network callback or a
nonblocking channel. It never blocks and creates no threads: you feed bytes when it asks for input and poll for
events. Grammar, limits, values, locations and errors are the same as for the
[blocking parser](native-parser.md) over the concatenated bytes, however the input is split.

1. TOC
{:toc}

## When to use it

- Bytes arrive asynchronously (NIO selectors, reactive streams, HTTP client callbacks) and you must not block a
  thread while waiting for the rest of the document.
- You want to start processing before the whole document has arrived, with memory bounded by the largest token rather
  than the document.

When you have an `InputStream`, a file or a byte array, the blocking cursor is simpler.

## Feed and poll

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/AsyncParsingExample.java#feeder -->
```java
XmlEngine engine = XmlEngine.secure();
byte[] xml = "<prices><p sku='A'>9.50</p><p sku='B'>12.00</p><p sku='C'>0.99</p></prices>".getBytes(StandardCharsets.UTF_8);
List<String> prices = new ArrayList<>();
int position = 0;
try (AsyncXmlFeeder feeder = engine.openAsync()) {
    String sku = null;
    boolean done = false;
    while (!done) {
        switch (feeder.poll()) {
            case EVENT -> {
                XmlCursor event = feeder.cursor();                 // accessors of the current event only
                if (event.event() == XmlEvent.START_ELEMENT && event.localName().equals("p")) {
                    sku = event.attributeValue(event.attributeIndex("", "sku")).asString();
                } else if (event.event() == XmlEvent.TEXT && sku != null) {
                    prices.add(sku + "=" + event.text().asDecimal());
                    sku = null;
                }
            }
            case NEED_INPUT -> {
                if (position == xml.length) {
                    feeder.endOfInput();                           // an empty chunk is not the end
                } else {
                    int chunk = Math.min(7, xml.length - position); // any chunking gives the same events
                    position += feeder.feed(xml, position, chunk); // copies the accepted bytes
                }
            }
            case END -> done = true;                               // complete and well-formed
            case ERROR -> throw feeder.failure();
        }
    }
}
```

`prices` is `[A=9.50, B=12.00, C=0.99]`, whatever the chunk size.

`poll()` returns a `Status`:

| Status | Meaning | What to do |
|---|---|---|
| `EVENT` | A new event is current. | Read it through `feeder.cursor()`. |
| `NEED_INPUT` | The fed bytes are not enough to complete the next token. | Call `feed(...)`, or `endOfInput()` when there is no more data, then poll again. |
| `END` | `END_DOCUMENT` was reached: the document is complete and well-formed. | Stop. |
| `ERROR` | A terminal failure. | `feeder.failure()` returns the `XmlException`. |

## Rules

- **Feed only when asked.** `feed` is allowed only while `needsInput()` is true, that is after `poll()` returned
  `NEED_INPUT`; otherwise it throws `IllegalStateException`.
- **Partial acceptance.** `feed` copies the bytes it accepts and returns how many it took, which can be fewer than
  offered. Feed the rest after the next poll. Your buffer can be reused as soon as `feed` returns.
- **End of input is explicit.** An empty chunk is not the end of the document; call `endOfInput()`.
- **Views are short-lived.** `feeder.cursor()` gives the accessors of the current event only; values are valid until
  the next `poll()`. `cursor().next()` is not supported: always advance with `poll()`.
- **Bounded memory.** The feeder buffers at most the larger of its initial window and twice the largest token,
  within the engine's working-memory limit; all other `XmlLimits` apply as usual.
- **One thread at a time.** Do not use a feeder from several threads concurrently. It may be handed between threads if your code provides the
  happens-before ordering (for example through a queue).
- Close the feeder (try-with-resources) to release its workspace; `close()` is idempotent.

## Feed from a ByteBuffer

`feed(ByteBuffer)` consumes bytes from the buffer's position and advances it:

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/AsyncParsingExample.java#bytebuffer -->
```java
ByteBuffer network = ByteBuffer.wrap(xml);                         // stands in for bytes read from a channel
int elements = 0;
try (AsyncXmlFeeder feeder = engine.openAsync()) {
    for (AsyncXmlFeeder.Status s = feeder.poll(); s != AsyncXmlFeeder.Status.END; s = feeder.poll()) {
        if (s == AsyncXmlFeeder.Status.ERROR) {
            throw feeder.failure();
        }
        if (s == AsyncXmlFeeder.Status.NEED_INPUT) {
            if (!network.hasRemaining()) {
                feeder.endOfInput();
            } else {
                ByteBuffer chunk = network.slice(network.position(), Math.min(16, network.remaining()));
                int accepted = feeder.feed(chunk);                 // advances chunk's position
                network.position(network.position() + accepted);
            }
        } else if (feeder.cursor().event() == XmlEvent.START_ELEMENT) {
            elements++;
        }
    }
}
```

With a real channel, read into a buffer, `flip()` it, `feed` it, and `compact()` it before the next read, so that
bytes the feeder did not accept are kept.

## Errors and cancellation

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/AsyncParsingExample.java#errors -->
```java
XmlException malformed = runToFailure(engine, "<a><b></a>".getBytes(StandardCharsets.UTF_8), false);
XmlException cancelled = runToFailure(engine, xml, true);
```

<!-- snippet: xmlith-examples/src/main/java/io/github/xmlith/examples/docs/AsyncParsingExample.java#run-to-failure -->
```java
static XmlException runToFailure(XmlEngine engine, byte[] xml, boolean cancelEarly) {
    try (AsyncXmlFeeder feeder = engine.openAsync()) {
        int position = 0;
        for (;;) {
            switch (feeder.poll()) {
                case EVENT -> {
                    if (cancelEarly) {
                        feeder.cancel();                               // from any code path; never blocks
                    }
                }
                case NEED_INPUT -> {
                    if (position == xml.length) {
                        feeder.endOfInput();
                    } else {
                        position += feeder.feed(xml, position, xml.length - position);
                    }
                }
                case END -> {
                    return null;
                }
                case ERROR -> {
                    return feeder.failure();                           // terminal: every later poll returns ERROR
                }
            }
        }
    }
}
```

- Malformed input makes `poll()` return `ERROR`; `failure()` holds the same error code and location the blocking
  parser reports (`MISMATCHED_END_TAG` here). Every later `poll()` returns `ERROR` again.
- `cancel()` makes the next `poll()` return `ERROR` with code `CANCELLED`. It never blocks.

## Encodings and progress

The encoding is detected from the first bytes, as for the blocking parser (UTF-8, UTF-16 and the supported
single-byte charsets). `fedBytes()` and `bufferedBytes()` report how many bytes were accepted and how many are
currently held.

## Related pages

- [Native parser](native-parser.md): events, typed values and limits.
- [Configuration reference](../reference/configuration.md#sessions-and-nonblocking-input)
- [Error codes](../reference/error-codes.md)
