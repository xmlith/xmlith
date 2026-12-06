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
package io.github.xmlith.binding.spi;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlWriter;

/**
 * The only object generated codecs write to. Wraps a strict {@link XmlWriter} (no namespace repair): the
 * writer validates names, characters, nesting and namespace consistency, this class chooses namespace declarations
 * deterministically. Elements always use the default namespace (declared, or undeclared with {@code xmlns=""}, only
 * where it changes); namespaced attributes use an in-scope prefix or a generated one ({@code xsi} for the XML Schema
 * instance namespace, else {@code ns1}, {@code ns2}, ... in document order). Single-threaded, one per document.
 */
public final class BindingWriter {
    public static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    private final XmlWriter w;
    /** The engine writer's leaf-element fast path, when available. */
    private final io.github.xmlith.core.internal.Utf8XmlWriter fast;
    private final int maxDepth;
    private String[] defaults = new String[16];
    private int[] bindingStart = new int[16];
    private int depth;
    private String[] bPrefix = new String[8];
    private String[] bUri = new String[8];
    private int bindings;
    private int generated;
    private final char[] digits = new char[20];
    private final char[] decimal = new char[64];

    private java.util.List<String> rootNamespaces = java.util.List.of();

    public BindingWriter(XmlWriter writer, int maxDepth) {
        this.w = writer;
        this.fast = writer instanceof io.github.xmlith.core.internal.Utf8XmlWriter u ? u : null;
        this.maxDepth = maxDepth;
        defaults[0] = "";
    }

    /** As above; {@code rootNamespaces} are declared on the first (root) element (see XmlCodec.rootNamespaces). */
    public BindingWriter(XmlWriter writer, int maxDepth, java.util.List<String> rootNamespaces) {
        this(writer, maxDepth);
        this.rootNamespaces = rootNamespaces;
    }

    public XmlWriter writer() {
        return w;
    }


    public void start(String uri, String local) {
        if (depth >= maxDepth) {
            throw new XmlException(XmlErrorCode.BIND_DEPTH_LIMIT, "object graph nested deeper than maxDepth " + maxDepth
                    + " (cyclic reference?)", XmlLocation.UNKNOWN, maxDepth, null);
        }
        String inherited = defaults[depth];
        w.writeStartElement(uri, local, "");
        depth++;
        if (depth == defaults.length) {
            defaults = java.util.Arrays.copyOf(defaults, depth * 2);
            bindingStart = java.util.Arrays.copyOf(bindingStart, depth * 2);
        }
        bindingStart[depth] = bindings;
        if (uri.equals(inherited)) {
            defaults[depth] = inherited;
        } else {
            w.writeNamespace("", uri);
            defaults[depth] = uri;
        }
        if (depth == 1 && !rootNamespaces.isEmpty()) {
            for (int i = 0; i < rootNamespaces.size(); i++) {
                prefixFor(rootNamespaces.get(i));
            }
            rootNamespaces = java.util.List.of();
        }
    }

    public void end() {
        w.writeEndElement();
        bindings = bindingStart[depth];
        depth--;
    }

    private String prefixFor(String uri) {
        for (int i = bindings - 1; i >= 0; i--) {
            if (bUri[i].equals(uri)) {
                return bPrefix[i];
            }
        }
        String p = uri.equals(XSI) ? "xsi" : "ns" + (++generated);
        if (bindings == bUri.length) {
            bUri = java.util.Arrays.copyOf(bUri, bindings * 2);
            bPrefix = java.util.Arrays.copyOf(bPrefix, bindings * 2);
        }
        bUri[bindings] = uri;
        bPrefix[bindings] = p;
        bindings++;
        w.writeNamespace(p, uri);
        return p;
    }


    public void attribute(String uri, String local, String value) {
        if (uri.isEmpty()) {
            w.writeAttribute(local, value);
        } else {
            w.writeAttribute(uri, local, prefixFor(uri), value);
        }
    }

    public void nilAttribute() {
        w.writeAttribute(XSI, "nil", prefixFor(XSI), "true");
    }


    public void text(String s) {
        w.writeText(s);
    }

    public void text(long v) {
        int p = digits(v);
        w.writeText(digits, p, digits.length - p);
    }

    /** Decimal digits of {@code v} into the end of {@link #digits}; returns the start index. */
    private int digits(long v) {
        char[] d = digits;
        int p = d.length;
        boolean neg = v < 0;
        if (!neg) {
            v = -v;
        }
        do {
            d[--p] = (char) ('0' - (v % 10));
            v /= 10;
        } while (v != 0);
        if (neg) {
            d[--p] = '-';
        }
        return p;
    }

    public void text(boolean v) {
        w.writeText(v ? "true" : "false");
    }

    public void text(double v) {
        w.writeText(Values.format(v));
    }

    public void text(float v) {
        w.writeText(Values.format(v));
    }

    public void text(BigDecimal v) {
        int len = Values.formatPlain(v, decimal);
        if (len >= 0) {
            w.writeText(decimal, 0, len);
        } else {
            w.writeText(Values.format(v));
        }
    }

    public void text(BigInteger v) {
        w.writeText(Values.format(v));
    }

    public void text(LocalDate v) {
        w.writeText(Values.format(v));
    }

    public void text(LocalDateTime v) {
        w.writeText(Values.format(v));
    }

    public void text(OffsetDateTime v) {
        w.writeText(Values.format(v));
    }


    /** Leaf element through the writer fast path when the namespace is the in-scope default (identical bytes). */
    private boolean leaf(String uri, String local, CharSequence v) {
        return fast != null && depth < maxDepth && fast.writeSimpleElement(uri, local, v);
    }

    public void element(String uri, String local, String v) {
        if (leaf(uri, local, v)) {
            return;
        }
        start(uri, local);
        if (!v.isEmpty()) {
            w.writeText(v);
        }
        end();
    }

    public void element(String uri, String local, long v) {
        if (fast != null && depth < maxDepth) {
            int p = digits(v);
            if (fast.writeSimpleElement(uri, local, digits, p, digits.length - p)) {
                return;
            }
        }
        start(uri, local);
        text(v);
        end();
    }

    public void element(String uri, String local, boolean v) {
        if (leaf(uri, local, v ? "true" : "false")) {
            return;
        }
        start(uri, local);
        text(v);
        end();
    }

    public void element(String uri, String local, double v) {
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void element(String uri, String local, float v) {
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void element(String uri, String local, BigDecimal v) {
        int len = Values.formatPlain(v, decimal); // same lexical form as toPlainString, no strings (A2)
        if (len >= 0) {
            if (fast != null && depth < maxDepth && fast.writeSimpleElement(uri, local, decimal, 0, len)) {
                return;
            }
            start(uri, local);
            w.writeText(decimal, 0, len);
            end();
            return;
        }
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void element(String uri, String local, BigInteger v) {
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void element(String uri, String local, LocalDate v) {
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void element(String uri, String local, LocalDateTime v) {
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void element(String uri, String local, OffsetDateTime v) {
        String lexical = Values.format(v);
        if (leaf(uri, local, lexical)) {
            return;
        }
        start(uri, local);
        w.writeText(lexical);
        end();
    }

    public void nilElement(String uri, String local) {
        start(uri, local);
        nilAttribute();
        end();
    }


    public XmlException requiredNull(String member, String type) {
        return new XmlException(XmlErrorCode.BIND_INVALID_VALUE, "required " + member + " of " + type + " is null",
                XmlLocation.UNKNOWN);
    }

    public XmlException nullItem(String member, String type) {
        return new XmlException(XmlErrorCode.BIND_INVALID_VALUE, "list " + member + " of " + type + " contains null",
                XmlLocation.UNKNOWN);
    }
}
