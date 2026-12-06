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
package io.github.xmlith.validate.internal;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import javax.xml.validation.ValidatorHandler;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.AttributesImpl;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.validate.ProviderInfo;
import io.github.xmlith.validate.ProviderSelection;
import io.github.xmlith.validate.SchemaDiagnostic;
import io.github.xmlith.validate.SchemaException;
import io.github.xmlith.validate.SchemaLimits;
import io.github.xmlith.validate.SchemaResolver;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationPolicy;
import io.github.xmlith.validate.ValidationReport;

/** Secured JAXP provider: compilation, bridge route and direct route. Immutable after construction. */
public final class ProviderBridge {
    public static final Set<String> JDK_CAPABILITIES = Set.of("XSD_1_0", "FULL_CONTENT_MODELS", "WILDCARDS", "SUBSTITUTION_GROUPS",
            "XSI_TYPE", "DERIVATION", "IDENTITY_CONSTRAINTS", "ID_IDREF", "DEFAULTS_FIXED_NIL", "PATTERN_FACETS", "LIST_UNION",
            "ALL_BUILTIN_TYPES", "IMPORT_INCLUDE_REDEFINE");

    private final Schema schema;
    private final ProviderInfo info;
    private final List<String> documents;

    private ProviderBridge(Schema schema, ProviderInfo info, List<String> documents) {
        this.schema = schema;
        this.info = info;
        this.documents = documents;
    }

    public Schema schema() {
        return schema;
    }

    public ProviderInfo info() {
        return info;
    }

    public List<String> documents() {
        return documents;
    }


    public static ProviderBridge compile(SchemaSource source, SchemaResolver resolver, ProviderSelection provider, SchemaLimits limits) {
        SchemaLoader loader = new SchemaLoader(resolver, limits);
        SchemaLoader.Doc main = loader.loadMain(source);
        SchemaFactory f;
        try {
            f = provider.newFactory();
        } catch (RuntimeException e) {
            throw SchemaLoader.fail(XmlErrorCode.SCHEMA_PROVIDER_ERROR, main.systemId(), "provider cannot be instantiated: "
                    + e.getClass().getSimpleName(), -1);
        }
        Denials denials = new Denials(loader.lsResolver());
        secure(f, denials, main.systemId());
        List<SchemaDiagnostic> diags = new ArrayList<>();
        f.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
                // warnings do not affect validity
            }

            @Override
            public void error(SAXParseException e) {
                record(e);
            }

            @Override
            public void fatalError(SAXParseException e) throws SAXParseException {
                record(e);
                throw e;
            }

            private void record(SAXParseException e) {
                if (diags.size() < 100) {
                    String msg = String.valueOf(e.getMessage());
                    XmlErrorCode code = msg.contains("maxOccur") || msg.contains("MaxOccur") || msg.contains("expansion of a content model") ? XmlErrorCode.SCHEMA_LIMIT
                            : XmlErrorCode.SCHEMA_INVALID;
                    diags.add(new SchemaDiagnostic(code, e.getSystemId() == null ? main.systemId() : e.getSystemId(), e.getLineNumber(),
                            e.getColumnNumber(), "", ErrorSink.clip(msg, 512)));
                }
            }
        });
        Schema s;
        try {
            s = f.newSchema(new StreamSource(new ByteArrayInputStream(main.bytes()), main.systemId()));
        } catch (SchemaException e) {
            throw e;
        } catch (SAXException | RuntimeException e) {
            if (denials.first != null) {
                throw denials.first;
            }
            if (diags.isEmpty()) {
                throw new SchemaException(List.of(new SchemaDiagnostic(XmlErrorCode.SCHEMA_PROVIDER_ERROR, main.systemId(), -1, -1, "",
                        "provider failed: " + e.getClass().getSimpleName() + ": " + ErrorSink.clip(e.getMessage(), 256))), -1, e);
            }
            throw new SchemaException(diags, -1, e);
        }
        if (denials.first != null) {
            throw denials.first; // never accept a schema whose resolution was denied, even if the provider continued
        }
        if (!diags.isEmpty()) {
            throw new SchemaException(diags, -1, null);
        }
        // probe: per-execution objects must accept the same security settings (fail closed at compile time)
        secure(s.newValidator(), main.systemId());
        secure(s.newValidatorHandler(), main.systemId());
        String cls = f.getClass().getName();
        ProviderInfo info = new ProviderInfo(provider.isJdk() ? "JDK built-in XSD 1.0 provider" : "explicit provider " + cls, cls,
                Runtime.version().toString(), "1.0", provider.isJdk(), provider.isJdk() ? JDK_CAPABILITIES : Set.of());
        List<String> docs = new ArrayList<>();
        for (SchemaLoader.Doc d : loader.documents()) {
            docs.add(d.systemId());
        }
        return new ProviderBridge(s, info, List.copyOf(docs));
    }

    /** Records the first denial even if the provider swallows the resolver's exception. */
    static final class Denials implements LSResourceResolver {
        final LSResourceResolver delegate;
        SchemaException first;

        Denials(LSResourceResolver delegate) {
            this.delegate = delegate;
        }

        @Override
        public org.w3c.dom.ls.LSInput resolveResource(String type, String ns, String publicId, String systemId, String baseURI) {
            try {
                return delegate.resolveResource(type, ns, publicId, systemId, baseURI);
            } catch (SchemaException e) {
                if (first == null) {
                    first = e;
                }
                throw e;
            }
        }
    }

    private static SchemaException insecure(String doc, String what, Exception e) {
        return new SchemaException(List.of(new SchemaDiagnostic(XmlErrorCode.SCHEMA_PROVIDER_INSECURE, doc, -1, -1, "",
                "provider does not support mandatory security setting " + what)), -1, e);
    }

    private static void secure(SchemaFactory f, LSResourceResolver r, String doc) {
        try {
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            if (!f.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING)) {
                throw insecure(doc, "FEATURE_SECURE_PROCESSING", null);
            }
        } catch (SAXNotRecognizedException | SAXNotSupportedException e) {
            throw insecure(doc, "FEATURE_SECURE_PROCESSING", e);
        }
        prop(f::setProperty, XMLConstants.ACCESS_EXTERNAL_DTD, doc);
        prop(f::setProperty, XMLConstants.ACCESS_EXTERNAL_SCHEMA, doc);
        f.setResourceResolver(r);
    }

    interface Setter {
        void set(String name, Object value) throws SAXNotRecognizedException, SAXNotSupportedException;
    }

    private static void prop(Setter s, String name, String doc) {
        try {
            s.set(name, "");
        } catch (SAXNotRecognizedException | SAXNotSupportedException e) {
            throw insecure(doc, name, e);
        }
    }

    /** Instance-side resolver: never resolves (xsi:schemaLocation hints are not followed). */
    static final LSResourceResolver DENY_INSTANCE = (type, ns, publicId, systemId, baseURI) -> {
        throw new XmlException(XmlErrorCode.SCHEMA_RESOLUTION_DENIED, "instance-side schema resolution denied", XmlLocation.UNKNOWN);
    };

    private static void secure(Validator v, String doc) {
        prop(v::setProperty, XMLConstants.ACCESS_EXTERNAL_DTD, doc);
        prop(v::setProperty, XMLConstants.ACCESS_EXTERNAL_SCHEMA, doc);
        v.setResourceResolver(DENY_INSTANCE);
    }

    private static void secure(ValidatorHandler v, String doc) {
        prop(v::setProperty, XMLConstants.ACCESS_EXTERNAL_DTD, doc);
        prop(v::setProperty, XMLConstants.ACCESS_EXTERNAL_SCHEMA, doc);
        v.setResourceResolver(DENY_INSTANCE);
    }


    /** Thrown through the provider to stop validation when the policy says so. */
    static final class Stop extends SAXException {
        private static final long serialVersionUID = 1L;

        Stop() {
            super("validation stopped by policy");
        }
    }

    static final class Errors implements ErrorHandler {
        final ErrorSink sink;
        final Path path;
        XmlException fatal;

        Errors(ErrorSink sink, Path path) {
            this.sink = sink;
            this.path = path;
        }

        @Override
        public void warning(SAXParseException e) {
            // not a validity judgement
        }

        @Override
        public void error(SAXParseException e) throws SAXException {
            String[] r = ErrorSink.redactProvider(e.getMessage());
            if (!sink.add(ValidationCode.PROVIDER_CONSTRAINT, -1, path == null ? "" : path.text(),
                    new XmlLocation(-1, e.getLineNumber(), e.getColumnNumber()), r[0], r[1])) {
                throw new Stop();
            }
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            String msg = String.valueOf(e.getMessage());
            XmlErrorCode code = msg.contains("disallow-doctype-decl") ? XmlErrorCode.DOCTYPE_PROHIBITED : XmlErrorCode.MALFORMED_MARKUP;
            fatal = new XmlException(code, "provider parser: " + ErrorSink.redactProvider(msg)[1],
                    new XmlLocation(-1, e.getLineNumber(), e.getColumnNumber()));
            throw e;
        }
    }

    /** Element path of the bridge (qualified names by depth). */
    static final class Path {
        String[] names = new String[16];
        int depth;

        void push(String q) {
            if (depth == names.length) {
                names = java.util.Arrays.copyOf(names, depth * 2);
            }
            names[depth++] = q;
        }

        void pop() {
            names[--depth] = null;
        }

        String text() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < depth; i++) {
                b.append('/').append(names[i]);
            }
            return b.toString();
        }
    }

    private ValidationReport report(ErrorSink sink, boolean completed, XmlException failure) {
        return report(sink, completed, failure, -1);
    }

    private ValidationReport report(ErrorSink sink, boolean completed, XmlException failure, long hw) {
        List<io.github.xmlith.validate.ValidationError> errs = sink.errors();
        ValidationReport.Status st;
        ValidationReport.DocumentValidation dv;
        if (failure != null) {
            st = ValidationReport.Status.FAILED;
            dv = ValidationReport.DocumentValidation.INCOMPLETE;
        } else if (!errs.isEmpty() || sink.limitReached()) {
            st = ValidationReport.Status.INVALID;
            dv = ValidationReport.DocumentValidation.INVALID;
        } else if (completed) {
            st = ValidationReport.Status.VALID;
            dv = ValidationReport.DocumentValidation.VALID;
        } else {
            st = ValidationReport.Status.FAILED;
            dv = ValidationReport.DocumentValidation.INCOMPLETE;
        }
        return new ValidationReport(st, dv, completed && failure == null, 0, 0, 0, errs, sink.limitReached(), "document:" + info.factoryClass(),
                failure, hw);
    }

    private static void requireDocumentPolicy(ValidationOptions o) {
        if (o.policy() == ValidationPolicy.RECORD_QUARANTINE) {
            throw new IllegalArgumentException("RECORD_QUARANTINE is not available for document validation");
        }
    }


    /** Engine parser -> per-call ValidatorHandler. */
    public ValidationReport validate(XmlEngine engine, XmlSource source, ValidationOptions options) {
        requireDocumentPolicy(options);
        ErrorSink sink = new ErrorSink(options);
        Path path = new Path();
        Errors eh = new Errors(sink, path);
        ValidatorHandler h = schema.newValidatorHandler();
        secure(h, "instance");
        h.setErrorHandler(eh);
        XmlCursor c = null;
        boolean completed = false;
        try {
            c = engine.open(source);
            new SaxDriver(c, h, path).run();
            completed = true;
        } catch (Stop stop) {
            // policy stop: the report is INVALID
        } catch (XmlException x) {
            return report(sink, false, x);
        } catch (SAXException e) {
            if (eh.fatal != null) {
                return report(sink, false, eh.fatal);
            }
            return report(sink, false, new XmlException(XmlErrorCode.SCHEMA_PROVIDER_ERROR, "provider failed: "
                    + ErrorSink.redactProvider(e.getMessage())[1], XmlLocation.UNKNOWN, -1, e));
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return report(sink, completed, null, c instanceof CursorImpl ci ? ci.managedHighWater() : -1);
    }


    /** Provider-parsed route: JDK SAX parser (DTD disallowed, no external entities) -> per-call Validator. */
    public ValidationReport validateWithProvider(XmlSource source, ValidationOptions options, XmlLimits limits) {
        requireDocumentPolicy(options);
        ErrorSink sink = new ErrorSink(options);
        Errors eh = new Errors(sink, null);
        Validator v = schema.newValidator();
        secure(v, "instance");
        v.setErrorHandler(eh);
        InputSource in;
        try {
            in = input(source, limits.maxInputBytes());
        } catch (IOException e) {
            return report(sink, false, new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot open source", XmlLocation.UNKNOWN, -1, e));
        }
        try {
            v.validate(new SAXSource(secureReader(), in));
            return report(sink, true, null);
        } catch (Stop stop) {
            return report(sink, false, null);
        } catch (SAXException e) {
            if (eh.fatal != null) {
                return report(sink, false, eh.fatal);
            }
            return report(sink, false, new XmlException(XmlErrorCode.SCHEMA_PROVIDER_ERROR, "provider failed: "
                    + ErrorSink.redactProvider(e.getMessage())[1], XmlLocation.UNKNOWN, -1, e));
        } catch (Limited.Exceeded e) {
            return report(sink, false, new XmlException(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", XmlLocation.UNKNOWN,
                    limits.maxInputBytes(), null));
        } catch (IOException e) {
            if (e.getCause() instanceof Limited.Exceeded) {
                return report(sink, false, new XmlException(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", XmlLocation.UNKNOWN,
                        limits.maxInputBytes(), null));
            }
            return report(sink, false, new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "read failed", XmlLocation.UNKNOWN, -1, e));
        } finally {
            close(source, in);
        }
    }

    private static void close(XmlSource source, InputSource in) {
        boolean owned = source instanceof XmlSource.PathSource || (source instanceof XmlSource.Stream s && s.closeWithCursor())
                || (source instanceof XmlSource.Channel ch && ch.closeWithCursor()) || source instanceof XmlSource.Bytes
                || source instanceof XmlSource.Buffer;
        try {
            if (owned && in.getByteStream() != null) {
                in.getByteStream().close();
            }
            if (source instanceof XmlSource.ReaderSource r && r.closeWithCursor()) {
                r.reader().close();
            }
        } catch (IOException ignored) {
            // the validation outcome is already determined
        }
    }

    static XMLReader secureReader() throws SAXException {
        SAXParserFactory pf = SAXParserFactory.newDefaultInstance();
        pf.setNamespaceAware(true);
        pf.setValidating(false);
        pf.setXIncludeAware(false);
        try {
            pf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            pf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            pf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            pf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            pf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            return pf.newSAXParser().getXMLReader();
        } catch (javax.xml.parsers.ParserConfigurationException e) {
            throw new SAXException("secure SAX parser unavailable", e);
        }
    }

    private static InputSource input(XmlSource s, long max) throws IOException {
        InputSource in;
        if (s instanceof XmlSource.Bytes b) {
            in = new InputSource(new Limited(new ByteArrayInputStream(b.data(), b.offset(), b.length()), max));
        } else if (s instanceof XmlSource.Buffer b) {
            java.nio.ByteBuffer d = b.buffer().duplicate();
            byte[] copy = new byte[d.remaining()];
            d.get(copy);
            in = new InputSource(new Limited(new ByteArrayInputStream(copy), max));
        } else if (s instanceof XmlSource.PathSource p) {
            in = new InputSource(new Limited(Files.newInputStream(p.path()), max));
        } else if (s instanceof XmlSource.Stream st) {
            in = new InputSource(new Limited(st.in(), max));
        } else if (s instanceof XmlSource.Channel ch) {
            in = new InputSource(new Limited(Channels.newInputStream(ch.channel()), max));
        } else {
            in = new InputSource(((XmlSource.ReaderSource) s).reader());
        }
        if (s.systemId() != null) {
            in.setSystemId("instance:/" + s.systemId());
        }
        return in;
    }

    /** Byte-bounded input for the direct route. */
    static final class Limited extends FilterInputStream {
        static final class Exceeded extends RuntimeException {
            private static final long serialVersionUID = 1L;
        }

        private final long max;
        private long n;

        Limited(InputStream in, long max) {
            super(in);
            this.max = max;
        }

        private void count(long k) {
            if (k > 0 && (n += k) > max) {
                throw new Exceeded();
            }
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            count(b < 0 ? 0 : 1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int k = super.read(b, off, len);
            count(k);
            return k;
        }
    }


    /** Feeds one engine cursor to a ValidatorHandler (namespaces, attributes, text order, locator). */
    static final class SaxDriver implements Locator {
        private final XmlCursor c;
        private final ValidatorHandler h;
        private final Path path;
        private final CursorImpl ci;
        private final Reservation mem;
        private final AttributesImpl atts = new AttributesImpl();
        private char[] chars = new char[512];
        private byte[] bytes;
        private int byteLen;
        private int[] declCounts = new int[16];
        private String[] prefixes = new String[16];
        private int prefixTop;

        SaxDriver(XmlCursor c, ValidatorHandler h, Path path) {
            this.c = c;
            this.h = h;
            this.path = path;
            this.ci = c instanceof CursorImpl x ? x : null;
            this.mem = Reservation.attach(c, true);
            mem.reserve(512 * 2 + 256, XmlLocation.UNKNOWN);
        }

        void run() throws SAXException {
            h.setDocumentLocator(this);
            for (;;) {
                XmlEvent e = c.next();
                switch (e) {
                    case START_DOCUMENT -> h.startDocument();
                    case START_ELEMENT -> start();
                    case TEXT, CDATA -> text();
                    case PROCESSING_INSTRUCTION -> h.processingInstruction(c.piTarget(), c.text().asString());
                    case END_ELEMENT -> end();
                    case END_DOCUMENT -> {
                        h.endDocument();
                        return;
                    }
                    default -> {
                        // comments are not content
                    }
                }
            }
        }

        private void start() throws SAXException {
            int depth = c.depth();
            if (depth >= declCounts.length) {
                mem.reserve(declCounts.length * 4L, XmlLocation.UNKNOWN);
                declCounts = java.util.Arrays.copyOf(declCounts, declCounts.length * 2);
            }
            int nd = c.namespaceDeclarationCount();
            declCounts[depth] = nd;
            for (int i = 0; i < nd; i++) {
                String p = c.namespaceDeclarationPrefix(i);
                if (prefixTop == prefixes.length) {
                    mem.reserve(prefixes.length * 8L, XmlLocation.UNKNOWN);
                    prefixes = java.util.Arrays.copyOf(prefixes, prefixes.length * 2);
                }
                prefixes[prefixTop++] = p;
                h.startPrefixMapping(p, c.namespaceDeclarationUri(i));
            }
            atts.clear();
            for (int i = 0, n = c.attributeCount(); i < n; i++) {
                String pf = c.attributePrefix(i);
                String local = c.attributeLocalName(i);
                atts.addAttribute(c.attributeNamespaceUri(i), local, pf.isEmpty() ? local : pf + ':' + local, "CDATA",
                        c.attributeValue(i).asString());
            }
            String pf = c.prefix();
            String q = pf.isEmpty() ? c.localName() : pf + ':' + c.localName();
            path.push(q);
            h.startElement(c.namespaceUri(), c.localName(), q, atts);
        }

        private void end() throws SAXException {
            String pf = c.prefix();
            String q = pf.isEmpty() ? c.localName() : pf + ':' + c.localName();
            h.endElement(c.namespaceUri(), c.localName(), q);
            path.pop();
            int nd = declCounts[c.depth()];
            for (int i = 0; i < nd; i++) {
                h.endPrefixMapping(prefixes[--prefixTop]);
            }
        }

        private void text() throws SAXException {
            byte[] b;
            int off;
            int len;
            if (ci != null) {
                b = ci.valueArray(-1);
                off = ci.valueOffset(-1);
                len = ci.valueLength(-1);
            } else {
                byteLen = 0;
                c.text().readUtf8(this::append);
                b = bytes;
                off = 0;
                len = byteLen;
            }
            if (len > chars.length) {
                int cap = Math.max(len, chars.length * 2);
                mem.reserve((cap - chars.length) * 2L, XmlLocation.UNKNOWN);
                chars = new char[cap];
            }
            int n = Utf8.decode(b, off, len, chars);
            h.characters(chars, 0, n);
        }

        private void append(byte[] b, int off, int len) {
            if (bytes == null || byteLen + len > bytes.length) {
                int cap = Math.max(byteLen + len, bytes == null ? 256 : bytes.length * 2);
                mem.reserve(cap - (bytes == null ? 0 : bytes.length), XmlLocation.UNKNOWN);
                bytes = bytes == null ? new byte[cap] : java.util.Arrays.copyOf(bytes, cap);
            }
            System.arraycopy(b, off, bytes, byteLen, len);
            byteLen += len;
        }

        @Override
        public String getPublicId() {
            return null;
        }

        @Override
        public String getSystemId() {
            return null;
        }

        @Override
        public int getLineNumber() {
            long l = c.location().line();
            return l > Integer.MAX_VALUE ? -1 : (int) l;
        }

        @Override
        public int getColumnNumber() {
            long l = c.location().column();
            return l > Integer.MAX_VALUE ? -1 : (int) l;
        }
    }
}
