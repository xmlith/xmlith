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

import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Drives an {@link EventSink} from any StAX {@link XMLStreamReader} (complete consumption). */
public final class StaxEvents {
    private StaxEvents() {
    }

    public static void pump(XMLStreamReader r, EventSink sink) throws XMLStreamException {
        int depth = 0;
        sink.startDocument();
        List<EventSink.Attr> attrs = new ArrayList<>();
        while (r.hasNext()) {
            int ev = r.next();
            switch (ev) {
                case XMLStreamConstants.START_ELEMENT -> {
                    depth++;
                    attrs.clear();
                    int n = r.getAttributeCount();
                    for (int i = 0; i < n; i++) {
                        attrs.add(new EventSink.Attr(nz(r.getAttributeNamespace(i)), r.getAttributeLocalName(i),
                                r.getAttributeValue(i)));
                    }
                    sink.startElement(nz(r.getNamespaceURI()), r.getLocalName(), attrs);
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    depth--;
                    sink.endElement(nz(r.getNamespaceURI()), r.getLocalName());
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    if (depth > 0) {
                        sink.characters(r.getTextCharacters(), r.getTextStart(), r.getTextLength());
                    }
                }
                case XMLStreamConstants.COMMENT -> sink.comment(r.getText());
                case XMLStreamConstants.PROCESSING_INSTRUCTION -> sink.processingInstruction(r.getPITarget(),
                        r.getPIData() == null ? "" : r.getPIData());
                case XMLStreamConstants.END_DOCUMENT -> {
                    // handled after loop
                }
                case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
                        throw new XMLStreamException("unexpected event in secure profile: " + ev);
                default -> {
                    // START_DOCUMENT is implicit; ATTRIBUTE/NAMESPACE events are not produced by stream readers
                }
            }
        }
        sink.endDocument();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
