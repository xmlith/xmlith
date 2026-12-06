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

import java.util.List;

/**
 * Engine-neutral semantic event stream used for correctness oracles. Producers report text
 * exactly as the parser delivered it (possibly split); consumers decide how to coalesce.
 * Whitespace outside the document element must not be reported as characters.
 */
public interface EventSink {
    record Attr(String namespaceUri, String localName, String value) {
    }

    void startDocument();

    /** Attributes exclude namespace declarations. Empty string = no namespace. */
    void startElement(String namespaceUri, String localName, List<Attr> attributes);

    void characters(char[] chars, int offset, int length);

    default void characters(CharSequence s) {
        char[] c = s.toString().toCharArray();
        characters(c, 0, c.length);
    }

    void comment(String text);

    void processingInstruction(String target, String data);

    void endElement(String namespaceUri, String localName);

    void endDocument();
}
