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
package io.github.xmlith;

/**
 * Pull cursor over one XML document. Confined to one thread; not reusable after close.
 *
 * <p><b>States:</b> OPEN until {@link XmlEvent#END_DOCUMENT} is returned (COMPLETED), a
 * parse failure (FAILED) or {@link #close()} (CLOSED). After FAILED or CLOSED every method
 * other than {@code close()} throws {@link IllegalStateException}; after COMPLETED, accessors
 * for the END_DOCUMENT event remain valid but {@link #next()} throws
 * {@link IllegalStateException}. A failure is terminal: the first error is preserved as the
 * cause of later state errors. {@code close()} is idempotent.
 *
 * <p><b>Validity:</b> the document is well-formed under the declared profile only once
 * {@code next()} returned END_DOCUMENT. Events delivered earlier are provisional.
 *
 * <p><b>Accessors</b> throw {@link IllegalStateException} when called for an event that does
 * not carry the requested data (for example {@link #name()} on TEXT).
 */
public interface XmlCursor extends AutoCloseable {

    /** Advances to the next event. The first call returns START_DOCUMENT. */
    XmlEvent next() throws XmlException;

    /** Current event, or {@code null} before the first {@link #next()}. */
    XmlEvent event();

    /** Element nesting depth: 1 for the document element's START/END, 0 outside it. */
    int depth();


    XmlName name();

    String localName();

    /** Namespace URI or the empty string for no namespace. */
    String namespaceUri();

    /** Prefix or the empty string. */
    String prefix();


    int attributeCount();

    XmlName attributeName(int index);

    String attributeLocalName(int index);

    String attributeNamespaceUri(int index);

    String attributePrefix(int index);

    ValueView attributeValue(int index);

    /** Index of the attribute with this expanded name, or -1. */
    int attributeIndex(String namespaceUri, String localName);


    int namespaceDeclarationCount();

    /** Declared prefix, or the empty string for a default namespace declaration. */
    String namespaceDeclarationPrefix(int index);

    /** Declared URI; the empty string undeclares the default namespace. */
    String namespaceDeclarationUri(int index);

    /** In-scope namespace URI for a prefix ({@code ""} = default), or {@code null} if unbound. */
    String namespaceUriForPrefix(String prefix);


    ValueView text();

    /** Target of the current PROCESSING_INSTRUCTION. */
    String piTarget();


    /** Location of the start of the current event (its {@code <} or first text byte). */
    XmlLocation location();

    /**
     * From START_ELEMENT, consumes the element's entire content with full well-formedness
     * checking and leaves the cursor on the matching END_ELEMENT.
     */
    void skipSubtree() throws XmlException;

    @Override
    void close() throws XmlException;
}
