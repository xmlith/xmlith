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
package io.github.xmlith.validate;

import javax.xml.XMLConstants;
import javax.xml.transform.Source;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;

/** Test provider that does not recognize ACCESS_EXTERNAL_SCHEMA (must be rejected, never silently used). */
public final class InsecureSchemaFactory extends SchemaFactory {
    private final SchemaFactory d = SchemaFactory.newDefaultInstance();

    @Override
    public boolean isSchemaLanguageSupported(String l) {
        return XMLConstants.W3C_XML_SCHEMA_NS_URI.equals(l);
    }

    @Override
    public void setProperty(String name, Object value) throws SAXNotRecognizedException {
        if (XMLConstants.ACCESS_EXTERNAL_SCHEMA.equals(name)) {
            throw new SAXNotRecognizedException(name);
        }
    }

    @Override
    public void setFeature(String name, boolean value) {
    }

    @Override
    public boolean getFeature(String name) {
        return true;
    }

    @Override
    public void setErrorHandler(ErrorHandler e) {
        d.setErrorHandler(e);
    }

    @Override
    public ErrorHandler getErrorHandler() {
        return d.getErrorHandler();
    }

    @Override
    public void setResourceResolver(LSResourceResolver r) {
        d.setResourceResolver(r);
    }

    @Override
    public LSResourceResolver getResourceResolver() {
        return d.getResourceResolver();
    }

    @Override
    public Schema newSchema(Source[] s) throws SAXException {
        return d.newSchema(s);
    }

    @Override
    public Schema newSchema() throws SAXException {
        return d.newSchema();
    }
}
