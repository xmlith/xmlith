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
 * Streaming UTF-8 XML writer. Confined to one thread.
 *
 * <p>The writer enforces well-formed output: names and characters are validated, text and
 * attribute values are escaped, attributes are only accepted directly after a start element,
 * duplicate expanded attribute names, undeclared prefixes (unless namespace repair is
 * enabled), multiple document elements and unmatched end calls are rejected with
 * {@link XmlErrorCategory#WRITER_ERROR}. A writer failure is terminal.
 *
 * <p>Carriage returns in text and attribute values, and tabs and newlines in attribute
 * values, are written as character references so that re-parsing yields the same value.
 * The writer never indents, trims or reorders content.
 */
public interface XmlWriter extends AutoCloseable {

    /** Writes the XML declaration {@code <?xml version="1.0" encoding="UTF-8"?>}. Optional. */
    void writeXmlDeclaration() throws XmlException;

    /** Starts an element in no namespace. */
    void writeStartElement(String localName) throws XmlException;

    /**
     * Starts an element. {@code prefix} is {@code ""} for the default namespace. Without
     * namespace repair the binding must be in scope or declared with
     * {@link #writeNamespace(String, String)} before the start tag is completed.
     */
    void writeStartElement(String namespaceUri, String localName, String prefix) throws XmlException;

    /** Declares a namespace on the current start tag; {@code prefix ""} = default namespace. */
    void writeNamespace(String prefix, String namespaceUri) throws XmlException;

    /** Attribute in no namespace. */
    void writeAttribute(String localName, CharSequence value) throws XmlException;

    /** Namespaced attribute; a non-empty namespace requires a non-empty prefix. */
    void writeAttribute(String namespaceUri, String localName, String prefix, CharSequence value) throws XmlException;

    void writeText(CharSequence text) throws XmlException;

    void writeText(char[] chars, int offset, int length) throws XmlException;

    /** Writes the normalized value of a view (no intermediate String). */
    void writeText(ValueView value) throws XmlException;

    /** CDATA section; content containing {@code ]]>} is split or rejected per options. */
    void writeCData(CharSequence text) throws XmlException;

    void writeComment(CharSequence text) throws XmlException;

    void writeProcessingInstruction(String target, CharSequence data) throws XmlException;

    void writeEndElement() throws XmlException;

    /** Closes all open elements and verifies that a document element was written. */
    void writeEndDocument() throws XmlException;

    /** Number of bytes produced so far (including buffered bytes). */
    long bytesWritten();

    void flush() throws XmlException;

    /** Flushes and releases the writer; closes the sink only if the writer owns it. Idempotent. */
    @Override
    void close() throws XmlException;
}
