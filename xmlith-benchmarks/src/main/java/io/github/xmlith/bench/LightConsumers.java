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
package io.github.xmlith.bench;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Lightweight consuming checksum used inside timed loops (semantic contract v1).
 *
 * <p>B01 RAW_EVENTS contract: every event type is observed; every element and attribute name
 * (namespace URI + local name) is observed; every character of every attribute value, text,
 * CDATA, comment and PI target/data is read once through the provider's cheapest complete
 * public representation of the decoded, normalized value. The fold is a cheap add/multiply
 * that the JIT cannot eliminate because the result is returned to JMH. Correctness is
 * verified separately with the SHA-256 canonical digest outside the timed section.
 */
public final class LightConsumers {
    private LightConsumers() {
    }

    static long chars(char[] c, int off, int len) {
        int s = 0;
        for (int i = off, e = off + len; i < e; i++) {
            s += c[i];
        }
        return s * 31L + len;
    }

    static long chars(String v) {
        int s = 0;
        for (int i = 0, n = v.length(); i < n; i++) {
            s += v.charAt(i);
        }
        return s * 31L + v.length();
    }

    /** B01 consumer over StAX; returns checksum, includes all events through END_DOCUMENT. */
    public static long rawEvents(XMLStreamReader r) throws XMLStreamException {
        long h = 1;
        int events = 0;
        while (r.hasNext()) {
            int ev = r.next();
            events++;
            switch (ev) {
                case XMLStreamConstants.START_ELEMENT -> {
                    h = h * 31 + r.getLocalName().hashCode();
                    String ns = r.getNamespaceURI();
                    h = h * 31 + (ns == null ? 0 : ns.hashCode());
                    for (int i = 0, n = r.getAttributeCount(); i < n; i++) {
                        h = h * 31 + r.getAttributeLocalName(i).hashCode();
                        String ans = r.getAttributeNamespace(i);
                        h = h * 31 + (ans == null ? 0 : ans.hashCode());
                        h = h * 31 + chars(r.getAttributeValue(i));
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> h = h * 31 + r.getLocalName().hashCode();
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE,
                        XMLStreamConstants.COMMENT ->
                        h = h * 31 + chars(r.getTextCharacters(), r.getTextStart(), r.getTextLength());
                case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                    h = h * 31 + chars(r.getPITarget());
                    String d = r.getPIData();
                    h = h * 31 + (d == null ? 0 : chars(d));
                }
                default -> h = h * 31 + ev;
            }
        }
        r.close();
        return h * 31 + events;
    }

    /**
     * B01b STRUCTURE_ONLY consumer: observes event types and names but does not request
     * values. Providers still validate the full input (lazy providers are forced to finish
     * each token by {@code next()}).
     */
    public static long structureOnly(XMLStreamReader r) throws XMLStreamException {
        long h = 1;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                h = h * 31 + r.getLocalName().hashCode() + r.getAttributeCount();
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                h = h * 31 + r.getLocalName().hashCode();
            } else {
                h = h * 31 + ev;
            }
        }
        r.close();
        return h;
    }
}
