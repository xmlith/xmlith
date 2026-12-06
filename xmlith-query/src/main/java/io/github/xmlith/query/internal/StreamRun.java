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
package io.github.xmlith.query.internal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.query.QueryLimits;
import io.github.xmlith.query.QuerySink;
import io.github.xmlith.query.QueryValue;

/**
 * Streaming execution of a compiled query over one cursor. Element steps are matched with per-depth
 * bitsets over interned name ids (child and descendant axes); predicated elements become candidates whose value
 * paths are captured into bounded slots and decided with three-valued logic as soon as possible; results are
 * delivered in document order through a FIFO that holds only results waiting for a predicate or for their own end
 * tag. Subtrees no step, capture or result can use are skipped with full well-formedness checking (the parser stays
 * the structural authority; the run always reads to END_DOCUMENT). Single-owner, not thread-safe.
 */
public final class StreamRun {
    static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    private final PathSpec spec;
    private final int n;
    private final int last;
    private final int words;
    private final boolean strict;
    private final boolean outermost;
    private final QueryLimits lim;
    private final CursorImpl c;
    private final QuerySink sink;
    private final RunMemory mem;
    private final Program[] progs;
    private final Map<String, Object> bindings;
    private final int[] predSteps;
    private final long[] childMask;
    private final long[] descMask;

    private final List<NameTest> names = new ArrayList<>();
    private int[] nameSym;
    private int[] nameUri;
    private int seenSyms = -1;
    private int seenUris = -1;
    private final int[] stepName;
    private final int termAttrName;
    private int xsiUri = -1;
    private int nilSym = -1;
    private final byte[] xsiBytes = XSI.getBytes(StandardCharsets.UTF_8);
    private final byte[] nilBytes = "nil".getBytes(StandardCharsets.UTF_8);
    /** Per program, per value path: name ids of its steps and terminal attribute. */
    private final int[][][] vpStepNames;
    private final int[][] vpAttrName;

    private int depth;
    private long[] matched;
    private long[] pending;
    private Cand[] candHead;
    private int[] flags;
    private long[] resSeq;
    private CapTarget[] capHead;
    private static final int F_RESULT_VALUE = 1;
    private static final int F_VALUE_TARGET = 2;
    private static final int F_COMPLEX = 4;
    private static final int F_NIL = 8;
    private static final int F_TEXT_RESULT = 16;
    private static final int F_RESULT_OPEN = 32;

    private final Bytes acc;
    private final Bytes capArena;
    private final Bytes resArena;
    private final List<Cand> alive = new ArrayList<>();
    private final List<Cand> free = new ArrayList<>();

    private long head;
    private long tail;
    private int cap = 64;
    private boolean[] rHasValue = new boolean[cap];
    private boolean[] rDropped = new boolean[cap];
    private int[] rGates = new int[cap];
    private int[] rKind = new int[cap];
    private int[] rFlags = new int[cap];
    private int[] rOff = new int[cap];
    private int[] rLen = new int[cap];
    private long deferredHigh;
    private long delivered;
    private long mismatches;
    private final View view = new View();

    public StreamRun(PathSpec spec, boolean strict, boolean outermost, QueryLimits lim, CursorImpl c, QuerySink sink, RunMemory mem,
            Map<String, Object> bindings) {
        this.spec = spec;
        this.n = spec.steps.length;
        this.last = n - 1;
        this.words = (n + 63) >>> 6;
        this.strict = strict;
        this.outermost = outermost;
        this.lim = lim;
        this.c = c;
        this.sink = sink;
        this.mem = mem;
        this.bindings = bindings;
        progs = new Program[n];
        int np = 0;
        for (int i = 0; i < n; i++) {
            progs[i] = spec.steps[i].predicate;
            if (progs[i] != null) {
                np++;
            }
        }
        predSteps = new int[np];
        for (int i = 0, k = 0; i < n; i++) {
            if (progs[i] != null) {
                predSteps[k++] = i;
            }
        }
        childMask = new long[words];
        descMask = new long[words];
        for (int i = 0; i < n; i++) {
            if (spec.steps[i].descendant) {
                descMask[i >>> 6] |= 1L << (i & 63);
            } else {
                childMask[i >>> 6] |= 1L << (i & 63);
            }
        }
        stepName = new int[n];
        for (int i = 0; i < n; i++) {
            stepName[i] = name(spec.steps[i].test);
        }
        termAttrName = spec.terminalAttr == null ? -1 : name(spec.terminalAttr);
        vpStepNames = new int[n][][];
        vpAttrName = new int[n][];
        for (int i = 0; i < n; i++) {
            if (progs[i] == null) {
                continue;
            }
            VPath[] ps = progs[i].paths;
            vpStepNames[i] = new int[ps.length][];
            vpAttrName[i] = new int[ps.length];
            for (int k = 0; k < ps.length; k++) {
                vpStepNames[i][k] = new int[ps[k].steps.length];
                for (int s = 0; s < ps[k].steps.length; s++) {
                    vpStepNames[i][k][s] = name(ps[k].steps[s]);
                }
                vpAttrName[i][k] = ps[k].attr == null ? -1 : name(ps[k].attr);
            }
        }
        nameSym = new int[names.size()];
        nameUri = new int[names.size()];
        java.util.Arrays.fill(nameSym, -1);
        java.util.Arrays.fill(nameUri, -1);
        int frames = 16;
        mem.reserve((long) frames * (words * 16L + 32) + 3 * 256 + cap * 26L, XmlLocation.UNKNOWN);
        matched = new long[frames * words];
        pending = new long[frames * words];
        candHead = new Cand[frames];
        flags = new int[frames];
        resSeq = new long[frames];
        capHead = new CapTarget[frames];
        acc = new Bytes(mem, 256);
        capArena = new Bytes(mem, 256);
        resArena = new Bytes(mem, 256);
        // document node: a '//' first step is pending everywhere
        if (n > 0 && spec.steps[0].descendant) {
            pending[0] |= 1L;
        }
    }

    private int name(NameTest t) {
        names.add(t);
        return names.size() - 1;
    }

    public long delivered() {
        return delivered;
    }

    public long mismatches() {
        long m = mismatches;
        return m;
    }

    public long deferredHighWater() {
        return deferredHigh;
    }


    public void run() {
        XmlEvent e;
        while ((e = c.next()) != XmlEvent.END_DOCUMENT) {
            switch (e) {
                case START_ELEMENT -> start();
                case END_ELEMENT -> end();
                case TEXT, CDATA -> text();
                default -> {
                }
            }
        }
        if (head != tail) {
            throw new IllegalStateException("query results left unresolved at end of document");
        }
    }


    private void resolve() {
        int s = c.symbolCount();
        int u = c.uriCount();
        if (s == seenSyms && u == seenUris) {
            return;
        }
        seenSyms = s;
        seenUris = u;
        for (int k = 0; k < names.size(); k++) {
            NameTest t = names.get(k);
            if (t.local != null && nameSym[k] < 0) {
                nameSym[k] = c.findSymbol(t.local.getBytes(StandardCharsets.UTF_8));
            }
            if (t.uri != null && nameUri[k] < 0) {
                nameUri[k] = c.findUri(t.uri.getBytes(StandardCharsets.UTF_8));
            }
        }
        if (xsiUri < 0) {
            xsiUri = c.findUri(xsiBytes);
        }
        if (nilSym < 0) {
            nilSym = c.findSymbol(nilBytes);
        }
    }

    private boolean elementMatches(int k) {
        NameTest t = names.get(k);
        return (t.local == null || (nameSym[k] >= 0 && c.elementLocalSymbol() == nameSym[k]))
                && (t.uri == null || (nameUri[k] >= 0 && c.elementUriId() == nameUri[k]));
    }

    private int attribute(int k) {
        if (k < 0) {
            return -1;
        }
        if (nameSym[k] < 0 || nameUri[k] < 0) {
            return -1;
        }
        for (int a = 0, na = c.attributeCount(); a < na; a++) {
            if (c.attributeLocalSymbol(a) == nameSym[k] && c.attributeUriId(a) == nameUri[k]) {
                return a;
            }
        }
        return -1;
    }

    private boolean nilAttribute() {
        if (xsiUri < 0 || nilSym < 0) {
            return false;
        }
        for (int a = 0, na = c.attributeCount(); a < na; a++) {
            if (c.attributeLocalSymbol(a) == nilSym && c.attributeUriId(a) == xsiUri) {
                byte[] b = c.valueArray(a);
                int o = c.valueOffset(a);
                int l = c.valueLength(a);
                while (l > 0 && isWs(b[o])) {
                    o++;
                    l--;
                }
                while (l > 0 && isWs(b[o + l - 1])) {
                    l--;
                }
                return (l == 4 && b[o] == 't' && b[o + 1] == 'r' && b[o + 2] == 'u' && b[o + 3] == 'e') || (l == 1 && b[o] == '1');
            }
        }
        return false;
    }

    private static boolean isWs(byte x) {
        return x == ' ' || x == '\t' || x == '\n' || x == '\r';
    }


    private void grow() {
        int frames = candHead.length;
        if (depth + 1 < frames) {
            return;
        }
        int nf = frames * 2;
        if (nf > 1 << 24) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, "query frame stack above 2^24", c.location());
        }
        mem.reserve((long) (nf - frames) * (words * 16L + 32), c.location());
        matched = java.util.Arrays.copyOf(matched, nf * words);
        pending = java.util.Arrays.copyOf(pending, nf * words);
        candHead = java.util.Arrays.copyOf(candHead, nf);
        flags = java.util.Arrays.copyOf(flags, nf);
        resSeq = java.util.Arrays.copyOf(resSeq, nf);
        capHead = java.util.Arrays.copyOf(capHead, nf);
    }

    private boolean bit(long[] a, int frame, int i) {
        return (a[frame * words + (i >>> 6)] & (1L << (i & 63))) != 0;
    }


    private void start() {
        resolve();
        int parent = depth;
        if ((flags[parent] & F_VALUE_TARGET) != 0) {
            flags[parent] |= F_COMPLEX;
        }
        grow();
        int d = parent + 1;
        int pb = parent * words;
        int db = d * words;
        boolean any = false;
        for (int w = 0; w < words; w++) {
            long shifted = matched[pb + w] << 1 | (w > 0 ? matched[pb + w - 1] >>> 63 : 0);
            if (parent == 0 && w == 0) {
                shifted |= 1L; // the document node "matched step -1": step 0 may be a child of it
            }
            long cand = (shifted & childMask[w]) | (pending[pb + w] & descMask[w]);
            long m = 0;
            while (cand != 0) {
                int bitIdx = Long.numberOfTrailingZeros(cand);
                cand &= cand - 1;
                int i = (w << 6) + bitIdx;
                if (i < n && elementMatches(stepName[i])) {
                    m |= 1L << bitIdx;
                }
            }
            matched[db + w] = m;
            any |= m != 0;
        }
        depth = d;
        flags[d] = 0;
        candHead[d] = null;
        capHead[d] = null;
        // predicates of matched steps
        if (any && predSteps.length > 0) {
            for (int j : predSteps) {
                if (bit(matched, d, j)) {
                    Cand k = newCand(j, d);
                    if (k.state == Evaluator.FALSE) {
                        matched[db + (j >>> 6)] &= ~(1L << (j & 63));
                    }
                }
            }
        }
        boolean anyPending = false;
        for (int w = 0; w < words; w++) {
            long m = matched[db + w];
            long shifted = m << 1 | (w > 0 ? matched[db + w - 1] >>> 63 : 0);
            long p = pending[pb + w] | (shifted & descMask[w]);
            pending[db + w] = p;
            anyPending |= p != 0;
        }
        boolean interesting = anyPending;
        for (int w = 0; w < words && !interesting; w++) {
            interesting = matched[db + w] != 0;
        }
        for (Cand k = candHead[d]; k != null && !interesting; k = k.next) {
            interesting = k.state == Evaluator.UNKNOWN; // still needs values from its subtree
        }
        // captures of open candidates
        interesting |= captureStart(d);
        // results
        if (n > 0 && bit(matched, d, last)) {
            interesting = true;
            resultStart(d);
        }
        if (!interesting && (flags[d] & (F_VALUE_TARGET | F_TEXT_RESULT)) == 0) {
            // nothing below can match, be captured or be selected: decided candidates are released now and the subtree
            // is consumed by the parser with full checking, without per-event work here
            if (candHead[d] != null) {
                releaseCands(d);
            }
            depth = parent;
            c.skipSubtree();
        }
    }

    private void releaseCands(int d) {
        for (Cand k = candHead[d], nx; k != null; k = nx) {
            nx = k.next;
            alive.remove(k);
            mismatches += k.eval.drainMismatches();
            k.recycle();
            free.add(k);
        }
        candHead[d] = null;
        capHead[d] = null;
    }

    private void end() {
        int d = depth;
        int f = flags[d];
        if ((f & F_VALUE_TARGET) != 0) {
            boolean complex = (f & F_COMPLEX) != 0;
            boolean nil = (f & F_NIL) != 0;
            int vf = nil ? Evaluator.NIL : complex ? Evaluator.COMPLEX : 0; // nil takes precedence
            int len = complex || nil ? 0 : acc.len;
            for (CapTarget t = capHead[d]; t != null; t = t.next) {
                if (t.kind == VPath.ELEMENT) {
                    capture(t.cand, t.path, vf, acc.a, 0, len);
                }
            }
            if ((f & F_RESULT_VALUE) != 0) {
                fill(resSeq[d], vf, acc.a, 0, len);
            }
        }
        // candidates of this element: all values are in
        for (Cand k = candHead[d]; k != null; k = k.next) {
            k.ended = true;
            if (k.state == Evaluator.UNKNOWN) {
                decide(k, deciding(k));
            }
        }
        if (candHead[d] != null) {
            releaseCands(d);
        }
        capHead[d] = null;
        flush();
        depth = d - 1;
    }

    private void text() {
        int d = depth;
        int f = flags[d];
        if ((f & (F_VALUE_TARGET | F_TEXT_RESULT)) == 0 && capHead[d] == null) {
            return;
        }
        byte[] b = c.valueArray(-1);
        int o = c.valueOffset(-1);
        int l = c.valueLength(-1);
        if ((f & F_VALUE_TARGET) != 0 && (f & F_COMPLEX) == 0) {
            acc.append(b, o, l, c.location());
        }
        for (CapTarget t = capHead[d]; t != null; t = t.next) {
            if (t.kind == VPath.TEXT) {
                capture(t.cand, t.path, 0, b, o, l);
            }
        }
        if ((f & F_TEXT_RESULT) != 0) {
            result(d, QueryValue.Kind.TEXT, 0, b, o, l, true);
        }
    }


    private Cand newCand(int step, int d) {
        Cand k = free.isEmpty() ? new Cand() : free.remove(free.size() - 1);
        Program p = progs[step];
        k.init(this, step, d, p, capArena.len);
        k.next = candHead[d];
        candHead[d] = k;
        alive.add(k);
        VPath[] ps = p.paths;
        // attributes and self values of the predicated element itself
        for (int i = 0; i < ps.length; i++) {
            VPath vp = ps[i];
            if (vp.selfAttribute()) {
                int a = attribute(vpAttrName[step][i]);
                if (a >= 0) {
                    capture0(k, i, 0, c.valueArray(a), c.valueOffset(a), c.valueLength(a));
                }
            } else if (vp.self()) {
                addTarget(d, k, i, vp.terminal);
            }
        }
        int r;
        if (p.attributeOnly) {
            r = deciding(k);
        } else if (strict || !p.earlySafe) {
            r = Evaluator.UNKNOWN;
        } else {
            r = k.eval.eval(k, false, c.location());
            if (r != Evaluator.UNKNOWN) {
                r = deciding(k);
            }
        }
        if (r != Evaluator.UNKNOWN) {
            decide(k, r);
        } else {
            k.state = r;
        }
        return k;
    }

    /**
     * The deciding evaluation of a candidate. A run-time expression error counts only if the element is selected by
     * every earlier predicated step, as in indexed and reference execution: while an enclosing predicate is
     * undecided the error waits on it (raised if it becomes TRUE, discarded if FALSE); the candidate is FALSE.
     */
    private int deciding(Cand k) {
        try {
            return k.eval.eval(k, true, c.location());
        } catch (XmlException e) {
            XmlErrorCode code = e.code();
            if (code != XmlErrorCode.QUERY_TYPE_ERROR && code != XmlErrorCode.QUERY_CARDINALITY && code != XmlErrorCode.QUERY_ARITHMETIC
                    && code != XmlErrorCode.QUERY_LIMIT) {
                throw e;
            }
            deferOrThrow(k, e);
            return Evaluator.FALSE;
        }
    }

    private void deferOrThrow(Cand k, XmlException e) {
        Cand innermostUnknown = null;
        for (int x = predSteps.length - 1; x >= 0; x--) {
            int j = predSteps[x];
            if (j >= k.step) {
                continue;
            }
            int ad = k.depth - (k.step - j);
            Cand g = ad < 1 ? null : candHead[ad];
            while (g != null && g.step != j) {
                g = g.next;
            }
            if (g == null) {
                continue;
            }
            if (g.state == Evaluator.FALSE) {
                return;
            }
            if (g.state == Evaluator.UNKNOWN && innermostUnknown == null) {
                innermostUnknown = g;
            }
        }
        if (innermostUnknown != null) {
            if (innermostUnknown.pendingError == null) {
                innermostUnknown.pendingError = e;
            }
            return;
        }
        throw e;
    }

    private void addTarget(int d, Cand k, int path, int kind) {
        CapTarget t = new CapTarget(k, path, kind, capHead[d]);
        capHead[d] = t;
        if (kind == VPath.ELEMENT) {
            valueTarget(d);
        }
    }

    private void valueTarget(int d) {
        if ((flags[d] & F_VALUE_TARGET) == 0) {
            flags[d] |= F_VALUE_TARGET;
            acc.len = 0;
            if (nilAttribute()) {
                flags[d] |= F_NIL;
            }
        }
    }

    /** At a start tag: advances the value-path progress of every open, still-capturing candidate. */
    private boolean captureStart(int d) {
        boolean interest = false;
        for (int x = 0, na = alive.size(); x < na; x++) {
            Cand k = alive.get(x);
            if (k.depth >= d || (k.state != Evaluator.UNKNOWN && !strict)) {
                continue;
            }
            int r = d - k.depth;
            if (r > k.maxRel) {
                continue;
            }
            long prev = k.prog[r - 1];
            long now = 0;
            VPath[] ps = k.p.paths;
            while (prev != 0) {
                int i = Long.numberOfTrailingZeros(prev);
                prev &= prev - 1;
                VPath vp = ps[i];
                if (vp.steps.length < r || !elementMatches(vpStepNames[k.step][i][r - 1])) {
                    continue;
                }
                if (vp.steps.length == r) {
                    interest = true;
                    switch (vp.terminal) {
                        case VPath.ATTRIBUTE -> {
                            int a = attribute(vpAttrName[k.step][i]);
                            if (a >= 0) {
                                capture(k, i, 0, c.valueArray(a), c.valueOffset(a), c.valueLength(a));
                            }
                        }
                        default -> addTarget(d, k, i, vp.terminal);
                    }
                } else {
                    now |= 1L << i;
                }
            }
            k.prog[r] = now;
            interest |= now != 0;
        }
        return interest;
    }

    private void capture(Cand k, int path, int vf, byte[] b, int o, int l) {
        if (k.state != Evaluator.UNKNOWN && !strict) {
            return;
        }
        capture0(k, path, vf, b, o, l);
        if (k.state == Evaluator.UNKNOWN && !strict && k.p.earlySafe) {
            int r = k.eval.eval(k, false, c.location());
            if (r != Evaluator.UNKNOWN) {
                decide(k, deciding(k));
            }
        }
    }

    private void capture0(Cand k, int path, int vf, byte[] b, int o, int l) {
        int cnt = k.count[path];
        if (cnt == lim.maxPredicateValues()) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + lim.maxPredicateValues() + " values of "
                    + k.p.paths[path] + " in one predicated element", c.location(), lim.maxPredicateValues(), null);
        }
        if (cnt == k.off[path].length) {
            int nc = Math.min(lim.maxPredicateValues(), cnt * 2);
            mem.reserve((nc - cnt) * 12L, c.location());
            k.off[path] = java.util.Arrays.copyOf(k.off[path], nc);
            k.len[path] = java.util.Arrays.copyOf(k.len[path], nc);
            k.flg[path] = java.util.Arrays.copyOf(k.flg[path], nc);
        }
        if (k.buf == null) {
            k.buf = new Bytes(mem, 64);
        }
        k.off[path][cnt] = k.buf.len;
        k.len[path][cnt] = l;
        k.flg[path][cnt] = vf;
        k.buf.append(b, o, l, c.location());
        k.count[path] = cnt + 1;
    }

    private void decide(Cand k, int r) {
        if (r == Evaluator.UNKNOWN) {
            throw new IllegalStateException("predicate undecided with all values present");
        }
        k.state = r;
        if (k.pendingError != null) {
            XmlException e = k.pendingError;
            k.pendingError = null;
            if (r == Evaluator.TRUE) {
                deferOrThrow(k, e);
            }
        }
        for (int x = 0; x < k.depCount; x++) {
            long seq = k.deps[x];
            int slot = (int) (seq % cap);
            if (r == Evaluator.TRUE) {
                rGates[slot]--;
            } else {
                rDropped[slot] = true;
            }
        }
        k.depCount = 0;
    }


    private void resultStart(int d) {
        switch (spec.terminal) {
            case PathSpec.TERM_ATTRIBUTE -> {
                int a = attribute(termAttrName);
                if (a >= 0) {
                    result(d, QueryValue.Kind.ATTRIBUTE, 0, c.valueArray(a), c.valueOffset(a), c.valueLength(a), true);
                }
            }
            case PathSpec.TERM_TEXT -> flags[d] |= F_TEXT_RESULT;
            default -> {
                if (outermost) {
                    for (int x = 1; x < d; x++) {
                        if ((flags[x] & F_RESULT_OPEN) != 0) {
                            return;
                        }
                    }
                }
                flags[d] |= F_RESULT_VALUE | F_RESULT_OPEN;
                valueTarget(d);
                resSeq[d] = result(d, QueryValue.Kind.ELEMENT, 0, null, 0, 0, false);
            }
        }
    }

    /**
     * Creates a result at depth {@code d}; returns its sequence number (or -1 when delivered or dropped at once).
     * Gates: for each predicated step j the element at depth d - (last - j) (child axes after the first predicate)
     *  must have its candidate for step j TRUE.
     */
    private long result(int d, QueryValue.Kind kind, int vf, byte[] b, int o, int l, boolean hasValue) {
        int gates = 0;
        Cand[] wait = null;
        int nw = 0;
        for (int j : predSteps) {
            int ad = d - (last - j);
            Cand k = candHead[ad];
            while (k != null && k.step != j) {
                k = k.next;
            }
            if (k == null) {
                continue;
            }
            if (k.state == Evaluator.FALSE) {
                return -1;
            }
            if (k.state == Evaluator.UNKNOWN) {
                if (wait == null) {
                    wait = new Cand[predSteps.length];
                }
                wait[nw++] = k;
                gates++;
            }
        }
        if (gates == 0 && hasValue && head == tail) {
            deliver(kind, vf, b, o, l, -1);
            return -1;
        }
        long seq = enqueue(kind, gates, hasValue, vf, b, o, l);
        for (int x = 0; x < nw; x++) {
            wait[x].addDep(seq, mem, c.location());
        }
        return seq;
    }

    private long enqueue(QueryValue.Kind kind, int gates, boolean hasValue, int vf, byte[] b, int o, int l) {
        if (tail - head == cap) {
            if (cap >= lim.maxDeferredResults()) {
                throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + lim.maxDeferredResults()
                        + " results waiting for predicates", c.location(), lim.maxDeferredResults(), null);
            }
            regrow(Math.min(lim.maxDeferredResults(), cap * 2));
        }
        long seq = tail++;
        int s = (int) (seq % cap);
        rKind[s] = kind.ordinal();
        rGates[s] = gates;
        rDropped[s] = false;
        rHasValue[s] = hasValue;
        if (hasValue) {
            store(s, vf, b, o, l);
        }
        deferredHigh = Math.max(deferredHigh, tail - head);
        return seq;
    }

    private void store(int s, int vf, byte[] b, int o, int l) {
        if ((long) resArena.len + l > lim.maxDeferredBytes()) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + lim.maxDeferredBytes()
                    + " bytes of results waiting for predicates", c.location(), lim.maxDeferredBytes(), null);
        }
        rFlags[s] = vf;
        rOff[s] = resArena.len;
        rLen[s] = l;
        resArena.append(b, o, l, c.location());
    }

    private void regrow(int nc) {
        mem.reserve((long) (nc - cap) * 26, c.location());
        boolean[] hv = new boolean[nc];
        boolean[] dr = new boolean[nc];
        int[] g = new int[nc];
        int[] k = new int[nc];
        int[] f = new int[nc];
        int[] of = new int[nc];
        int[] ln = new int[nc];
        for (long q = head; q < tail; q++) {
            int a = (int) (q % cap);
            int z = (int) (q % nc);
            hv[z] = rHasValue[a];
            dr[z] = rDropped[a];
            g[z] = rGates[a];
            k[z] = rKind[a];
            f[z] = rFlags[a];
            of[z] = rOff[a];
            ln[z] = rLen[a];
        }
        rHasValue = hv;
        rDropped = dr;
        rGates = g;
        rKind = k;
        rFlags = f;
        rOff = of;
        rLen = ln;
        cap = nc;
    }

    private void fill(long seq, int vf, byte[] b, int o, int l) {
        if (seq < 0) {
            return;
        }
        int s = (int) (seq % cap);
        flags[depth] &= ~F_RESULT_OPEN;
        if (rDropped[s]) {
            rHasValue[s] = true;
            return;
        }
        if (seq == head && rGates[s] == 0) {
            head++;
            deliver(QueryValue.Kind.ELEMENT, vf, b, o, l, -1);
            return;
        }
        rHasValue[s] = true;
        store(s, vf, b, o, l);
    }

    private void flush() {
        while (head < tail) {
            int s = (int) (head % cap);
            if (rDropped[s] && rHasValue[s]) {
                head++;
                continue;
            }
            if (rDropped[s] || !rHasValue[s] || rGates[s] > 0) {
                break;
            }
            head++;
            deliver(QueryValue.Kind.values()[rKind[s]], rFlags[s], resArena.a, rOff[s], rLen[s], -1);
        }
        if (head == tail) {
            resArena.len = 0;
        }
    }

    private void deliver(QueryValue.Kind kind, int vf, byte[] b, int o, int l, int node) {
        if (lim.maxResults() > 0 && delivered == lim.maxResults()) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + lim.maxResults() + " results", c.location(), lim.maxResults(),
                    null);
        }
        view.set(kind, vf, b, o, l, delivered, node);
        delivered++;
        sink.accept(view);
    }


    /** A capture target registered on an element: (candidate, value path, terminal kind). */
    private static final class CapTarget {
        final Cand cand;
        final int path;
        final int kind;
        final CapTarget next;

        CapTarget(Cand cand, int path, int kind, CapTarget next) {
            this.cand = cand;
            this.path = path;
            this.kind = kind;
            this.next = next;
        }
    }

    /** A predicated element: captured values of its value paths and results waiting for it. */
    private static final class Cand implements Evaluator.Values {
        StreamRun run;
        int step;
        int depth;
        int state;
        boolean ended;
        Program p;
        Evaluator eval;
        int maxRel;
        long[] prog;
        int[] count;
        int[][] off;
        int[][] len;
        int[][] flg;
        long[] deps = new long[4];
        int depCount;
        int arenaMark;
        /** Captured value bytes of this candidate only (captures of an outer candidate can arrive after inner ones). */
        Bytes buf;
        XmlException pendingError;
        Cand next;

        void init(StreamRun r, int step, int d, Program prog, int mark) {
            this.run = r;
            this.step = step;
            this.depth = d;
            this.ended = false;
            this.depCount = 0;
            this.pendingError = null;
            this.arenaMark = mark;
            this.next = null;
            if (this.p != prog) {
                this.p = prog;
                this.eval = new Evaluator(prog, r.strict, r.lim.maxDecimalDigits());
                this.eval.bind(r.bindings);
                int np = prog.paths.length;
                int mr = 0;
                for (VPath v : prog.paths) {
                    mr = Math.max(mr, v.steps.length);
                }
                this.maxRel = mr;
                this.prog = new long[mr + 1];
                this.count = new int[np];
                this.off = new int[np][4];
                this.len = new int[np][4];
                this.flg = new int[np][4];
                r.mem.reserve(np * 48L + (mr + 1) * 8L + 64, XmlLocation.UNKNOWN);
            }
            java.util.Arrays.fill(count, 0);
            if (buf != null) {
                buf.len = 0;
            }
            long init = 0;
            for (int i = 0; i < prog.paths.length; i++) {
                if (prog.paths[i].steps.length > 0) {
                    init |= 1L << i;
                }
            }
            this.prog[0] = init;
        }

        void recycle() {
            next = null;
        }

        void addDep(long seq, RunMemory mem, XmlLocation at) {
            if (depCount == deps.length) {
                mem.reserve(deps.length * 8L, at);
                deps = java.util.Arrays.copyOf(deps, deps.length * 2);
            }
            deps[depCount++] = seq;
        }

        @Override
        public int count(int path) {
            return count[path];
        }

        @Override
        public boolean complete(int path) {
            return ended || p.paths[path].selfAttribute();
        }

        @Override
        public int flags(int path, int i) {
            return flg[path][i];
        }

        @Override
        public byte[] array(int path, int i) {
            return buf.a;
        }

        @Override
        public int offset(int path, int i) {
            return off[path][i];
        }

        @Override
        public int length(int path, int i) {
            return len[path][i];
        }
    }

    /** The borrowed result view handed to the sink. */
    private static final class View implements QueryValue {
        Kind kind;
        int vf;
        byte[] b;
        int o;
        int l;
        long ord;
        int node;

        void set(Kind kind, int vf, byte[] b, int o, int l, long ord, int node) {
            this.kind = kind;
            this.vf = vf;
            this.b = b == null ? new byte[0] : b;
            this.o = o;
            this.l = l;
            this.ord = ord;
            this.node = node;
        }

        @Override
        public Kind kind() {
            return kind;
        }

        @Override
        public boolean isNil() {
            return (vf & Evaluator.NIL) != 0;
        }

        @Override
        public boolean isComplex() {
            return (vf & Evaluator.COMPLEX) != 0;
        }

        @Override
        public byte[] utf8Array() {
            return b;
        }

        @Override
        public int utf8Offset() {
            return o;
        }

        @Override
        public int utf8Length() {
            return l;
        }

        @Override
        public long ordinal() {
            return ord;
        }

        @Override
        public int node() {
            return node;
        }

        @Override
        public long origin() {
            return 0;
        }
    }
}
