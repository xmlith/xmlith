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
package io.github.xmlith.validate.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlErrorCode;

/**
 * Compiles a particle tree into a strongly deterministic counter automaton. Positions are element
 * particles (never occurrences); occurrence bounds become counters with exit/iterate/enter actions on transitions.
 * Rejected: a name reachable twice from one state, one transition with two different counter actions, repetition of
 * an emptiable particle, {@code xs:all} outside the top level.
 */
final class ContentModelBuilder {
    static final int LEAF = 0;
    static final int SEQ = 1;
    static final int CHOICE = 2;
    static final int ALL = 3;

    /** Particle tree node. {@code max} = Long.MAX_VALUE for unbounded. */
    static final class Particle {
        final int kind;
        final long min;
        final long max;
        final List<Particle> kids;
        final Model.ElementDecl decl;
        final XsdNode node;
        int pos = -1;
        int counter = -1;

        Particle(int kind, long min, long max, List<Particle> kids, Model.ElementDecl decl, XsdNode node) {
            this.kind = kind;
            this.min = min;
            this.max = max;
            this.kids = kids;
            this.decl = decl;
            this.node = node;
        }
    }

    /** Thrown for a rejected model; the compiler converts it to a located diagnostic. */
    static final class Reject extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final XmlErrorCode code;
        final XsdNode node;
        final long limit;

        Reject(XmlErrorCode code, XsdNode node, String message, long limit) {
            super(message, null, false, false);
            this.code = code;
            this.node = node;
            this.limit = limit;
        }
    }

    private record Entry(int pos, int[] ctrs) {
    }

    private record Info(boolean nullable, List<Entry> first, List<Entry> last) {
    }

    private record Action(int[] exit, int iter, int[] enter) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Action a && iter == a.iter && Arrays.equals(exit, a.exit) && Arrays.equals(enter, a.enter);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(exit) * 31 + Arrays.hashCode(enter) * 7 + iter;
        }
    }

    private final int maxParticles;
    private final int maxTransitions;
    private final List<Particle> leaves = new ArrayList<>();
    private final List<Particle> counted = new ArrayList<>();
    /** (from << 32 | to) -> action. */
    private final Map<Long, Action> transitions = new LinkedHashMap<>();
    private final XsdNode where;

    private ContentModelBuilder(int maxParticles, int maxTransitions, XsdNode where) {
        this.maxParticles = maxParticles;
        this.maxTransitions = maxTransitions;
        this.where = where;
    }

    /** Marker: a group that matches only the empty sequence (as opposed to an absent, maxOccurs=0 particle). */
    private static final Particle EMPTY = new Particle(SEQ, 1, 1, List.of(), null, null);

    /**
     * Normalizes a particle tree: {@code maxOccurs=0} particles are absent (XSD 1.0: they correspond to no
     * component); groups left without particles match only the empty sequence and are dropped from sequences. A
     * choice with an empty-only branch beside element branches is refused (OD-V05); a choice without any
     * branch and minOccurs > 0 is refused. Returns null when the whole particle is absent or empty-only.
     */
    static Particle simplify(Particle p) {
        Particle r = norm(p);
        return r == EMPTY ? null : r;
    }

    private static Particle norm(Particle p) {
        if (p.max == 0) {
            return null;
        }
        if (p.kind == LEAF) {
            return new Particle(LEAF, p.min, p.max, List.of(), p.decl, p.node);
        }
        List<Particle> ks = new ArrayList<>();
        boolean emptyBranch = false;
        for (Particle k : p.kids) {
            Particle s = norm(k);
            if (s == EMPTY) {
                emptyBranch = true;
            } else if (s != null) {
                ks.add(s);
            }
        }
        if (p.kind == CHOICE) {
            if (ks.isEmpty()) {
                if (!emptyBranch && p.min > 0) {
                    throw new Reject(XmlErrorCode.SCHEMA_UNSUPPORTED, p.node, "choice without branches and minOccurs > 0 (no content can satisfy it)", -1);
                }
                return EMPTY;
            }
            if (emptyBranch) {
                // XSD 1.0 makes the choice emptiable; the reference provider honours or drops such branches depending on
                // sibling particles (oracle difference OD-V05), so the native profile refuses instead of judging
                throw new Reject(XmlErrorCode.SCHEMA_UNSUPPORTED, p.node, "choice with an empty-only branch next to element branches "
                        + "(reference semantics differ, OD-V05)", -1);
            }
            return new Particle(CHOICE, p.min, p.max, ks, null, p.node);
        }
        if (ks.isEmpty()) {
            return EMPTY;
        }
        return new Particle(p.kind, p.min, p.max, ks, null, p.node);
    }

    static Model.ContentModel build(Particle root, int maxParticles, int maxTransitions, XsdNode where) {
        Particle r = simplify(root);
        if (r == null) {
            return null;
        }
        ContentModelBuilder b = new ContentModelBuilder(maxParticles, maxTransitions, where);
        if (r.kind == ALL) {
            return b.all(r);
        }
        b.number(r, 0);
        return b.automaton(r);
    }

    private Model.ContentModel all(Particle a) {
        if (a.min > 1 || a.max != 1) {
            throw new Reject(XmlErrorCode.SCHEMA_INVALID, a.node, "xs:all must have minOccurs 0 or 1 and maxOccurs 1", -1);
        }
        if (a.kids.size() > 64) {
            throw new Reject(XmlErrorCode.SCHEMA_UNSUPPORTED, a.node, "xs:all with more than 64 elements", 64);
        }
        Model.ContentModel m = new Model.ContentModel();
        int n = a.kids.size();
        m.all = true;
        m.allLocal = new String[n];
        m.allNs = new String[n];
        m.allDecl = new Model.ElementDecl[n];
        for (int i = 0; i < n; i++) {
            Particle k = a.kids.get(i);
            if (k.kind != LEAF) {
                throw new Reject(XmlErrorCode.SCHEMA_INVALID, k.node, "xs:all may contain only element particles", -1);
            }
            if (k.max > 1) {
                throw new Reject(XmlErrorCode.SCHEMA_INVALID, k.node, "elements in xs:all must have maxOccurs 0 or 1", -1);
            }
            for (int j = 0; j < i; j++) {
                if (m.allLocal[j].equals(k.decl.local) && m.allNs[j].equals(k.decl.ns)) {
                    throw new Reject(XmlErrorCode.SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC, k.node, "element " + k.decl.display()
                            + " occurs twice in xs:all (unique particle attribution)", -1);
                }
            }
            m.allLocal[i] = k.decl.local;
            m.allNs[i] = k.decl.ns;
            m.allDecl[i] = k.decl;
            if (k.min > 0) {
                m.allRequired |= 1L << i;
            }
        }
        m.allEmptiable = a.min == 0;
        return m;
    }

    /** Assigns positions and counters; checks limits, nesting of xs:all, repeated emptiable particles. */
    private boolean number(Particle p, int depth) {
        if (leaves.size() + counted.size() > maxParticles) {
            throw new Reject(XmlErrorCode.SCHEMA_LIMIT, where, "content model has more than " + maxParticles + " particles", maxParticles);
        }
        if (p.max < p.min) {
            throw new Reject(XmlErrorCode.SCHEMA_INVALID, p.node, "minOccurs greater than maxOccurs", -1);
        }
        boolean bodyNullable;
        if (p.kind == LEAF) {
            p.pos = leaves.size() + 1;
            leaves.add(p);
            bodyNullable = false;
        } else {
            if (p.kind == ALL) {
                throw new Reject(XmlErrorCode.SCHEMA_INVALID, p.node, "xs:all must be the whole content model (cos-all-limited)", -1);
            }
            boolean all = true;
            boolean any = false;
            for (Particle k : p.kids) {
                boolean kn = number(k, depth + 1);
                all &= kn;
                any |= kn;
            }
            bodyNullable = p.kind == SEQ ? all : any;
        }
        if (p.max > 1 || p.min > 1) {
            if (bodyNullable) {
                throw new Reject(XmlErrorCode.SCHEMA_UNSUPPORTED, p.node, "repeated particle with emptiable content (counter actions would be ambiguous)", -1);
            }
            p.counter = counted.size();
            counted.add(p);
        }
        return p.min == 0 || bodyNullable;
    }

    private static int[] concat(int c, int[] tail, boolean prepend) {
        if (c < 0) {
            return tail;
        }
        int[] r = new int[tail.length + 1];
        if (prepend) {
            r[0] = c;
            System.arraycopy(tail, 0, r, 1, tail.length);
        } else {
            System.arraycopy(tail, 0, r, 0, tail.length);
            r[tail.length] = c;
        }
        return r;
    }

    private void add(int from, int[] exit, int iter, int[] enter, int to) {
        long key = ((long) from << 32) | to;
        Action a = new Action(exit, iter, enter);
        Action old = transitions.get(key);
        if (old != null) {
            if (!old.equals(a)) {
                throw new Reject(XmlErrorCode.SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC, where, "element " + leaves.get(to - 1).decl.display()
                        + " can follow its predecessor through two different occurrence paths (not strongly deterministic)", -1);
            }
            return;
        }
        if (transitions.size() >= maxTransitions) {
            throw new Reject(XmlErrorCode.SCHEMA_LIMIT, where, "content model automaton exceeds " + maxTransitions + " transitions", maxTransitions);
        }
        transitions.put(key, a);
    }

    private Info info(Particle p) {
        if (p.kind == LEAF) {
            int[] c = p.counter >= 0 ? new int[] {p.counter} : new int[0];
            if (p.max > 1) {
                add(p.pos, new int[0], p.counter, new int[0], p.pos);
            }
            List<Entry> l = List.of(new Entry(p.pos, c));
            return new Info(p.min == 0, l, l);
        }
        List<Info> ks = new ArrayList<>(p.kids.size());
        for (Particle k : p.kids) {
            ks.add(info(k));
        }
        List<Entry> first = new ArrayList<>();
        List<Entry> last = new ArrayList<>();
        boolean bodyNullable;
        if (p.kind == SEQ) {
            int n = ks.size();
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    for (Entry x : ks.get(i).last()) {
                        for (Entry y : ks.get(j).first()) {
                            add(x.pos(), x.ctrs(), -1, y.ctrs(), y.pos());
                        }
                    }
                    if (!ks.get(j).nullable()) {
                        break;
                    }
                }
            }
            bodyNullable = true;
            for (Info k : ks) {
                first.addAll(k.first());
                if (!k.nullable()) {
                    bodyNullable = false;
                    break;
                }
            }
            for (int i = n - 1; i >= 0; i--) {
                last.addAll(ks.get(i).last());
                if (!ks.get(i).nullable()) {
                    break;
                }
            }
            if (!bodyNullable) {
                bodyNullable = ks.stream().allMatch(Info::nullable);
            }
        } else {
            bodyNullable = false;
            for (Info k : ks) {
                first.addAll(k.first());
                last.addAll(k.last());
                bodyNullable |= k.nullable();
            }
        }
        if (p.max > 1) {
            for (Entry x : last) {
                for (Entry y : first) {
                    add(x.pos(), x.ctrs(), p.counter, y.ctrs(), y.pos());
                }
            }
        }
        List<Entry> f = new ArrayList<>(first.size());
        for (Entry e : first) {
            f.add(new Entry(e.pos(), concat(p.counter, e.ctrs(), true)));
        }
        List<Entry> l = new ArrayList<>(last.size());
        for (Entry e : last) {
            l.add(new Entry(e.pos(), concat(p.counter, e.ctrs(), false)));
        }
        return new Info(p.min == 0 || bodyNullable, f, l);
    }

    private Model.ContentModel automaton(Particle root) {
        Info ri = info(root);
        for (Entry y : ri.first()) {
            add(0, new int[0], -1, y.ctrs(), y.pos());
        }
        int states = leaves.size() + 1;
        Model.ContentModel m = new Model.ContentModel();
        m.counters = counted.size();
        m.cmin = new long[m.counters];
        m.cmax = new long[m.counters];
        for (Particle c : counted) {
            m.cmin[c.counter] = c.min;
            m.cmax[c.counter] = c.max;
        }
        m.posDecl = new Model.ElementDecl[states];
        for (Particle l : leaves) {
            m.posDecl[l.pos] = l.decl;
        }
        m.fin = new boolean[states];
        m.finExit = new int[states][];
        for (Entry x : ri.last()) {
            m.fin[x.pos()] = true;
            m.finExit[x.pos()] = x.ctrs();
        }
        if (ri.nullable()) {
            m.fin[0] = true;
            m.finExit[0] = new int[0];
        }
        // group transitions per state, check one target per name, intern actions
        List<List<long[]>> per = new ArrayList<>(states);
        for (int s = 0; s < states; s++) {
            per.add(new ArrayList<>());
        }
        Map<Action, Integer> actionIds = new HashMap<>();
        List<Action> actions = new ArrayList<>();
        for (Map.Entry<Long, Action> e : transitions.entrySet()) {
            int from = (int) (e.getKey() >>> 32);
            int to = (int) (long) e.getKey();
            Integer id = actionIds.get(e.getValue());
            if (id == null) {
                id = actions.size();
                actionIds.put(e.getValue(), id);
                actions.add(e.getValue());
            }
            per.get(from).add(new long[] {to, id});
        }
        m.tLocal = new String[states][];
        m.tNs = new String[states][];
        m.tTarget = new int[states][];
        m.tAction = new int[states][];
        for (int s = 0; s < states; s++) {
            List<long[]> ts = per.get(s);
            int n = ts.size();
            m.tLocal[s] = new String[n];
            m.tNs[s] = new String[n];
            m.tTarget[s] = new int[n];
            m.tAction[s] = new int[n];
            for (int i = 0; i < n; i++) {
                int to = (int) ts.get(i)[0];
                Model.ElementDecl d = m.posDecl[to];
                for (int j = 0; j < i; j++) {
                    if (m.tLocal[s][j].equals(d.local) && m.tNs[s][j].equals(d.ns)) {
                        throw new Reject(XmlErrorCode.SCHEMA_CONTENT_MODEL_NOT_DETERMINISTIC, leaves.get(to - 1).node, "element " + d.display()
                                + " matches two particles at the same point (unique particle attribution)", -1);
                    }
                }
                m.tLocal[s][i] = d.local;
                m.tNs[s][i] = d.ns;
                m.tTarget[s][i] = to;
                m.tAction[s][i] = (int) ts.get(i)[1];
            }
        }
        m.aExit = new int[actions.size()][];
        m.aIter = new int[actions.size()];
        m.aEnter = new int[actions.size()][];
        for (int i = 0; i < actions.size(); i++) {
            m.aExit[i] = actions.get(i).exit();
            m.aIter[i] = actions.get(i).iter();
            m.aEnter[i] = actions.get(i).enter();
        }
        return m;
    }
}
