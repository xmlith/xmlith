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
 * Immutable writer options.
 *
 * @param repairNamespaces   declare missing bindings automatically with deterministic
 *                           generated prefixes ({@code ns0}, {@code ns1}, ...)
 * @param selfClosingEmpty   write empty elements as {@code <a/>} instead of {@code <a></a>}
 * @param splitCData         split CDATA content containing {@code ]]>} into adjacent sections
 *                           instead of rejecting it
 * @param maxOutputBytes     output byte budget
 */
public record XmlWriterOptions(boolean repairNamespaces, boolean selfClosingEmpty, boolean splitCData,
                               long maxOutputBytes, String encoding) {
    /** Output encodings: UTF-8 (default), UTF-16 (big-endian with byte order mark), UTF-16BE, UTF-16LE (no BOM). */
    public static final java.util.List<String> ENCODINGS = java.util.List.of("UTF-8", "UTF-16", "UTF-16BE", "UTF-16LE");

    public XmlWriterOptions {
        if (maxOutputBytes <= 0) {
            throw new IllegalArgumentException("maxOutputBytes must be positive");
        }
        java.util.Objects.requireNonNull(encoding, "encoding");
        String up = encoding.toUpperCase(java.util.Locale.ROOT);
        if (!ENCODINGS.contains(up)) {
            throw new IllegalArgumentException("unsupported output encoding " + encoding + " (supported: " + ENCODINGS + ")");
        }
        encoding = up;
    }

    public XmlWriterOptions(boolean repairNamespaces, boolean selfClosingEmpty, boolean splitCData, long maxOutputBytes) {
        this(repairNamespaces, selfClosingEmpty, splitCData, maxOutputBytes, "UTF-8");
    }

    public static XmlWriterOptions defaults() {
        return new XmlWriterOptions(false, true, false, XmlLimits.secureDefaults().maxOutputBytes(), "UTF-8");
    }

    public XmlWriterOptions withRepairNamespaces(boolean v) {
        return new XmlWriterOptions(v, selfClosingEmpty, splitCData, maxOutputBytes, encoding);
    }

    public XmlWriterOptions withSelfClosingEmpty(boolean v) {
        return new XmlWriterOptions(repairNamespaces, v, splitCData, maxOutputBytes, encoding);
    }

    public XmlWriterOptions withSplitCData(boolean v) {
        return new XmlWriterOptions(repairNamespaces, selfClosingEmpty, v, maxOutputBytes, encoding);
    }

    public XmlWriterOptions withMaxOutputBytes(long v) {
        return new XmlWriterOptions(repairNamespaces, selfClosingEmpty, splitCData, v, encoding);
    }

    /** Output encoding; the XML declaration written by the writer names it. */
    public XmlWriterOptions withEncoding(String v) {
        return new XmlWriterOptions(repairNamespaces, selfClosingEmpty, splitCData, maxOutputBytes, v);
    }
}
