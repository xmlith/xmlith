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

import java.util.Arrays;
import java.util.Map;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.query.QueryLimits;
import io.github.xmlith.query.QuerySink;
import io.github.xmlith.query.QueryValue;

/**
 * Executes a compiled query over an {@link IndexData}: step-by-step frontier expansion over preorder
 * node ids (child steps walk sibling chains; descendant steps scan preorder ranges, intersected with postings when
 * available), predicates evaluated with the shared {@link Evaluator} over complete values, results in document order
 * without duplicates. One instance per run; the index itself is shared and read-only.
 */
public final class IndexRun {
    private final IndexData x;
    private final PathSpec spec;
    private final boolean strict;
    private final boolean outermost;
    private final QueryLimits lim;
    private final QuerySink sink;
    private final RunMemory mem;
    private final Evaluator[] evals;
    private final Values values;
    private final View view = new View();
    private int[] a;
    private int na;
    private int[] b;
    private int nb;
    private long delivered;
    private long mismatches;
    private final Bytes scratch;

    public IndexRun(IndexData x, PathSpec spec, boolean strict, boolean outermost, QueryLimits lim, QuerySink sink, RunMemory mem,
            Map<String, Object> bindings) {
        this.x = x;
        this.spec = spec;
        this.strict = strict;
        this.outermost = outermost;
        this.lim = lim;
        this.sink = sink;
        this.mem = mem;
        evals = new Evaluator[spec.steps.length];
        for (int i = 0; i < evals.length; i++) {
            Program p = spec.steps[i].predicate;
            if (p != null) {
                evals[i] = new Evaluator(p, strict, lim.maxDecimalDigits());
                evals[i].bind(bindings);
            }
        }
        mem.reserve(2 * 1024 * 4L, XmlLocation.UNKNOWN);
        a = new int[1024];
        b = new int[1024];
        scratch = new Bytes(mem, 256);
        values = new Values();
    }

    public long delivered() {
        return delivered;
    }

    public long mismatches() {
        return mismatches;
    }


    public void run() {
        na = 0;
        if (x.nodes() == 0) {
            return;
        }
        for (int i = 0; i < spec.steps.length; i++) {
            PathSpec.Step st = spec.steps[i];
            boolean[] names = x.nameSet(st.test);
            nb = 0;
            if (i == 0) {
                if (st.descendant) {
                    descendants(-1, x.nodes(), st.test, names);
                } else if (x.kindOf(0) == IndexData.ELEMENT && names[x.nameOf(0)]) {
                    add(0);
                }
            } else if (st.descendant) {
                int covered = -1;
                for (int k = 0; k < na; k++) {
                    int p = a[k];
                    if (p < covered) {
                        continue;
                    }
                    descendants(p, x.endOf(p), st.test, names);
                    covered = x.endOf(p);
                }
            } else {
                boolean nested = false;
                int maxEnd = -1;
                int[] plist = null;
                boolean triedPostings = false;
                int[] hint = {0};
                for (int k = 0; k < na; k++) {
                    int p = a[k];
                    if (p < maxEnd) {
                        nested = true;
                    }
                    maxEnd = Math.max(maxEnd, x.endOf(p));
                    int size = x.endOf(p) - p - 1;
                    room(size);
                    if (size > IndexData.POSTINGS_CHILD_THRESHOLD && plist == null && !triedPostings) {
                        plist = x.postingsOf(st.test);
                        triedPostings = true;
                    }
                    nb = size > IndexData.POSTINGS_CHILD_THRESHOLD && plist != null ? x.namedChildren(p, plist, b, nb, hint)
                            : x.elementChildren(p, names, b, nb);
                }
                if (nested) {
                    Arrays.sort(b, 0, nb);
                }
            }
            swap();
            if (evals[i] != null) {
                int keep = 0;
                for (int k = 0; k < na; k++) {
                    int node = a[k];
                    values.at(node, spec.steps[i].predicate);
                    int r = evals[i].eval(values, true, XmlLocation.UNKNOWN);
                    if (r == Evaluator.TRUE) {
                        a[keep++] = node;
                    }
                }
                na = keep;
                mismatches += evals[i].drainMismatches();
            }
            if (na == 0) {
                return;
            }
        }
        results();
    }

    private void descendants(int p, int end, NameTest test, boolean[] names) {
        int[][] post = null;
        int exact = test.uri != null && test.local != null ? x.exactName(test.uri, test.local) : -2;
        if (exact == -1) {
            return; // the name does not occur in the document
        }
        if (exact >= 0) {
            post = x.postings();
        }
        if (post != null) {
            int[] list = post[exact];
            int from = Arrays.binarySearch(list, p + 1);
            if (from < 0) {
                from = -from - 1;
            }
            for (int k = from; k < list.length && list[k] < end; k++) {
                add(list[k]);
            }
            return;
        }
        room(end - p - 1);
        nb = x.elementsIn(p + 1, end, names, b, nb);
    }

    private void add(int node) {
        if (nb == b.length) {
            mem.reserve(b.length * 4L, XmlLocation.UNKNOWN);
            b = Arrays.copyOf(b, b.length * 2);
        }
        b[nb++] = node;
    }

    /** Ensures room for {@code n} more entries in the next-step buffer. */
    private void room(int n) {
        if (nb + n > b.length) {
            int len = (int) Math.min(Integer.MAX_VALUE - 8, Math.max((long) b.length * 2, (long) nb + n));
            mem.reserve((len - b.length) * 4L, XmlLocation.UNKNOWN);
            b = Arrays.copyOf(b, len);
        }
    }

    private void swap() {
        int[] t = a;
        a = b;
        b = t;
        na = nb;
        if (b.length < a.length) {
            mem.reserve((a.length - b.length) * 4L, XmlLocation.UNKNOWN);
            b = new int[a.length];
        }
    }

    private void results() {
        switch (spec.terminal) {
            case PathSpec.TERM_ATTRIBUTE -> {
                String u = spec.terminalAttr.uri;
                String l = spec.terminalAttr.local;
                int nid = x.exactName(u, l);
                if (nid < 0) {
                    return;
                }
                for (int k = 0; k < na; k++) {
                    int n = a[k];
                    int as = x.attrStart(n);
                    for (int q = 0, c = x.attrCount(n); q < c; q++) {
                        if (x.attrNameOf(as + q) == nid) {
                            deliver(QueryValue.Kind.ATTRIBUTE, 0, x.attrArray(as + q), x.attrOffset(as + q), x.attrLength(as + q), -1);
                            break;
                        }
                    }
                }
            }
            case PathSpec.TERM_TEXT -> {
                nb = 0;
                boolean nested = false;
                int maxEnd = -1;
                for (int k = 0; k < na; k++) {
                    int p = a[k];
                    nested |= p < maxEnd;
                    maxEnd = Math.max(maxEnd, x.endOf(p));
                    for (int c = p + 1, e = x.endOf(p); c < e; c = x.endOf(c)) {
                        if (x.kindOf(c) == IndexData.TEXT) {
                            add(c);
                        }
                    }
                }
                if (nested) {
                    Arrays.sort(b, 0, nb);
                }
                for (int k = 0; k < nb; k++) {
                    int t = b[k];
                    deliver(QueryValue.Kind.TEXT, 0, x.textArray(t), x.textOffset(t), x.textLength(t), t);
                }
            }
            default -> {
                int skipUntil = -1;
                for (int k = 0; k < na; k++) {
                    int n = a[k];
                    if (outermost && n < skipUntil) {
                        continue;
                    }
                    skipUntil = x.endOf(n);
                    elementValue(n);
                    deliver(QueryValue.Kind.ELEMENT, ev.flags, ev.arr, ev.off, ev.len, n);
                }
            }
        }
    }


    private static final class Ev {
        int flags;
        byte[] arr;
        int off;
        int len;
    }

    private final Ev ev = new Ev();
    private static final byte[] EMPTY = new byte[0];

    /** Simple value of element {@code n}: nil, complex, or the concatenation of its text children. */
    private void elementValue(int n) {
        int f = x.flagsOf(n);
        ev.flags = 0;
        ev.arr = EMPTY;
        ev.off = 0;
        ev.len = 0;
        if ((f & IndexData.F_NIL) != 0) {
            ev.flags = Evaluator.NIL;
            return;
        }
        if ((f & IndexData.F_ELEMENT_CHILD) != 0) {
            ev.flags = Evaluator.COMPLEX;
            return;
        }
        int first = -1;
        int count = 0;
        for (int c = n + 1, e = x.endOf(n); c < e; c++) {
            if (x.kindOf(c) == IndexData.TEXT) {
                if (count == 0) {
                    first = c;
                }
                count++;
            }
        }
        if (count == 1) {
            ev.arr = x.textArray(first);
            ev.off = x.textOffset(first);
            ev.len = x.textLength(first);
        } else if (count > 1) {
            scratch.len = 0;
            for (int c = n + 1, e = x.endOf(n); c < e; c++) {
                if (x.kindOf(c) == IndexData.TEXT) {
                    scratch.append(x.textArray(c), x.textOffset(c), x.textLength(c), XmlLocation.UNKNOWN);
                }
            }
            ev.arr = scratch.a;
            ev.len = scratch.len;
        }
    }

    private void deliver(QueryValue.Kind kind, int vf, byte[] arr, int off, int len, int node) {
        if (lim.maxResults() > 0 && delivered == lim.maxResults()) {
            throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + lim.maxResults() + " results", XmlLocation.UNKNOWN,
                    lim.maxResults(), null);
        }
        view.set(kind, vf, arr, off, len, delivered, node, x.stamp());
        delivered++;
        sink.accept(view);
    }


    /** Values of a predicate's value paths for one element, computed by navigation (all complete). */
    private final class Values implements Evaluator.Values {
        private Program p;
        private int[] count = new int[0];
        private int[][] flg = new int[0][];
        private byte[][][] arr = new byte[0][][];
        private int[][] off = new int[0][];
        private int[][] len = new int[0][];
        private final Bytes concat = new Bytes(mem, 256);
        private int[] set = new int[64];
        private int[] set2 = new int[64];
        private boolean[][][] stepSets;
        private int[][][] lists;
        private boolean[][] tried;
        private int[][][] hints;
        private boolean[][] attrSets;

        void at(int node, Program prog) {
            if (prog != p) {
                p = prog;
                int np = prog.paths.length;
                count = new int[np];
                flg = new int[np][8];
                arr = new byte[np][8][];
                off = new int[np][8];
                len = new int[np][8];
                stepSets = new boolean[np][][];
                lists = new int[np][][];
                tried = new boolean[np][];
                hints = new int[np][][];
                attrSets = new boolean[np][];
                for (int i = 0; i < np; i++) {
                    VPath vp = prog.paths[i];
                    stepSets[i] = new boolean[vp.steps.length][];
                    lists[i] = new int[vp.steps.length][];
                    tried[i] = new boolean[vp.steps.length];
                    hints[i] = new int[vp.steps.length][1];
                    for (int s = 0; s < vp.steps.length; s++) {
                        stepSets[i][s] = x.nameSet(vp.steps[s]);
                    }
                    attrSets[i] = vp.attr == null ? null : x.nameSet(vp.attr);
                }
                mem.reserve(np * 160L + (long) np * x.names() * 2, XmlLocation.UNKNOWN);
            }
            concat.len = 0;
            for (int i = 0; i < prog.paths.length; i++) {
                collect(i, prog.paths[i], node);
            }
        }

        private void collect(int pi, VPath vp, int node) {
            count[pi] = 0;
            int ns = 1;
            set[0] = node;
            for (int si = 0; si < vp.steps.length; si++) {
                boolean[] t = stepSets[pi][si];
                int m = 0;
                for (int k = 0; k < ns; k++) {
                    int q = set[k];
                    int need = m + x.endOf(q) - q - 1;
                    if (need > set2.length) {
                        int len = Math.max(set2.length * 2, need);
                        mem.reserve((len - set2.length) * 4L, XmlLocation.UNKNOWN);
                        set2 = Arrays.copyOf(set2, len);
                    }
                    int size = x.endOf(q) - q - 1;
                    if (size > IndexData.POSTINGS_CHILD_THRESHOLD && !tried[pi][si]) {
                        tried[pi][si] = true;
                        lists[pi][si] = x.postingsOf(p.paths[pi].steps[si]);
                    }
                    int[] pl = lists[pi][si];
                    m = size > IndexData.POSTINGS_CHILD_THRESHOLD && pl != null ? x.namedChildren(q, pl, set2, m, hints[pi][si])
                            : x.elementChildren(q, t, set2, m);
                }
                int[] tmp = set;
                set = set2;
                set2 = tmp;
                ns = m;
                if (ns == 0) {
                    return;
                }
            }
            for (int k = 0; k < ns; k++) {
                int q = set[k];
                switch (vp.terminal) {
                    case VPath.ATTRIBUTE -> {
                        int as = x.attrStart(q);
                        for (int z = 0, c = x.attrCount(q); z < c; z++) {
                            int nid = x.attrNameOf(as + z);
                            if (attrSets[pi][nid]) {
                                put(pi, 0, x.attrArray(as + z), x.attrOffset(as + z), x.attrLength(as + z));
                                break;
                            }
                        }
                    }
                    case VPath.TEXT -> {
                        for (int c = q + 1, e = x.endOf(q); c < e; c = x.endOf(c)) {
                            if (x.kindOf(c) == IndexData.TEXT) {
                                put(pi, 0, x.textArray(c), x.textOffset(c), x.textLength(c));
                            }
                        }
                    }
                    default -> {
                        elementValue(q);
                        if (ev.arr == scratch.a && ev.len > 0) {
                            int start = concat.len;
                            concat.append(scratch.a, 0, ev.len, XmlLocation.UNKNOWN);
                            put(pi, ev.flags, null, start, ev.len);
                        } else {
                            put(pi, ev.flags, ev.arr, ev.off, ev.len);
                        }
                    }
                }
            }
        }

        private void put(int pi, int f, byte[] ar, int o, int l) {
            int c = count[pi];
            if (c == lim.maxPredicateValues()) {
                throw new XmlException(XmlErrorCode.QUERY_LIMIT, "more than " + lim.maxPredicateValues() + " values of " + p.paths[pi]
                        + " in one predicated element", XmlLocation.UNKNOWN, lim.maxPredicateValues(), null);
            }
            if (c == flg[pi].length) {
                int nc = Math.min(lim.maxPredicateValues(), c * 2);
                flg[pi] = Arrays.copyOf(flg[pi], nc);
                arr[pi] = Arrays.copyOf(arr[pi], nc);
                off[pi] = Arrays.copyOf(off[pi], nc);
                len[pi] = Arrays.copyOf(len[pi], nc);
            }
            flg[pi][c] = f;
            arr[pi][c] = ar;
            off[pi][c] = o;
            len[pi][c] = l;
            count[pi] = c + 1;
        }

        @Override
        public int count(int path) {
            return count[path];
        }

        @Override
        public boolean complete(int path) {
            return true;
        }

        @Override
        public int flags(int path, int i) {
            return flg[path][i];
        }

        @Override
        public byte[] array(int path, int i) {
            byte[] r = arr[path][i];
            return r == null ? concat.a : r;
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

    private static final class View implements QueryValue {
        Kind kind;
        int vf;
        byte[] b;
        int o;
        int l;
        long ord;
        int node;
        long origin;

        void set(Kind kind, int vf, byte[] b, int o, int l, long ord, int node, long origin) {
            this.kind = kind;
            this.vf = vf;
            this.b = b;
            this.o = o;
            this.l = l;
            this.ord = ord;
            this.node = node;
            this.origin = origin;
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
            return origin;
        }
    }
}
