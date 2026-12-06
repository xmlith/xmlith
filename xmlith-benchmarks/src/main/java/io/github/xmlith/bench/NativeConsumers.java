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

import io.github.xmlith.Utf8Sink;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;

/**
 * Native-engine consumers with the same contracts as {@link LightConsumers}: every name observed via
 * its interned String hash, every value byte of every attribute/text/CDATA/comment/PI read once through the
 * borrowed normalized UTF-8 view and folded into a returned checksum.
 */
public final class NativeConsumers {
    private NativeConsumers() {
    }

    /** Folding sink; one instance per document. */
    static final class Fold implements Utf8Sink {
        long h;

        @Override
        public void accept(byte[] b, int off, int len) {
            int s = 0;
            for (int i = off, e = off + len; i < e; i++) {
                s += b[i];
            }
            h = h * 31 + (s * 31L + len);
        }
    }

    public static long rawEvents(XmlCursor c) {
        Fold f = new Fold();
        long h = 1;
        int events = 0;
        try (c) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                events++;
                switch (e) {
                    case START_ELEMENT -> {
                        h = h * 31 + c.localName().hashCode();
                        h = h * 31 + c.namespaceUri().hashCode();
                        for (int i = 0, n = c.attributeCount(); i < n; i++) {
                            h = h * 31 + c.attributeLocalName(i).hashCode();
                            h = h * 31 + c.attributeNamespaceUri(i).hashCode();
                            c.attributeValue(i).readUtf8(f);
                        }
                    }
                    case END_ELEMENT -> h = h * 31 + c.localName().hashCode();
                    case TEXT, CDATA, COMMENT -> c.text().readUtf8(f);
                    case PROCESSING_INSTRUCTION -> {
                        h = h * 31 + c.piTarget().hashCode();
                        c.text().readUtf8(f);
                    }
                    default -> h = h * 31 + e.ordinal();
                }
            }
        }
        return h * 31 + events + f.h;
    }

    public static long structureOnly(XmlCursor c) {
        long h = 1;
        try (c) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                if (e == XmlEvent.START_ELEMENT) {
                    h = h * 31 + c.localName().hashCode() + c.attributeCount();
                } else if (e == XmlEvent.END_ELEMENT) {
                    h = h * 31 + c.localName().hashCode();
                } else {
                    h = h * 31 + e.ordinal();
                }
            }
        }
        return h;
    }

    public static long rawEventsStrings(XmlCursor c) {
        long h = 1;
        try (c) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT; e = c.next()) {
                switch (e) {
                    case START_ELEMENT -> {
                        h = h * 31 + c.localName().hashCode() + 7L * c.namespaceUri().hashCode();
                        for (int i = 0, n = c.attributeCount(); i < n; i++) {
                            h = h * 31 + c.attributeLocalName(i).hashCode() + c.attributeValue(i).asString().hashCode();
                        }
                    }
                    case END_ELEMENT -> h = h * 31 + c.localName().hashCode();
                    case TEXT, CDATA, COMMENT -> h = h * 31 + c.text().asString().hashCode();
                    case PROCESSING_INSTRUCTION -> h = h * 31 + c.piTarget().hashCode() + c.text().asString().hashCode();
                    default -> h = h * 31 + e.ordinal();
                }
            }
        }
        return h;
    }
}
