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
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;

/** Drives an {@link EventSink} from an {@link XmlCursor} (complete consumption through END_DOCUMENT). */
public final class NativeEvents {
    private NativeEvents() {
    }

    public static void pump(XmlCursor c, EventSink sink) {
        List<EventSink.Attr> attrs = new ArrayList<>();
        for (XmlEvent e = c.next(); ; e = c.next()) {
            switch (e) {
                case START_DOCUMENT -> sink.startDocument();
                case START_ELEMENT -> {
                    attrs.clear();
                    for (int i = 0, n = c.attributeCount(); i < n; i++) {
                        attrs.add(new EventSink.Attr(c.attributeNamespaceUri(i), c.attributeLocalName(i),
                                c.attributeValue(i).asString()));
                    }
                    sink.startElement(c.namespaceUri(), c.localName(), attrs);
                }
                case TEXT, CDATA -> sink.characters(c.text().asString());
                case COMMENT -> sink.comment(c.text().asString());
                case PROCESSING_INSTRUCTION -> sink.processingInstruction(c.piTarget(), c.text().asString());
                case END_ELEMENT -> sink.endElement(c.namespaceUri(), c.localName());
                case END_DOCUMENT -> {
                    sink.endDocument();
                    return;
                }
            }
        }
    }

    /** Canonical digest trace of a document (for compact test expectations). */
    public static List<String> trace(XmlCursor c) {
        CanonicalDigest d = new CanonicalDigest(CanonicalDigest.Mode.FULL, 100_000);
        pump(c, d);
        return d.trace();
    }

    public static String digest(XmlCursor c) {
        CanonicalDigest d = new CanonicalDigest();
        pump(c, d);
        return d.hex();
    }
}
