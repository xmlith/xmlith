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
package io.github.xmlith.testkit;

import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlWriter;

/** Copies every event of a cursor into a writer, preserving prefixes and namespace declarations. */
public final class Copier {
    private Copier() {
    }

    public static void copy(XmlCursor c, XmlWriter w) {
        for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
            switch (e) {
                case START_ELEMENT -> {
                    w.writeStartElement(c.namespaceUri(), c.localName(), c.prefix());
                    for (int i = 0; i < c.namespaceDeclarationCount(); i++) {
                        w.writeNamespace(c.namespaceDeclarationPrefix(i), c.namespaceDeclarationUri(i));
                    }
                    for (int i = 0; i < c.attributeCount(); i++) {
                        w.writeAttribute(c.attributeNamespaceUri(i), c.attributeLocalName(i), c.attributePrefix(i),
                                c.attributeValue(i).asString());
                    }
                }
                case END_ELEMENT -> w.writeEndElement();
                case TEXT -> w.writeText(c.text());
                case CDATA -> w.writeCData(c.text().asString());
                case COMMENT -> w.writeComment(c.text().asString());
                case PROCESSING_INSTRUCTION -> w.writeProcessingInstruction(c.piTarget(), c.text().asString());
                default -> {
                }
            }
        }
        w.writeEndDocument();
    }
}
