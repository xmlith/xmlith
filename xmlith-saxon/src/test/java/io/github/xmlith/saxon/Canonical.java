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
package io.github.xmlith.saxon;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Canonical form of serialized XML for cross-provider comparison, read with the native parser: expanded names,
 * attributes sorted by expanded name, adjacent text merged, comments and processing instructions kept; namespace
 * declaration placement, prefixes, attribute order, quoting and the XML declaration are ignored.
 */
final class Canonical {
    private Canonical() {
    }

    static String of(byte[] xml) {
        StringBuilder b = new StringBuilder();
        StringBuilder text = new StringBuilder();
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(xml))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.TEXT || e == XmlEvent.CDATA) {
                    text.append(c.text().asString());
                    continue;
                }
                if (!text.isEmpty()) {
                    b.append("T[").append(text).append("]");
                    text.setLength(0);
                }
                switch (e) {
                    case START_ELEMENT -> {
                        b.append("<{").append(c.namespaceUri()).append('}').append(c.localName());
                        List<String> atts = new ArrayList<>();
                        for (int i = 0; i < c.attributeCount(); i++) {
                            atts.add("{" + c.attributeNamespaceUri(i) + "}" + c.attributeLocalName(i) + "=" + c.attributeValue(i).asString());
                        }
                        atts.sort(null);
                        b.append(atts).append('>');
                    }
                    case END_ELEMENT -> b.append("</>");
                    case COMMENT -> b.append("C[").append(c.text().asString()).append(']');
                    case PROCESSING_INSTRUCTION -> b.append("P[").append(c.piTarget()).append(' ').append(c.text().asString()).append(']');
                    default -> {
                    }
                }
            }
        }
        return b.toString();
    }

    static String of(String xml) {
        return of(xml.getBytes(StandardCharsets.UTF_8));
    }
}
