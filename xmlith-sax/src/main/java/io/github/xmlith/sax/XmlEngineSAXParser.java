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

import java.util.Map;
import javax.xml.parsers.SAXParser;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;

/**
 * JAXP {@link SAXParser} over {@link XmlEngineXMLReader}. The inherited {@code parse(..., DefaultHandler)}
 * methods install the handler and parse through the reader ({@code parse(File, ...)} and {@code parse(String uri, ...)}
 * use the system-id rule: absolute {@code file:} URIs only). SAX1 ({@link #getParser()} and the {@code HandlerBase}
 * methods) is not supported. {@link #reset()} restores the factory configuration.
 */
final class XmlEngineSAXParser extends SAXParser {
    private final Map<String, Boolean> features;
    private XmlEngineXMLReader reader;

    XmlEngineSAXParser(Map<String, Boolean> features) throws SAXNotRecognizedException, SAXNotSupportedException {
        this.features = features;
        this.reader = configured();
    }

    private XmlEngineXMLReader configured() throws SAXNotRecognizedException, SAXNotSupportedException {
        XmlEngineXMLReader r = new XmlEngineXMLReader();
        for (Map.Entry<String, Boolean> e : features.entrySet()) {
            r.setFeature(e.getKey(), e.getValue());
        }
        return r;
    }

    @Override
    public void reset() {
        try {
            reader = configured();
        } catch (SAXException e) { // the features were validated by the factory
            throw new IllegalStateException(e);
        }
    }

    /** SAX1 is not supported: use {@link #getXMLReader()}. */
    @Override
    @SuppressWarnings("deprecation")
    public org.xml.sax.Parser getParser() throws SAXException {
        throw new SAXNotSupportedException("SAX1 org.xml.sax.Parser is not supported: use getXMLReader()");
    }

    @Override
    public XMLReader getXMLReader() {
        return reader;
    }

    @Override
    public boolean isNamespaceAware() {
        return true;
    }

    @Override
    public boolean isValidating() {
        return false;
    }

    @Override
    public boolean isXIncludeAware() {
        return false;
    }

    @Override
    public void setProperty(String name, Object value) throws SAXNotRecognizedException, SAXNotSupportedException {
        reader.setProperty(name, value);
    }

    @Override
    public Object getProperty(String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return reader.getProperty(name);
    }
}
