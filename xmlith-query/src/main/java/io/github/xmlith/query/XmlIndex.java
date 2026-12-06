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
package io.github.xmlith.query;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.query.internal.IndexData;

/**
 * An optional in-memory structural index over an engine-owned immutable snapshot, for repeated
 * and random-access queries. Built by one complete authoritative parse (a malformed document yields no index);
 * immutable and safe for concurrent queries after build; {@link #close()} releases its memory and invalidates it.
 * No Java object per node: chunked primitive columns, values as spans into the snapshot or copies in a value arena.
 */
public final class XmlIndex implements AutoCloseable {
    /** What node offsets refer to. */
    public enum OffsetKind {
        /** Byte offsets in the original UTF-8 snapshot. */
        ORIGINAL_UTF8,
        /** Offsets in the parser's internal UTF-8 stream (the snapshot was in another encoding). */
        TRANSCODED_UTF8
    }

    private volatile IndexData data;
    private final MemoryBudget budget;

    private XmlIndex(IndexData data, MemoryBudget budget) {
        this.data = data;
        this.budget = budget;
    }

    public static XmlIndex build(XmlEngine engine, IndexSource source) {
        return build(engine, source, IndexOptions.defaults());
    }

    public static XmlIndex build(XmlEngine engine, IndexSource source, IndexOptions options) {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(options, "options");
        MemoryBudget budget = new MemoryBudget(options.maxMemoryBytes());
        byte[] snapshot = switch (source) {
            case IndexSource.Copy c -> {
                reserve(budget, options, c.length());
                byte[] s = new byte[c.length()];
                System.arraycopy(c.data(), c.offset(), s, 0, c.length());
                yield s;
            }
            case IndexSource.File f -> readFile(f.path(), budget, options);
        };
        return new XmlIndex(IndexData.build(engine, snapshot, budget, options), budget);
    }

    private static void reserve(MemoryBudget budget, IndexOptions o, long bytes) {
        if (bytes > o.maxSourceBytes()) {
            throw new XmlException(XmlErrorCode.INDEX_MEMORY_LIMIT, "source of " + bytes + " bytes exceeds maxSourceBytes "
                    + o.maxSourceBytes(), XmlLocation.UNKNOWN, o.maxSourceBytes(), null);
        }
        if (!budget.tryReserve(bytes)) {
            throw new XmlException(XmlErrorCode.INDEX_MEMORY_LIMIT, "source snapshot of " + bytes + " bytes exceeds the index budget "
                    + budget.limit(), XmlLocation.UNKNOWN, budget.limit(), null);
        }
    }

    private static byte[] readFile(Path p, MemoryBudget budget, IndexOptions o) {
        try {
            BasicFileAttributes before = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile()) {
                throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "not a regular file (symbolic links are not followed): " + p,
                        XmlLocation.UNKNOWN);
            }
            long size = before.size();
            reserve(budget, o, size);
            byte[] s = new byte[(int) size];
            int n = 0;
            try (InputStream in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) {
                while (n < s.length) {
                    int r = in.read(s, n, s.length - n);
                    if (r < 0) {
                        break;
                    }
                    n += r;
                }
                if (n != s.length || in.read() >= 0) {
                    throw changed(p);
                }
            }
            BasicFileAttributes after = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (after.size() != size || !after.lastModifiedTime().equals(before.lastModifiedTime())
                    || !Objects.equals(after.fileKey(), before.fileKey())) {
                throw changed(p);
            }
            return s;
        } catch (IOException e) {
            IndexData.releaseAll(budget);
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read " + p + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        } catch (RuntimeException e) {
            IndexData.releaseAll(budget);
            throw e;
        }
    }

    private static XmlException changed(Path p) {
        return new XmlException(XmlErrorCode.INDEX_SOURCE_CHANGED, "the file changed while its snapshot was read: " + p,
                XmlLocation.UNKNOWN);
    }

    /** The live index data (internal); fails with INDEX_CLOSED after close. */
    IndexData data() {
        IndexData d = data;
        if (d == null) {
            throw new XmlException(XmlErrorCode.INDEX_CLOSED, "the index is closed", XmlLocation.UNKNOWN);
        }
        return d;
    }

    long stamp() {
        return data().stamp();
    }

    public boolean isClosed() {
        return data == null;
    }

    public IndexMemory memory() {
        return data().memory();
    }

    public int nodeCount() {
        return data().nodes();
    }

    public OffsetKind offsetKind() {
        return data().originalOffsets() ? OffsetKind.ORIGINAL_UTF8 : OffsetKind.TRANSCODED_UTF8;
    }


    /** The node id of an indexed query result; INDEX_FOREIGN_NODE for a result of another index or a streaming run. */
    public int node(QueryValue v) {
        IndexData d = data();
        if (v.origin() != d.stamp() || v.node() < 0) {
            throw new XmlException(XmlErrorCode.INDEX_FOREIGN_NODE, "the result does not belong to this index", XmlLocation.UNKNOWN);
        }
        return v.node();
    }

    private IndexData check(int node) {
        IndexData d = data();
        if (node < 0 || node >= d.nodes()) {
            throw new XmlException(XmlErrorCode.INDEX_FOREIGN_NODE, "no node " + node + " in this index", XmlLocation.UNKNOWN);
        }
        return d;
    }

    /** The document element's id, or -1 for an empty index. */
    public int root() {
        return data().nodes() == 0 ? -1 : 0;
    }

    public boolean isElement(int node) {
        return check(node).kindOf(node) == IndexData.ELEMENT;
    }

    public int parent(int node) {
        return check(node).parentOf(node);
    }

    public int firstChild(int node) {
        IndexData d = check(node);
        return node + 1 < d.endOf(node) ? node + 1 : -1;
    }

    public int nextSibling(int node) {
        IndexData d = check(node);
        int p = d.parentOf(node);
        int e = d.endOf(node);
        return p >= 0 && e < d.endOf(p) ? e : -1;
    }

    /** One past the last descendant (preorder): descendants of n are the ids in (n, subtreeEnd(n)). */
    public int subtreeEnd(int node) {
        return check(node).endOf(node);
    }

    public String localName(int node) {
        IndexData d = check(node);
        return d.kindOf(node) == IndexData.ELEMENT ? d.localOf(d.nameOf(node)) : null;
    }

    public String namespaceUri(int node) {
        IndexData d = check(node);
        return d.kindOf(node) == IndexData.ELEMENT ? d.uriOf(d.nameOf(node)) : null;
    }

    public int attributeCount(int node) {
        IndexData d = check(node);
        return d.kindOf(node) == IndexData.ELEMENT ? d.attrCount(node) : 0;
    }

    /** Value of attribute {namespaceUri}localName of an element, or null. */
    public String attribute(int node, String namespaceUri, String localName) {
        IndexData d = check(node);
        if (d.kindOf(node) != IndexData.ELEMENT) {
            return null;
        }
        int as = d.attrStart(node);
        for (int q = 0, c = d.attrCount(node); q < c; q++) {
            int nid = d.attrNameOf(as + q);
            if (d.uriOf(nid).equals(namespaceUri) && d.localOf(nid).equals(localName)) {
                return new String(d.attrArray(as + q), d.attrOffset(as + q), d.attrLength(as + q), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /** Text of a text node, or the simple value of an element without element children (null if it has some). */
    public String value(int node) {
        IndexData d = check(node);
        if (d.kindOf(node) == IndexData.TEXT) {
            return new String(d.textArray(node), d.textOffset(node), d.textLength(node), StandardCharsets.UTF_8);
        }
        if ((d.flagsOf(node) & IndexData.F_ELEMENT_CHILD) != 0) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        for (int c = node + 1, e = d.endOf(node); c < e; c++) {
            b.append(new String(d.textArray(c), d.textOffset(c), d.textLength(c), StandardCharsets.UTF_8));
        }
        return b.toString();
    }

    public XmlLocation location(int node) {
        return check(node).location(node);
    }

    @Override
    public void close() {
        synchronized (this) {
            if (data != null) {
                data = null;
                IndexData.releaseAll(budget);
            }
        }
    }
}
