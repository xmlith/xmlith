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
package io.github.xmlith.binding;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlName;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.binding.spi.BindingReader;
import io.github.xmlith.binding.spi.BindingWriter;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.XmlSession;

/**
 * Binding facade: whole-document read and write, and streaming record binding, over an engine and an
 * explicit {@link CodecRegistry}. Immutable and thread-safe; every call uses its own cursor/writer and state.
 */
public final class XmlBinder {
    private final XmlEngine engine;
    private final CodecRegistry registry;
    private final BindingOptions options;

    private XmlBinder(XmlEngine engine, CodecRegistry registry, BindingOptions options) {
        this.engine = Objects.requireNonNull(engine);
        this.registry = Objects.requireNonNull(registry);
        this.options = Objects.requireNonNull(options);
        if (options.maxDepth() > engine.limits().maxDepth()) {
            throw new IllegalArgumentException("BindingOptions.maxDepth exceeds the engine's maxDepth");
        }
    }

    public static XmlBinder of(XmlEngine engine, CodecRegistry registry) {
        return new XmlBinder(engine, registry, BindingOptions.defaults().withMaxDepth(Math.min(BindingOptions.DEFAULT_MAX_DEPTH,
                engine.limits().maxDepth())));
    }

    public static XmlBinder of(XmlEngine engine, CodecRegistry registry, BindingOptions options) {
        return new XmlBinder(engine, registry, options);
    }

    public CodecRegistry registry() {
        return registry;
    }

    BindingReader reader(XmlCursor c) {
        return new BindingReader(c, options.maxDepth(), options.maxListSize(), engine.limits().maxTextLength());
    }


    /**
     * Reads the document element as {@code type} and validates the rest of the document (epilog) before returning.
     * The document element must be the codec's root element.
     */
    public <T> T read(XmlSource source, Class<T> type) {
        return read(engine.open(source), registry.codec(type));
    }

    /** As {@link #read(XmlSource, Class)} with a session cursor (bounded workspace reuse). */
    public <T> T read(XmlSession session, XmlSource source, Class<T> type) {
        return read(session.open(source), registry.codec(type));
    }

    public <T> T read(byte[] xml, Class<T> type) {
        return read(XmlSource.bytes(xml), type);
    }

    /** Reads the document element with the codec registered for its name (root dispatch). */
    public Object read(XmlSource source) {
        XmlCursor c = engine.open(source);
        BindingReader in = reader(c);
        try {
            in.startDocument();
            XmlCodec<?> codec = registry.codecForRoot(new XmlName(c.namespaceUri(), c.localName(), ""));
            if (codec == null) {
                throw in.error(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, "no codec for document element <" + c.name().qualifiedName() + ">");
            }
            Object v = codec.read(in);
            in.endDocument();
            return v;
        } finally {
            in.close();
        }
    }

    private <T> T read(XmlCursor c, XmlCodec<T> codec) {
        BindingReader in = reader(c);
        try {
            in.startDocument();
            XmlName root = codec.elementName();
            if (root == null) {
                throw new IllegalArgumentException(codec.type().getName() + " has no root element mapping");
            }
            if (!in.isElement(root.namespaceUri(), root.localName())) {
                throw in.error(XmlErrorCode.BIND_UNEXPECTED_ELEMENT, "document element <" + c.name().qualifiedName() + "> {"
                        + c.namespaceUri() + "} is not {" + root.namespaceUri() + "}" + root.localName());
            }
            T v = codec.read(in);
            in.endDocument();
            return v;
        } finally {
            in.close();
        }
    }


    /**
     * Streams every element with the codec's root name whose ancestors are exactly {@code ancestors} (document element
     * first; an ancestor with an empty local name matches any element). Content outside records is validated and
     * skipped; each record is limited by {@code XmlLimits.maxRecordBytes}.
     */
    public <T> RecordStream<T> stream(XmlSource source, Class<T> type, List<XmlName> ancestors) {
        XmlCodec<T> codec = registry.codec(type);
        if (codec.elementName() == null) {
            throw new IllegalArgumentException(type.getName() + " has no root element mapping");
        }
        XmlCursor c = engine.open(source);
        return new RecordStream<>(reader(c), codec, List.copyOf(ancestors));
    }


    /** Writes {@code value} as a complete UTF-8 document (XML declaration, root element). */
    public <T> void write(T value, Class<T> type, OutputStream out) {
        write(value, type, out, XmlWriterOptions.defaults());
    }

    public <T> void write(T value, Class<T> type, OutputStream out, XmlWriterOptions writerOptions) {
        XmlCodec<T> codec = registry.codec(type);
        XmlName root = codec.elementName();
        if (root == null) {
            throw new IllegalArgumentException(type.getName() + " has no root element mapping");
        }
        if (writerOptions.repairNamespaces()) {
            throw new IllegalArgumentException("binding writes with explicit namespace declarations; repair must be off");
        }
        XmlWriter w = engine.newWriter(out, writerOptions, false);
        boolean ok = false;
        try {
            w.writeXmlDeclaration();
            writeElement(value, codec, w, root);
            w.writeEndDocument();
            w.flush();
            ok = true;
        } finally {
            if (ok) {
                w.close();
            } else {
                try {
                    w.close();
                } catch (XmlException suppressed) {
                    // the original failure is reported; the output is incomplete and must be discarded
                }
            }
        }
    }

    public <T> byte[] writeBytes(T value, Class<T> type) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(4096);
        write(value, type, b);
        return b.toByteArray();
    }

    /** Writes {@code value} as one element into an existing writer (caller owns the document structure). */
    public <T> void writeElement(T value, XmlCodec<T> codec, XmlWriter w, XmlName name) {
        if (value == null) {
            throw new XmlException(XmlErrorCode.BIND_INVALID_VALUE, "root value is null", io.github.xmlith.XmlLocation.UNKNOWN);
        }
        codec.write(value, new BindingWriter(w, options.maxDepth(), codec.rootNamespaces()), name.namespaceUri(), name.localName());
    }
}
