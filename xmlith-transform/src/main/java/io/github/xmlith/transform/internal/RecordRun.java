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
package io.github.xmlith.transform.internal;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.ValueCodec;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.query.internal.Evaluator;
import io.github.xmlith.query.internal.NameTest;
import io.github.xmlith.query.internal.Program;
import io.github.xmlith.query.internal.RunMemory;
import io.github.xmlith.transform.MissingPolicy;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordHook;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;

/**
 * Executes a compiled record transform over one cursor in a single pass: record framing on the
 * absolute record path, value capture through the program's trie (groups as items), the optional validation hook on
 * every record event, record-end structural checks, filter, conversion, derived values, then one {@link RecordView}
 * per accepted record to the sink. Unselected subtrees are skipped by the parser with full checking, or consumed and
 * forwarded when a hook observes the record. Single-owner; all buffers reserved in the run memory.
 */
public final class RecordRun {
    static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    private final RProgram p;
    private CursorImpl c;
    private final RecordHook hook;
    private final RecordSink sink;
    private final RunMemory mem;
    private final Bytes.Here here;
    private final Map<String, Object> bindings;
    private final long maxRecordBytes;

    private final List<NameTest> names = new ArrayList<>();
    private int[] sym;
    private int[] uri;
    private int seenS = -1;
    private int seenU = -1;
    private final int[] recName;
    private final int[] nodeName;
    private final int[][] nodeAttrName;
    private final int[][] kidIds;
    private final boolean[] slotOutput;
    private final int[][] kidNames;
    private final boolean[] anyLocal;
    private final boolean[] anyUri;
    private int xsiUri = -1;
    private int nilSym = -1;

    private int depth;
    private int matched;

    private long ordinal = -1;
    private long recordStart;
    private int[] actNodes = new int[64];
    private int[] actStart = new int[16];
    private int[] actCount = new int[16];
    private int[] vflags = new int[16];
    private int[][] elemCaps = new int[16][];
    private int[] elemCapN = new int[16];
    private int[][] elemCapItem = new int[16][];
    private int[][] textCaps = new int[16][];
    private int[] textCapN = new int[16];
    private int[][] textCapItem = new int[16][];
    private static final int V_TARGET = 1;
    private static final int V_COMPLEX = 2;
    private static final int V_NIL = 4;
    private final Bytes acc;
    // concat captures (open)
    private int concatN;
    private int[] concatSlot = new int[4];
    private int[] concatDepth = new int[4];
    private int[] concatItem = new int[4];
    private int[] concatNil = new int[4];
    private Bytes[] concatBuf = new Bytes[4];

    private final Bytes data;
    private final int[] cnt;
    private int[][] eOff;
    private int[][] eLen;
    private int[][] eFlg;
    private int[][] eItem;
    // group items
    private final int[] items;
    private int[][] itemParent;
    private final int[] curItem;

    private final Bytes text;
    private int[][] tOff;
    private int[][] tLen;
    private long[][] lv;
    private double[][] dv;
    private Object[][] ov;
    private int[][] slotItemStart;
    private int[][] groupItemStart;
    private final Object[][] deriveVal;
    /** B1: output bytes of each derived value, formatted once per item into the text arena. */
    private int[][] deriveOff;
    private int[][] deriveLen;
    private final Evaluator filterEval;
    private final Evaluator[] deriveEval;
    private final SlotValues values = new SlotValues();
    private final View[] views;
    private final String[] defaults;

    public long seen;
    public long filtered;
    public long rejected;
    public long emitted;
    public XmlException firstRejection;
    public long typeMismatches;

    /**
     * Upper-bound estimate of the run structures the constructor allocates: the fixed growable arrays, per
     * node/name/slot/group/derive arrays, the views, the evaluators' stacks and their copies of the bound variables, and
     * the three value buffers' initial capacities. Reserved before any of them is allocated.
     */
    static long initBytes(RProgram p, Map<String, Object> bindings) {
        long b = 4096; // fixed arrays (activation, capture and concat stacks) and object headers
        long names = p.recordSteps.length;
        for (RProgram.Node n : p.nodes) {
            b += 4 + 2 * (8 + 16) + 8 + 16 + 8L * n.children.size() + 4L * n.attrTests.size();
            names += 1 + n.attrTests.size();
        }
        b += names * (2 + 8 + 64);
        b += p.slots.size() * 512L;
        b += p.groups.size() * 320L;
        long vars = 0;
        for (Object v : bindings.values()) {
            vars += v instanceof String str ? 16 + 3L * str.length() : 32;
        }
        int evals = p.derives.size() + (p.filter == null ? 0 : 1);
        for (RProgram.Derive d : p.derives) {
            b += 40 + 256 + 40L * (d.program.maxStack + 1) + 2 * (16 + 16); // + derived output spans (B1)
        }
        if (p.filter != null) {
            b += 256 + 40L * (p.filter.maxStack + 1);
        }
        b += evals * vars;
        return b;
    }

    public RecordRun(RProgram p, CursorImpl c, RecordHook hook, RecordSink sink, RunMemory mem, Map<String, Object> bindings) {
        this.p = p;
        this.c = c;
        this.hook = hook;
        this.sink = sink;
        this.mem = mem;
        this.bindings = bindings;
        this.maxRecordBytes = c.maxRecordBytes();
        this.here = () -> this.c.location();
        mem.reserve(initBytes(p, bindings), XmlLocation.UNKNOWN); // before any run structure is allocated
        recName = new int[p.recordSteps.length];
        for (int i = 0; i < recName.length; i++) {
            recName[i] = name(p.recordSteps[i]);
        }
        nodeName = new int[p.nodes.size()];
        nodeAttrName = new int[p.nodes.size()][];
        for (RProgram.Node n : p.nodes) {
            nodeName[n.id] = n.test == null ? -1 : name(n.test);
            nodeAttrName[n.id] = new int[n.attrTests.size()];
            for (int k = 0; k < n.attrTests.size(); k++) {
                nodeAttrName[n.id][k] = name(n.attrTests.get(k));
            }
        }
        slotOutput = new boolean[p.slots.size()];
        for (RProgram.Slot sl : p.slots) {
            slotOutput[sl.id] = sl.output;
        }
        kidIds = new int[p.nodes.size()][];
        kidNames = new int[p.nodes.size()][];
        for (RProgram.Node n : p.nodes) {
            kidIds[n.id] = new int[n.children.size()];
            kidNames[n.id] = new int[n.children.size()];
            for (int j = 0; j < n.children.size(); j++) {
                kidIds[n.id][j] = n.children.get(j).id;
                kidNames[n.id][j] = nodeName[n.children.get(j).id];
            }
        }
        anyLocal = new boolean[names.size()];
        anyUri = new boolean[names.size()];
        for (int k = 0; k < names.size(); k++) {
            anyLocal[k] = names.get(k).local == null;
            anyUri[k] = names.get(k).uri == null;
        }
        sym = new int[names.size()];
        uri = new int[names.size()];
        Arrays.fill(sym, -1);
        Arrays.fill(uri, -1);
        int ns = p.slots.size();
        int ng = p.groups.size();
        acc = new Bytes(mem, 256);
        data = new Bytes(mem, 1024);
        text = new Bytes(mem, 1024);
        cnt = new int[ns];
        eOff = new int[ns][4];
        eLen = new int[ns][4];
        eFlg = new int[ns][4];
        eItem = new int[ns][4];
        tOff = new int[ns][4];
        tLen = new int[ns][4];
        lv = new long[ns][4];
        dv = new double[ns][4];
        ov = new Object[ns][4];
        slotItemStart = new int[ns][];
        items = new int[ng];
        itemParent = new int[ng][4];
        curItem = new int[ng];
        groupItemStart = new int[ng][];
        deriveVal = new Object[p.derives.size()][4];
        deriveOff = new int[p.derives.size()][4];
        deriveLen = new int[p.derives.size()][4];
        deriveEval = new Evaluator[p.derives.size()];
        for (int k = 0; k < deriveEval.length; k++) {
            deriveEval[k] = new Evaluator(p.derives.get(k).program, false, p.maxDecimalDigits);
            deriveEval[k].bind(bindings);
        }
        if (p.filter != null) {
            filterEval = new Evaluator(p.filter, false, p.maxDecimalDigits);
            filterEval.bind(bindings);
        } else {
            filterEval = null;
        }
        defaults = new String[ns];
        for (RProgram.Slot sl : p.slots) {
            if (sl.defaultValue != null) {
                defaults[sl.id] = canonicalDefault(sl);
            }
        }
        views = new View[ng];
        for (int g = 0; g < ng; g++) {
            views[g] = new View(g);
        }
    }

    /** The default value in the field type's canonical output form (validated once per run). */
    private static String canonicalDefault(RProgram.Slot s) {
        byte[] u = s.defaultValue.getBytes(StandardCharsets.UTF_8);
        try {
            return switch (s.type) {
                case STRING -> s.defaultValue;
                case INT, LONG -> Long.toString(ValueCodec.parseLong(u, 0, u.length, s.type == FieldType.INT ? Integer.MIN_VALUE
                        : Long.MIN_VALUE, s.type == FieldType.INT ? Integer.MAX_VALUE : Long.MAX_VALUE, s.type.name()));
                case BIG_INTEGER -> ValueCodec.parseBigInteger(u, 0, u.length).toString();
                case DECIMAL -> ValueCodec.parseDecimal(u, 0, u.length).toPlainString();
                case DOUBLE -> Double.toString(ValueCodec.parseDouble(u, 0, u.length, false));
                case BOOLEAN -> ValueCodec.parseBoolean(u, 0, u.length) ? "true" : "false";
                case DATE -> ValueCodec.parseDate(u, 0, u.length).toString();
                case DATE_TIME -> ValueCodec.parseDateTime(u, 0, u.length, false).toString();
                case OFFSET_DATE_TIME -> ValueCodec.parseDateTime(u, 0, u.length, true).toString();
            };
        } catch (XmlException x) {
            throw new XmlException(XmlErrorCode.TRANSFORM_INVALID, "default value of field '" + s.name + "' is not a valid " + s.type,
                    XmlLocation.UNKNOWN, -1, x);
        }
    }

    private int name(NameTest t) {
        names.add(t);
        return names.size() - 1;
    }


    public void run() {
        sink.open(p.shape);
        XmlEvent e;
        while ((e = c.next()) != XmlEvent.END_DOCUMENT) {
            if (e == XmlEvent.START_ELEMENT) {
                resolve();
                if (depth == matched && matched < recName.length && elementIs(recName[matched])) {
                    matched++;
                    depth++;
                    if (matched == recName.length) {
                        record();
                        matched--;
                        depth--;
                    }
                } else {
                    c.skipSubtree(); // not on the record path: checked by the parser, nothing to do here
                }
            } else if (e == XmlEvent.END_ELEMENT) {
                if (matched == depth) {
                    matched--;
                }
                depth--;
            }
        }
    }


    /**
     * Worker mode: processes one owned record fragment. {@code fc} is positioned before the fragment's START_DOCUMENT;
     * its root element is record {@code ordinal} (0-based; the coordinator matched the record path). The sink was
     * opened once by {@link #openWorker()}; name resolution is redone for the fragment's own name tables.
     */
    public void runFragment(CursorImpl fc, long recordOrdinal) {
        this.c = fc; // the worker's fragments share one parser whose name tables persist: resolved ids stay valid
        XmlEvent e = fc.next();
        while (e != XmlEvent.START_ELEMENT) {
            e = fc.next(); // START_DOCUMENT
        }
        resolve();
        ordinal = recordOrdinal - 1;
        int m = matched;
        int d = depth;
        matched = recName.length;
        depth = recName.length;
        try {
            record();
        } finally {
            matched = m;
            depth = d;
        }
        while (fc.next() != XmlEvent.END_DOCUMENT) {
            // nothing follows the record in a fragment but END_DOCUMENT
        }
    }

    /** Worker mode: the fragments now come from a new parser workspace (fresh name tables): resolve names again. */
    public void resetResolution() {
        seenS = -1;
        seenU = -1;
        Arrays.fill(sym, -1);
        Arrays.fill(uri, -1);
        xsiUri = -1;
        nilSym = -1;
    }

    /** Worker mode: opens the worker's fragment writer once. */
    public void openWorker() {
        sink.open(p.shape);
    }

    private byte[][] localBytes;
    private byte[][] uriBytes;
    private static final byte[] XSI_BYTES = XSI.getBytes(StandardCharsets.UTF_8);
    private static final byte[] NIL_BYTES = "nil".getBytes(StandardCharsets.UTF_8);

    private void resolve() {
        int s = c.symbolCount();
        int u = c.uriCount();
        if (s == seenS && u == seenU) {
            return;
        }
        seenS = s;
        seenU = u;
        if (localBytes == null) {
            localBytes = new byte[names.size()][];
            uriBytes = new byte[names.size()][];
            for (int k = 0; k < names.size(); k++) {
                NameTest t = names.get(k);
                localBytes[k] = t.local == null ? null : t.local.getBytes(StandardCharsets.UTF_8);
                uriBytes[k] = t.uri == null ? null : t.uri.getBytes(StandardCharsets.UTF_8);
            }
        }
        for (int k = 0; k < names.size(); k++) {
            if (localBytes[k] != null && sym[k] < 0) {
                sym[k] = c.findSymbol(localBytes[k]);
            }
            if (uriBytes[k] != null && uri[k] < 0) {
                uri[k] = c.findUri(uriBytes[k]);
            }
        }
        if (xsiUri < 0) {
            xsiUri = c.findUri(XSI_BYTES);
        }
        if (nilSym < 0) {
            nilSym = c.findSymbol(NIL_BYTES);
        }
    }

    private boolean elementIs(int k) {
        NameTest t = names.get(k);
        return (t.local == null || (sym[k] >= 0 && c.elementLocalSymbol() == sym[k])) && (t.uri == null || (uri[k] >= 0 && c.elementUriId() == uri[k]));
    }

    private int attribute(int k) {
        if (sym[k] < 0 || uri[k] < 0) {
            return -1;
        }
        for (int a = 0, n = c.attributeCount(); a < n; a++) {
            if (c.attributeLocalSymbol(a) == sym[k] && c.attributeUriId(a) == uri[k]) {
                return a;
            }
        }
        return -1;
    }

    private boolean nil() {
        if (xsiUri < 0 || nilSym < 0) {
            return false;
        }
        for (int a = 0, n = c.attributeCount(); a < n; a++) {
            if (c.attributeLocalSymbol(a) == nilSym && c.attributeUriId(a) == xsiUri) {
                String v = new String(c.valueArray(a), c.valueOffset(a), c.valueLength(a), StandardCharsets.UTF_8).strip();
                return v.equals("true") || v.equals("1");
            }
        }
        return false;
    }


    /** Cooperative cancellation (sequential runs). */
    public io.github.xmlith.transform.RunControl control;

    private void record() {
        if (control != null && control.cancelled()) {
            throw new XmlException(io.github.xmlith.XmlErrorCode.CANCELLED, "run cancelled", c.location());
        }
        long ord = ++ordinal;
        seen++;
        recordStart = c.eventStartOffset();
        XmlLocation where = c.location();
        data.len = 0;
        text.len = 0;
        acc.len = 0;
        concatN = 0;
        Arrays.fill(cnt, 0);
        Arrays.fill(items, 0);
        items[0] = 1;
        itemParent[0][0] = -1;
        Arrays.fill(curItem, 0);
        if (hook != null) {
            hook.beginRecord(c.namespaceUri(), c.localName(), ord);
            hook.event(XmlEvent.START_ELEMENT);
        }
        int r = 0;
        actStart[0] = 0;
        actCount[0] = 1;
        actNodes[0] = p.root.id;
        vflags[0] = 0;
        elemCapN[0] = 0;
        textCapN[0] = 0;
        enter(0, p.root);
        while (true) {
            XmlEvent e = c.next();
            if (hook != null) {
                hook.event(e);
            }
            if (c.consumedOffset() - recordStart > maxRecordBytes) {
                throw new XmlException(XmlErrorCode.RECORD_SIZE_LIMIT, "record " + ord + " exceeds maxRecordBytes " + maxRecordBytes,
                        c.location(), maxRecordBytes, null);
            }
            switch (e) {
                case START_ELEMENT -> {
                    resolve();
                    if ((vflags[r] & V_TARGET) != 0) {
                        vflags[r] |= V_COMPLEX;
                    }
                    int nr = r + 1;
                    ensureDepth(nr);
                    int start = actStart[r] + actCount[r];
                    int n = 0;
                    int es = c.elementLocalSymbol();
                    int eu = c.elementUriId();
                    for (int k = 0; k < actCount[r]; k++) {
                        int nid = actNodes[actStart[r] + k];
                        int[] kids = kidIds[nid];
                        int[] kn = kidNames[nid];
                        for (int j = 0; j < kids.length; j++) {
                            int t = kn[j];
                            if ((anyLocal[t] || sym[t] == es && es >= 0) && (anyUri[t] || uri[t] == eu && eu >= 0)) {
                                if (start + n == actNodes.length) {
                                    mem.reserve(actNodes.length * 8L, c.location()); // new capacity while the old is live
                                    actNodes = Arrays.copyOf(actNodes, actNodes.length * 2);
                                    mem.unreserve(actNodes.length * 2L);
                                }
                                actNodes[start + n++] = kids[j];
                            }
                        }
                    }
                    if (n == 0 && concatN == 0) {
                        skip();
                        continue;
                    }
                    r = nr;
                    actStart[r] = start;
                    actCount[r] = n;
                    vflags[r] = 0;
                    elemCapN[r] = 0;
                    textCapN[r] = 0;
                    for (int k = 0; k < n; k++) {
                        enter(r, p.nodes.get(actNodes[start + k]));
                    }
                }
                case TEXT, CDATA -> {
                    byte[] b = c.valueArray(-1);
                    int o = c.valueOffset(-1);
                    int l = c.valueLength(-1);
                    if ((vflags[r] & (V_TARGET | V_COMPLEX)) == V_TARGET) {
                        acc.append(b, o, l, here);
                    }
                    for (int k = 0; k < textCapN[r]; k++) {
                        put(textCaps[r][k], textCapItem[r][k], 0, b, o, l);
                    }
                    for (int k = 0; k < concatN; k++) {
                        concatBuf[k].append(b, o, l, here);
                    }
                }
                case END_ELEMENT -> {
                    leave(r);
                    if (r == 0) {
                        boolean ok = hook == null || hook.endRecord();
                        if (ok) {
                            finish(ord, where);
                        } else {
                            rejected++;
                        }
                        return;
                    }
                    r--;
                }
                default -> {
                }
            }
        }
    }

    /** Skips the current START_ELEMENT's subtree: by the parser, or event by event when a hook observes the record. */
    private void skip() {
        if (hook == null) {
            c.skipSubtree();
            return;
        }
        int d = 1;
        while (d > 0) {
            XmlEvent e = c.next();
            hook.event(e);
            if (e == XmlEvent.START_ELEMENT) {
                d++;
            } else if (e == XmlEvent.END_ELEMENT) {
                d--;
            } else if (e == XmlEvent.END_DOCUMENT) {
                throw new IllegalStateException("END_DOCUMENT inside a record");
            }
        }
    }

    private void ensureDepth(int r) {
        if (r < vflags.length) {
            return;
        }
        int n = vflags.length * 2;
        mem.reserve(n * 40L, c.location()); // new capacity while the old is live; old released after the copy
        actStart = Arrays.copyOf(actStart, n);
        actCount = Arrays.copyOf(actCount, n);
        vflags = Arrays.copyOf(vflags, n);
        elemCaps = Arrays.copyOf(elemCaps, n);
        elemCapN = Arrays.copyOf(elemCapN, n);
        elemCapItem = Arrays.copyOf(elemCapItem, n);
        textCaps = Arrays.copyOf(textCaps, n);
        textCapN = Arrays.copyOf(textCapN, n);
        textCapItem = Arrays.copyOf(textCapItem, n);
        mem.unreserve(n / 2 * 40L);
    }

    /** Applies trie node {@code n} to the element at relative depth {@code r} (its start tag is current). */
    private void enter(int r, RProgram.Node n) {
        for (int gid : n.groupStarts) {
            RProgram.Group g = p.groups.get(gid);
            int it = items[gid];
            if (it == itemParent[gid].length) {
                mem.reserve(it * 8L, c.location());
                itemParent[gid] = Arrays.copyOf(itemParent[gid], it * 2);
                mem.unreserve(it * 4L);
            }
            itemParent[gid][it] = curItem[g.parent];
            curItem[gid] = it;
            items[gid] = it + 1;
        }
        for (int k = 0; k < n.attrCaptures.size(); k++) {
            int[] ac = n.attrCaptures.get(k);
            int a = attribute(nodeAttrName[n.id][ac[1]]);
            if (a >= 0) {
                int s = ac[0];
                put(s, curItem[p.slots.get(s).group], 0, c.valueArray(a), c.valueOffset(a), c.valueLength(a));
            }
        }
        boolean nil = false;
        if (!n.elementCaptures.isEmpty()) {
            nil = nil();
        }
        for (int s : n.elementCaptures) {
            RProgram.Slot slot = p.slots.get(s);
            int item = curItem[slot.group];
            if (slot.concat) {
                openConcat(s, r, item, nil);
                continue;
            }
            if (elemCaps[r] == null) {
                elemCaps[r] = new int[4];
                elemCapItem[r] = new int[4];
            }
            if (elemCapN[r] == elemCaps[r].length) {
                elemCaps[r] = Arrays.copyOf(elemCaps[r], elemCapN[r] * 2);
                elemCapItem[r] = Arrays.copyOf(elemCapItem[r], elemCapN[r] * 2);
            }
            elemCaps[r][elemCapN[r]] = s;
            elemCapItem[r][elemCapN[r]++] = item;
            if ((vflags[r] & V_TARGET) == 0) {
                vflags[r] |= V_TARGET | (nil ? V_NIL : 0);
                acc.len = 0;
            }
        }
        for (int s : n.textCaptures) {
            if (textCaps[r] == null) {
                textCaps[r] = new int[4];
                textCapItem[r] = new int[4];
            }
            if (textCapN[r] == textCaps[r].length) {
                textCaps[r] = Arrays.copyOf(textCaps[r], textCapN[r] * 2);
                textCapItem[r] = Arrays.copyOf(textCapItem[r], textCapN[r] * 2);
            }
            textCaps[r][textCapN[r]] = s;
            textCapItem[r][textCapN[r]++] = curItem[p.slots.get(s).group];
        }
    }

    private void openConcat(int s, int r, int item, boolean nil) {
        if (concatN == concatSlot.length) {
            concatSlot = Arrays.copyOf(concatSlot, concatN * 2);
            concatDepth = Arrays.copyOf(concatDepth, concatN * 2);
            concatItem = Arrays.copyOf(concatItem, concatN * 2);
            concatNil = Arrays.copyOf(concatNil, concatN * 2);
            concatBuf = Arrays.copyOf(concatBuf, concatN * 2);
        }
        if (concatBuf[concatN] == null) {
            concatBuf[concatN] = new Bytes(mem, 64);
        }
        concatBuf[concatN].len = 0;
        concatSlot[concatN] = s;
        concatDepth[concatN] = r;
        concatItem[concatN] = item;
        concatNil[concatN] = nil ? 1 : 0;
        concatN++;
    }

    private void leave(int r) {
        int f = vflags[r];
        if ((f & V_TARGET) != 0) {
            int flags = (f & V_NIL) != 0 ? Evaluator.NIL : (f & V_COMPLEX) != 0 ? Evaluator.COMPLEX : 0;
            int len = flags == 0 ? acc.len : 0;
            for (int k = 0; k < elemCapN[r]; k++) {
                put(elemCaps[r][k], elemCapItem[r][k], flags, acc.a, 0, len);
            }
        }
        while (concatN > 0 && concatDepth[concatN - 1] == r) {
            int k = --concatN;
            boolean nil = concatNil[k] == 1;
            put(concatSlot[k], concatItem[k], nil ? Evaluator.NIL : 0, concatBuf[k].a, 0, nil ? 0 : concatBuf[k].len);
        }
        vflags[r] = 0;
        elemCapN[r] = 0;
        textCapN[r] = 0;
    }

    private void put(int s, int item, int flags, byte[] b, int o, int l) {
        int n = cnt[s];
        if (n == eOff[s].length) {
            int nn = n * 2;
            mem.reserve(nn * 16L, c.location());
            eOff[s] = Arrays.copyOf(eOff[s], nn);
            eLen[s] = Arrays.copyOf(eLen[s], nn);
            eFlg[s] = Arrays.copyOf(eFlg[s], nn);
            eItem[s] = Arrays.copyOf(eItem[s], nn);
            mem.unreserve(n * 16L);
        }
        eOff[s][n] = data.len;
        eLen[s][n] = l;
        eFlg[s][n] = flags;
        eItem[s][n] = item;
        data.append(b, o, l, here);
        cnt[s] = n + 1;
        if (!slotOutput[s] && n + 1 > p.maxPredicateValues) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + p.maxPredicateValues + " values of "
                    + p.slots.get(s).path + " in one record", c.location(), p.maxPredicateValues, null);
        }
    }


    private XmlException violation(XmlErrorCode code, String what, long ord, XmlLocation where) {
        return new XmlException(code, "record " + ord + ": " + what, where);
    }

    private void finish(long ord, XmlLocation where) {
        indexItems();
        try {
            // 1. structural contract of every record (filtered or not)
            for (RProgram.Group g : p.groups) {
                if (g.id > 0) {
                    int[] st = groupItemStart[g.id];
                    for (int pi = 0; pi < items[g.parent]; pi++) {
                        int n = st[pi + 1] - st[pi];
                        if (n < g.min) {
                            throw violation(XmlErrorCode.TRANSFORM_REQUIRED, "group '" + g.name + "' has " + n + " items, at least " + g.min
                                    + " required", ord, where);
                        }
                        if (n > g.max) {
                            throw violation(XmlErrorCode.TRANSFORM_CARDINALITY, "group '" + g.name + "' has " + n + " items, at most " + g.max,
                                    ord, where);
                        }
                    }
                }
            }
            for (RProgram.Slot s : p.slots) {
                if (!s.output) {
                    continue;
                }
                int[] st = slotItemStart[s.id];
                for (int it = 0; it < items[s.group]; it++) {
                    int n = st[it + 1] - st[it];
                    if (n < s.min && s.defaultValue == null) {
                        throw violation(XmlErrorCode.TRANSFORM_REQUIRED, "required field '" + s.name + "' (" + s.path + ") is missing", ord, where);
                    }
                    if (n > s.max) {
                        throw violation(XmlErrorCode.TRANSFORM_CARDINALITY, "field '" + s.name + "' occurs " + n + " times, at most " + s.max,
                                ord, where);
                    }
                    for (int e = st[it]; e < st[it + 1]; e++) {
                        int f = eFlg[s.id][e];
                        if ((f & Evaluator.NIL) != 0 && !s.nillable) {
                            throw violation(XmlErrorCode.TRANSFORM_NIL, "field '" + s.name + "' is xsi:nil but not nillable()", ord, where);
                        }
                        if ((f & Evaluator.COMPLEX) != 0) {
                            throw violation(XmlErrorCode.TRANSFORM_MIXED_CONTENT, "field '" + s.name + "' (" + s.path
                                    + ") has element children; select concatText() to convert mixed content explicitly", ord, where);
                        }
                    }
                }
            }
            // 2. filter
            if (filterEval != null) {
                values.at(p.filterSlots, 0);
                int r = filterEval.eval(values, true, where);
                typeMismatches += filterEval.drainMismatches();
                if (r != Evaluator.TRUE) {
                    filtered++;
                    return;
                }
            }
            // 3. conversions and derived values (accepted records only)
            convert(ord, where);
            derive(ord, where);
        } catch (XmlException x) {
            if (p.onError == OnError.REJECT_RECORD && isRecordError(x.code())) {
                rejected++;
                if (firstRejection == null) {
                    firstRejection = x;
                }
                return;
            }
            throw x;
        }
        emitted++;
        View v = views[0];
        v.item = 0;
        v.ordinal = ord;
        sink.accept(v);
    }

    private static boolean isRecordError(XmlErrorCode c) {
        return switch (c) {
            case TRANSFORM_REQUIRED, TRANSFORM_CARDINALITY, TRANSFORM_NIL, TRANSFORM_MIXED_CONTENT, TRANSFORM_CONVERSION, TRANSFORM_VALUE,
                    QUERY_CARDINALITY, QUERY_ARITHMETIC, QUERY_TYPE_ERROR -> true;
            default -> false;
        };
    }

    /** Entry ranges per (slot, item) and item ranges per (group, parent item): entries and items are in document order. */
    private void indexItems() {
        for (RProgram.Slot s : p.slots) {
            int ni = items[s.group];
            int[] st = slotItemStart[s.id];
            if (st == null || st.length < ni + 1) {
                st = new int[Math.max(ni + 1, 4)];
                slotItemStart[s.id] = st;
            }
            Arrays.fill(st, 0, ni + 1, 0);
            int n = cnt[s.id];
            for (int e = 0; e < n; e++) {
                st[eItem[s.id][e] + 1]++;
            }
            for (int it = 0; it < ni; it++) {
                st[it + 1] += st[it];
            }
        }
        for (RProgram.Group g : p.groups) {
            if (g.id == 0) {
                continue;
            }
            int np = items[g.parent];
            int[] st = groupItemStart[g.id];
            if (st == null || st.length < np + 1) {
                st = new int[Math.max(np + 1, 4)];
                groupItemStart[g.id] = st;
            }
            Arrays.fill(st, 0, np + 1, 0);
            for (int it = 0; it < items[g.id]; it++) {
                st[itemParent[g.id][it] + 1]++;
            }
            for (int k = 0; k < np; k++) {
                st[k + 1] += st[k];
            }
        }
    }

    private void convert(long ord, XmlLocation where) {
        for (RProgram.Slot s : p.slots) {
            if (!s.output) {
                continue;
            }
            int n = cnt[s.id];
            if (tOff[s.id].length < n) {
                int nn = Math.max(n, tOff[s.id].length * 2);
                int old = tOff[s.id].length;
                mem.reserve(nn * 32L, where);
                tOff[s.id] = new int[nn];
                tLen[s.id] = new int[nn];
                lv[s.id] = new long[nn];
                dv[s.id] = new double[nn];
                ov[s.id] = new Object[nn];
                mem.unreserve(old * 32L);
            }
            for (int e = 0; e < n; e++) {
                if ((eFlg[s.id][e] & Evaluator.NIL) != 0) {
                    continue;
                }
                convert(s, e, data.a, eOff[s.id][e], eLen[s.id][e], ord, where);
            }
        }
    }

    private void convert(RProgram.Slot s, int e, byte[] b, int o, int l, long ord, XmlLocation where) {
        int id = s.id;
        try {
            switch (s.type) {
                case STRING -> {
                    tOff[id][e] = -1 - o; // a span of the data arena
                    tLen[id][e] = l;
                }
                case INT, LONG -> {
                    long v = ValueCodec.parseLong(b, o, o + l, s.type == FieldType.INT ? Integer.MIN_VALUE : Long.MIN_VALUE,
                            s.type == FieldType.INT ? Integer.MAX_VALUE : Long.MAX_VALUE, s.type.name());
                    lv[id][e] = v;
                    textLong(id, e, v);
                }
                case BIG_INTEGER -> textString(id, e, (ov[id][e] = ValueCodec.parseBigInteger(b, o, o + l)).toString());
                case DECIMAL -> {
                    long span = canonicalDecimal(b, o, l);
                    if (span >= 0) {
                        // already canonical: output the source bytes; the BigDecimal is made only on request
                        ov[id][e] = null;
                        tOff[id][e] = -1 - (int) (span >>> 32);
                        tLen[id][e] = (int) span;
                    } else {
                        BigDecimal d = ValueCodec.parseDecimal(b, o, o + l);
                        ov[id][e] = d;
                        textString(id, e, d.toPlainString());
                    }
                }
                case DOUBLE -> {
                    double d = ValueCodec.parseDouble(b, o, o + l, false);
                    dv[id][e] = d;
                    textString(id, e, Double.toString(d));
                }
                case BOOLEAN -> {
                    boolean v = ValueCodec.parseBoolean(b, o, o + l);
                    lv[id][e] = v ? 1 : 0;
                    textString(id, e, v ? "true" : "false");
                }
                case DATE -> textString(id, e, (ov[id][e] = ValueCodec.parseDate(b, o, o + l)).toString());
                case DATE_TIME -> textString(id, e, (ov[id][e] = ValueCodec.parseDateTime(b, o, o + l, false)).toString());
                case OFFSET_DATE_TIME -> textString(id, e, (ov[id][e] = ValueCodec.parseDateTime(b, o, o + l, true)).toString());
            }
        } catch (XmlException x) {
            throw new XmlException(XmlErrorCode.TRANSFORM_CONVERSION, "record " + ord + ": field '" + s.name + "' value is not a valid "
                    + s.type + " (" + x.code() + ")", where, -1, x);
        }
    }

    /**
     * When {@code b[o, o+l)} (after xs:decimal whitespace trimming) is already the canonical output form, i.e. equal
     * to {@code ValueCodec.parseDecimal(...).toPlainString()}: returns (start << 32 | length) of the trimmed span,
     * otherwise -1. Canonical: optional '-' on a non-zero value, no '+', integer digits without leading zeros
     * (a single 0 allowed), optionally '.' and at least one fraction digit.
     */
    static long canonicalDecimal(byte[] b, int o, int l) {
        int s = o;
        int e = o + l;
        while (s < e && (b[s] == ' ' || b[s] == '\t' || b[s] == '\n' || b[s] == '\r')) {
            s++;
        }
        while (e > s && (b[e - 1] == ' ' || b[e - 1] == '\t' || b[e - 1] == '\n' || b[e - 1] == '\r')) {
            e--;
        }
        int i = s;
        boolean neg = i < e && b[i] == '-';
        if (neg) {
            i++;
        }
        int is = i;
        while (i < e && b[i] >= '0' && b[i] <= '9') {
            i++;
        }
        int n = i - is;
        if (n == 0 || (n > 1 && b[is] == '0')) {
            return -1;
        }
        boolean nonZero = n > 1 || b[is] != '0';
        if (i < e) {
            if (b[i] != '.') {
                return -1;
            }
            i++;
            int fs = i;
            while (i < e && b[i] >= '0' && b[i] <= '9') {
                nonZero |= b[i] != '0';
                i++;
            }
            if (i == fs || i != e) {
                return -1;
            }
        }
        if (neg && !nonZero) {
            return -1;
        }
        return ((long) s << 32) | (e - s);
    }

    private final byte[] digits = new byte[20];
    private final byte[] plainDec = new byte[64];

    /**
     * Appends the output bytes of a derived value to the text arena: {@code toPlainString()} of a decimal (written
     * directly for an unscaled part of at most 18 digits and |scale| <= 40), else {@code String.valueOf} - the bytes the
     * view produced before B1, now made once instead of on every sink access.
     */
    private void textObject(Object v) {
        if (v instanceof BigDecimal d) {
            int n = plain(d, plainDec);
            if (n >= 0) {
                text.append(plainDec, 0, n, XmlLocation.UNKNOWN);
                return;
            }
            byte[] u = d.toPlainString().getBytes(StandardCharsets.US_ASCII);
            text.append(u, 0, u.length, XmlLocation.UNKNOWN);
            return;
        }
        byte[] u = String.valueOf(v).getBytes(StandardCharsets.UTF_8);
        text.append(u, 0, u.length, XmlLocation.UNKNOWN);
    }

    /** {@code toPlainString()} into {@code dst} (64 bytes) when unscaled <= 18 digits and |scale| <= 40; else -1. */
    static int plain(BigDecimal d, byte[] dst) {
        int scale = d.scale();
        if (scale > 40 || scale < -40 || d.precision() > 18) {
            return -1;
        }
        long u = scale == 0 ? d.longValueExact() : d.unscaledValue().longValue();
        int p = 64;
        long x = u < 0 ? u : -u;
        do {
            dst[--p] = (byte) ('0' - (x % 10));
            x /= 10;
        } while (x != 0);
        int digits = 64 - p;
        if (u == 0 && scale < 0) {
            dst[0] = '0';
            return 1;
        }
        int o = 0;
        if (u < 0) {
            dst[o++] = '-';
        }
        if (scale <= 0) {
            System.arraycopy(dst, p, dst, o, digits);
            o += digits;
            for (int i = 0; i < -scale; i++) {
                dst[o++] = '0';
            }
            return o;
        }
        int insertion = digits - scale;
        if (insertion > 0) {
            System.arraycopy(dst, p, dst, o, insertion);
            o += insertion;
            dst[o++] = '.';
            System.arraycopy(dst, p + insertion, dst, o, scale);
            return o + scale;
        }
        dst[o++] = '0';
        dst[o++] = '.';
        for (int i = 0; i < -insertion; i++) {
            dst[o++] = '0';
        }
        System.arraycopy(dst, p, dst, o, digits);
        return o + digits;
    }

    private void textLong(int id, int e, long v) {
        int n = 0;
        boolean neg = v < 0;
        long t = v;
        do {
            digits[n++] = (byte) ('0' + Math.abs(t % 10));
            t /= 10;
        } while (t != 0);
        text.ensure(n + 1, XmlLocation.UNKNOWN);
        int start = text.len;
        int pos = start;
        if (neg) {
            text.a[pos++] = '-';
        }
        for (int k = n - 1; k >= 0; k--) {
            text.a[pos++] = digits[k];
        }
        tOff[id][e] = start;
        tLen[id][e] = pos - start;
        text.len = pos;
    }

    private void textString(int id, int e, String s) {
        byte[] u = s.getBytes(StandardCharsets.UTF_8);
        tOff[id][e] = text.len;
        tLen[id][e] = u.length;
        text.append(u, 0, u.length, XmlLocation.UNKNOWN);
    }

    private void derive(long ord, XmlLocation where) {
        for (int k = 0; k < p.derives.size(); k++) {
            RProgram.Derive d = p.derives.get(k);
            int ni = items[d.group];
            if (deriveVal[k].length < ni) {
                int nn = Math.max(ni, deriveVal[k].length * 2);
                mem.reserve(nn * 8L, where); // the two span arrays (B1)
                deriveVal[k] = new Object[nn];
                deriveOff[k] = new int[nn];
                deriveLen[k] = new int[nn];
            }
            for (int it = 0; it < ni; it++) {
                values.at(d.pathSlots, it);
                Object v = deriveEval[k].evalValue(values, where);
                typeMismatches += deriveEval[k].drainMismatches();
                Object t = typed(d, v, ord, where);
                deriveVal[k][it] = t;
                deriveOff[k][it] = text.len;
                textObject(t);
                deriveLen[k][it] = text.len - deriveOff[k][it];
            }
        }
    }

    private Object typed(RProgram.Derive d, Object v, long ord, XmlLocation where) {
        if (v == null) {
            return null;
        }
        return switch (d.type) {
            case DECIMAL -> {
                if (v instanceof BigDecimal b) {
                    yield b;
                }
                if (v instanceof String s) {
                    byte[] u = s.getBytes(StandardCharsets.UTF_8);
                    BigDecimal b = io.github.xmlith.query.internal.DecimalText.parse(u, 0, u.length);
                    if (b == null) {
                        throw new XmlException(XmlErrorCode.TRANSFORM_VALUE, "record " + ord + ": derived '" + d.name + "' is not a decimal",
                                where);
                    }
                    yield b;
                }
                throw new XmlException(XmlErrorCode.TRANSFORM_VALUE, "record " + ord + ": derived '" + d.name + "' is not a decimal", where);
            }
            case BOOLEAN -> v instanceof Boolean ? v : null;
            default -> v instanceof BigDecimal b ? b.toPlainString() : String.valueOf(v);
        };
    }


    private final class SlotValues implements Evaluator.Values {
        int[] slots;
        int item;

        void at(int[] slots, int item) {
            this.slots = slots;
            this.item = item;
        }

        private int start(int path) {
            return slotItemStart[slots[path]][item];
        }

        @Override
        public int count(int path) {
            int s = slots[path];
            return slotItemStart[s][item + 1] - slotItemStart[s][item];
        }

        @Override
        public boolean complete(int path) {
            return true;
        }

        @Override
        public int flags(int path, int i) {
            return eFlg[slots[path]][start(path) + i];
        }

        @Override
        public byte[] array(int path, int i) {
            return data.a;
        }

        @Override
        public int offset(int path, int i) {
            return eOff[slots[path]][start(path) + i];
        }

        @Override
        public int length(int path, int i) {
            return eLen[slots[path]][start(path) + i];
        }
    }


    private final class View implements RecordView {
        final int g;
        int item;
        long ordinal;
        final RProgram.Group group;
        final OutputShape shape;

        View(int g) {
            this.g = g;
            this.group = p.groups.get(g);
            this.shape = g == 0 ? p.shape : group.shape;
        }

        private int[] col(int f) {
            return group.columns.get(f);
        }

        @Override
        public OutputShape shape() {
            return shape;
        }

        @Override
        public int count(int f) {
            int[] cl = col(f);
            return switch (cl[0]) {
                case RProgram.COL_FIELD -> {
                    int[] st = slotItemStart[cl[1]];
                    int n = st[item + 1] - st[item];
                    yield n == 0 && p.slots.get(cl[1]).defaultValue != null ? 1 : n;
                }
                case RProgram.COL_GROUP -> {
                    int[] st = groupItemStart[cl[1]];
                    yield st[item + 1] - st[item];
                }
                case RProgram.COL_DERIVE -> deriveVal[cl[1]][item] == null ? 0 : 1;
                default -> 1;
            };
        }

        private int entry(int f, int i) {
            int[] cl = col(f);
            return slotItemStart[cl[1]][item] + i;
        }

        @Override
        public boolean isNull(int f) {
            int[] cl = col(f);
            return switch (cl[0]) {
                case RProgram.COL_FIELD -> {
                    RProgram.Slot s = p.slots.get(cl[1]);
                    int[] st = slotItemStart[s.id];
                    int n = st[item + 1] - st[item];
                    if (n == 0) {
                        yield s.defaultValue == null && s.missing == MissingPolicy.NULL;
                    }
                    yield (eFlg[s.id][st[item]] & Evaluator.NIL) != 0;
                }
                case RProgram.COL_DERIVE -> deriveVal[cl[1]][item] == null;
                default -> false;
            };
        }

        @Override
        public boolean isNullAt(int f, int i) {
            int[] cl = col(f);
            if (cl[0] != RProgram.COL_FIELD || defaulted(f)) {
                return false;
            }
            return (eFlg[cl[1]][entry(f, i)] & Evaluator.NIL) != 0;
        }

        @Override
        public boolean isOmitted(int f) {
            int[] cl = col(f);
            if (cl[0] != RProgram.COL_FIELD) {
                return false;
            }
            RProgram.Slot s = p.slots.get(cl[1]);
            int[] st = slotItemStart[s.id];
            return st[item + 1] == st[item] && s.defaultValue == null && s.missing == MissingPolicy.OMIT;
        }

        private boolean defaulted(int f) {
            int[] cl = col(f);
            int[] st = slotItemStart[cl[1]];
            return st[item + 1] == st[item];
        }

        @Override
        public long getLong(int f, int i) {
            int[] cl = col(f);
            if (cl[0] == RProgram.COL_DERIVE) {
                return ((BigDecimal) deriveVal[cl[1]][item]).longValueExact();
            }
            if (defaulted(f)) {
                return Long.parseLong(defaults[cl[1]]);
            }
            return lv[cl[1]][entry(f, i)];
        }

        @Override
        public boolean getBoolean(int f, int i) {
            int[] cl = col(f);
            if (cl[0] == RProgram.COL_DERIVE) {
                return (Boolean) deriveVal[cl[1]][item];
            }
            if (defaulted(f)) {
                return Boolean.parseBoolean(defaults[cl[1]]); // canonical "true"/"false" (compile-time converted)
            }
            return lv[cl[1]][entry(f, i)] != 0;
        }

        @Override
        public double getDouble(int f, int i) {
            int[] cl = col(f);
            if (cl[0] == RProgram.COL_FIELD && defaulted(f)) {
                return Double.parseDouble(defaults[cl[1]]); // canonical Double.toString form
            }
            return dv[cl[1]][entry(f, i)];
        }

        /** The typed object of an occurrence (BigInteger, LocalDate, LocalDateTime, OffsetDateTime), or null if defaulted. */
        private Object object(int f, int i) {
            int[] cl = col(f);
            if (cl[0] != RProgram.COL_FIELD || defaulted(f)) {
                return null;
            }
            return ov[cl[1]][entry(f, i)];
        }

        @Override
        public java.math.BigInteger getBigInteger(int f, int i) {
            return object(f, i) instanceof java.math.BigInteger b ? b : new java.math.BigInteger(getString(f, i));
        }

        @Override
        public java.time.LocalDate getDate(int f, int i) {
            return object(f, i) instanceof java.time.LocalDate d ? d : java.time.LocalDate.parse(getString(f, i));
        }

        @Override
        public java.time.LocalDateTime getDateTime(int f, int i) {
            return object(f, i) instanceof java.time.LocalDateTime d ? d : java.time.LocalDateTime.parse(getString(f, i));
        }

        @Override
        public java.time.OffsetDateTime getOffsetDateTime(int f, int i) {
            return object(f, i) instanceof java.time.OffsetDateTime d ? d : java.time.OffsetDateTime.parse(getString(f, i));
        }

        @Override
        public BigDecimal getDecimal(int f, int i) {
            int[] cl = col(f);
            if (cl[0] == RProgram.COL_DERIVE) {
                return (BigDecimal) deriveVal[cl[1]][item];
            }
            if (defaulted(f)) {
                return new BigDecimal(defaults[cl[1]]);
            }
            Object o = ov[cl[1]][entry(f, i)];
            if (o instanceof BigDecimal d) {
                return d;
            }
            if (p.slots.get(cl[1]).type == FieldType.DECIMAL) {
                return new BigDecimal(getString(f, i)); // canonical lexical form kept as bytes
            }
            return BigDecimal.valueOf(lv[cl[1]][entry(f, i)]);
        }

        @Override
        public String getString(int f, int i) {
            return new String(utf8Array(f, i), utf8Offset(f, i), utf8Length(f, i), StandardCharsets.UTF_8);
        }

        private byte[] scratch;
        private int scratchLen;

        private void scratch(String s) {
            scratch = s.getBytes(StandardCharsets.UTF_8);
            scratchLen = scratch.length;
        }

        @Override
        public byte[] utf8Array(int f, int i) {
            int[] cl = col(f);
            switch (cl[0]) {
                case RProgram.COL_FIELD -> {
                    if (defaulted(f)) {
                        scratch(defaults[cl[1]]);
                        return scratch;
                    }
                    return tOff[cl[1]][entry(f, i)] < 0 ? data.a : text.a;
                }
                case RProgram.COL_DERIVE -> {
                    return text.a; // formatted once in derive() (B1)
                }
                default -> {
                    scratch(group.constValues.get(cl[1]));
                    return scratch;
                }
            }
        }

        @Override
        public int utf8Offset(int f, int i) {
            int[] cl = col(f);
            if (cl[0] == RProgram.COL_DERIVE) {
                return deriveOff[cl[1]][item];
            }
            if (cl[0] != RProgram.COL_FIELD || defaulted(f)) {
                return 0;
            }
            int o = tOff[cl[1]][entry(f, i)];
            return o < 0 ? -1 - o : o;
        }

        @Override
        public int utf8Length(int f, int i) {
            int[] cl = col(f);
            if (cl[0] == RProgram.COL_DERIVE) {
                return deriveLen[cl[1]][item];
            }
            if (cl[0] != RProgram.COL_FIELD || defaulted(f)) {
                utf8Array(f, i);
                return scratchLen;
            }
            return tLen[cl[1]][entry(f, i)];
        }

        @Override
        public RecordView item(int f, int i) {
            int[] cl = col(f);
            View v = views[cl[1]];
            v.item = groupItemStart[cl[1]][item] + i;
            v.ordinal = ordinal;
            return v;
        }

        @Override
        public long ordinal() {
            return ordinal;
        }

        @Override
        public long sourceOffset() {
            return recordStart;
        }
    }
}
