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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.github.xmlith.sax.SaxTraces.LEXICAL;
import static io.github.xmlith.sax.SaxTraces.bytes;
import static io.github.xmlith.sax.SaxTraces.chars;
import static io.github.xmlith.sax.SaxTraces.trace;
import static io.github.xmlith.sax.SaxTraces.utf16le;
import static io.github.xmlith.sax.SaxTraces.utf8;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.Attributes2;
import org.xml.sax.ext.DeclHandler;
import org.xml.sax.ext.Locator2;
import org.xml.sax.helpers.DefaultHandler;
import io.github.xmlith.XmlErrorCategory;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;

/** SAX2 adapter contract - features, properties, InputSource rules, ErrorHandler, callback exceptions, Locator, JAXP factory. */
class SaxAdapterTest {
    static final String F = "http://xml.org/sax/features/";


    @Test
    void featureDefaultsSettableValuesAndRejections() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        assertTrue(r.getFeature(F + "namespaces"));
        assertFalse(r.getFeature(F + "namespace-prefixes"));
        assertFalse(r.getFeature(F + "xmlns-uris"));
        assertFalse(r.getFeature(F + "validation"));
        assertFalse(r.getFeature(F + "external-general-entities"));
        assertFalse(r.getFeature(F + "external-parameter-entities"));
        assertFalse(r.getFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd"));
        assertTrue(r.getFeature("http://apache.org/xml/features/disallow-doctype-decl"));
        assertTrue(r.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING));
        assertTrue(r.getFeature(F + "use-attributes2"));
        assertTrue(r.getFeature(F + "use-locator2"));
        assertFalse(r.getFeature(F + "string-interning"));
        assertFalse(r.getFeature(F + "lexical-handler/parameter-entities"));
        assertFalse(r.getFeature(F + "xml-1.1"));
        // settable
        r.setFeature(F + "namespace-prefixes", true);
        assertTrue(r.getFeature(F + "namespace-prefixes"));
        r.setFeature(F + "xmlns-uris", true);
        assertTrue(r.getFeature(F + "xmlns-uris"));
        // the fixed (secure) value is accepted, anything else is refused explicitly
        r.setFeature(F + "namespaces", true);
        r.setFeature(F + "validation", false);
        r.setFeature(F + "external-general-entities", false);
        r.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        r.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        for (String f : new String[] {F + "namespaces", F + "use-attributes2", F + "use-locator2", XMLConstants.FEATURE_SECURE_PROCESSING,
            "http://apache.org/xml/features/disallow-doctype-decl"}) {
            assertThrows(SAXNotSupportedException.class, () -> r.setFeature(f, false), f);
        }
        for (String f : new String[] {F + "validation", F + "external-general-entities", F + "external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd", F + "string-interning", F + "xml-1.1",
            F + "lexical-handler/parameter-entities"}) {
            assertThrows(SAXNotSupportedException.class, () -> r.setFeature(f, true), f);
        }
        assertThrows(SAXNotRecognizedException.class, () -> r.getFeature(F + "unknown"));
        assertThrows(SAXNotRecognizedException.class, () -> r.setFeature("urn:x:unknown", false));
        assertThrows(SAXNotSupportedException.class, () -> r.getFeature(F + "is-standalone"), "parse-time only");
        assertThrows(SAXNotSupportedException.class, () -> r.setFeature(F + "is-standalone", true));
    }

    @Test
    void propertiesAreTypeCheckedAndUnknownOnesNotRecognized() throws Exception {
        XmlEngineXMLReader r = new XmlEngineXMLReader();
        assertNull(r.getProperty(LEXICAL));
        SaxTraces.Recorder h = new SaxTraces.Recorder(false, false);
        r.setProperty(LEXICAL, h);
        assertSame(h, r.getProperty(LEXICAL));
        r.setProperty(LEXICAL, null);
        assertThrows(SAXNotSupportedException.class, () -> r.setProperty(LEXICAL, "not a handler"));
        DeclHandler decl = new org.xml.sax.ext.DefaultHandler2();
        r.setProperty("http://xml.org/sax/properties/declaration-handler", decl);
        assertSame(decl, r.getProperty("http://xml.org/sax/properties/declaration-handler"));
        assertThrows(SAXNotSupportedException.class, () -> r.setProperty("http://xml.org/sax/properties/declaration-handler", 1));
        assertEquals("", r.getProperty(XMLConstants.ACCESS_EXTERNAL_DTD));
        r.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        r.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        assertThrows(SAXNotSupportedException.class, () -> r.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "all"));
        assertThrows(SAXNotSupportedException.class, () -> r.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file"));
        assertNull(r.getProperty("http://xml.org/sax/properties/document-xml-version"), "before a parse");
        assertThrows(SAXNotSupportedException.class, () -> r.setProperty("http://xml.org/sax/properties/document-xml-version", "1.0"));
        r.setProperty(XmlEngineXMLReader.LIMITS, XmlLimits.secureDefaults());
        assertThrows(SAXNotSupportedException.class, () -> r.setProperty(XmlEngineXMLReader.LIMITS, "x"));
        assertThrows(SAXNotRecognizedException.class, () -> r.getProperty("http://xml.org/sax/properties/dom-node"));
        assertThrows(SAXNotRecognizedException.class, () -> r.setProperty("urn:x:unknown", 1));
    }

    /** Regression: document information must not be read from the kernel parser after it is released (END_DOCUMENT). */
    @Test
    void documentInformationStaysValidInEndDocumentAndAfterTheParse() throws Exception {
        XmlEngineXMLReader r = new XmlEngineXMLReader();
        List<Object> seen = new ArrayList<>();
        Locator2[] loc = new Locator2[1];
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void setDocumentLocator(Locator l) {
                loc[0] = (Locator2) l;
            }

            @Override
            public void endDocument() throws SAXException {
                seen.add(loc[0].getXMLVersion());
                seen.add(loc[0].getEncoding());
                seen.add(r.getFeature(F + "is-standalone"));
                seen.add(r.getProperty("http://xml.org/sax/properties/document-xml-version"));
            }
        });
        r.parse(bytes(utf8("<?xml version='1.0' encoding='utf-8' standalone='yes'?><r/>")));
        assertEquals(List.of("1.0", "utf-8", true, "1.0"), seen);
        assertEquals("1.0", loc[0].getXMLVersion(), "after the parse");
        assertEquals("utf-8", loc[0].getEncoding(), "after the parse");
        seen.clear();
        r.parse(bytes(utf16le("<r/>")));
        assertEquals(List.of("1.0", "UTF-16LE", false, "1.0"), seen);
        assertEquals("UTF-16LE", loc[0].getEncoding(), "after the parse");
        assertThrows(SAXNotSupportedException.class, () -> r.getFeature(F + "is-standalone"), "outside a parse");
        assertNull(r.getProperty("http://xml.org/sax/properties/document-xml-version"), "outside a parse");
    }

    @Test
    void parseTimeFeatureAndPropertyAndNoChangesDuringAParse() throws Exception {
        XmlEngineXMLReader r = new XmlEngineXMLReader();
        List<Object> seen = new ArrayList<>();
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(String u, String l, String q, Attributes a) throws SAXException {
                seen.add(r.getFeature(F + "is-standalone"));
                seen.add(r.getProperty("http://xml.org/sax/properties/document-xml-version"));
                try {
                    r.setFeature(F + "namespace-prefixes", true);
                    seen.add("changed");
                } catch (SAXNotSupportedException e) {
                    seen.add("refused");
                }
            }
        });
        r.parse(chars("<?xml version='1.0' standalone='yes'?><r/>"));
        r.parse(chars("<r/>"));
        assertEquals(List.of(true, "1.0", "refused", false, "1.0", "refused"), seen);
        assertFalse(r.getFeature(F + "namespace-prefixes"));
    }


    @Test
    void attributesAreAttributes2WithCdataTypeAndQNames() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        List<String> seen = new ArrayList<>();
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(String u, String l, String q, Attributes a) {
                Attributes2 a2 = assertInstanceOf(Attributes2.class, a);
                for (int i = 0; i < a.getLength(); i++) {
                    seen.add(a.getURI(i) + "|" + a.getLocalName(i) + "|" + a.getQName(i) + "|" + a.getType(i) + "|" + a.getValue(i)
                            + "|" + a2.isSpecified(i) + "|" + a2.isDeclared(i));
                }
                seen.add("index " + a.getIndex("urn:p", "x") + " " + a.getIndex("p:x") + " " + a.getType("y") + " " + a.getValue("urn:p", "x"));
            }
        });
        r.parse(chars("<r xmlns:p='urn:p' p:x='1' y=' 2 '/>"));
        assertEquals(List.of("urn:p|x|p:x|CDATA|1|true|false", "|y|y|CDATA| 2 |true|false", "index 0 0 CDATA 1"), seen);
    }

    @Test
    void lexicalHandlerReceivesCommentsAndCdataBoundariesButNeverDtdOrEntityEvents() throws Exception {
        List<String> t = trace(new XmlEngineXMLReader(), chars("<!--a--><r><![CDATA[x]]><![CDATA[]]>y<!--b--></r>"), false, false);
        assertEquals(List.of("locator", "SD", "C a", "SE {}r q=r", "SCD", "T x", "ECD", "SCD", "ECD", "T y", "C b", "EE {}r q=r", "ED"), t);
        // without a lexical handler, CDATA is plain character data
        XMLReader r = new XmlEngineXMLReader();
        SaxTraces.Recorder h = new SaxTraces.Recorder(false, false);
        r.setContentHandler(h);
        r.parse(chars("<r>a<![CDATA[b]]><!--c-->d</r>"));
        h.flush();
        assertEquals(List.of("locator", "SD", "SE {}r q=r", "T abd", "EE {}r q=r", "ED"), h.out);
    }

    @Test
    void largeTextAndSupplementaryCharacters() throws Exception {
        String big = "é😀x".repeat(30_000);
        List<String> t = trace(new XmlEngineXMLReader(), bytes(utf8("<r>" + big + "</r>")), false, false);
        assertEquals("T " + big, t.get(3));
    }


    @Test
    void fatalErrorCarriesLocationAndIdsThenTheExceptionPropagatesWithoutEndDocument() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        List<SAXParseException> fatal = new ArrayList<>();
        List<String> events = new ArrayList<>();
        Locator[] loc = new Locator[1];
        int[] atFatal = new int[2];
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void setDocumentLocator(Locator l) {
                loc[0] = l;
            }

            @Override
            public void endDocument() {
                events.add("ED");
            }
        });
        r.setErrorHandler(new DefaultHandler() {
            @Override
            public void fatalError(SAXParseException e) {
                fatal.add(e); // returns normally: the parser still throws
                atFatal[0] = loc[0].getLineNumber();
                atFatal[1] = loc[0].getColumnNumber();
            }
        });
        InputSource in = chars("<r>\n  <a></b></r>");
        in.setSystemId("urn:sys");
        in.setPublicId("-//pub");
        SAXParseException x = assertThrows(SAXParseException.class, () -> r.parse(in));
        assertEquals(1, fatal.size());
        assertSame(fatal.get(0), x);
        assertEquals(2, x.getLineNumber());
        assertEquals(6, x.getColumnNumber());
        assertEquals("urn:sys", x.getSystemId());
        assertEquals("-//pub", x.getPublicId());
        assertEquals(XmlErrorCode.MISMATCHED_END_TAG, ((XmlException) x.getException()).code());
        assertEquals(List.of(), events, "no endDocument after a fatal error (JDK and Woodstox behaviour)");
        assertEquals(2, atFatal[0], "the Locator reports the error position during fatalError");
        assertEquals(6, atFatal[1]);
        assertDoesNotThrow(() -> loc[0].getLineNumber() + loc[0].getColumnNumber(), "Locator calls after the parse do not throw");
        // an ErrorHandler that throws its own exception: that exception propagates
        SAXException own = new SAXException("handler's own");
        r.setErrorHandler(new DefaultHandler() {
            @Override
            public void fatalError(SAXParseException e) throws SAXException {
                throw own;
            }
        });
        assertSame(own, assertThrows(SAXException.class, () -> r.parse(chars("<r>"))));
        // no ErrorHandler: the SAXParseException is thrown (nothing printed)
        r.setErrorHandler(null);
        assertInstanceOf(SAXParseException.class, assertThrows(SAXException.class, () -> r.parse(chars("<r>"))));
    }

    @Test
    void callbackExceptionsPropagateUnchangedAndStopParsingWithoutFatalError() throws Exception {
        for (Exception thrown : new Exception[] {new IllegalStateException("boom"), new SAXException("sax"),
            new XmlException(XmlErrorCode.BIND_REQUIRED, "handler's own kernel-type exception", null)}) {
            XMLReader r = new XmlEngineXMLReader();
            List<String> calls = new ArrayList<>();
            boolean[] closed = {false};
            InputStream in = new ByteArrayInputStream(utf8("<r><a/><b/></r>")) {
                @Override
                public void close() {
                    closed[0] = true;
                }
            };
            r.setContentHandler(new DefaultHandler() {
                @Override
                public void startElement(String u, String l, String q, Attributes a) throws SAXException {
                    calls.add(l);
                    if (l.equals("a")) {
                        if (thrown instanceof SAXException s) {
                            throw s;
                        }
                        throw (RuntimeException) thrown;
                    }
                }

                @Override
                public void endDocument() {
                    calls.add("ED");
                }
            });
            r.setErrorHandler(new DefaultHandler() {
                @Override
                public void fatalError(SAXParseException e) {
                    calls.add("FATAL");
                }
            });
            Exception got = assertThrows(Exception.class, () -> r.parse(new InputSource(in)));
            assertSame(thrown, got, "propagates unchanged");
            assertEquals(List.of("r", "a"), calls, "parsing stops; no fatalError, no endDocument");
            assertTrue(closed[0], "the input stream is closed at the end of the parse (SAX InputSource contract)");
            // the reader is reusable
            calls.clear();
            r.parse(chars("<z/>"));
            assertEquals(List.of("z", "ED"), calls);
        }
    }

    @Test
    void ioExceptionsFromTheInputPropagateUnchanged() throws Exception {
        IOException boom = new IOException("disk");
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw boom;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw boom;
            }
        };
        XMLReader r = new XmlEngineXMLReader();
        List<String> fatal = new ArrayList<>();
        r.setErrorHandler(new DefaultHandler() {
            @Override
            public void fatalError(SAXParseException e) {
                fatal.add("fatal");
            }
        });
        assertSame(boom, assertThrows(IOException.class, () -> r.parse(new InputSource(failing))));
        assertEquals(List.of(), fatal);
    }

    @Test
    void parseIsNotReentrantAndHandlersMayChangeMidParse() throws Exception {
        XmlEngineXMLReader r = new XmlEngineXMLReader();
        List<String> seen = new ArrayList<>();
        SaxTraces.Recorder second = new SaxTraces.Recorder(false, false);
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(String u, String l, String q, Attributes a) {
                try {
                    r.parse(chars("<x/>"));
                } catch (SAXException | IOException e) {
                    seen.add("nested refused: " + (e instanceof SAXException));
                }
                r.setContentHandler(second);
            }
        });
        r.parse(chars("<r><a/></r>"));
        second.flush();
        assertEquals(List.of("nested refused: true"), seen);
        assertEquals(List.of("SE {}a q=a", "EE {}a q=a", "EE {}r q=r", "ED"), second.out);
    }

    @Test
    void entityResolverAndDtdHandlerAreAcceptedButNeverInvoked() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        r.setEntityResolver((p, s) -> {
            throw new AssertionError("never invoked");
        });
        r.setDTDHandler(new DefaultHandler() {
            @Override
            public void notationDecl(String n, String p, String s) {
                throw new AssertionError("never invoked");
            }
        });
        assertTrue(r.getEntityResolver() != null && r.getDTDHandler() != null);
        SAXParseException x = assertThrows(SAXParseException.class, () -> r.parse(chars(
                "<!DOCTYPE r SYSTEM 'http://example.invalid/x.dtd' [<!NOTATION n SYSTEM 'x'>]><r/>")));
        assertEquals(XmlErrorCode.DOCTYPE_PROHIBITED, ((XmlException) x.getException()).code());
    }

    @Test
    void limitsPropertyBoundsTheParse() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        r.setProperty(XmlEngineXMLReader.LIMITS, XmlLimits.builder().maxDepth(3).build());
        SAXParseException x = assertThrows(SAXParseException.class, () -> r.parse(chars("<a><b><c><d/></c></b></a>")));
        assertEquals(XmlErrorCategory.LIMIT_EXCEEDED, ((XmlException) x.getException()).category());
        r.parse(chars("<a><b><c/></b></a>"));
    }


    @Test
    void locatorIsLocator2ReportingStartPositionsVersionAndEncoding() throws Exception {
        List<String> seen = new ArrayList<>();
        XMLReader r = new XmlEngineXMLReader();
        r.setContentHandler(new DefaultHandler() {
            Locator l;

            @Override
            public void setDocumentLocator(Locator locator) {
                l = locator;
            }

            @Override
            public void startElement(String u, String n, String q, Attributes a) {
                Locator2 l2 = (Locator2) l;
                seen.add(n + "@" + l.getLineNumber() + ":" + l.getColumnNumber() + " " + l2.getXMLVersion() + " " + l2.getEncoding()
                        + " " + l.getSystemId() + " " + l.getPublicId());
            }
        });
        InputSource in = bytes(utf8("<?xml version='1.0' encoding='utf-8'?>\n<r>\n  <é/></r>"));
        in.setSystemId("urn:s");
        r.parse(in);
        assertEquals(List.of("r@2:1 1.0 utf-8 urn:s null", "é@3:3 1.0 utf-8 urn:s null"), seen);
        seen.clear();
        r.parse(bytes(utf16le("<r/>")));
        assertEquals(List.of("r@1:1 1.0 UTF-16LE null null"), seen, "detected encoding without a declaration");
        seen.clear();
        r.parse(chars("<r/>"));
        assertEquals(List.of("r@1:1 1.0 null null null"), seen, "character stream without a declaration");
        seen.clear();
        InputSource declared = bytes(utf16le("<r/>"));
        declared.setEncoding("UTF-16");
        r.parse(declared);
        assertEquals(List.of("r@1:1 1.0 UTF-16 null null"), seen, "the InputSource encoding comes first (Locator2)");
    }


    @Test
    void byteAndCharacterStreamsAreClosedAtTheEndOfTheParse() throws Exception {
        boolean[] closed = {false, false};
        InputStream b = new ByteArrayInputStream(utf8("<r/>")) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        StringReader c = new StringReader("<r/>") {
            @Override
            public void close() {
                closed[1] = true;
            }
        };
        XMLReader r = new XmlEngineXMLReader();
        r.parse(new InputSource(b));
        r.parse(new InputSource(c));
        assertTrue(closed[0] && closed[1], "SAX InputSource contract (and JDK/Woodstox behaviour)");
        boolean[] onError = {false};
        InputStream bad = new ByteArrayInputStream(utf8("<r>")) {
            @Override
            public void close() {
                onError[0] = true;
            }
        };
        assertThrows(SAXParseException.class, () -> r.parse(new InputSource(bad)));
        assertTrue(onError[0], "also after a failure");
    }

    @Test
    void inputSourceEncodingMustAgreeWithTheDetectedEncoding() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        r.setContentHandler(new DefaultHandler());
        for (String ok : new String[] {"UTF-16", "UTF-16LE", "utf-16le"}) {
            InputSource in = bytes(utf16le("<r/>"));
            in.setEncoding(ok);
            r.parse(in);
        }
        InputSource latin = bytes("<?xml version='1.0' encoding='ISO-8859-1'?><r>é</r>".getBytes(StandardCharsets.ISO_8859_1));
        latin.setEncoding("latin1");
        r.parse(latin);
        for (String bad : new String[] {"ISO-8859-1", "UTF-16BE", "no-such-charset"}) {
            InputSource in = bytes(utf8("<r>é</r>"));
            in.setEncoding(bad);
            SAXParseException x = assertThrows(SAXParseException.class, () -> r.parse(in), bad);
            assertEquals(XmlErrorCode.ENCODING_MISMATCH, ((XmlException) x.getException()).code(), bad);
        }
        InputSource ignored = chars("<r/>");
        ignored.setEncoding("UTF-16"); // no effect on a character stream (SAX)
        r.parse(ignored);
    }

    @Test
    void systemIdOnlyOpensAbsoluteFileUrisAndNothingElse(@TempDir Path dir) throws Exception {
        Path doc = dir.resolve("d o c.xml");
        Files.writeString(doc, "<r>file</r>");
        List<String> t = trace(new XmlEngineXMLReader(), new InputSource(doc.toUri().toString()), false, false);
        assertEquals(List.of("locator", "SD", "SE {}r q=r", "T file", "EE {}r q=r", "ED"), t);
        XMLReader r = new XmlEngineXMLReader();
        List<String> calls = new ArrayList<>();
        r.setContentHandler(new DefaultHandler() {
            @Override
            public void startDocument() {
                calls.add("SD");
            }
        });
        r.parse(doc.toUri().toString());
        assertEquals(List.of("SD"), calls, "parse(String systemId)");
        calls.clear();
        InputSource fileWithEncoding = new InputSource(doc.toUri().toString());
        fileWithEncoding.setEncoding("UTF-16");
        SAXParseException mismatch = assertThrows(SAXParseException.class, () -> r.parse(fileWithEncoding),
                "the InputSource encoding rule applies to file: byte input too");
        assertEquals(XmlErrorCode.ENCODING_MISMATCH, ((XmlException) mismatch.getException()).code());
        calls.clear();
        for (String refused : new String[] {"http://example.invalid/x.xml", "https://example.invalid/x.xml", "ftp://h/x.xml",
            "jar:file:/x.jar!/x.xml", "file://remotehost/x.xml", "d o c.xml", "x.xml", "/etc/hosts", "file:x.xml",
            doc.toUri() + "?q=1", "mailto:a@b"}) {
            SAXException x = assertThrows(SAXException.class, () -> r.parse(new InputSource(refused)), refused);
            assertFalse(x instanceof SAXParseException, refused);
            assertTrue(x.getMessage().contains("file:"), x.getMessage());
        }
        assertEquals(List.of(), calls, "refused before any callback");
        assertThrows(IOException.class, () -> r.parse(dir.resolve("missing.xml").toUri().toString()));
        assertThrows(SAXException.class, () -> r.parse(new InputSource()), "no stream and no system id");
    }


    @Test
    void jaxpFactoryIsNamespaceAwareSecureAndExplicitAboutWhatItRefuses(@TempDir Path dir) throws Exception {
        SAXParserFactory f = new XmlEngineSAXParserFactory();
        assertTrue(f.isNamespaceAware());
        assertTrue(f.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING));
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        assertThrows(SAXNotSupportedException.class, () -> f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, false));
        assertThrows(SAXNotSupportedException.class, () -> f.setFeature(F + "validation", true));
        assertThrows(SAXNotRecognizedException.class, () -> f.setFeature("urn:x:unknown", true));
        assertThrows(UnsupportedOperationException.class, () -> f.setXIncludeAware(true));
        f.setFeature(F + "namespace-prefixes", true);
        SAXParser p = f.newSAXParser();
        assertTrue(p.isNamespaceAware());
        assertFalse(p.isValidating());
        assertFalse(p.isXIncludeAware());
        assertInstanceOf(XmlEngineXMLReader.class, p.getXMLReader());
        assertTrue(p.getXMLReader().getFeature(F + "namespace-prefixes"), "factory features reach the reader");
        assertThrows(SAXException.class, p::getParser, "SAX1 Parser not supported");
        p.setProperty(LEXICAL, new org.xml.sax.ext.DefaultHandler2());
        assertTrue(p.getProperty(LEXICAL) != null);
        p.getXMLReader().setFeature(F + "namespace-prefixes", false);
        p.reset();
        assertTrue(p.getXMLReader().getFeature(F + "namespace-prefixes"), "reset restores the factory configuration");
        assertNull(p.getProperty(LEXICAL));
        // parse(File, DefaultHandler) goes through the file: system id path
        Path doc = dir.resolve("f.xml");
        Files.writeString(doc, "<r a='1'/>");
        List<String> names = new ArrayList<>();
        p.parse(new File(doc.toString()), new DefaultHandler() {
            @Override
            public void startElement(String u, String l, String q, Attributes a) {
                names.add(l + a.getLength());
            }
        });
        assertEquals(List.of("r1"), names);
        names.clear();
        p.parse(new ByteArrayInputStream(utf8("<q/>")), new DefaultHandler() {
            @Override
            public void startElement(String u, String l, String q, Attributes a) {
                names.add(l);
            }
        });
        assertEquals(List.of("q"), names);
        // namespace-unaware or validating configurations are refused explicitly
        SAXParserFactory unaware = new XmlEngineSAXParserFactory();
        unaware.setNamespaceAware(false);
        assertThrows(ParserConfigurationException.class, unaware::newSAXParser);
        SAXParserFactory validating = new XmlEngineSAXParserFactory();
        validating.setValidating(true);
        assertThrows(ParserConfigurationException.class, validating::newSAXParser);
    }

    @Test
    void contentHandlerIsOptional() throws Exception {
        XMLReader r = new XmlEngineXMLReader();
        r.parse(chars("<r>t<!--c--><?p d?><![CDATA[x]]></r>"));
        ContentHandler none = r.getContentHandler();
        assertNull(none);
        assertNull(r.getErrorHandler());
    }
}
