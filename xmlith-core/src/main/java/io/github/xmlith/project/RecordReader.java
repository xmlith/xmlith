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
package io.github.xmlith.project;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Utf8;
import io.github.xmlith.core.internal.MemoryBudget;

/**
 * Sequential execution of a {@link RecordPlan} over one document (single owner). {@link #next()}
 * advances to the next record that passes the filter; {@code false} means the whole document was
 * read and validated to END_DOCUMENT. XML, conversion and projection errors are terminal: the
 * reader and its cursor are closed.
 *
 * <p><b>Resources</b>. All engine-owned execution state - matcher arrays, the
 * record's slot arrays and arena, repeated-value lists, converted objects, the value cache and
 * conversion scratch - is reserved in the projection partition of the document's working-memory
 * budget before it is allocated, so {@code maxWorkingMemoryBytes} bounds kernel plus projection.
 * The partition is released when the document completes, fails or the reader closes. Each record
 * is limited to {@code XmlLimits.maxRecordBytes} (selected, unselected and filtered-out content).
 * Objects returned by getters ({@code String}, {@code BigDecimal}, lists copied by the caller ...)
 * are caller-owned and not accounted once returned; the list returned by {@code getList} is a
 * view of engine-owned storage valid until the reader advances.
 */
public final class RecordReader implements AutoCloseable {
    private static final byte[] XSI = "http://www.w3.org/2001/XMLSchema-instance".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NIL = "nil".getBytes(StandardCharsets.UTF_8);
    /** Upper bound for one field value assembled from several text segments (mixed content / CDATA splits). */
    static final int MAX_VALUE_BYTES = 16 * 1024 * 1024;

    private final RecordPlan plan;
    private final CursorImpl c;
    private Record rec;
    private final int recordDepth;
    // per-document name resolution (symbol ids), -1 = not resolved yet
    private final int[] childSym;
    private final int[] childUri;
    private final int[] attrSym;
    private final int[] attrUri;
    private final int[] recSym;
    private final int[] recUri;
    private int xsiUri = -1;
    private int nilSym = -1;
    private int resolvedAtSymbols = -1;
    private int resolvedAtUris = -1;
    private int unresolved;
    // traversal
    private int matchDepth;
    /** Experiment D: per trie node, the child entry to try first (the one after the last match: field order repeats). */
    private final int[] hint;
    private static final int HINT_MIN_ENTRIES = 6;
    private final int[] nodeStack;
    private final ProjectionMemory mem;
    /**
     * Experiment B: fused lane (true, default) or the per-event cursor path (false: the reference execution the
     * fused one is compared against in {@code FusedProjectionDifferentialTest}).
     */
    final boolean fused;
    static boolean fusedDefault = true;
    private final long maxRecordBytes;
    private long recordStart;
    private boolean done;
    private boolean closed;
    private long scanned;
    private long accepted;

    RecordReader(RecordPlan plan, CursorImpl cursor) {
        this.plan = plan;
        this.c = cursor;
        int entries = plan.childUri.length;
        int nf = plan.fields.size();
        this.recordDepth = plan.recordPath.steps.size();
        ProjectionMemory m = new ProjectionMemory(cursor); // the lease must be active
        this.mem = m;
        try {
            cursor.onLeaseEnd(this::releaseMemory);
            // reserve before allocating: matcher state, then the record
            m.reserve(ProjectionMemory.OBJECT * 2 + 2 * MemoryBudget.bytesOf(entries, 4) + 2 * MemoryBudget.bytesOf(nf, 4)
                    + 2 * MemoryBudget.bytesOf(recordDepth, 4) + MemoryBudget.bytesOf(plan.maxNodeDepth + 1, 4)
                    + MemoryBudget.bytesOf(plan.nodeCount, 4));
            m.reserve(Record.fixedBytes(nf));
        } catch (RuntimeException | Error x) {
            cursor.close(); // runs the lease hook (releases anything reserved) and ends the lease
            throw x;
        }
        this.maxRecordBytes = cursor.maxRecordBytes();
        this.fused = fusedDefault;
        childSym = filled(entries);
        childUri = filled(entries);
        attrSym = filled(nf);
        attrUri = filled(nf);
        recSym = filled(recordDepth);
        recUri = filled(recordDepth);
        nodeStack = new int[plan.maxNodeDepth + 1];
        hint = new int[plan.nodeCount];
        for (int n = 0; n < plan.nodeCount; n++) {
            hint[n] = plan.childStart[n];
        }
        this.rec = new Record(plan, m);
        unresolved = Integer.MAX_VALUE;
    }

    /** Lease-end hook: drops record storage and releases the whole projection partition (idempotent). */
    private void releaseMemory() {
        if (rec != null) {
            rec.drop();
        }
        if (mem != null) {
            mem.releaseAll();
        }
    }

    private static int[] filled(int n) {
        int[] a = new int[n];
        Arrays.fill(a, -1);
        return a;
    }

    /** The current record (valid until the next call to {@link #next()}). */
    public Record record() {
        return rec;
    }

    /** Records seen (accepted or not). */
    public long recordsScanned() {
        return scanned;
    }

    public long recordsAccepted() {
        return accepted;
    }

    /** Advances to the next record passing the filter; false at the end of the (fully validated) document. */
    public boolean next() {
        if (closed) {
            throw new IllegalStateException("reader closed");
        }
        if (done) {
            return false;
        }
        try {
            for (;;) {
                XmlEvent e = fused ? c.nextTag(Long.MAX_VALUE) : c.next(); // fused: text/comments/PIs parsed, not returned
                switch (e) {
                    case START_ELEMENT -> {
                        int d = c.depth();
                        if (d == matchDepth + 1 && matches(d - 1)) {
                            matchDepth = d;
                            if (d == recordDepth) {
                                if (extract()) {
                                    return true;
                                }
                            }
                        } else {
                            if (fused) {
                                c.skipSubtree(Long.MAX_VALUE); // validated, not materialized
                            } else {
                                c.skipSubtree();
                            }
                        }
                    }
                    case END_ELEMENT -> {
                        if (c.depth() == matchDepth) {
                            matchDepth--;
                        }
                    }
                    case END_DOCUMENT -> {
                        done = true;
                        c.close();
                        return false;
                    }
                    default -> {
                    }
                }
            }
        } catch (RuntimeException | Error x) {
            close();
            throw x;
        }
    }


    private void resolve() {
        int ns = c.symbolCount();
        int nu = c.uriCount();
        if (unresolved == 0 || (ns == resolvedAtSymbols && nu == resolvedAtUris)) {
            return; // nothing new interned since the last attempt
        }
        resolvedAtSymbols = ns;
        resolvedAtUris = nu;
        int left = 0;
        for (int i = 0; i < childSym.length; i++) {
            if (!plan.childWildcard[i]) {
                if (childSym[i] < 0) {
                    childSym[i] = c.findSymbol(plan.childLocalUtf8[i]);
                }
                if (childUri[i] < 0) {
                    childUri[i] = c.findUri(plan.childUriUtf8[i]);
                }
                left += (childSym[i] < 0 ? 1 : 0) + (childUri[i] < 0 ? 1 : 0);
            }
        }
        for (int f = 0; f < attrSym.length; f++) {
            if (plan.attrLocalUtf8[f] != null) {
                if (attrSym[f] < 0) {
                    attrSym[f] = c.findSymbol(plan.attrLocalUtf8[f]);
                }
                if (attrUri[f] < 0) {
                    attrUri[f] = c.findUri(plan.attrUriUtf8[f]);
                }
                left += (attrSym[f] < 0 ? 1 : 0) + (attrUri[f] < 0 ? 1 : 0);
            }
        }
        for (int i = 0; i < recordDepth; i++) {
            PathExpr.Step st = plan.recordPath.steps.get(i);
            if (!st.wildcard()) {
                if (recSym[i] < 0) {
                    recSym[i] = c.findSymbol(Utf8.encodeStrict(st.local(), "record element name"));
                }
                if (recUri[i] < 0) {
                    recUri[i] = c.findUri(Utf8.encodeStrict(st.uri(), "record namespace URI"));
                }
                left += (recSym[i] < 0 ? 1 : 0) + (recUri[i] < 0 ? 1 : 0);
            }
        }
        if (xsiUri < 0) {
            xsiUri = c.findUri(XSI);
        }
        if (nilSym < 0) {
            nilSym = c.findSymbol(NIL);
        }
        unresolved = left + (xsiUri < 0 ? 1 : 0) + (nilSym < 0 ? 1 : 0);
    }

    /** Record path step {@code i} against the current element. */
    private boolean matches(int i) {
        if (plan.recordPath.steps.get(i).wildcard()) {
            return true;
        }
        resolve();
        return recSym[i] == c.elementLocalSymbol() && recUri[i] == c.elementUriId();
    }

    /** Child entry of trie node {@code node} matching the current element, or -1. */
    private int child(int node) {
        resolve();
        int local = c.elementLocalSymbol();
        int uri = c.elementUriId();
        int start = plan.childStart[node];
        int end = plan.childEnd[node];
        // Experiment D: try the predicted entry first. Exact names precede the wildcard in the entry order, so a
        // predicted exact match is the entry the linear scan would return; a predicted wildcard is only taken when
        // no exact entry matches (the scan below).
        // Only for nodes with many entries: with few entries the scan is cheap and a mispredicted hint (unprojected
        // siblings interleaved) costs more than it saves (measured: 3-of-20 -1.5 % with the hint on 3 entries).
        int h = end - start >= HINT_MIN_ENTRIES ? hint[node] : end;
        if (h < end && !plan.childWildcard[h] && childSym[h] == local && childUri[h] == uri) {
            hint[node] = h + 1 < end ? h + 1 : start;
            return h;
        }
        for (int e = start; e < end; e++) {
            if (plan.childWildcard[e] || (childSym[e] == local && childUri[e] == uri)) {
                hint[node] = e + 1 < end ? e + 1 : start;
                return e;
            }
        }
        return -1;
    }


    /** Extracts the record at the current START_ELEMENT; returns true if it passes the filter. */
    private boolean extract() {
        recordStart = c.eventStartOffset();
        sizeCheck();
        rec.reset();
        attributes(0);
        int top = 0;
        nodeStack[0] = 0;
        long maxEnd = recordStart + maxRecordBytes < 0 ? Long.MAX_VALUE : recordStart + maxRecordBytes;
        for (;;) {
            XmlEvent e = fused ? c.nextTag(maxEnd) : c.next();
            sizeCheck();
            if (e == XmlEvent.START_ELEMENT) {
                int ch = child(nodeStack[top]);
                if (ch < 0) {
                    skip();
                    continue;
                }
                int n = plan.childNode[ch];
                attributes(n);
                if (plan.nodeValueFields[n].length > 0) {
                    value(n);
                } else {
                    nodeStack[++top] = n; // bounded: the plan's compiled trie depth sizes the stack
                }
            } else if (e == XmlEvent.END_ELEMENT) {
                if (top == 0) {
                    break;
                }
                top--;
            }
        }
        matchDepth--; // the record element ended
        scanned++;
        for (int f = 0; f < rec.count.length; f++) {
            if (rec.count[f] < plan.fieldArr[f].min) {
                throw projection(XmlErrorCode.PROJECTION_REQUIRED_FIELD, "required field '" + plan.fieldArr[f].name
                        + "' is missing (record " + scanned + ")");
            }
        }
        if (plan.filterProgram == null || rec.eval(plan.filterProgram)) {
            accepted++;
            return true;
        }
        return false;
    }

    /** Skips the current element's subtree inside a record: fully validated, and bounded by the record-size limit. */
    private void skip() {
        if (!fused) {
            int target = c.depth();
            for (;;) {
                XmlEvent e = c.next();
                sizeCheck();
                if (e == XmlEvent.END_ELEMENT && c.depth() == target) {
                    return;
                }
            }
        }
        long maxEnd = recordStart + maxRecordBytes < 0 ? Long.MAX_VALUE : recordStart + maxRecordBytes;
        if (!c.skipSubtree(maxEnd)) {
            sizeCheck(); // stopped at the first event ending beyond the record limit: throws
            throw new IllegalStateException("record-size stop without exceeding the limit");
        }
        sizeCheck();
    }

    /**
     * Record-size limit: the bytes consumed since the first byte of the record's start tag. Checked after
     * every event of the record, so the error is raised at the first event that ends beyond the limit; events do
     * not depend on input chunking, so the error and its location are deterministic.
     */
    private void sizeCheck() {
        long size = c.consumedOffset() - recordStart;
        if (size > maxRecordBytes) {
            throw new XmlException(XmlErrorCode.RECORD_SIZE_LIMIT, "record " + (scanned + 1) + " exceeds maxRecordBytes "
                    + maxRecordBytes + " (record started at internal offset " + recordStart + ")", c.location(),
                    maxRecordBytes, null);
        }
    }

    private void attributes(int node) {
        int[] fs = plan.nodeAttrFields[node];
        if (fs.length == 0) {
            return;
        }
        resolve();
        int n = c.attributeCount();
        for (int f : fs) {
            for (int i = 0; i < n; i++) {
                if (c.attributeLocalSymbol(i) == attrSym[f] && c.attributeUriId(i) == attrUri[f]) {
                    occurrence(f);
                    rec.store(f, c.valueArray(i), c.valueOffset(i), c.valueOffset(i) + c.valueLength(i), false);
                    break;
                }
            }
        }
    }

    private boolean nilAttribute() {
        if (c.attributeCount() == 0) {
            return false; // the common case: no attribute, no nil
        }
        resolve();
        if (xsiUri < 0 || nilSym < 0) {
            return false;
        }
        for (int i = 0, n = c.attributeCount(); i < n; i++) {
            if (c.attributeLocalSymbol(i) == nilSym && c.attributeUriId(i) == xsiUri) {
                return c.attributeValue(i).asBoolean();
            }
        }
        return false;
    }

    /** Reads the text content of the current value element (consumes through its END_ELEMENT). */
    private void value(int node) {
        boolean nil = nilAttribute();
        int[] fs = plan.nodeValueFields[node];
        Field.Mixed mixed = plan.fieldArr[fs[0]].mixed; // uniform per element: conflicts are compile errors
        for (int f : fs) {
            if (nil && !plan.fieldArr[f].nillable) {
                throw projection(XmlErrorCode.PROJECTION_NIL, "field '" + plan.fieldArr[f].name + "' is nil but not nillable");
            }
            occurrence(f);
        }
        int start = rec.beginValue();
        int len = 0;
        int nested = 0;
        boolean child = false;
        for (;;) {
            XmlEvent e = c.next();
            sizeCheck();
            if (e == XmlEvent.TEXT || e == XmlEvent.CDATA) {
                int n = c.valueLength(-1);
                if ((long) len + n > MAX_VALUE_BYTES) {
                    throw new XmlException(XmlErrorCode.TEXT_LENGTH_LIMIT, "projected field value exceeds " + MAX_VALUE_BYTES + " bytes",
                            c.location(), MAX_VALUE_BYTES, null);
                }
                rec.appendValue(c.valueArray(-1), c.valueOffset(-1), n);
                len += n;
            } else if (e == XmlEvent.START_ELEMENT) {
                child = true;
                if (mixed == Field.Mixed.REJECT) {
                    throw projection(XmlErrorCode.PROJECTION_MIXED_CONTENT, "field '" + plan.fieldArr[fs[0]].name
                            + "' element contains child elements (mixed content rejected)");
                }
                nested++;
            } else if (e == XmlEvent.END_ELEMENT) {
                if (nested == 0) {
                    break;
                }
                nested--;
            }
        }
        if (nil && (len > 0 || child)) {
            throw projection(XmlErrorCode.PROJECTION_NIL, "nil element of field '" + plan.fieldArr[fs[0]].name + "' has content");
        }
        for (int f : fs) {
            rec.store(f, rec.arena, start, start + len, nil);
        }
        rec.endValue();
    }

    /** Cardinality check before storing an occurrence. */
    private void occurrence(int f) {
        if (rec.count[f] >= plan.fieldArr[f].max) {
            throw projection(XmlErrorCode.PROJECTION_CARDINALITY, "field '" + plan.fieldArr[f].name + "' occurs more than "
                    + plan.fieldArr[f].max + " time(s)");
        }
    }

    private XmlException projection(XmlErrorCode code, String msg) {
        return new XmlException(code, msg, c.location(), -1, null);
    }

    /**
     * Combined high-water (kernel + projection) of this document's accounted working memory, in bytes; valid after
     * close. Bounded by {@code maxWorkingMemoryBytes}.
     */
    public long workingMemoryHighWater() {
        return c.managedHighWater();
    }

    /** Kernel-partition high-water (input window, names, attributes, namespaces, scratch). */
    public long kernelMemoryHighWater() {
        return c.kernelHighWater();
    }

    /** Projection-partition high-water (matcher state, record storage, lists, caches, conversion scratch). */
    public long projectionMemoryHighWater() {
        return c.projectionHighWater();
    }

    /** Bytes currently reserved by the projection partition (0 once the document completed, failed or closed). */
    long projectionReserved() {
        return mem.reserved();
    }

    /** Closes the reader and its cursor (releasing all projection memory first). Idempotent. */
    @Override
    public void close() {
        if (!closed) {
            closed = true;
            releaseMemory();
            c.close();
        }
    }
}
