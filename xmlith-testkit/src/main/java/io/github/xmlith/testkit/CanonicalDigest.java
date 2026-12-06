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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Canonical semantic event digest, contract version 1 (frozen, see docs/performance/methodology.md).
 *
 * <p>Record stream hashed with SHA-256; {@code str(s)} = 4-byte big-endian UTF-8 length + UTF-8
 * bytes, {@code int} = 4-byte big-endian.
 * <pre>
 *   'D'                                        start document
 *   'S' str(ns) str(local) int(n) n*(str(ns) str(local) str(value))   attributes sorted by (ns, local)
 *   'T' str(text)      maximal run of adjacent character data (TEXT + CDATA), non-empty
 *   'C' str(text)      comment            (only in mode FULL)
 *   'P' str(target) str(data)             (only in mode FULL)
 *   'E' str(ns) str(local)
 *   'Z' int(elements) int(attributes)     end document
 * </pre>
 * Comments and processing instructions always terminate a pending text run, whether or not
 * they are hashed. Prefixes and namespace declarations are lexical and are excluded.
 */
public final class CanonicalDigest implements EventSink {
    public enum Mode { FULL, NO_COMMENTS_PIS }

    private static final Comparator<Attr> ATTR_ORDER =
            Comparator.comparing(Attr::namespaceUri).thenComparing(Attr::localName);

    private final Mode mode;
    private final MessageDigest sha;
    private final StringBuilder pendingText = new StringBuilder();
    private final List<String> trace;
    private final int traceLimit;
    private final byte[] intBuf = new byte[4];
    private long elements;
    private long attributes;
    private boolean ended;

    public CanonicalDigest() {
        this(Mode.FULL, 0);
    }

    public CanonicalDigest(Mode mode, int traceLimit) {
        this.mode = mode;
        try {
            this.sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        this.traceLimit = traceLimit;
        this.trace = traceLimit > 0 ? new ArrayList<>() : null;
    }

    @Override
    public void startDocument() {
        sha.update((byte) 'D');
        trace("D");
    }

    @Override
    public void startElement(String ns, String local, List<Attr> attrs) {
        flushText();
        elements++;
        attributes += attrs.size();
        sha.update((byte) 'S');
        str(ns);
        str(local);
        List<Attr> sorted = attrs;
        if (attrs.size() > 1) {
            sorted = new ArrayList<>(attrs);
            sorted.sort(ATTR_ORDER);
        }
        integer(sorted.size());
        StringBuilder t = trace != null ? new StringBuilder("S {" + ns + "}" + local) : null;
        for (Attr a : sorted) {
            str(a.namespaceUri());
            str(a.localName());
            str(a.value());
            if (t != null) {
                t.append(" {").append(a.namespaceUri()).append('}').append(a.localName()).append("=\"")
                        .append(escape(a.value())).append('"');
            }
        }
        if (t != null) {
            trace(t.toString());
        }
    }

    @Override
    public void characters(char[] chars, int offset, int length) {
        pendingText.append(chars, offset, length);
    }

    @Override
    public void characters(CharSequence s) {
        pendingText.append(s);
    }

    @Override
    public void comment(String text) {
        flushText();
        if (mode == Mode.FULL) {
            sha.update((byte) 'C');
            str(text);
            trace("C " + escape(text));
        }
    }

    @Override
    public void processingInstruction(String target, String data) {
        flushText();
        if (mode == Mode.FULL) {
            sha.update((byte) 'P');
            str(target);
            str(data);
            trace("P " + target + " " + escape(data));
        }
    }

    @Override
    public void endElement(String ns, String local) {
        flushText();
        sha.update((byte) 'E');
        str(ns);
        str(local);
        trace("E {" + ns + "}" + local);
    }

    @Override
    public void endDocument() {
        flushText();
        sha.update((byte) 'Z');
        integer((int) elements);
        integer((int) attributes);
        trace("Z " + elements + " " + attributes);
        ended = true;
    }

    private void flushText() {
        if (pendingText.length() > 0) {
            String s = pendingText.toString();
            pendingText.setLength(0);
            sha.update((byte) 'T');
            str(s);
            trace("T " + escape(s));
        }
    }

    /** Hex SHA-256; only valid after {@link #endDocument()}. */
    public String hex() {
        if (!ended) {
            throw new IllegalStateException("document not ended");
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    public long elements() {
        return elements;
    }

    public long attributes() {
        return attributes;
    }

    public List<String> trace() {
        return trace == null ? List.of() : List.copyOf(trace);
    }

    private void str(String s) {
        byte[] b = strictUtf8(s);
        integer(b.length);
        sha.update(b);
    }

    /** UTF-8 encoding that refuses unpaired surrogates instead of substituting '?'. */
    static byte[] strictUtf8(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isSurrogate(c)) {
                if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                    i++;
                } else {
                    throw new IllegalArgumentException("unpaired surrogate at index " + i);
                }
            }
        }
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private void integer(int v) {
        intBuf[0] = (byte) (v >>> 24);
        intBuf[1] = (byte) (v >>> 16);
        intBuf[2] = (byte) (v >>> 8);
        intBuf[3] = (byte) v;
        sha.update(intBuf);
    }

    private void trace(String line) {
        if (trace != null && trace.size() < traceLimit) {
            trace.add(line);
        }
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\\' -> sb.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /** Convenience: digest bytes of an already-assembled record stream (testing helper). */
    static byte[] utf8(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(s.getBytes(StandardCharsets.UTF_8));
        return o.toByteArray();
    }
}
