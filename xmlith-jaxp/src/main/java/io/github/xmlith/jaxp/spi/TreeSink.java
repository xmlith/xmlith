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
package io.github.xmlith.jaxp.spi;

/**
 * Receives a document as tree-building events from {@link NativeTrees} (native cursor or screened caller DOM).
 * Order per element: {@code startElement}, its {@code namespace} declarations, its {@code attribute}s, content,
 * {@code endElement}. Adjacent text and CDATA arrive merged as one {@code text} call (XPath data model). Text outside
 * the document element is never delivered. Implementations wrap their own checked exceptions.
 */
public interface TreeSink {
    void startElement(String namespaceUri, String localName, String prefix);

    void namespace(String prefix, String namespaceUri);

    void attribute(String namespaceUri, String localName, String prefix, String value);

    void text(String text);

    void comment(String text);

    void processingInstruction(String target, String data);

    void endElement();

    void endDocument();
}
