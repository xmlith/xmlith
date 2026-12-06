/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * See the NOTICE file distributed with this work for copyright ownership.
 */
package io.github.xmlith.core;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;
import java.util.function.BiFunction;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.internal.ByteInput;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Encodings;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.core.internal.Sources;
import io.github.xmlith.core.internal.Utf8XmlWriter;

/**
 * Immutable, thread-safe entry point. Holds configuration only; every {@link #open} creates an
 * independent single-threaded cursor with its own buffers, name tables and memory budget.
 *
 * <pre>{@code
 * XmlEngine engine = XmlEngine.builder().limits(XmlLimits.secureDefaults()).build();
 * try (XmlCursor cursor = engine.open(XmlSource.path(path))) {
 *     for (XmlEvent e = cursor.next(); e != XmlEvent.END_DOCUMENT; e = cursor.next()) { ... }
 * }
 * }</pre>
 */
public final class XmlEngine {
    /** Profile implemented by this engine version. */
    public static final String PROFILE = "SECURE_XML10";

    private final XmlLimits limits;

    private XmlEngine(Builder b) {
        this.limits = b.limits;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Engine with secure default limits. */
    public static XmlEngine secure() {
        return builder().build();
    }

    public XmlLimits limits() {
        return limits;
    }

    /**
     * Opens a cursor. Opening a path or channel may perform I/O; failures are reported as
     * {@link XmlErrorCode#SOURCE_IO_ERROR}.
     */
    public XmlCursor open(XmlSource source) {
        return open(source, Parser::new);
    }

    /**
     * Transactional open: the source is acquired, then the parser is initialized; if
     * initialization fails for any reason the acquired input is closed exactly once when it is
     * owned (path, or stream/channel with {@code closeWithCursor}) and left open when borrowed.
     * A close failure during that cleanup is added as suppressed to the primary failure.
     * Package-private seam: tests inject initialization failures through {@code streaming}.
     */
    XmlCursor open(XmlSource source, BiFunction<XmlLimits, ByteInput, Parser> streaming) {
        Objects.requireNonNull(source, "source");
        if (source instanceof XmlSource.Bytes b && !Encodings.detect(b.data(), b.offset(), Math.min(b.length(), Encodings.HEAD)).transcoded()) {
            return new CursorImpl(new Parser(limits, b.data(), b.offset(), b.length())); // UTF-8 fast path, no wrapper
        }
        Sources.Prepared prep = prepare(source, limits);
        if (prep.in() == null) {
            return new CursorImpl(new Parser(limits, prep.data(), prep.off(), prep.len()));
        }
        ByteInput in = prep.in();
        if (!prep.enc().transcoded()) {
            return new CursorImpl(initialize(in, () -> streaming.apply(limits, in)));
        }
        return new CursorImpl(initialize(in, () -> new Parser(limits, in, prep.enc())));
    }

    /**
     * Acquires the source and detects its encoding. If detection fails, an acquired owned
     * input is closed exactly once before the failure propagates.
     */
    static Sources.Prepared prepare(XmlSource source, XmlLimits limits) {
        long max = limits.maxInputBytes();
        try {
            if (source instanceof XmlSource.Bytes b) {
                return Sources.bytes(b.data(), b.offset(), b.length(), max);
            }
            if (source instanceof XmlSource.ReaderSource r) {
                return Sources.reader(r.reader(), r.closeWithCursor(), max);
            }
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot open source: " + e.getClass().getSimpleName(),
                    XmlLocation.UNKNOWN, -1, e);
        }
        ByteInput raw = acquire(source);
        return initialize(raw, () -> {
            try {
                return Sources.stream(raw, max);
            } catch (io.github.xmlith.core.internal.InputFailure f) {
                throw new XmlException(f.code(), f.getMessage(), XmlLocation.UNKNOWN, f.code() == XmlErrorCode.INPUT_SIZE_LIMIT ? max
                        : f.limitValue(), f);
            } catch (IOException e) {
                throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read source: " + e.getClass().getSimpleName(),
                        XmlLocation.UNKNOWN, -1, e);
            }
        });
    }

    /**
     * Rejects an open request: a stream, channel or reader the caller handed over with
     * {@code closeWithCursor} is closed (open failures never leave an owned source open).
     */
    static RuntimeException rejectOwned(XmlSource source, RuntimeException failure) {
        if (source instanceof XmlSource.Gzip g) {
            return rejectOwned(g.compressed(), failure);
        }
        try {
            if (source instanceof XmlSource.Stream st && st.closeWithCursor()) {
                st.in().close();
            } else if (source instanceof XmlSource.Channel ch && ch.closeWithCursor()) {
                ch.channel().close();
            } else if (source instanceof XmlSource.ReaderSource rd && rd.closeWithCursor()) {
                rd.reader().close();
            }
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
        }
        return failure;
    }

    /** Opens the byte input of a streaming source (owned inputs are closed by whoever ends up owning them). */
    static ByteInput acquire(XmlSource source) {
        try {
            return switch (source) {
                case XmlSource.Buffer b -> ByteInput.of(b.buffer());
                case XmlSource.PathSource ps -> ByteInput.of(ps.path());
                case XmlSource.Stream s -> ByteInput.of(s.in(), s.closeWithCursor());
                case XmlSource.Channel c -> ByteInput.of(c.channel(), c.closeWithCursor());
                case XmlSource.Bytes b -> throw new IllegalArgumentException("in-memory source has no byte input");
                case XmlSource.ReaderSource r -> throw new IllegalArgumentException("character source has no byte input");
                case XmlSource.Gzip g -> new io.github.xmlith.core.internal.GzipInput(g.compressed() instanceof XmlSource.Bytes b
                        ? ByteInput.of(java.nio.ByteBuffer.wrap(b.data(), b.offset(), b.length())) : acquire(g.compressed()), g.limits(),
                        g.stats(), Long.MAX_VALUE);
            };
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot open source: " + e.getClass().getSimpleName(),
                    XmlLocation.UNKNOWN, -1, e);
        }
    }

    /**
     * Runs parser initialization for an acquired input; on any failure the input is closed exactly
     * once (a no-op for borrowed inputs) and close failures are suppressed into the primary one.
     */
    static <T> T initialize(ByteInput in, java.util.function.Supplier<T> init) {
        try {
            return init.get();
        } catch (RuntimeException | Error e) {
            try {
                in.close();
            } catch (IOException | RuntimeException c) {
                e.addSuppressed(c);
            }
            throw e;
        }
    }

    /** A nonblocking feeder with this engine's limits. */
    public AsyncXmlFeeder openAsync() {
        return new AsyncXmlFeeder(limits);
    }

    /**
     * Creates an explicit reusable session: single owner, not thread-safe, one open
     * cursor at a time; its parser workspace is reset between documents and bounded in size.
     */
    public XmlSession newSession() {
        return new XmlSession(limits);
    }

    /**
     * Creates a UTF-8 writer. If {@code closeStream} is true, {@link XmlWriter#close()} closes
     * the stream; otherwise it only flushes.
     */
    public XmlWriter newWriter(OutputStream out, XmlWriterOptions options, boolean closeStream) {
        return new Utf8XmlWriter(Objects.requireNonNull(out, "out"), Objects.requireNonNull(options, "options"), closeStream);
    }

    public XmlWriter newWriter(OutputStream out) {
        return newWriter(out, XmlWriterOptions.defaults().withMaxOutputBytes(limits.maxOutputBytes()), false);
    }

    public static final class Builder {
        private XmlLimits limits = XmlLimits.secureDefaults();

        private Builder() {
        }

        public Builder limits(XmlLimits limits) {
            this.limits = Objects.requireNonNull(limits, "limits");
            return this;
        }

        public XmlEngine build() {
            return new XmlEngine(this);
        }
    }
}
