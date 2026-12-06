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
package io.github.xmlith.jaxb;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBElement;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import jakarta.xml.bind.Unmarshaller;
import jakarta.xml.bind.ValidationEvent;
import jakarta.xml.bind.ValidationEventLocator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.stax.XmlEngineInputFactory;
import io.github.xmlith.stax.XmlEngineOutputFactory;

/**
 * Explicit Jakarta XML Binding 4 (JAXB RI) route. The caller chooses it in code with a
 * {@link JAXBContext} it created; there is no discovery and no fallback to the native generated codecs (or from them):
 * the native codecs ({@code io.github.xmlith.binding.XmlBinder}) remain the primary fast path for the declared annotation
 * subset, this bridge runs the full RI on any model the RI accepts.
 * <ul>
 * <li><b>Reading</b>: the document is parsed by the native secure kernel (SECURE_XML10: no DTD, no external entities,
 * {@link XmlLimits}) and handed to the RI's {@code Unmarshaller} as an {@link XMLStreamReader}; the RI never parses
 * input itself, so XXE and DTD attacks are excluded by construction.</li>
 * <li><b>Writing</b>: the RI's {@code Marshaller} writes through the native stream writer (well-formedness and escaping
 * by the native writer). Caller streams are never closed.</li>
 * <li><b>Errors</b>: native parse/limit errors keep their {@link XmlErrorCode}; RI rejections become
 * {@code BIND_INVALID_VALUE} with the event location only - RI messages are not passed through because they may quote
 * document values. {@link #strict()} turns every RI validation event (unknown element/attribute,
 * conversion error) into a failure; by default the RI's own lenient semantics apply.</li>
 * <li><b>Memory</b>: the object graph and RI internals are outside Xmlith's native budget (materialized provider execution);
 * only the input is bounded by the native limits.</li>
 * </ul>
 * Thread-safe (a JAXBContext is thread-safe; unmarshallers and marshallers are created per call).
 */
public final class JaxbRiBridge {
    private final JAXBContext context;
    private final XmlLimits limits;
    private final boolean strict;

    private JaxbRiBridge(JAXBContext context, XmlLimits limits, boolean strict) {
        this.context = Objects.requireNonNull(context, "context");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.strict = strict;
    }

    /** The RI route over {@code context} with the native secure defaults and the RI's own (lenient) event handling. */
    public static JaxbRiBridge of(JAXBContext context) {
        return new JaxbRiBridge(context, XmlLimits.secureDefaults(), false);
    }

    public JaxbRiBridge withLimits(XmlLimits l) {
        return new JaxbRiBridge(context, l, strict);
    }

    /** Every RI validation event (unknown content, conversion errors) fails the call. */
    public JaxbRiBridge strict() {
        return new JaxbRiBridge(context, limits, true);
    }

    public JAXBContext context() {
        return context;
    }

    /** Provider facts for reports and {@code explain}: name, implementation, version, execution class. */
    public String describe() {
        Package p = context.getClass().getPackage();
        String version = p == null ? null : p.getImplementationVersion();
        return "JAXB RI (" + context.getClass().getName() + (version == null ? "" : " " + version) + "); materialized provider "
                + "execution over native secure parsing; strict=" + strict;
    }

    public <T> T read(byte[] xml, Class<T> type) {
        return read(new ByteArrayInputStream(xml), type);
    }

    public <T> T read(Path file, Class<T> type) {
        try (InputStream in = Files.newInputStream(file)) {
            return read(in, type);
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read " + file + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    /** Unmarshals the document element as {@code type} (declared type; the root name is not checked, as in the RI). */
    public <T> T read(InputStream in, Class<T> type) {
        Objects.requireNonNull(type, "type");
        return unmarshal(in, (u, r) -> u.unmarshal(r, type).getValue());
    }

    /** Unmarshals a document whose root element is mapped by {@code @XmlRootElement} (a {@code JAXBElement} is unwrapped). */
    public Object read(InputStream in) {
        return unmarshal(in, (u, r) -> {
            Object o = u.unmarshal(r);
            return o instanceof JAXBElement<?> e ? e.getValue() : o;
        });
    }

    /**
     * Marshals {@code value} (a root element or a {@code JAXBElement}) as UTF-8 through the native writer, bounded by
     * {@link XmlLimits#maxOutputBytes()} of {@link #withLimits}; {@code out} stays open. A failure to flush or finish the
     * writer after a successful marshal is reported, never swallowed.
     */
    public void write(Object value, OutputStream out) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(out, "out");
        XMLStreamWriter w = null;
        boolean closed = false;
        try {
            Marshaller m = context.createMarshaller();
            m.setProperty(Marshaller.JAXB_ENCODING, "UTF-8");
            if (strict) {
                m.setEventHandler(JaxbRiBridge::fail);
            }
            XmlEngineOutputFactory f = new XmlEngineOutputFactory();
            f.setProperty(XmlEngineOutputFactory.LIMITS, limits);
            w = f.createXMLStreamWriter(out, "UTF-8");
            m.marshal(value, w);
            w.flush();
            closed = true;
            w.close(); // releases writer state and reports a finishing failure; the caller's stream stays open (StAX contract)
        } catch (JAXBException e) {
            throw translate(e, "marshal", null);
        } catch (XMLStreamException e) {
            throw kernel(e, "marshal");
        } finally {
            if (w != null && !closed) {
                try {
                    w.close(); // failure path: release state only
                } catch (XMLStreamException | RuntimeException ignored) {
                    // the primary failure is already being reported
                }
            }
        }
    }

    private interface Call<T> {
        T run(Unmarshaller u, XMLStreamReader r) throws JAXBException, XMLStreamException;
    }

    private XMLStreamReader open(InputStream in) throws XMLStreamException {
        XmlEngineInputFactory f = new XmlEngineInputFactory();
        f.setProperty(XmlEngineInputFactory.LIMITS, limits);
        return f.createXMLStreamReader(in);
    }

    /**
     * One document: the RI binds the root element, then the rest of the input is read to the end of the document so that
     * trailing content (a second root, text, malformed markup) is checked by the native parser and fails the call;
     * the reader is closed on every path, the caller's stream never is.
     */
    private <T> T unmarshal(InputStream in, Call<T> call) {
        Objects.requireNonNull(in, "in");
        ValidationEvent[] first = new ValidationEvent[1];
        XMLStreamReader r = null;
        boolean closed = false;
        try {
            Unmarshaller u = context.createUnmarshaller();
            // the RI's default semantics (continue after errors, stop at fatal errors) unless strict; the first event's
            // location is kept for the diagnostic
            u.setEventHandler(e -> {
                if (first[0] == null) {
                    first[0] = e;
                }
                return !strict && e.getSeverity() != ValidationEvent.FATAL_ERROR;
            });
            r = open(in);
            T result = call.run(u, r);
            while (r.hasNext()) {
                r.next(); // trailing comments/PIs/whitespace are allowed; anything else is a native parse error
            }
            closed = true;
            r.close();
            return result;
        } catch (JAXBException e) {
            throw translate(e, "unmarshal", first[0]);
        } catch (XMLStreamException e) {
            throw kernel(e, "unmarshal");
        } finally {
            if (r != null && !closed) {
                try {
                    r.close();
                } catch (XMLStreamException | RuntimeException ignored) {
                    // the primary failure is already being reported
                }
            }
        }
    }

    private static boolean fail(ValidationEvent e) {
        return false; // strict: stop at the first event
    }

    /** The kernel's own error when the cause chain holds one; otherwise an RI rejection reported by location only. */
    static XmlException translate(JAXBException e, String what, ValidationEvent event) {
        XmlException k = kernelCause(e);
        if (k != null) {
            return k;
        }
        XmlLocation at = XmlLocation.UNKNOWN;
        if (e instanceof jakarta.xml.bind.UnmarshalException || e instanceof jakarta.xml.bind.MarshalException) {
            Throwable c = e.getLinkedException() != null ? e.getLinkedException() : e.getCause();
            if (c instanceof XMLStreamException x && x.getLocation() != null) {
                at = new XmlLocation(x.getLocation().getCharacterOffset(), x.getLocation().getLineNumber(), x.getLocation().getColumnNumber());
            }
        }
        ValidationEventLocator l = event == null ? null : event.getLocator();
        if (l != null && l.getLineNumber() > 0) {
            at = new XmlLocation(l.getOffset(), l.getLineNumber(), l.getColumnNumber());
        }
        Throwable root = rootCause(e);
        return new XmlException(XmlErrorCode.BIND_INVALID_VALUE, "JAXB RI rejected the " + (what.equals("marshal") ? "object graph" : "document")
                + " (" + what + "; " + (root == null ? e.getClass().getSimpleName() : root.getClass().getSimpleName()) + "; provider message "
                + "withheld: it may quote document values)", at);
    }

    private static Throwable rootCause(Throwable e) {
        Throwable t = e;
        for (int i = 0; i < 32; i++) {
            Throwable n = next(t);
            if (n == null || n == t) {
                return t == e ? null : t;
            }
            t = n;
        }
        return t;
    }

    /** The next link: JAXB's linked exception, StAX's nested exception (the adapter keeps the kernel error there), or the cause. */
    private static Throwable next(Throwable t) {
        if (t instanceof JAXBException j && j.getLinkedException() != null) {
            return j.getLinkedException();
        }
        if (t instanceof XMLStreamException x && x.getNestedException() != null) {
            return x.getNestedException();
        }
        return t.getCause();
    }

    private static XmlException kernelCause(Throwable e) {
        Throwable t = e;
        for (int i = 0; i < 32 && t != null; i++) {
            if (t instanceof XmlException x) {
                return x;
            }
            Throwable n = next(t);
            if (n == t) {
                break;
            }
            t = n;
        }
        return null;
    }

    private static XmlException kernel(XMLStreamException e, String what) {
        XmlException k = kernelCause(e);
        if (k != null) {
            return k;
        }
        javax.xml.stream.Location l = e.getLocation();
        return new XmlException(XmlErrorCode.BIND_INVALID_VALUE, "StAX error during " + what + " (" + e.getClass().getSimpleName() + ")",
                l == null ? XmlLocation.UNKNOWN : new XmlLocation(l.getCharacterOffset(), l.getLineNumber(), l.getColumnNumber()));
    }
}
