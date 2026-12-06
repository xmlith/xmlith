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

import java.io.InputStream;
import java.io.Reader;
import java.util.Map;
import java.util.Objects;
import javax.xml.stream.EventFilter;
import javax.xml.stream.StreamFilter;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLReporter;
import javax.xml.stream.XMLResolver;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.util.StreamReaderDelegate;
import javax.xml.stream.util.XMLEventAllocator;
import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamSource;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Opt-in {@link XMLInputFactory} backed by the native kernel. Instantiate explicitly
 * ({@code new XmlEngineInputFactory()}); it is <em>not</em> registered as a service provider, so it
 * never replaces the JDK's or another provider's factory globally.
 *
 * <p>Profile: SECURE_XML10 - namespace-aware, non-validating, no DTD (a DOCTYPE is an error), no
 * external entities, predefined entities only. Supported properties are listed in
 * {@code docs/interop/stax.md}; setting an unsupported property or an unsupported value
 * throws {@link IllegalArgumentException}. {@link XMLEventReader}s wrap the stream reader of the
 * same source form; an {@link XMLEventAllocator} is not supported. Note: the static lookup methods
 * inherited from {@link XMLInputFactory} ({@code newInstance()}, {@code newFactory()},
 * {@code newDefaultFactory()}) return the JDK's or a registered provider's factory, not this one.
 */
public final class XmlEngineInputFactory extends XMLInputFactory {
    /** Engine-specific property: the {@link XmlLimits} to use (default {@link XmlLimits#secureDefaults()}). */
    public static final String LIMITS = "io.github.xmlith.limits";

    private boolean coalescing;
    private XmlLimits limits = XmlLimits.secureDefaults();
    private XmlEngine engine = XmlEngine.secure();


    private static final Map<String, Object> FIXED = Map.of(
            IS_NAMESPACE_AWARE, Boolean.TRUE,
            IS_VALIDATING, Boolean.FALSE,
            IS_REPLACING_ENTITY_REFERENCES, Boolean.TRUE,
            IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE,
            SUPPORT_DTD, Boolean.FALSE);

    @Override
    public void setProperty(String name, Object value) {
        Objects.requireNonNull(name, "name");
        if (FIXED.containsKey(name)) {
            if (!FIXED.get(name).equals(value)) {
                throw new IllegalArgumentException("property " + name + " supports only " + FIXED.get(name)
                        + " (secure profile: namespace-aware, non-validating, no DTD, no external entities)");
            }
            return;
        }
        switch (name) {
            case IS_COALESCING -> coalescing = (Boolean) value;
            case RESOLVER -> resolver = (XMLResolver) value; // stored, never invoked
            case REPORTER -> reporter = (XMLReporter) value; // stored, never invoked
            case LIMITS -> {
                limits = (XmlLimits) Objects.requireNonNull(value);
                engine = XmlEngine.builder().limits(limits).build();
            }
            default -> throw new IllegalArgumentException("unsupported property " + name);
        }
    }

    @Override
    public Object getProperty(String name) {
        if (FIXED.containsKey(name)) {
            return FIXED.get(name);
        }
        return switch (name) {
            case IS_COALESCING -> coalescing;
            case RESOLVER -> resolver;
            case REPORTER -> reporter;
            case LIMITS -> limits;
            default -> throw new IllegalArgumentException("unsupported property " + name);
        };
    }

    @Override
    public boolean isPropertySupported(String name) {
        return FIXED.containsKey(name) || IS_COALESCING.equals(name) || LIMITS.equals(name) || RESOLVER.equals(name) || REPORTER.equals(name);
    }


    private XMLStreamReader reader(XmlSource src, String systemId) throws XMLStreamException {
        try {
            return new XmlEngineStreamReader(engine.open(src), coalescing, systemId, limits.maxTextLength());
        } catch (XmlException e) {
            throw Stax.translate(e);
        }
    }

    /** Bytes; the encoding is detected (BOM/declaration). The stream is not closed by the reader (StAX contract). */
    @Override
    public XMLStreamReader createXMLStreamReader(InputStream stream) throws XMLStreamException {
        return reader(XmlSource.inputStream(Objects.requireNonNull(stream, "stream"), false), null);
    }

    /**
     * Bytes in an explicit encoding ({@link ExplicitEncoding}): the encoding must be supported, decodes the
     * bytes strictly, and must agree with any BOM and declared encoding; {@code maxInputBytes} limits raw bytes.
     */
    @Override
    public XMLStreamReader createXMLStreamReader(InputStream stream, String encoding) throws XMLStreamException {
        Objects.requireNonNull(stream, "stream");
        if (encoding == null) {
            return createXMLStreamReader(stream);
        }
        ExplicitEncoding.Opened o = ExplicitEncoding.open(stream, encoding, limits.maxInputBytes());
        XMLStreamReader r = reader(XmlSource.reader(o.reader(), false), null);
        try {
            ExplicitEncoding.checkDeclared(encoding, o.effective(), r.getCharacterEncodingScheme());
        } catch (XMLStreamException e) {
            r.close();
            throw e;
        }
        return r;
    }

    @Override
    public XMLStreamReader createXMLStreamReader(Reader reader) throws XMLStreamException {
        return reader(XmlSource.reader(Objects.requireNonNull(reader, "reader"), false), null);
    }

    @Override
    public XMLStreamReader createXMLStreamReader(String systemId, InputStream stream) throws XMLStreamException {
        return reader(XmlSource.inputStream(Objects.requireNonNull(stream, "stream"), false), systemId);
    }

    @Override
    public XMLStreamReader createXMLStreamReader(String systemId, Reader reader) throws XMLStreamException {
        return reader(XmlSource.reader(Objects.requireNonNull(reader, "reader"), false), systemId);
    }

    /** {@link StreamSource} with an InputStream or Reader. A source given only by system id is refused (no resource loading). */
    @Override
    public XMLStreamReader createXMLStreamReader(Source source) throws XMLStreamException {
        if (source instanceof StreamSource ss) {
            if (ss.getInputStream() != null) {
                return createXMLStreamReader(ss.getSystemId(), ss.getInputStream());
            }
            if (ss.getReader() != null) {
                return createXMLStreamReader(ss.getSystemId(), ss.getReader());
            }
            throw new XMLStreamException("loading a source by system id is not supported (secure profile): open it yourself");
        }
        throw new UnsupportedOperationException("only StreamSource is supported");
    }

    @Override
    public XMLStreamReader createFilteredReader(XMLStreamReader reader, StreamFilter filter) throws XMLStreamException {
        Objects.requireNonNull(filter, "filter");
        XMLStreamReader r = new StreamReaderDelegate(reader) {
            @Override
            public int next() throws XMLStreamException {
                int e;
                do {
                    e = super.next();
                } while (!filter.accept(this) && super.hasNext());
                return e;
            }

            @Override
            public int nextTag() throws XMLStreamException {
                int e;
                do {
                    e = super.nextTag();
                } while (!filter.accept(this));
                return e;
            }
        };
        while (!filter.accept(r) && r.hasNext()) {
            reader.next();
        }
        return r;
    }

    // Every form is the matching stream reader wrapped: source forms, encoding rules, limits and ownership are the
    // stream reader's. The event reader's close() closes that stream reader (never the caller's input).

    private XMLEventReader events(XMLStreamReader r) throws XMLStreamException {
        try {
            return new XmlEngineEventReader(r, limits.maxTextLength());
        } catch (XMLStreamException | RuntimeException e) {
            r.close();
            throw e;
        }
    }

    @Override
    public XMLEventReader createXMLEventReader(Reader reader) throws XMLStreamException {
        return events(createXMLStreamReader(reader));
    }

    @Override
    public XMLEventReader createXMLEventReader(String systemId, Reader reader) throws XMLStreamException {
        return events(createXMLStreamReader(systemId, reader));
    }

    /**
     * Events over any namespace-aware stream reader (for example a filtered one), starting at its current event. The
     * stream reader must not be used directly afterwards; closing the event reader closes it. Its event kinds must lie
     * in the secure profile (no DTD or entity-reference events). {@code getElementText()} is bounded by this factory's
     * {@code maxTextLength}.
     */
    @Override
    public XMLEventReader createXMLEventReader(XMLStreamReader reader) throws XMLStreamException {
        return new XmlEngineEventReader(Objects.requireNonNull(reader, "reader"), limits.maxTextLength());
    }

    /** {@link StreamSource} with an InputStream or Reader; a source given only by system id is refused (no resource loading). */
    @Override
    public XMLEventReader createXMLEventReader(Source source) throws XMLStreamException {
        return events(createXMLStreamReader(source));
    }

    @Override
    public XMLEventReader createXMLEventReader(InputStream stream) throws XMLStreamException {
        return events(createXMLStreamReader(stream));
    }

    @Override
    public XMLEventReader createXMLEventReader(InputStream stream, String encoding) throws XMLStreamException {
        return events(createXMLStreamReader(stream, encoding));
    }

    @Override
    public XMLEventReader createXMLEventReader(String systemId, InputStream stream) throws XMLStreamException {
        return events(createXMLStreamReader(systemId, stream));
    }

    @Override
    public XMLEventReader createFilteredReader(XMLEventReader reader, EventFilter filter) {
        return new FilteredEventReader(Objects.requireNonNull(reader, "reader"), Objects.requireNonNull(filter, "filter"));
    }


    private static UnsupportedOperationException allocator() {
        return new UnsupportedOperationException("XMLEventAllocator is not supported by this adapter: events are built by the adapter");
    }

    private XMLResolver resolver;
    private XMLReporter reporter;

    @Override
    public XMLResolver getXMLResolver() {
        return resolver;
    }

    /** Accepted for portable hardening code but never invoked: nothing external is ever resolved. */
    @Override
    public void setXMLResolver(XMLResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public XMLReporter getXMLReporter() {
        return reporter;
    }

    /** Accepted but never invoked: the secure profile has no recoverable warnings; every error is fatal. */
    @Override
    public void setXMLReporter(XMLReporter reporter) {
        this.reporter = reporter;
    }

    @Override
    public void setEventAllocator(XMLEventAllocator allocator) {
        throw allocator();
    }

    @Override
    public XMLEventAllocator getEventAllocator() {
        return null;
    }
}
