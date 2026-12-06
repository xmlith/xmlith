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
package io.github.xmlith.saxon.internal;

import java.io.IOException;
import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;

/**
 * The XML parser Saxon uses when it parses text itself ({@code parse-xml()}, {@code parse-xml-fragment()},
 * {@code fn:transform} with {@code stylesheet-text}); installed through {@code Feature.SOURCE_PARSER_CLASS} and
 * {@code Feature.STYLE_PARSER_CLASS}, which take a class name, hence public with a public no-argument constructor.
 * It is the JDK SAX parser ({@code newDefaultInstance()}) with secure processing, {@code disallow-doctype-decl} and no
 * external entities; requests to turn those off are refused. Inputs and main stylesheets given to the bridge never use
 * it: they come from the native parser. Approved stylesheet modules are accepted by the native parser and
 * screen first and then parsed by it from the same in-memory bytes (Saxon needs parse-time module locations). It
 * never fetches a document by URI.
 */
public final class SecureSaxReader implements XMLReader {
    static final String DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";
    static final String EXTERNAL_GENERAL = "http://xml.org/sax/features/external-general-entities";
    static final String EXTERNAL_PARAMETER = "http://xml.org/sax/features/external-parameter-entities";
    static final String LOAD_EXTERNAL_DTD = "http://apache.org/xml/features/nonvalidating/load-external-dtd";

    private final XMLReader d;

    public SecureSaxReader() {
        try {
            SAXParserFactory f = SAXParserFactory.newDefaultInstance();
            f.setNamespaceAware(true);
            f.setXIncludeAware(false);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature(DISALLOW_DOCTYPE, true);
            f.setFeature(EXTERNAL_GENERAL, false);
            f.setFeature(EXTERNAL_PARAMETER, false);
            f.setFeature(LOAD_EXTERNAL_DTD, false);
            d = f.newSAXParser().getXMLReader();
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("cannot create a secure SAX parser", e);
        }
    }

    @Override
    public boolean getFeature(String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return d.getFeature(name);
    }

    @Override
    public void setFeature(String name, boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
        boolean weakens = (DISALLOW_DOCTYPE.equals(name) && !value) || (EXTERNAL_GENERAL.equals(name) && value)
                || (EXTERNAL_PARAMETER.equals(name) && value) || (LOAD_EXTERNAL_DTD.equals(name) && value)
                || (XMLConstants.FEATURE_SECURE_PROCESSING.equals(name) && !value)
                || ("http://apache.org/xml/features/xinclude".equals(name) && value);
        if (weakens) {
            throw new SAXNotSupportedException("refused by the secure profile: " + name + "=" + value);
        }
        d.setFeature(name, value);
    }

    @Override
    public Object getProperty(String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return d.getProperty(name);
    }

    @Override
    public void setProperty(String name, Object value) throws SAXNotRecognizedException, SAXNotSupportedException {
        d.setProperty(name, value);
    }

    @Override
    public void setEntityResolver(EntityResolver resolver) {
        d.setEntityResolver(resolver);
    }

    @Override
    public EntityResolver getEntityResolver() {
        return d.getEntityResolver();
    }

    @Override
    public void setDTDHandler(DTDHandler handler) {
        d.setDTDHandler(handler);
    }

    @Override
    public DTDHandler getDTDHandler() {
        return d.getDTDHandler();
    }

    @Override
    public void setContentHandler(ContentHandler handler) {
        d.setContentHandler(handler);
    }

    @Override
    public ContentHandler getContentHandler() {
        return d.getContentHandler();
    }

    @Override
    public void setErrorHandler(ErrorHandler handler) {
        d.setErrorHandler(handler);
    }

    @Override
    public ErrorHandler getErrorHandler() {
        return d.getErrorHandler();
    }

    /**
     * Parses only text already in hand (a byte or character stream). An input that carries only a system id would make
     * the JDK parser open the URI itself, outside every resolver (Saxon's document builder does this for a system-id-only
     * Source), so it is refused and recorded as a denied resolution.
     */
    @Override
    public void parse(InputSource input) throws IOException, SAXException {
        if (input == null || (input.getByteStream() == null && input.getCharacterStream() == null)) {
            throw denied();
        }
        d.parse(input);
    }

    @Override
    public void parse(String systemId) throws IOException, SAXException {
        throw denied();
    }

    private static SAXException denied() {
        Scope.record(io.github.xmlith.jaxp.ProviderErrorCode.RESOLUTION_DENIED,
                "document fetched by URI denied (provider-side parser; deny-all)");
        return new SAXException("fetching a document by URI is denied by policy (deny-all)");
    }
}
