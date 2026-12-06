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
package io.github.xmlith.stax;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import javax.xml.stream.XMLEventWriter;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.Result;
import javax.xml.transform.stream.StreamResult;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.XmlEngine;

/**
 * Opt-in {@link XMLOutputFactory} backed by the native writer; instantiate explicitly (no
 * service registration). Properties: {@link #IS_REPAIRING_NAMESPACES} (default false), {@link #LIMITS} (The {@link XmlLimits} whose {@code maxOutputBytes} bounds every writer, default {@link XmlLimits#secureDefaults()}).
 * Output
 * encodings: UTF-8, UTF-16, UTF-16BE, UTF-16LE. {@link XMLEventWriter}s wrap the stream writer
 * of the same target form. Writers never close the target stream or {@link Writer} (StAX contract).
 */
public final class XmlEngineOutputFactory extends XMLOutputFactory {
    /** Engine-specific property: the {@link XmlLimits} whose {@code maxOutputBytes} bounds the writers. */
    public static final String LIMITS = XmlEngineInputFactory.LIMITS;

    private boolean repairing;
    private XmlLimits limits = XmlLimits.secureDefaults();
    private final XmlEngine engine = XmlEngine.secure();

    @Override
    public void setProperty(String name, Object value) {
        if (IS_REPAIRING_NAMESPACES.equals(name)) {
            repairing = (Boolean) value;
            return;
        }
        if (LIMITS.equals(name)) {
            if (!(value instanceof XmlLimits l)) {
                throw new IllegalArgumentException(LIMITS + " must be an XmlLimits");
            }
            limits = l;
            return;
        }
        throw new IllegalArgumentException("unsupported property " + name);
    }

    @Override
    public Object getProperty(String name) {
        if (IS_REPAIRING_NAMESPACES.equals(name)) {
            return repairing;
        }
        if (LIMITS.equals(name)) {
            return limits;
        }
        throw new IllegalArgumentException("unsupported property " + name);
    }

    @Override
    public boolean isPropertySupported(String name) {
        return IS_REPAIRING_NAMESPACES.equals(name) || LIMITS.equals(name);
    }

    private XmlWriterOptions options(String encoding) throws XMLStreamException {
        try {
            return XmlWriterOptions.defaults().withRepairNamespaces(repairing).withEncoding(encoding)
                    .withMaxOutputBytes(limits.maxOutputBytes());
        } catch (IllegalArgumentException e) {
            throw new XMLStreamException(e.getMessage());
        }
    }

    @Override
    public XMLStreamWriter createXMLStreamWriter(OutputStream stream) throws XMLStreamException {
        return createXMLStreamWriter(stream, "UTF-8");
    }

    @Override
    public XMLStreamWriter createXMLStreamWriter(OutputStream stream, String encoding) throws XMLStreamException {
        Objects.requireNonNull(stream, "stream");
        XmlWriterOptions o = options(encoding == null ? "UTF-8" : encoding.toUpperCase(Locale.ROOT));
        return new XmlEngineStreamWriter(engine.newWriter(stream, o, false), o, repairing);
    }

    /** Characters: the writer's UTF-8 output is decoded strictly into the {@link Writer}. */
    @Override
    public XMLStreamWriter createXMLStreamWriter(Writer w) throws XMLStreamException {
        Objects.requireNonNull(w, "writer");
        XmlWriterOptions o = options("UTF-8");
        return new XmlEngineStreamWriter(engine.newWriter(new CharBridge(w), o, false), o, repairing);
    }

    @Override
    public XMLStreamWriter createXMLStreamWriter(Result result) throws XMLStreamException {
        if (result instanceof StreamResult sr) {
            if (sr.getOutputStream() != null) {
                return createXMLStreamWriter(sr.getOutputStream());
            }
            if (sr.getWriter() != null) {
                return createXMLStreamWriter(sr.getWriter());
            }
            throw new XMLStreamException("writing to a system id is not supported: open the output yourself");
        }
        throw new UnsupportedOperationException("only StreamResult is supported");
    }

    // Each form wraps the stream writer of the same target form (encodings, ownership and well-formedness rules).

    @Override
    public XMLEventWriter createXMLEventWriter(Result result) throws XMLStreamException {
        return new XmlEngineEventWriter(createXMLStreamWriter(result));
    }

    @Override
    public XMLEventWriter createXMLEventWriter(OutputStream stream) throws XMLStreamException {
        return new XmlEngineEventWriter(createXMLStreamWriter(stream));
    }

    @Override
    public XMLEventWriter createXMLEventWriter(OutputStream stream, String encoding) throws XMLStreamException {
        return new XmlEngineEventWriter(createXMLStreamWriter(stream, encoding));
    }

    @Override
    public XMLEventWriter createXMLEventWriter(Writer stream) throws XMLStreamException {
        return new XmlEngineEventWriter(createXMLStreamWriter(stream));
    }

    /** UTF-8 bytes -> chars for a {@link Writer} target (sequences split across writes are handled). */
    static final class CharBridge extends OutputStream {
        private final Writer w;
        private final CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        private final ByteBuffer in = ByteBuffer.allocate(8192);
        private final CharBuffer out = CharBuffer.allocate(8192);

        CharBridge(Writer w) {
            this.w = w;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int n = Math.min(len, in.remaining());
                in.put(b, off, n);
                off += n;
                len -= n;
                in.flip();
                for (;;) {
                    var r = dec.decode(in, out, false);
                    if (r.isError()) {
                        r.throwException();
                    }
                    out.flip();
                    w.write(out.array(), 0, out.limit());
                    out.clear();
                    if (r.isUnderflow()) {
                        break;
                    }
                }
                in.compact();
            }
        }

        @Override
        public void flush() throws IOException {
            w.flush();
        }

        @Override
        public void close() throws IOException {
            flush(); // never closes the caller's Writer
        }
    }
}
