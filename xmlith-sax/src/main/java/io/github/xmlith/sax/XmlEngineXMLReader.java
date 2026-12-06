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
package io.github.xmlith.sax;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import javax.xml.XMLConstants;
import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.Attributes2Impl;
import org.xml.sax.ext.DeclHandler;
import org.xml.sax.ext.LexicalHandler;
import org.xml.sax.ext.Locator2;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Parser;

/**
 * Opt-in SAX2 {@link XMLReader} backed by the native kernel. Instantiate explicitly
 * ({@code new XmlEngineXMLReader()}); nothing is registered as a service provider and no system property is read or
 * set, so {@code XMLReaderFactory} and the JDK's {@code SAXParserFactory} are never redirected.
 *
 * <p><b>Profile</b> SECURE_XML10: namespace-aware, non-validating; a DOCTYPE is a fatal error, so no DTD, entity or
 * notation callback ever happens and nothing external is resolved. Features and properties are listed in
 * {@code docs/interop/sax.md}: a secure feature accepts only its secure value ({@link SAXNotSupportedException}
 * otherwise), an unknown name is {@link SAXNotRecognizedException}; nothing is silently ignored.
 *
 * <p><b>Callbacks</b>: {@code setDocumentLocator}, {@code startDocument}, {@code declaration} (when the document has an
 * XML declaration), prefix mappings before {@code startElement} and
 * after {@code endElement} in declaration order, {@code Attributes2} (type {@code CDATA}, specified, not declared),
 * character data as whole text runs, {@code processingInstruction}, and with a {@link LexicalHandler} comments and
 * CDATA boundaries (the kernel reports CDATA sections), then {@code endDocument}. Never {@code ignorableWhitespace}
 * (no DTD content models), {@code skippedEntity} or DTD/entity events.
 *
 * <p><b>Errors</b>: malformed input, limits and encoding errors are reported once to
 * {@link ErrorHandler#fatalError} as a {@link SAXParseException} (line, column in code points, public and system id;
 * the native {@link XmlException} as its exception), then that exception is thrown - or the handler's own. No
 * {@code endDocument} follows a fatal error (JDK behaviour). An exception thrown by a callback propagates unchanged and
 * stops the parse; it is never routed to the ErrorHandler. An {@link IOException} from the input propagates unchanged.
 *
 * <p><b>InputSource</b>: a character stream, else a byte stream (encoding detected per XML 1.0 Appendix F; an
 * {@code InputSource} encoding must denote the detected charset, else ENCODING_MISMATCH - it never overrides
 * detection), else the system id, which is opened only if it is an absolute {@code file:} URI without authority, query
 * or fragment (network and other schemes, relative ids and plain paths are refused before any callback). Streams of the
 * InputSource are closed at the end of the parse, as the SAX {@code InputSource} contract describes.
 *
 * <p>Not thread-safe; reusable for sequential parses; {@link #parse} is not reentrant.
 */
public final class XmlEngineXMLReader implements XMLReader {
    /** Engine-specific property: the {@link XmlLimits} to use (default {@link XmlLimits#secureDefaults()}). */
    public static final String LIMITS = "io.github.xmlith.limits";

    private static final String FEATURES = "http://xml.org/sax/features/";
    static final String NAMESPACES = FEATURES + "namespaces";
    static final String NAMESPACE_PREFIXES = FEATURES + "namespace-prefixes";
    static final String XMLNS_URIS = FEATURES + "xmlns-uris";
    static final String IS_STANDALONE = FEATURES + "is-standalone";
    private static final String PROPERTIES = "http://xml.org/sax/properties/";
    static final String LEXICAL_HANDLER = PROPERTIES + "lexical-handler";
    static final String DECLARATION_HANDLER = PROPERTIES + "declaration-handler";
    static final String DOCUMENT_XML_VERSION = PROPERTIES + "document-xml-version";

    /** Features with one supported value: setting it is accepted, any other value is refused. */
    private static final Map<String, Boolean> FIXED = Map.ofEntries(
            Map.entry(NAMESPACES, true),
            Map.entry(FEATURES + "validation", false),
            Map.entry(FEATURES + "external-general-entities", false),
            Map.entry(FEATURES + "external-parameter-entities", false),
            Map.entry("http://apache.org/xml/features/nonvalidating/load-external-dtd", false),
            Map.entry("http://apache.org/xml/features/disallow-doctype-decl", true),
            Map.entry(XMLConstants.FEATURE_SECURE_PROCESSING, true),
            Map.entry(FEATURES + "use-attributes2", true),
            Map.entry(FEATURES + "use-locator2", true),
            Map.entry(FEATURES + "string-interning", false),
            Map.entry(FEATURES + "lexical-handler/parameter-entities", false),
            Map.entry(FEATURES + "unicode-normalization-checking", false),
            Map.entry(FEATURES + "xml-1.1", false));

    private ContentHandler contentHandler;
    private ErrorHandler errorHandler;
    private EntityResolver entityResolver;
    private DTDHandler dtdHandler;
    private LexicalHandler lexicalHandler;
    private DeclHandler declHandler;
    private boolean namespacePrefixes;
    private boolean xmlnsUris;
    private XmlLimits limits = XmlLimits.secureDefaults();
    private XmlEngine engine = XmlEngine.secure();

    // per-parse state
    private boolean parsing;
    private XmlCursor cursor;
    /** Document information copied at START_DOCUMENT (the kernel parser is released when the document ends). */
    private DocInfo doc;
    private SaxLocator locator;
    private final Attributes2Impl attributes = new Attributes2Impl();
    private char[] chars = new char[256];
    /** Prefixes declared per open element (endPrefixMapping), with per-element marks. */
    private String[] declared = new String[16];
    private int declaredTop;
    private int[] marks = new int[16];
    private int depth;


    /** Validates a feature setting (shared with {@link XmlEngineSAXParserFactory}). */
    static void checkFeature(String name, boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
        Objects.requireNonNull(name, "name");
        Boolean fixed = FIXED.get(name);
        if (fixed != null) {
            if (fixed != value) {
                throw new SAXNotSupportedException("feature " + name + " supports only " + fixed
                        + " (secure profile: namespace-aware, non-validating, no DTD, no external entities)");
            }
            return;
        }
        if (name.equals(NAMESPACE_PREFIXES) || name.equals(XMLNS_URIS)) {
            return;
        }
        if (name.equals(IS_STANDALONE)) {
            throw new SAXNotSupportedException("feature " + name + " is read-only");
        }
        throw new SAXNotRecognizedException("feature " + name + " is not recognized");
    }

    @Override
    public boolean getFeature(String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        Objects.requireNonNull(name, "name");
        Boolean fixed = FIXED.get(name);
        if (fixed != null) {
            return fixed;
        }
        return switch (name) {
            case NAMESPACE_PREFIXES -> namespacePrefixes;
            case XMLNS_URIS -> xmlnsUris;
            case IS_STANDALONE -> {
                if (doc == null) {
                    throw new SAXNotSupportedException("feature " + name + " is available only during a parse");
                }
                yield Boolean.TRUE.equals(doc.standalone());
            }
            default -> throw new SAXNotRecognizedException("feature " + name + " is not recognized");
        };
    }

    @Override
    public void setFeature(String name, boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
        checkFeature(name, value);
        if (name.equals(NAMESPACE_PREFIXES) || name.equals(XMLNS_URIS)) {
            if (parsing) {
                throw new SAXNotSupportedException("feature " + name + " cannot change during a parse");
            }
            if (name.equals(NAMESPACE_PREFIXES)) {
                namespacePrefixes = value;
            } else {
                xmlnsUris = value;
            }
        }
    }


    @Override
    public Object getProperty(String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        Objects.requireNonNull(name, "name");
        return switch (name) {
            case LEXICAL_HANDLER -> lexicalHandler;
            case DECLARATION_HANDLER -> declHandler;
            case DOCUMENT_XML_VERSION -> doc == null ? null : doc.versionOrDefault();
            case XMLConstants.ACCESS_EXTERNAL_DTD, XMLConstants.ACCESS_EXTERNAL_SCHEMA -> "";
            case LIMITS -> limits;
            default -> throw new SAXNotRecognizedException("property " + name + " is not recognized");
        };
    }

    @Override
    public void setProperty(String name, Object value) throws SAXNotRecognizedException, SAXNotSupportedException {
        Objects.requireNonNull(name, "name");
        switch (name) {
            case LEXICAL_HANDLER -> {
                if (value != null && !(value instanceof LexicalHandler)) {
                    throw new SAXNotSupportedException("property " + name + " requires an org.xml.sax.ext.LexicalHandler");
                }
                lexicalHandler = (LexicalHandler) value;
            }
            case DECLARATION_HANDLER -> {
                if (value != null && !(value instanceof DeclHandler)) {
                    throw new SAXNotSupportedException("property " + name + " requires an org.xml.sax.ext.DeclHandler");
                }
                declHandler = (DeclHandler) value; // stored, never invoked: a DOCTYPE is rejected before any declaration
            }
            case DOCUMENT_XML_VERSION -> throw new SAXNotSupportedException("property " + name + " is read-only");
            case XMLConstants.ACCESS_EXTERNAL_DTD, XMLConstants.ACCESS_EXTERNAL_SCHEMA -> {
                if (!"".equals(value)) {
                    throw new SAXNotSupportedException("property " + name + " supports only \"\" (no external access)");
                }
            }
            case LIMITS -> {
                if (!(value instanceof XmlLimits l)) {
                    throw new SAXNotSupportedException("property " + name + " requires an io.github.xmlith.XmlLimits");
                }
                if (parsing) {
                    throw new SAXNotSupportedException("property " + name + " cannot change during a parse");
                }
                limits = l;
                engine = XmlEngine.builder().limits(l).build();
            }
            default -> throw new SAXNotRecognizedException("property " + name + " is not recognized");
        }
    }


    /** Accepted but never invoked: nothing external is ever resolved (a DOCTYPE is a fatal error). */
    @Override
    public void setEntityResolver(EntityResolver resolver) {
        this.entityResolver = resolver;
    }

    @Override
    public EntityResolver getEntityResolver() {
        return entityResolver;
    }

    /** Accepted but never invoked: there are no notation or unparsed-entity declarations without a DTD. */
    @Override
    public void setDTDHandler(DTDHandler handler) {
        this.dtdHandler = handler;
    }

    @Override
    public DTDHandler getDTDHandler() {
        return dtdHandler;
    }

    @Override
    public void setContentHandler(ContentHandler handler) {
        this.contentHandler = handler;
    }

    @Override
    public ContentHandler getContentHandler() {
        return contentHandler;
    }

    @Override
    public void setErrorHandler(ErrorHandler handler) {
        this.errorHandler = handler;
    }

    @Override
    public ErrorHandler getErrorHandler() {
        return errorHandler;
    }


    @Override
    public void parse(String systemId) throws IOException, SAXException {
        parse(new InputSource(systemId));
    }

    @Override
    public void parse(InputSource input) throws IOException, SAXException {
        Objects.requireNonNull(input, "input");
        if (parsing) {
            throw new SAXException("parse() is already in progress on this reader (not reentrant)");
        }
        XmlSource source = source(input); // policy refusals happen before any callback
        parsing = true;
        locator = new SaxLocator(input.getPublicId(), input.getSystemId());
        Throwable primary = null;
        try {
            run(input, source);
        } catch (Throwable t) {
            primary = t;
            throw t;
        } finally {
            XmlCursor c = cursor;
            locator.finish(c);
            cursor = null;
            doc = null;
            parsing = false;
            depth = 0;
            declaredTop = 0;
            attributes.clear();
            if (chars.length > 8192) { // do not retain a large text buffer between parses
                chars = new char[256];
            }
            if (c != null) {
                try {
                    c.close(); // closes the InputSource stream (handed over with closeWithCursor)
                } catch (XmlException e) {
                    if (primary != null) {
                        primary.addSuppressed(e);
                    } else {
                        throw closeFailure(e);
                    }
                }
            }
        }
    }

    private static IOException closeFailure(XmlException e) {
        return e.getCause() instanceof IOException io ? io : new IOException(e.getMessage(), e);
    }

    /**
     * The kernel source for an InputSource: character stream, else byte stream, else an absolute {@code file:} URI.
     * Caller streams are handed over to the cursor (closed at the end of the parse).
     */
    private static XmlSource source(InputSource in) throws SAXException {
        if (in.getCharacterStream() != null) {
            return XmlSource.reader(in.getCharacterStream(), true);
        }
        if (in.getByteStream() != null) {
            return XmlSource.inputStream(in.getByteStream(), true);
        }
        String id = in.getSystemId();
        if (id == null) {
            throw new SAXException("the InputSource has no character stream, byte stream or system id");
        }
        return XmlSource.path(fileUri(id));
    }

    /** Fail-closed system id rule: only an absolute {@code file:} URI without authority, query or fragment. */
    static Path fileUri(String id) throws SAXException {
        String refused = "system id refused: only absolute file: URIs without authority, query or fragment are opened"
                + " (secure profile; network and other schemes, relative ids and plain paths are not resolved)";
        URI u;
        try {
            u = new URI(id);
        } catch (URISyntaxException e) {
            throw new SAXException(refused);
        }
        if (!u.isAbsolute() || u.isOpaque() || !"file".equalsIgnoreCase(u.getScheme()) || u.getRawAuthority() != null
                || u.getRawQuery() != null || u.getRawFragment() != null || u.getRawPath() == null || u.getRawPath().isEmpty()) {
            throw new SAXException(refused);
        }
        try {
            return Path.of(u);
        } catch (IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
            throw new SAXException(refused);
        }
    }

    private void run(InputSource input, XmlSource source) throws IOException, SAXException {
        ContentHandler ch = contentHandler;
        if (ch != null) {
            try {
                ch.setDocumentLocator(locator);
            } catch (RuntimeException e) { // not handed over to a cursor yet: close the InputSource stream here
                closeQuietly(input, e);
                throw e;
            }
        }
        try {
            cursor = engine.open(source); // owns the InputSource stream from here (closed with the cursor, or on failure)
            locator.attach(cursor);
            cursor.next(); // START_DOCUMENT: the XML declaration and the encoding are read here
            Parser p = ((CursorImpl) cursor).parser();
            doc = new DocInfo(p.declaredVersion(), p.declaredEncoding(), p.inputEncoding(), p.declaredStandalone());
            // the InputSource encoding concerns byte input only (byte stream or a file: system id)
            locator.document(doc, input.getCharacterStream() == null ? input.getEncoding() : null);
        } catch (XmlException e) {
            rethrowIo(e);
            startDocument();
            throw fatal(e);
        }
        startDocument();
        DocInfo d = doc;
        if (d.version() != null) { // ContentHandler.declaration (Java 14+), after startDocument as the JDK
            ContentHandler h = contentHandler;
            if (h != null) {
                Boolean sa = d.standalone();
                h.declaration(d.version(), d.declaredEncoding(), sa == null ? null : sa ? "yes" : "no");
            }
        }
        String requested = locator.externalEncoding;
        if (requested != null && !sameCharset(requested, d.inputEncoding())) {
            throw fatal(new XmlException(XmlErrorCode.ENCODING_MISMATCH, "the InputSource encoding " + requested
                    + " does not denote the encoding detected from the document (" + d.inputEncoding() + ")",
                    new XmlLocation(0, 1, 1)));
        }
        XmlCursor c = cursor;
        for (;;) {
            XmlEvent ev;
            try {
                ev = c.next();
            } catch (XmlException e) {
                throw fatal(e);
            }
            switch (ev) {
                case START_ELEMENT -> startElement(c);
                case END_ELEMENT -> endElement(c);
                case TEXT -> {
                    ContentHandler h = contentHandler;
                    if (h != null) {
                        int n = text(c.text().asString());
                        if (n > 0) {
                            h.characters(chars, 0, n);
                        }
                    }
                }
                case CDATA -> {
                    LexicalHandler lh = lexicalHandler;
                    if (lh != null) {
                        lh.startCDATA();
                    }
                    ContentHandler h = contentHandler;
                    if (h != null) {
                        int n = text(c.text().asString());
                        if (n > 0) {
                            h.characters(chars, 0, n);
                        }
                    }
                    lh = lexicalHandler;
                    if (lh != null) {
                        lh.endCDATA();
                    }
                }
                case COMMENT -> {
                    LexicalHandler lh = lexicalHandler;
                    if (lh != null) {
                        int n = text(c.text().asString());
                        lh.comment(chars, 0, n);
                    }
                }
                case PROCESSING_INSTRUCTION -> {
                    ContentHandler h = contentHandler;
                    if (h != null) {
                        h.processingInstruction(c.piTarget(), c.text().asString());
                    }
                }
                case END_DOCUMENT -> {
                    ContentHandler h = contentHandler;
                    if (h != null) {
                        h.endDocument();
                    }
                    return;
                }
                default -> throw new IllegalStateException("unexpected kernel event " + ev);
            }
        }
    }

    private static void closeQuietly(InputSource in, RuntimeException primary) {
        try {
            if (in.getCharacterStream() != null) {
                in.getCharacterStream().close();
            } else if (in.getByteStream() != null) {
                in.getByteStream().close();
            }
        } catch (IOException e) {
            primary.addSuppressed(e);
        }
    }

    private void startDocument() throws SAXException {
        ContentHandler h = contentHandler;
        if (h != null) {
            h.startDocument();
        }
    }

    /** Copies {@code s} into the reusable character buffer; returns its length. */
    private int text(String s) {
        int n = s.length();
        if (n > chars.length) {
            chars = new char[Math.max(n, chars.length * 2)];
        }
        s.getChars(0, n, chars, 0);
        return n;
    }

    private static String qname(String prefix, String local) {
        return prefix.isEmpty() ? local : prefix + ":" + local;
    }

    private void startElement(XmlCursor c) throws SAXException {
        if (depth == marks.length) {
            marks = Arrays.copyOf(marks, depth * 2);
        }
        marks[depth++] = declaredTop;
        int nd = c.namespaceDeclarationCount();
        for (int i = 0; i < nd; i++) {
            String p = c.namespaceDeclarationPrefix(i);
            if (declaredTop == declared.length) {
                declared = Arrays.copyOf(declared, declaredTop * 2);
            }
            declared[declaredTop++] = p;
            ContentHandler h = contentHandler;
            if (h != null) {
                h.startPrefixMapping(p, c.namespaceDeclarationUri(i));
            }
        }
        ContentHandler h = contentHandler;
        if (h == null) {
            return;
        }
        Attributes2Impl a = attributes;
        a.clear();
        if (namespacePrefixes) { // the JDK's naming; the declarations come before the other attributes
            for (int i = 0; i < nd; i++) {
                String p = c.namespaceDeclarationPrefix(i);
                String q = p.isEmpty() ? "xmlns" : "xmlns:" + p;
                if (xmlnsUris) { // local name "xmlns" for the default declaration (JDK and Woodstox)
                    a.addAttribute(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, p.isEmpty() ? "xmlns" : p, q, "CDATA",
                            c.namespaceDeclarationUri(i));
                } else {
                    a.addAttribute("", "", q, "CDATA", c.namespaceDeclarationUri(i));
                }
            }
        }
        for (int i = 0, n = c.attributeCount(); i < n; i++) {
            String local = c.attributeLocalName(i);
            a.addAttribute(c.attributeNamespaceUri(i), local, qname(c.attributePrefix(i), local), "CDATA",
                    c.attributeValue(i).asString());
        }
        String local = c.localName();
        h.startElement(c.namespaceUri(), local, qname(c.prefix(), local), a);
    }

    private void endElement(XmlCursor c) throws SAXException {
        String local = c.localName();
        ContentHandler h = contentHandler;
        if (h != null) {
            h.endElement(c.namespaceUri(), local, qname(c.prefix(), local));
        }
        int base = marks[--depth];
        for (int i = base; i < declaredTop; i++) { // declaration order, as the JDK and Woodstox
            h = contentHandler;
            if (h != null) {
                h.endPrefixMapping(declared[i]);
            }
        }
        Arrays.fill(declared, base, declaredTop, null);
        declaredTop = base;
    }

    private static void rethrowIo(XmlException e) throws IOException {
        if (e.category() == XmlErrorCategory.SOURCE_IO && e.getCause() instanceof IOException io) {
            throw io;
        }
    }

    /**
     * Reports a kernel failure: an input {@link IOException} is rethrown unchanged; anything else goes once to
     * {@link ErrorHandler#fatalError} and is returned for the caller to throw (unless the handler threw its own).
     */
    private SAXParseException fatal(XmlException e) throws IOException, SAXException {
        rethrowIo(e);
        XmlLocation l = e.location();
        locator.fail(l);
        SAXParseException x = new SAXParseException(e.getMessage(), locator.publicId, locator.systemId, SaxLocator.toInt(l.line()),
                SaxLocator.toInt(l.column()), e);
        ErrorHandler eh = errorHandler;
        if (eh != null) {
            eh.fatalError(x);
        }
        return x;
    }

    /** True if {@code requested} names the detected charset (UTF-16 also matches UTF-16LE/BE). */
    static boolean sameCharset(String requested, String detected) {
        if (detected == null) {
            return false;
        }
        try {
            Charset r = Charset.forName(requested);
            Charset d = Charset.forName(detected);
            return r.equals(d) || r.name().equals("UTF-16") && (d.name().equals("UTF-16LE") || d.name().equals("UTF-16BE"));
        } catch (IllegalArgumentException e) { // illegal or unsupported charset name
            return false;
        }
    }

    /** The XML declaration and the detected encoding, copied at START_DOCUMENT. */
    record DocInfo(String version, String declaredEncoding, String inputEncoding, Boolean standalone) {
        String versionOrDefault() {
            return version == null ? "1.0" : version;
        }
    }


    /**
     * {@link Locator2} over the cursor: the start of the current event (line, column in code points); during
     * {@code fatalError} the error position; after the parse the last known position. Version and encoding become
     * available with {@code startDocument}.
     */
    static final class SaxLocator implements Locator2 {
        final String publicId;
        final String systemId;
        private XmlCursor cursor;
        private XmlLocation fixed;
        private DocInfo doc;
        String externalEncoding;

        SaxLocator(String publicId, String systemId) {
            this.publicId = publicId;
            this.systemId = systemId;
        }

        void document(DocInfo d, String external) {
            doc = d;
            externalEncoding = external;
        }

        void fail(XmlLocation l) {
            fixed = l;
        }

        void finish(XmlCursor c) {
            if (fixed == null) {
                fixed = current(c);
            }
            cursor = null;
        }

        private static XmlLocation current(XmlCursor c) {
            if (c == null) {
                return XmlLocation.UNKNOWN;
            }
            try {
                return c.location();
            } catch (IllegalStateException e) { // no current event, or the cursor failed
                return XmlLocation.UNKNOWN;
            }
        }

        private XmlLocation location() {
            return fixed != null ? fixed : cursor != null ? current(cursor) : XmlLocation.UNKNOWN;
        }

        void attach(XmlCursor c) {
            cursor = c;
        }

        static int toInt(long v) {
            return v < 0 || v > Integer.MAX_VALUE ? -1 : (int) v;
        }

        @Override
        public String getPublicId() {
            return publicId;
        }

        @Override
        public String getSystemId() {
            return systemId;
        }

        @Override
        public int getLineNumber() {
            return toInt(location().line());
        }

        @Override
        public int getColumnNumber() {
            return toInt(location().column());
        }

        @Override
        public String getXMLVersion() {
            return doc == null ? null : doc.versionOrDefault();
        }

        /** The InputSource encoding (byte stream), else the declared name, else the detected encoding; null if none. */
        @Override
        public String getEncoding() {
            if (externalEncoding != null) {
                return externalEncoding;
            }
            if (doc == null) {
                return null;
            }
            return doc.declaredEncoding() != null ? doc.declaredEncoding() : doc.inputEncoding();
        }
    }
}
