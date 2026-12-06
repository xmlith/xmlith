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

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Writes well-formed XML bytes and, in lock step, reports the <em>logical</em> semantic events
 * to an {@link EventSink}. The sink therefore receives the expected parse result computed from
 * the generator model, independently of any XML parser (an independent oracle).
 *
 * <p>Serialization variants (character references, CRLF line ends, raw whitespace in attribute
 * values, {@code &gt;}) are chosen by the seeded random source so that equal logical content
 * is exercised through different lexical forms.
 */
public final class XmlEmitter implements AutoCloseable {

    /** Lexical variation knobs; all probabilities in [0,1]. */
    public record Style(double charRefProbability, double crlfProbability, double rawAttrWhitespaceProbability,
                        double gtEscapeProbability, boolean singleQuoteAttributes) {
        public static final Style PLAIN = new Style(0, 0, 0, 0, false);
    }

    public record NsDecl(String prefix, String uri) {
    }

    public record GAttr(String prefix, String localName, String namespaceUri, String value) {
        public static GAttr plain(String localName, String value) {
            return new GAttr("", localName, "", value);
        }
    }

    private record Open(String qname, String ns, String local) {
    }

    private final OutputStream out;
    private final EventSink sink;
    private final SplittableRandom rnd;
    private final Style style;
    private final MessageDigest sha;
    private final byte[] buf = new byte[1 << 16];
    private int pos;
    private long bytes;
    private final Deque<Open> stack = new ArrayDeque<>();
    private boolean rootClosed;
    private long elements;
    /** Logical ']' characters at the end of the previous text() output; reset by any other output. */
    private int trailingBrackets;

    public XmlEmitter(OutputStream out, EventSink sink, SplittableRandom rnd, Style style) {
        this.out = out;
        this.sink = sink;
        this.rnd = rnd;
        this.style = style;
        try {
            this.sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public long bytesWritten() {
        return bytes + pos;
    }

    public long elements() {
        return elements;
    }

    public int depth() {
        return stack.size();
    }

    public String sha256Hex() {
        flushBuffer();
        return java.util.HexFormat.of().formatHex(sha.digest());
    }


    public void declaration() {
        raw("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
    }

    public void startDocument() {
        sink.startDocument();
    }

    public void endDocument() {
        if (!stack.isEmpty()) {
            throw new IllegalStateException("unclosed elements: " + stack.size());
        }
        sink.endDocument();
        flushBuffer();
    }

    public void start(String prefix, String local, String ns, List<NsDecl> decls, List<GAttr> attrs) {
        trailingBrackets = 0;
        String qname = prefix.isEmpty() ? local : prefix + ':' + local;
        raw("<");
        raw(qname);
        for (NsDecl d : decls) {
            raw(" ");
            raw(d.prefix().isEmpty() ? "xmlns" : "xmlns:" + d.prefix());
            raw("=\"");
            attrValue(d.uri(), false);
            raw("\"");
        }
        List<EventSink.Attr> logical = new ArrayList<>(attrs.size());
        for (GAttr a : attrs) {
            raw(" ");
            raw(a.prefix().isEmpty() ? a.localName() : a.prefix() + ':' + a.localName());
            boolean sq = style.singleQuoteAttributes() && rnd.nextBoolean();
            raw(sq ? "='" : "=\"");
            attrValue(a.value(), sq);
            raw(sq ? "'" : "\"");
            logical.add(new EventSink.Attr(a.namespaceUri(), a.localName(), a.value()));
        }
        raw(">");
        stack.push(new Open(qname, ns, local));
        elements++;
        sink.startElement(ns, local, logical);
    }

    public void start(String local, List<GAttr> attrs) {
        start("", local, "", List.of(), attrs);
    }

    /** Writes an empty-element tag {@code <x .../>}. */
    public void empty(String prefix, String local, String ns, List<NsDecl> decls, List<GAttr> attrs) {
        start(prefix, local, ns, decls, attrs);
        // rewrite trailing '>' into '/>': it is still in the buffer (start always ends with raw(">"))
        pos--;
        raw("/>");
        Open o = stack.pop();
        sink.endElement(o.ns(), o.local());
    }

    public void end() {
        trailingBrackets = 0;
        Open o = stack.pop();
        raw("</");
        raw(o.qname());
        raw(">");
        sink.endElement(o.ns(), o.local());
        if (stack.isEmpty()) {
            rootClosed = true;
        }
    }

    /** Leaf element with text content: {@code <q>text</q>}. */
    public void leaf(String prefix, String local, String ns, String text) {
        start(prefix, local, ns, List.of(), List.of());
        text(text);
        end();
    }


    /** Character data inside the document element; logical value given, serialization varies. */
    public void text(String logical) {
        requireInsideRoot();
        if (logical.isEmpty()) {
            return;
        }
        int rb = trailingBrackets;
        for (int i = 0; i < logical.length(); ) {
            int cp = logical.codePointAt(i);
            i += Character.charCount(cp);
            switch (cp) {
                case '&' -> raw("&amp;");
                case '<' -> raw("&lt;");
                case '>' -> {
                    if (rb >= 2 || rnd.nextDouble() < style.gtEscapeProbability()) {
                        raw("&gt;");
                    } else {
                        raw(">");
                    }
                }
                case '\r' -> raw("&#13;");
                case '\n' -> {
                    double r = rnd.nextDouble();
                    if (r < style.crlfProbability()) {
                        raw("\r\n");
                    } else if (r < style.crlfProbability() + style.charRefProbability() / 4) {
                        raw("&#10;");
                    } else {
                        raw("\n");
                    }
                }
                default -> codePoint(cp, true);
            }
            rb = cp == ']' ? rb + 1 : 0;
        }
        trailingBrackets = rb;
        sink.characters(logical);
    }

    /** Whitespace text; inside the root it is semantic character data, outside it is not reported. */
    public void whitespace(String ws) {
        trailingBrackets = 0;
        raw(ws);
        if (!stack.isEmpty()) {
            sink.characters(ws);
        }
    }

    public void cdata(String logical) {
        trailingBrackets = 0;
        requireInsideRoot();
        if (logical.contains("]]>")) {
            throw new IllegalArgumentException("CDATA content must not contain ]]>");
        }
        raw("<![CDATA[");
        for (int i = 0; i < logical.length(); ) {
            int cp = logical.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') {
                throw new IllegalArgumentException("logical CDATA cannot contain CR");
            }
            if (cp == '\n' && rnd.nextDouble() < style.crlfProbability()) {
                raw("\r\n");
            } else {
                codePoint(cp, false);
            }
        }
        raw("]]>");
        sink.characters(logical);
    }

    public void comment(String text) {
        trailingBrackets = 0;
        if (text.contains("--") || text.endsWith("-")) {
            throw new IllegalArgumentException("invalid comment content");
        }
        raw("<!--");
        rawText(text);
        raw("-->");
        sink.comment(text);
    }

    public void pi(String target, String data) {
        trailingBrackets = 0;
        if (data.contains("?>")) {
            throw new IllegalArgumentException("invalid PI data");
        }
        raw("<?");
        raw(target);
        if (!data.isEmpty()) {
            raw(" ");
            rawText(data);
        }
        raw("?>");
        sink.processingInstruction(target, data);
    }


    private void requireInsideRoot() {
        if (stack.isEmpty()) {
            throw new IllegalStateException("character data outside the document element");
        }
    }

    private void attrValue(String logical, boolean singleQuoted) {
        for (int i = 0; i < logical.length(); ) {
            int cp = logical.codePointAt(i);
            i += Character.charCount(cp);
            switch (cp) {
                case '&' -> raw("&amp;");
                case '<' -> raw("&lt;");
                case '"' -> raw(singleQuoted ? "\"" : "&quot;");
                case '\'' -> raw(singleQuoted ? "&apos;" : "'");
                case '\t' -> raw("&#9;");
                case '\n' -> raw("&#10;");
                case '\r' -> raw("&#13;");
                case ' ' -> {
                    double r = rnd.nextDouble();
                    double p = style.rawAttrWhitespaceProbability();
                    if (r < p / 3) {
                        raw("\t");
                    } else if (r < 2 * p / 3) {
                        raw("\n");
                    } else if (r < p) {
                        raw("\r\n"); // CRLF normalizes to one LF, then to one space
                    } else {
                        raw(" ");
                    }
                }
                default -> codePoint(cp, true);
            }
        }
    }

    /** Writes text verbatim (comments, PIs): no references allowed there. */
    private void rawText(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') {
                throw new IllegalArgumentException("logical comment/PI cannot contain CR");
            }
            codePoint(cp, false);
        }
    }

    private void codePoint(int cp, boolean refAllowed) {
        if (refAllowed && cp > ' ' && style.charRefProbability() > 0 && rnd.nextDouble() < style.charRefProbability()) {
            raw(rnd.nextBoolean() ? "&#x" + Integer.toHexString(cp).toUpperCase() + ";" : "&#" + cp + ";");
            return;
        }
        if (cp < 0x80) {
            put((byte) cp);
        } else if (cp < 0x800) {
            put((byte) (0xC0 | (cp >> 6)));
            put((byte) (0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            put((byte) (0xE0 | (cp >> 12)));
            put((byte) (0x80 | ((cp >> 6) & 0x3F)));
            put((byte) (0x80 | (cp & 0x3F)));
        } else {
            put((byte) (0xF0 | (cp >> 18)));
            put((byte) (0x80 | ((cp >> 12) & 0x3F)));
            put((byte) (0x80 | ((cp >> 6) & 0x3F)));
            put((byte) (0x80 | (cp & 0x3F)));
        }
    }

    /** ASCII-only markup. */
    public void raw(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x80) {
                codePoint(s.codePointAt(i), false);
                if (Character.isHighSurrogate(c)) {
                    i++;
                }
            } else {
                put((byte) c);
            }
        }
    }

    /** Raw bytes (used only to build deliberately malformed fixtures). */
    public void rawBytes(byte[] b) {
        for (byte x : b) {
            put(x);
        }
    }

    private void put(byte b) {
        if (pos == buf.length) {
            flushBuffer();
        }
        buf[pos++] = b;
    }

    private void flushBuffer() {
        if (pos == 0) {
            return;
        }
        sha.update(buf, 0, pos);
        try {
            out.write(buf, 0, pos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        bytes += pos;
        pos = 0;
    }

    public boolean rootClosed() {
        return rootClosed;
    }

    @Override
    public void close() {
        flushBuffer();
        try {
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }
}
