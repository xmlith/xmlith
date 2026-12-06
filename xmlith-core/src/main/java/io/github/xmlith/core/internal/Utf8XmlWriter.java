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
package io.github.xmlith.core.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.ValueView;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;

/**
 * Well-formedness-enforcing UTF-8 writer. A start tag is buffered until its content
 * begins so that namespace declarations and attributes may arrive in any order and namespace
 * repair can add declarations deterministically.
 */
public final class Utf8XmlWriter implements XmlWriter {
    private static final int ST_START = 0;     // nothing written
    private static final int ST_PROLOG = 1;    // declaration / misc written, no root yet
    private static final int ST_CONTENT = 2;   // inside the document element
    private static final int ST_EPILOG = 3;    // document element closed
    private static final int ST_FAILED = 4;
    private static final int ST_CLOSED = 5;

    private final OutputStream out;
    private final XmlWriterOptions options;
    private final boolean closeStream;
    private final byte[] buf = new byte[8192];
    private int n;
    private long flushed;
    /** Output limit and effective buffer capacity: {@code n} never exceeds {@code maxOutput - flushed}. */
    private final long maxOutput;
    private int cap;
    /** Lower bound of the serialized size of the pending start tag's attributes and declarations. */
    private long pendingBytes;
    private java.util.HashSet<String> pendingNames;
    // UTF-16 output: the writer serializes UTF-8 internally and transcodes complete sequences on drain
    private final boolean utf16;
    private final boolean bigEndian;
    private boolean bomPending;
    private byte[] enc;
    private long encoded;
    private int state = ST_START;
    private XmlException failure;

    // open element stack
    private final List<String> stackQName = new ArrayList<>();
    private int[] nsMarks = new int[16]; // namespace-binding mark per open element (parallel to stackQName)
    // namespace bindings (prefix, uri), innermost last
    private final List<String> bindPrefix = new ArrayList<>();
    private final List<String> bindUri = new ArrayList<>();
    private int generated;

    // pending start tag
    private boolean pending;
    private String pUri;
    private String pLocal;
    private String pPrefix;
    private final Rows pAttrs = new Rows(4);   // {uri, local, prefix, value}
    private final Rows pDecls = new Rows(2);   // {prefix, uri}

    /**
     * Pending attribute / declaration rows, reused across start tags (A2: no array per attribute). A row returned by
     * {@link #get} stays the same object until {@link #clear}, so identity comparisons between rows remain valid.
     */
    private static final class Rows {
        private final int width;
        private String[][] rows = new String[8][];
        private int size;

        Rows(int width) {
            this.width = width;
        }

        int size() {
            return size;
        }

        String[] get(int i) {
            return rows[i];
        }

        private String[] next() {
            if (size == rows.length) {
                rows = java.util.Arrays.copyOf(rows, size * 2);
            }
            String[] r = rows[size];
            if (r == null) {
                r = rows[size] = new String[width];
            }
            size++;
            return r;
        }

        void add(String a, String b) {
            String[] r = next();
            r[0] = a;
            r[1] = b;
        }

        void add(String a, String b, String c, String d) {
            String[] r = next();
            r[0] = a;
            r[1] = b;
            r[2] = c;
            r[3] = d;
        }

        void clear() {
            for (int i = 0; i < size; i++) {
                java.util.Arrays.fill(rows[i], null); // no retention of attribute values
            }
            size = 0;
        }
    }

    // Bounded identity cache of URIs already validated by this writer (Strings are immutable)
    private final String[] okUris = new String[64];

    /**
     * Amendment (A1, bounded in bytes): process-wide identity cache of validated NCNames with their
     * UTF-8 bytes. An entry exists only for a String instance of at most {@link #MAX_CACHED_NAME_CHARS} chars that passed
     * {@link XmlChars#isNCName}; longer names are validated and encoded on every use and never retained. Entries are
     * immutable (final fields), so a racy overwrite by another thread only loses a cache entry, never pairs a name with
     * other bytes. Identity, not equality: an equal but different String is validated again.
     * <p>
     * Capacity: {@link #NAME_CACHE_SLOTS} slots of at most {@link #MAX_ENTRY_BYTES} each (the slot array included,
     * {@link #MAX_RETAINED_BYTES} ≈ 220 KiB per process, whatever the number of documents, writers or engines). This is a
     * fixed process-level capacity shared by all writers, outside the execution-managed memory budgets
     * ({@code maxWorkingMemoryBytes}, {@code MemoryBudget}), which account per-execution memory only.
     */
    private static final class Name {
        final String s;
        final byte[] utf8;

        Name(String s) {
            this.s = s;
            this.utf8 = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /** Longest name (UTF-16 chars) kept in the process-wide cache; longer names bypass it. */
    static final int MAX_CACHED_NAME_CHARS = 64;
    static final int NAME_CACHE_SLOTS = 512;
    /**
     * Worst-case retained bytes of one entry, uncompressed 64-bit references: Name (16 header + 2 × 8) 32, String
     * (16 + 8 + 4 + 1 + 1, aligned) 32, its value array (16 + 4, aligned 24, + 2 × 64 UTF-16 bytes) 152, the UTF-8 copy
     * (24 + 3 × 64: a BMP char is at most 3 bytes, a surrogate pair 4 for 2 chars) 216.
     */
    static final long MAX_ENTRY_BYTES = 32 + 32 + (24 + 2L * MAX_CACHED_NAME_CHARS) + (24 + 3L * MAX_CACHED_NAME_CHARS);
    /** Worst case of the whole cache: every slot full plus the slot array (16 + 8 per slot). */
    static final long MAX_RETAINED_BYTES = NAME_CACHE_SLOTS * MAX_ENTRY_BYTES + 16 + 8L * NAME_CACHE_SLOTS;

    private static final Name[] NAMES = new Name[NAME_CACHE_SLOTS];

    private static boolean validName(String s) {
        int h = s.hashCode() & (NAME_CACHE_SLOTS - 1);
        Name e = NAMES[h];
        if (e != null && e.s == s) {
            return true;
        }
        if (!XmlChars.isNCName(s)) {
            return false;
        }
        if (s.length() <= MAX_CACHED_NAME_CHARS) {
            NAMES[h] = new Name(s);
        }
        return true;
    }

    /** Test view: the retained names and the bytes their entries hold (String chars counted as 2 bytes each). */
    static long[] nameCacheUsage() {
        long entries = 0;
        long bytes = 0;
        for (Name e : NAMES) {
            if (e != null) {
                entries++;
                bytes += 32 + 32 + 24 + 2L * e.s.length() + 24 + e.utf8.length;
            }
        }
        return new long[] {entries, bytes + 16 + 8L * NAME_CACHE_SLOTS};
    }

    /** Test view: whether this String instance is a cache entry. */
    static boolean nameCached(String s) {
        for (Name e : NAMES) {
            if (e != null && e.s == s) {
                return true;
            }
        }
        return false;
    }

    /** Writes a name: one block copy when it is a cached validated name and fits the buffer, else byte by byte. */
    private void putName(String s) {
        Name e = NAMES[s.hashCode() & (NAME_CACHE_SLOTS - 1)];
        if (e != null && e.s == s) {
            byte[] b = e.utf8;
            if (cap - n >= b.length) {
                System.arraycopy(b, 0, buf, n, b.length);
                n += b.length;
                return;
            }
        }
        putAscii0(s);
    }

    /** Default namespace in scope after the pending start tag was closed, cached per binding change (A1). */
    private int bindVersion;
    private int defaultVersion = -1;
    private String defaultUri;

    private String defaultUri() {
        if (defaultVersion != bindVersion) {
            defaultUri = boundUri("");
            defaultVersion = bindVersion;
        }
        return defaultUri;
    }

    private char[] chunk;

    private void checkUri(String s) {
        int h = s.hashCode() & 63;
        if (okUris[h] == s) {
            return;
        }
        checkChars(s);
        okUris[h] = s;
    }

    public Utf8XmlWriter(OutputStream out, XmlWriterOptions options, boolean closeStream) {
        this.out = out;
        this.options = options;
        this.closeStream = closeStream;
        this.maxOutput = options.maxOutputBytes();
        this.utf16 = !options.encoding().equals("UTF-8");
        this.bigEndian = !options.encoding().equals("UTF-16LE");
        this.bomPending = options.encoding().equals("UTF-16");
        // UTF-8: the buffer capacity enforces the limit byte-exactly; UTF-16: the limit is checked on encoded bytes per drain
        this.cap = utf16 ? buf.length : (int) Math.min(buf.length, maxOutput);
    }


    private XmlException error(XmlErrorCode code, String msg) {
        return error(code, msg, -1);
    }

    private XmlException error(XmlErrorCode code, String msg, long limitValue) {
        XmlException e = new XmlException(code, msg, new XmlLocation(bytesWritten(), -1, -1), limitValue, null);
        if (state != ST_CLOSED) {
            state = ST_FAILED;
            failure = e;
        }
        return e;
    }

    private void usable() {
        if (state == ST_FAILED) {
            IllegalStateException ex = new IllegalStateException("writer failed; only close() is allowed");
            ex.initCause(failure);
            throw ex;
        }
        if (state == ST_CLOSED) {
            throw new IllegalStateException("writer closed");
        }
    }


    /**
     * Transcodes the complete UTF-8 sequences of the buffer to UTF-16 and writes them; an incomplete
     * trailing sequence stays buffered (unless {@code all}). Nothing is written if the encoded chunk
     * would exceed {@code maxOutputBytes}.
     */
    private void drainUtf16(boolean all) {
        int complete = all ? n : completeLength(buf, n);
        if (enc == null) {
            enc = new byte[buf.length * 2 + 2];
        }
        int e = 0;
        if (bomPending && complete > 0) {
            e = putUnit(0xFEFF, enc, e);
        }
        for (int i = 0; i < complete; ) {
            int cp = buf[i];
            if (cp >= 0) {
                i++;
            } else {
                long r = Utf8.decode(buf, i, complete); // multi-byte only (the writer emits valid UTF-8)
                cp = (int) (r >>> 8);
                i += (int) (r & 0xFF);
            }
            if (cp >= 0x10000) {
                e = putUnit(Character.highSurrogate(cp), enc, e);
                e = putUnit(Character.lowSurrogate(cp), enc, e);
            } else {
                e = putUnit(cp, enc, e);
            }
        }
        if (encoded + e > maxOutput) {
            throw outputLimit();
        }
        try {
            out.write(enc, 0, e);
        } catch (IOException x) {
            XmlException ex = new XmlException(XmlErrorCode.SINK_IO_ERROR, "write failed", XmlLocation.UNKNOWN, -1, x);
            state = ST_FAILED;
            failure = ex;
            throw ex;
        }
        if (e > 0) {
            bomPending = false;
        }
        encoded += e;
        flushed += complete;
        System.arraycopy(buf, complete, buf, 0, n - complete);
        n -= complete;
    }

    private int putUnit(int u, byte[] b, int e) {
        if (bigEndian) {
            b[e] = (byte) (u >>> 8);
            b[e + 1] = (byte) u;
        } else {
            b[e] = (byte) u;
            b[e + 1] = (byte) (u >>> 8);
        }
        return e + 2;
    }

    /** Length of the longest prefix of {@code b[0, n)} that ends on a UTF-8 sequence boundary. */
    private static int completeLength(byte[] b, int n) {
        int i = n;
        int back = 0;
        while (i > 0 && back < 3 && (b[i - 1] & 0xC0) == 0x80) {
            i--;
            back++;
        }
        if (i == 0) {
            return n;
        }
        int lead = b[i - 1] & 0xFF;
        int need = lead < 0x80 ? 1 : lead < 0xE0 ? 2 : lead < 0xF0 ? 3 : 4;
        return (n - (i - 1)) >= need ? n : i - 1;
    }

    private void put(int b) {
        if (n == cap) {
            makeRoom();
        }
        buf[n++] = (byte) b;
    }

    /** Called when the buffer is at its effective capacity: the next byte either needs a drain or would exceed the limit. */
    private void makeRoom() {
        if (!utf16 && flushed + n >= maxOutput) {
            throw outputLimit();
        }
        drain();
    }

    private XmlException outputLimit() {
        return error(XmlErrorCode.OUTPUT_SIZE_LIMIT, "output exceeds maxOutputBytes", maxOutput);
    }

    /** Fails early when pending start-tag content cannot fit the remaining output budget. */
    private void addPending(long minBytes) {
        pendingBytes += minBytes;
        if (flushed + n + pendingBytes > maxOutput) {
            throw outputLimit();
        }
    }

    private void putAscii(String s) {
        for (int i = 0, len = s.length(); i < len; i++) {
            if (n == cap) {
                makeRoom();
            }
            buf[n++] = (byte) s.charAt(i);
        }
    }

    /** Writes the buffer to the sink (the limit is enforced byte by byte in {@link #put}). */
    private void drain() {
        if (utf16) {
            drainUtf16(false);
            return;
        }
        try {
            out.write(buf, 0, n);
        } catch (IOException e) {
            XmlException x = new XmlException(XmlErrorCode.SINK_IO_ERROR, "write failed", XmlLocation.UNKNOWN, -1, e);
            state = ST_FAILED;
            failure = x;
            throw x;
        }
        flushed += n;
        n = 0;
        cap = (int) Math.min(buf.length, maxOutput - flushed);
    }

    private void putCodePoint(int cp) {
        if (cp < 0x80) {
            put(cp);
        } else if (cp < 0x800) {
            put(0xC0 | (cp >> 6));
            put(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            put(0xE0 | (cp >> 12));
            put(0x80 | ((cp >> 6) & 0x3F));
            put(0x80 | (cp & 0x3F));
        } else {
            put(0xF0 | (cp >> 18));
            put(0x80 | ((cp >> 12) & 0x3F));
            put(0x80 | ((cp >> 6) & 0x3F));
            put(0x80 | (cp & 0x3F));
        }
    }

    /**
     * {@link #escape} for a String (A1): chars are copied in chunks (pairs never split across chunks) and runs of
     * plain chars are stored without a per-byte capacity check while the buffer has room; everything else - a full
     * buffer, escapes, non-ASCII, surrogates, invalid characters - goes through exactly the per-character path, so bytes,
     * errors and the byte-exact output limit are unchanged.
     */
    private void escapeString(String s, boolean attr) {
        int len = s.length();
        if (len <= 16) { // short values: the per-character loop is cheaper than a chunk copy (A3)
            escapeShort(s, len, attr);
            return;
        }
        char[] cb = chunk;
        if (cb == null) {
            cb = chunk = new char[512];
        }
        for (int i = 0; i < len; ) {
            int end = Math.min(len, i + cb.length);
            if (end < len && Character.isHighSurrogate(s.charAt(end - 1))) {
                end--;
            }
            int m = end - i;
            s.getChars(i, end, cb, 0);
            escapeRun(cb, 0, m, attr);
            i = end;
        }
    }

    /** {@link #escapeString} for up to 16 chars: one capacity check for the plain prefix, then the general path. */
    private void escapeShort(String s, int len, boolean attr) {
        if (cap - n >= len) {
            byte[] b = buf;
            int p = n;
            int i = 0;
            boolean[] t = attr ? PLAIN_ATTR : PLAIN_TEXT;
            for (; i < len; i++) {
                char c = s.charAt(i);
                if (c >= 0x80 || !t[c]) {
                    break;
                }
                b[p++] = (byte) c;
            }
            n = p;
            if (i == len) {
                return;
            }
            char[] cb = chunk;
            if (cb == null) {
                cb = chunk = new char[512];
            }
            s.getChars(i, len, cb, 0);
            escapeRun(cb, 0, len - i, attr);
            return;
        }
        char[] cb = chunk;
        if (cb == null) {
            cb = chunk = new char[512];
        }
        s.getChars(0, len, cb, 0);
        escapeRun(cb, 0, len, attr);
    }

    /** Escapes {@code cb[from, to)}, which holds no surrogate pair split at {@code to} unless it is the end of the text. */
    private void escapeRun(char[] cb, int from, int to, boolean attr) {
        int j = from;
        while (j < to) {
            int stop = Math.min(to, j + (cap - n));
            byte[] b = buf;
            int p = n;
            while (j < stop) {
                char c = cb[j];
                if (!plain(c, attr)) {
                    break;
                }
                b[p++] = (byte) c;
                j++;
            }
            n = p;
            if (j == to) {
                return;
            }
            char c = cb[j];
            if (plain(c, attr)) { // the buffer is full: same order as the per-byte path
                makeRoom();
                continue;
            }
            int cp = c;
            if (Character.isHighSurrogate(c)) {
                if (j + 1 < to && Character.isLowSurrogate(cb[j + 1])) {
                    cp = Character.toCodePoint(c, cb[++j]);
                } else {
                    throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "unpaired surrogate");
                }
            } else if (Character.isLowSurrogate(c)) {
                throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "unpaired surrogate");
            }
            escapeCodePoint(cp, attr);
            j++;
        }
    }

    /** True for a char that is written as itself, one byte, in text ({@code attr} false) or attribute values. */
    private static boolean plain(char c, boolean attr) {
        return c < 0x80 && (attr ? PLAIN_ATTR : PLAIN_TEXT)[c];
    }

    /** A3: plain-character tables (same set as before: 0x20..0x7E without {@code < & >}, and {@code "} in attributes). */
    private static final boolean[] PLAIN_TEXT = new boolean[128];
    private static final boolean[] PLAIN_ATTR = new boolean[128];

    static {
        for (char c = 0x20; c < 0x7F; c++) {
            boolean p = c != '<' && c != '&' && c != '>';
            PLAIN_TEXT[c] = p;
            PLAIN_ATTR[c] = p && c != '"';
        }
    }

    /** Escaped character data or attribute value from Java chars, validating XML Char (ASCII fast path). */
    private void escape(CharSequence s, boolean attr) {
        if (s instanceof String str) {
            escapeString(str, attr);
            return;
        }
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (plain(c, attr)) {
                if (n == cap) {
                    makeRoom();
                }
                buf[n++] = (byte) c;
                continue;
            }
            int cp = c;
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < len && Character.isLowSurrogate(s.charAt(i + 1))) {
                    cp = Character.toCodePoint(c, s.charAt(++i));
                } else {
                    throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "unpaired surrogate");
                }
            } else if (Character.isLowSurrogate(c)) {
                throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "unpaired surrogate");
            }
            escapeCodePoint(cp, attr);
        }
    }

    private void escapeCodePoint(int cp, boolean attr) {
        switch (cp) {
            case '<' -> putAscii("&lt;");
            case '&' -> putAscii("&amp;");
            case '>' -> putAscii("&gt;");
            case '\r' -> putAscii("&#13;");
            case '"' -> {
                if (attr) {
                    putAscii("&quot;");
                } else {
                    put('"');
                }
            }
            case '\t' -> {
                if (attr) {
                    putAscii("&#9;");
                } else {
                    put('\t');
                }
            }
            case '\n' -> {
                if (attr) {
                    putAscii("&#10;");
                } else {
                    put('\n');
                }
            }
            default -> {
                if (!XmlChars.isChar(cp)) {
                    throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "character not allowed in XML 1.0");
                }
                putCodePoint(cp);
            }
        }
    }

    /** Validates that raw content (comment, PI, CDATA) has only XML chars; returns code points. */
    private void rawChars(CharSequence s, boolean allowCR) {
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            int cp = c;
            if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(s.charAt(i + 1))) {
                cp = Character.toCodePoint(c, s.charAt(++i));
            } else if (Character.isSurrogate(c)) {
                throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "unpaired surrogate");
            }
            if (!XmlChars.isChar(cp)) {
                throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "character not allowed in XML 1.0");
            }
            if (cp == '\r' && !allowCR) {
                throw error(XmlErrorCode.WRITER_INVALID_CONTENT,
                        "carriage return cannot be represented here (it would be normalized on re-parse)");
            }
            putCodePoint(cp);
        }
    }


    private String boundUri(String prefix) {
        for (int i = pDecls.size() - 1; i >= 0; i--) {
            if (pDecls.get(i)[0].equals(prefix)) {
                return pDecls.get(i)[1];
            }
        }
        for (int i = bindPrefix.size() - 1; i >= 0; i--) {
            if (bindPrefix.get(i).equals(prefix)) {
                return bindUri.get(i);
            }
        }
        if (prefix.equals("xml")) {
            return UriTable.XML_NS_URI;
        }
        return prefix.isEmpty() ? "" : null;
    }

    private boolean declaredHere(String prefix) {
        for (int i1 = 0; i1 < pDecls.size(); i1++) {
            String[] d = pDecls.get(i1);
            if (d[0].equals(prefix)) {
                return true;
            }
        }
        return false;
    }

    private void validateDeclaration(String prefix, String uri) {
        if (prefix.equals("xmlns")) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "the xmlns prefix cannot be declared");
        }
        if (uri.equals(UriTable.XMLNS_NS_URI)) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "the xmlns namespace cannot be bound");
        }
        if (prefix.equals("xml") != uri.equals(UriTable.XML_NS_URI)) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "the xml prefix and the XML namespace must be bound together");
        }
        if (!prefix.isEmpty() && uri.isEmpty()) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "a prefix cannot be bound to the empty namespace name (Namespaces 1.0)");
        }
        if (!prefix.isEmpty() && !XmlChars.isNCName(prefix)) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid namespace prefix");
        }
        checkChars(uri);
    }

    private void checkChars(CharSequence s) {
        for (int i = 0; i < s.length(); i++) {
            int cp = Character.codePointAt(s, i);
            if (cp >= 0xD800 && cp <= 0xDFFF || !XmlChars.isChar(cp)) {
                throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "character not allowed in XML 1.0");
            }
            i += Character.charCount(cp) - 1;
        }
    }

    private String generatePrefix() {
        for (;;) {
            String p = "ns" + generated++;
            if (boundUri(p) == null) {
                return p;
            }
        }
    }


    private void beforeContent(boolean rootAllowed) {
        usable();
        if (pending) {
            closeStartTag(false);
        }
        if (rootAllowed && state == ST_START) {
            state = ST_PROLOG;
        }
    }

    private void closeStartTag(boolean empty) {
        pending = false;
        // resolve element namespace
        if (pPrefix.equals("xmlns")) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "element prefix xmlns is reserved");
        }
        if (!pPrefix.isEmpty() && pUri.isEmpty()) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "a prefixed element must have a namespace");
        }
        String bound = pPrefix.isEmpty() && pDecls.size() == 0 ? defaultUri() : boundUri(pPrefix);
        if (!pUri.equals(bound)) {
            if (!options.repairNamespaces() || declaredHere(pPrefix) || pPrefix.equals("xml")) {
                throw error(XmlErrorCode.WRITER_NAMESPACE, "element namespace binding is not in scope");
            }
            validateDeclaration(pPrefix, pUri);
            pDecls.add(pPrefix, pUri);
        }
        // attributes
        for (int i2 = 0; i2 < pAttrs.size(); i2++) {
            String[] a = pAttrs.get(i2);
            String uri = a[0];
            String prefix = a[2];
            if (uri.isEmpty()) {
                if (!prefix.isEmpty()) {
                    throw error(XmlErrorCode.WRITER_NAMESPACE, "a prefixed attribute must have a namespace");
                }
                continue;
            }
            if (prefix.isEmpty() || !uri.equals(boundUri(prefix))) {
                if (!options.repairNamespaces()) {
                    throw error(XmlErrorCode.WRITER_NAMESPACE, "attribute namespace binding is not in scope");
                }
                if (uri.equals(UriTable.XML_NS_URI)) {
                    prefix = "xml";
                } else if (prefix.isEmpty() || declaredHere(prefix) || prefix.equals("xml") || prefixInUseHere(prefix, a)) {
                    prefix = findPrefixFor(uri);
                    if (prefix == null) {
                        prefix = generatePrefix();
                        validateDeclaration(prefix, uri);
                        pDecls.add(prefix, uri);
                    }
                } else {
                    validateDeclaration(prefix, uri);
                    pDecls.add(prefix, uri);
                }
                a[2] = prefix;
            }
        }
        // emit
        put('<');
        String qn = pPrefix.isEmpty() ? pLocal : pPrefix + ':' + pLocal;
        if (pPrefix.isEmpty()) {
            putName(pLocal);
        } else {
            putAscii0(qn);
        }
        int mark = bindPrefix.size();
        for (int i3 = 0; i3 < pDecls.size(); i3++) {
            String[] d = pDecls.get(i3);
            put(' ');
            if (d[0].isEmpty()) {
                putAscii("xmlns");
            } else {
                putAscii("xmlns:");
                putAscii0(d[0]);
            }
            putAscii("=\"");
            escape(d[1], true);
            put('"');
            bindPrefix.add(d[0]);
            bindVersion++;
            bindUri.add(d[1]);
        }
        for (int i4 = 0; i4 < pAttrs.size(); i4++) {
            String[] a = pAttrs.get(i4);
            put(' ');
            if (!a[2].isEmpty()) {
                putName(a[2]);
                put(':');
            }
            putName(a[1]);
            putAscii("=\"");
            escape(a[3], true);
            put('"');
        }
        pAttrs.clear();
        pDecls.clear();
        pendingBytes = 0;
        if (pendingNames != null) {
            pendingNames.clear();
        }
        if (stackQName.size() == nsMarks.length) {
            nsMarks = java.util.Arrays.copyOf(nsMarks, nsMarks.length * 2);
        }
        nsMarks[stackQName.size()] = mark;
        stackQName.add(qn);
        if (empty) {
            putAscii("/>");
            popElement();
        } else {
            put('>');
        }
    }

    /**
     * True if the element or another attribute of the pending start tag relies on the current binding of
     * {@code prefix}; repair must then not rebind it on this element.
     */
    private boolean prefixInUseHere(String prefix, String[] self) {
        if (pPrefix.equals(prefix)) {
            return true;
        }
        for (int i5 = 0; i5 < pAttrs.size(); i5++) {
            String[] o = pAttrs.get(i5);
            if (o != self && o[2].equals(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** Writes a (validated) name; names may contain non-ASCII characters. */
    private void putAscii0(String s) {
        for (int i = 0, len = s.length(); i < len; i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                if (n == cap) {
                    makeRoom();
                }
                buf[n++] = (byte) c;
                continue;
            }
            int cp = s.codePointAt(i);
            putCodePoint(cp);
            i += Character.charCount(cp) - 1;
        }
    }

    private String findPrefixFor(String uri) {
        for (int i = pDecls.size() - 1; i >= 0; i--) {
            String[] d = pDecls.get(i);
            if (!d[0].isEmpty() && d[1].equals(uri)) {
                return d[0];
            }
        }
        for (int i = bindPrefix.size() - 1; i >= 0; i--) {
            String p = bindPrefix.get(i);
            if (!p.isEmpty() && bindUri.get(i).equals(uri) && uri.equals(boundUri(p))) {
                return p;
            }
        }
        return null;
    }

    private void popElement() {
        int last = stackQName.size() - 1;
        stackQName.remove(last);
        int mark = nsMarks[last];
        while (bindPrefix.size() > mark) {
            bindPrefix.remove(bindPrefix.size() - 1);
            bindVersion++;
            bindUri.remove(bindUri.size() - 1);
        }
        if (stackQName.isEmpty()) {
            state = ST_EPILOG;
        }
    }


    @Override
    public void writeXmlDeclaration() {
        usable();
        if (state != ST_START || flushed + n != 0) {
            throw error(XmlErrorCode.WRITER_STATE, "the XML declaration must be the first output");
        }
        putAscii("<?xml version=\"1.0\" encoding=\"" + options.encoding() + "\"?>");
        state = ST_PROLOG;
    }

    @Override
    public void writeStartElement(String localName) {
        writeStartElement("", localName, "");
    }

    @Override
    public void writeStartElement(String namespaceUri, String localName, String prefix) {
        beforeContent(true);
        if (state == ST_EPILOG) {
            throw error(XmlErrorCode.WRITER_STATE, "only one document element is allowed");
        }
        if (!validName(localName)) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid element local name");
        }
        if (!prefix.isEmpty() && !validName(prefix)) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid element prefix");
        }
        checkUri(namespaceUri);
        state = ST_CONTENT;
        pending = true;
        pUri = namespaceUri;
        pLocal = localName;
        pPrefix = prefix;
    }

    @Override
    public void writeNamespace(String prefix, String namespaceUri) {
        usable();
        if (!pending) {
            throw error(XmlErrorCode.WRITER_STATE, "namespace declarations must directly follow a start element");
        }
        validateDeclaration(prefix, namespaceUri);
        if (declaredHere(prefix)) {
            throw error(XmlErrorCode.WRITER_DUPLICATE_ATTRIBUTE, "duplicate namespace declaration on one element");
        }
        addPending(prefix.length() + namespaceUri.length() + 9L);
        pDecls.add(prefix, namespaceUri);
    }

    @Override
    public void writeAttribute(String localName, CharSequence value) {
        writeAttribute("", localName, "", value);
    }

    @Override
    public void writeAttribute(String namespaceUri, String localName, String prefix, CharSequence value) {
        usable();
        if (!pending) {
            throw error(XmlErrorCode.WRITER_STATE, "attributes must directly follow a start element");
        }
        if (!validName(localName)) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid attribute local name");
        }
        if (!prefix.isEmpty() && !validName(prefix)) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid attribute prefix");
        }
        if (prefix.equals("xmlns") || (prefix.isEmpty() && localName.equals("xmlns")) || namespaceUri.equals(UriTable.XMLNS_NS_URI)) {
            throw error(XmlErrorCode.WRITER_NAMESPACE, "use writeNamespace for namespace declarations");
        }
        checkUri(namespaceUri);
        if (isPendingDuplicate(namespaceUri, localName)) {
            throw error(XmlErrorCode.WRITER_DUPLICATE_ATTRIBUTE, "duplicate attribute (same expanded name)");
        }
        String v = value.toString();
        checkChars(v);
        // lower bound of the serialized size: ' p:name="value"'
        addPending(prefix.length() + localName.length() + v.length() + 4L);
        pAttrs.add(namespaceUri, localName, prefix, v);
    }

    /** Duplicate check: linear for few attributes, hashed (linear overall) for many. */
    private boolean isPendingDuplicate(String uri, String local) {
        int k = pAttrs.size();
        if (k < 8) {
            for (int i6 = 0; i6 < pAttrs.size(); i6++) {
                String[] a = pAttrs.get(i6);
                if (a[0].equals(uri) && a[1].equals(local)) {
                    return true;
                }
            }
            return false;
        }
        if (pendingNames == null) {
            pendingNames = new java.util.HashSet<>();
        }
        if (pendingNames.isEmpty()) {
            for (int i7 = 0; i7 < pAttrs.size(); i7++) {
                String[] a = pAttrs.get(i7);
                pendingNames.add(a[0] + '\u0000' + a[1]);
            }
        }
        return !pendingNames.add(uri + '\u0000' + local);
    }

    private void textAllowed(CharSequence text) {
        if (state != ST_CONTENT) {
            for (int i = 0; i < text.length(); i++) {
                if (!XmlChars.isSpace(text.charAt(i))) {
                    throw error(XmlErrorCode.WRITER_STATE, "character data outside the document element");
                }
            }
        }
    }

    @Override
    public void writeText(CharSequence text) {
        beforeContent(true);
        textAllowed(text);
        if (state != ST_CONTENT) {
            // prolog/epilog: only S is allowed and references are illegal there, so write raw
            putAscii(text.toString());
            return;
        }
        escape(text, false);
    }

    /**
     * Internal fast path for generated binding (Experiment 3): writes the leaf element
     * {@code <localName>text</localName>} inside the current element when {@code namespaceUri} is the in-scope
     * default namespace, with the same validation (element name, XML characters, escaping) and the same byte-exact
     * output limit as {@code writeStartElement(namespaceUri, localName, ""); writeText(text); writeEndElement()},
     * producing identical bytes. Returns false, having written nothing, when the fast path does not apply (no open
     * element, or another namespace is needed); the caller then uses the general API.
     */
    public boolean writeSimpleElement(String namespaceUri, String localName, CharSequence text) {
        if (!enterSimple(namespaceUri, localName)) {
            return false;
        }
        if (text.length() == 0) {
            emptySimple(localName);
            return true;
        }
        put('>');
        escape(text, false);
        endSimple(localName);
        return true;
    }

    /** As {@link #writeSimpleElement(String, String, CharSequence)} for text in {@code chars[offset, offset + length)}. */
    public boolean writeSimpleElement(String namespaceUri, String localName, char[] chars, int offset, int length) {
        java.util.Objects.checkFromIndexSize(offset, length, chars.length);
        if (!enterSimple(namespaceUri, localName)) {
            return false;
        }
        if (length == 0) {
            emptySimple(localName);
            return true;
        }
        put('>');
        escapeRun(chars, offset, offset + length, false);
        endSimple(localName);
        return true;
    }

    private boolean enterSimple(String namespaceUri, String localName) {
        usable();
        if (pending) {
            closeStartTag(false);
        }
        if (stackQName.isEmpty() || !namespaceUri.equals(defaultUri())) {
            return false;
        }
        if (!validName(localName)) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid element local name");
        }
        put('<');
        putName(localName);
        return true;
    }

    private void emptySimple(String localName) {
        if (options.selfClosingEmpty()) {
            putAscii("/>");
        } else {
            put('>');
            endSimple(localName);
        }
    }

    private void endSimple(String localName) {
        put('<');
        put('/');
        putName(localName);
        put('>');
    }

    @Override
    public void writeText(char[] chars, int offset, int length) {
        java.util.Objects.checkFromIndexSize(offset, length, chars.length);
        beforeContent(true);
        if (state != ST_CONTENT) {
            writeText(new String(chars, offset, length)); // prolog/epilog whitespace rules (rare)
            return;
        }
        escapeRun(chars, offset, offset + length, false); // same per-character semantics, block stores (A1)
    }

    @Override
    public void writeText(ValueView value) {
        beforeContent(true);
        if (state != ST_CONTENT) {
            String ws = value.asString();
            textAllowed(ws);
            putAscii(ws);
            return;
        }
        value.readUtf8((b, off, len) -> {
            for (int i = off, e = off + len; i < e; i++) {
                int c = b[i];
                switch (c) {
                    case '<' -> putAscii("&lt;");
                    case '&' -> putAscii("&amp;");
                    case '>' -> putAscii("&gt;");
                    case '\r' -> putAscii("&#13;");
                    default -> {
                        if (c >= 0 && c < 0x20 && c != '\t' && c != '\n') {
                            throw error(XmlErrorCode.WRITER_INVALID_CHARACTER, "character not allowed in XML 1.0");
                        }
                        put(c);
                    }
                }
            }
        });
    }

    @Override
    public void writeCData(CharSequence text) {
        beforeContent(false);
        if (state != ST_CONTENT) {
            throw error(XmlErrorCode.WRITER_STATE, "CDATA outside the document element");
        }
        String s = text.toString();
        if (s.contains("]]>") && !options.splitCData()) {
            throw error(XmlErrorCode.WRITER_INVALID_CONTENT, "CDATA content contains ']]>'");
        }
        putAscii("<![CDATA[");
        int i = 0;
        while (i < s.length()) {
            int j = s.indexOf("]]>", i);
            int cr = s.indexOf('\r', i);
            int stop = j < 0 ? s.length() : j + 2;  // split between "]]" and ">"
            if (cr >= 0 && cr < stop) {
                rawChars(s.substring(i, cr), true);
                putAscii("]]>&#13;<![CDATA[");
                i = cr + 1;
                continue;
            }
            rawChars(s.substring(i, stop), true);
            i = stop;
            if (j >= 0) {
                putAscii("]]><![CDATA[");
            }
        }
        putAscii("]]>");
    }

    @Override
    public void writeComment(CharSequence text) {
        beforeContent(true);
        String s = text.toString();
        if (s.contains("--") || s.endsWith("-")) {
            throw error(XmlErrorCode.WRITER_INVALID_CONTENT, "comment must not contain '--' or end with '-'");
        }
        putAscii("<!--");
        rawChars(s, false);
        putAscii("-->");
    }

    @Override
    public void writeProcessingInstruction(String target, CharSequence data) {
        beforeContent(true);
        if (!XmlChars.isNCName(target) || target.equalsIgnoreCase("xml")) {
            throw error(XmlErrorCode.WRITER_INVALID_NAME, "invalid processing instruction target");
        }
        String d = data == null ? "" : data.toString();
        if (d.contains("?>")) {
            throw error(XmlErrorCode.WRITER_INVALID_CONTENT, "processing instruction data contains '?>'");
        }
        if (!d.isEmpty() && XmlChars.isSpace(d.charAt(0))) {
            throw error(XmlErrorCode.WRITER_INVALID_CONTENT, "processing instruction data must not start with whitespace");
        }
        put('<');
        put('?');
        putAscii0(target);
        if (!d.isEmpty()) {
            put(' ');
            rawChars(d, false);
        }
        putAscii("?>");
    }

    @Override
    public void writeEndElement() {
        usable();
        if (pending) {
            if (options.selfClosingEmpty()) {
                closeStartTag(true);
                return;
            }
            closeStartTag(false);
        }
        if (stackQName.isEmpty()) {
            throw error(XmlErrorCode.WRITER_STATE, "no open element to end");
        }
        put('<');
        put('/');
        putName(stackQName.get(stackQName.size() - 1));
        put('>');
        popElement();
    }

    @Override
    public void writeEndDocument() {
        usable();
        while (pending || !stackQName.isEmpty()) {
            writeEndElement();
        }
        if (state != ST_EPILOG) {
            throw error(XmlErrorCode.WRITER_STATE, "no document element was written");
        }
        flush();
    }

    /** Bytes handed to the output stream without error; never more than {@link #bytesWritten()}. */
    public long bytesDelivered() {
        return utf16 ? encoded : flushed;
    }

    /** True when an output write or flush failed: the stream may hold bytes beyond {@link #bytesDelivered()}. */
    public boolean ioFailed() {
        return failure != null && failure.code() == XmlErrorCode.SINK_IO_ERROR;
    }

    @Override
    public long bytesWritten() {
        if (utf16) {
            // encoded bytes written plus the encoded size of the buffer (2 per BMP code point, 4 per supplementary)
            long b = encoded + (bomPending ? 2 : 0);
            for (int i = 0; i < n; i++) {
                int c = buf[i] & 0xFF;
                b += c < 0x80 || c >= 0xC0 && c < 0xF0 ? 2 : c >= 0xF0 ? 4 : 0;
            }
            return b;
        }
        return flushed + n;
    }

    @Override
    public void flush() {
        usable();
        drain();
        try {
            out.flush();
        } catch (IOException e) {
            XmlException x = new XmlException(XmlErrorCode.SINK_IO_ERROR, "flush failed", XmlLocation.UNKNOWN, -1, e);
            state = ST_FAILED;
            failure = x;
            throw x;
        }
    }

    /**
     * Completes the writer. If the writer is usable, buffered output is written and the
     * sink flushed; after a terminal failure nothing more is written. An owned sink is then closed
     * exactly once, even if writing or flushing failed; a borrowed sink is never closed. The first
     * failure is thrown as {@link XmlErrorCode#SINK_IO_ERROR} with later cleanup failures
     * suppressed. Idempotent: later calls do nothing.
     */
    @Override
    public void close() {
        if (state == ST_CLOSED) {
            return;
        }
        boolean ok = state != ST_FAILED;
        state = ST_CLOSED;
        XmlException primary = null;
        if (ok) {
            try {
                if (utf16) {
                    if (n > 0) {
                        drainUtf16(true);
                    }
                } else if (n > 0) {
                    out.write(buf, 0, n);
                    flushed += n;
                }
                out.flush();
            } catch (XmlException e) {
                primary = e;
            } catch (IOException | RuntimeException e) {
                primary = new XmlException(XmlErrorCode.SINK_IO_ERROR, "close failed", XmlLocation.UNKNOWN, -1, e);
            }
        }
        n = 0;
        cap = 0;
        if (closeStream) {
            try {
                out.close();
            } catch (IOException | RuntimeException e) {
                if (primary == null) {
                    primary = new XmlException(XmlErrorCode.SINK_IO_ERROR, "close failed", XmlLocation.UNKNOWN, -1, e);
                } else {
                    primary.addSuppressed(e);
                }
            }
        }
        pAttrs.clear();
        pDecls.clear();
        pendingNames = null;
        stackQName.clear();
        bindPrefix.clear();
        bindVersion++;
        bindUri.clear();
        if (primary != null) {
            throw primary;
        }
    }
}
