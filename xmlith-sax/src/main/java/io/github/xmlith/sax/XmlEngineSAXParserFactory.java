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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;

/**
 * Opt-in JAXP {@link SAXParserFactory} whose parsers use {@link XmlEngineXMLReader}. Instantiate explicitly
 * ({@code new XmlEngineSAXParserFactory()}); it is not registered as a service provider. Note that the static lookups
 * inherited from {@link SAXParserFactory} ({@code newInstance()}, {@code newDefaultInstance()},
 * {@code newNSInstance()}, ...) return the JDK's or a registered provider's factory, not this one.
 *
 * <p>Namespace-aware by default (unlike the JAXP default); {@code setNamespaceAware(false)} and
 * {@code setValidating(true)} make {@link #newSAXParser()} fail with {@link ParserConfigurationException};
 * {@code setXIncludeAware(true)} and {@code setSchema} are unsupported (inherited {@link UnsupportedOperationException}).
 * Features follow the reader's rules: secure features accept only their secure value, unknown names are not
 * recognized.
 */
public final class XmlEngineSAXParserFactory extends SAXParserFactory {
    private final Map<String, Boolean> features = new LinkedHashMap<>();

    public XmlEngineSAXParserFactory() {
        setNamespaceAware(true);
    }

    @Override
    public SAXParser newSAXParser() throws ParserConfigurationException, SAXException {
        if (!isNamespaceAware()) {
            throw new ParserConfigurationException("the secure profile is namespace-aware only: setNamespaceAware(false) is not supported");
        }
        if (isValidating()) {
            throw new ParserConfigurationException("validation is not supported (secure profile: no DTD)");
        }
        return new XmlEngineSAXParser(Map.copyOf(features));
    }

    @Override
    public void setFeature(String name, boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
        XmlEngineXMLReader.checkFeature(name, value);
        features.put(name, value);
    }

    @Override
    public boolean getFeature(String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        Objects.requireNonNull(name, "name");
        Boolean v = features.get(name);
        return v != null ? v : new XmlEngineXMLReader().getFeature(name);
    }
}
