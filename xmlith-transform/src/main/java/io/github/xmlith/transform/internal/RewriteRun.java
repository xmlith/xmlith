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

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.core.internal.Utf8XmlWriter;
import io.github.xmlith.query.internal.Evaluator;
import io.github.xmlith.query.internal.NameTest;
import io.github.xmlith.query.internal.PathSpec;
import io.github.xmlith.query.internal.RunMemory;
import io.github.xmlith.transform.RecordHook;

/**
 * Streaming tree-preserving rewrite: one pass, everything copied in order through the engine writer
 * (namespace repair on) except what rules rename or remove. Rule paths are matched with one 64-bit state word per rule
 * and depth (child and descendant steps). A validation hook, when present, observes the document element as one record
 * and every event (removed subtrees are consumed and forwarded, never skipped invisibly).
 */
public final class RewriteRun {
    private final List<RewriteCompiler.Rule> rules;
    private final int nr;
    private final CursorImpl c;
    private final RecordHook hook;
    private final RunMemory mem;
    private final Utf8XmlWriter w;
    private final boolean dropComments;
    private final boolean dropPIs;
    private final long[] childMask;
    private final long[] descMask;
    private final int[] last;
    private long[] matched;
    private long[] pending;
    private int depth;
    private final AttrValues attrValues = new AttrValues();
    private final Evaluator[] evals;
    public long removed;
    public long kept;
    public boolean rejected;

    public RewriteRun(List<RewriteCompiler.Rule> rules, boolean dropComments, boolean dropPIs, CursorImpl c, RecordHook hook,
            RunMemory mem, OutputStream out, long maxOutputBytes, Map<String, Object> bindings) {
        this.rules = rules;
        this.nr = rules.size();
        this.c = c;
        this.hook = hook;
        this.mem = mem;
        this.dropComments = dropComments;
        this.dropPIs = dropPIs;
        this.w = new Utf8XmlWriter(out, XmlWriterOptions.defaults().withRepairNamespaces(true).withMaxOutputBytes(maxOutputBytes), false);
        childMask = new long[nr];
        descMask = new long[nr];
        last = new int[nr];
        evals = new Evaluator[nr];
        for (int k = 0; k < nr; k++) {
            PathSpec.Step[] st = rules.get(k).path.steps;
            for (int i = 0; i < st.length; i++) {
                if (st[i].descendant) {
                    descMask[k] |= 1L << i;
                } else {
                    childMask[k] |= 1L << i;
                }
            }
            last[k] = st.length - 1;
            if (rules.get(k).predicate != null) {
                evals[k] = new Evaluator(rules.get(k).predicate, false, 1000);
                evals[k].bind(bindings);
            }
        }
        mem.reserve(64L * nr * 16 + 1024 + XmlRecordSink.WRITER_RESERVE + 64L * nr, XmlLocation.UNKNOWN); // masks, writer
        matched = new long[64 * Math.max(1, nr)];
        pending = new long[64 * Math.max(1, nr)];
        for (int k = 0; k < nr; k++) {
            if (rules.get(k).path.steps[0].descendant) {
                pending[k] = 1L;
            }
        }
    }

    public long bytesWritten() {
        return w.bytesWritten();
    }

    public long bytesDelivered() {
        return w.bytesDelivered();
    }

    public boolean ioFailed() {
        return w.ioFailed();
    }

    /** Cooperative cancellation. */
    public io.github.xmlith.transform.RunControl control;

    public void run() {
        w.writeXmlDeclaration();
        XmlEvent e;
        boolean inRoot = false;
        while ((e = c.next()) != XmlEvent.END_DOCUMENT) {
            if (e == XmlEvent.START_ELEMENT && control != null && control.cancelled()) {
                throw new io.github.xmlith.XmlException(io.github.xmlith.XmlErrorCode.CANCELLED, "run cancelled", c.location());
            }
            if (hook != null && (inRoot || e == XmlEvent.START_ELEMENT && depth == 0)) {
                if (!inRoot) {
                    hook.beginRecord(c.namespaceUri(), c.localName(), 0);
                    inRoot = true;
                }
                hook.event(e);
            }
            switch (e) {
                case START_ELEMENT -> start();
                case END_ELEMENT -> {
                    w.writeEndElement();
                    depth--;
                    if (depth == 0 && hook != null) {
                        inRoot = false;
                        rejected = !hook.endRecord();
                    }
                }
                case TEXT -> w.writeText(c.text());
                case CDATA -> w.writeCData(c.text().asString());
                case COMMENT -> {
                    if (!dropComments) {
                        w.writeComment(c.text().asString());
                    }
                }
                case PROCESSING_INSTRUCTION -> {
                    if (!dropPIs) {
                        w.writeProcessingInstruction(c.piTarget(), c.text().asString());
                    }
                }
                default -> {
                }
            }
        }
        w.writeEndDocument();
        w.flush();
    }

    private boolean matches(PathSpec.Step s) {
        NameTest t = s.test;
        return t.matches(c.namespaceUri(), c.localName());
    }

    private void start() {
        int parent = depth;
        int d = parent + 1;
        if ((d + 1) * nr > matched.length) {
            int n = matched.length * 2;
            mem.reserve(n * 16L, c.location());
            matched = Arrays.copyOf(matched, n);
            pending = Arrays.copyOf(pending, n);
        }
        boolean remove = false;
        int rename = -1;
        long applies = 0;
        for (int k = 0; k < nr; k++) {
            long pm = matched[parent * nr + k];
            long shifted = pm << 1 | (parent == 0 ? 1L : 0);
            long cand = (shifted & childMask[k]) | (pending[parent * nr + k] & descMask[k]);
            long m = 0;
            PathSpec.Step[] st = rules.get(k).path.steps;
            while (cand != 0) {
                int i = Long.numberOfTrailingZeros(cand);
                cand &= cand - 1;
                if (matches(st[i])) {
                    m |= 1L << i;
                }
            }
            matched[d * nr + k] = m;
            pending[d * nr + k] = pending[parent * nr + k] | ((m << 1) & descMask[k]);
            if ((m & (1L << last[k])) != 0) {
                applies |= 1L << k;
                RewriteCompiler.Rule r = rules.get(k);
                switch (r.kind) {
                    case "remove" -> remove = true;
                    case "filter" -> {
                        int res = evals[k].eval(attrValues.at(r), true, c.location());
                        if (res != Evaluator.TRUE) {
                            remove = true;
                        } else {
                            kept++;
                        }
                    }
                    case "rename" -> {
                        if (rename < 0) {
                            rename = k;
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        if (remove) {
            if (parent == 0) {
                throw new XmlException(XmlErrorCode.TRANSFORM_INVALID, "a rewrite cannot remove the document element", c.location());
            }
            removed++;
            skip();
            return;
        }
        depth = d;
        if (rename >= 0) {
            RewriteCompiler.Rule r = rules.get(rename);
            w.writeStartElement(r.newUri, r.newLocal, r.newPrefix);
        } else {
            w.writeStartElement(c.namespaceUri(), c.localName(), c.prefix());
        }
        for (int k = 0, n = c.namespaceDeclarationCount(); k < n; k++) {
            w.writeNamespace(c.namespaceDeclarationPrefix(k), c.namespaceDeclarationUri(k));
        }
        for (int a = 0, n = c.attributeCount(); a < n; a++) {
            String au = c.attributeNamespaceUri(a);
            String al = c.attributeLocalName(a);
            String ap = c.attributePrefix(a);
            boolean drop = false;
            String[] to = null;
            for (long ap2 = applies; ap2 != 0; ap2 &= ap2 - 1) {
                RewriteCompiler.Rule r = rules.get(Long.numberOfTrailingZeros(ap2));
                if (r.attrLocal != null && r.attrLocal.equals(al) && r.attrUri.equals(au)) {
                    if (r.kind.equals("removeAttribute")) {
                        drop = true;
                    } else if (r.kind.equals("renameAttribute") && to == null) {
                        to = new String[] {r.newUri, r.newLocal, r.newPrefix};
                    }
                }
            }
            if (drop) {
                continue;
            }
            String v = new String(c.valueArray(a), c.valueOffset(a), c.valueLength(a), StandardCharsets.UTF_8);
            if (to != null) {
                w.writeAttribute(to[0], to[1], to[2], v);
            } else {
                w.writeAttribute(au, al, ap, v);
            }
        }
    }

    /** Consumes the removed subtree: by the parser, or event by event when the hook observes the document. */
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
            }
        }
    }

    /** Values of a filter predicate: attributes of the current element only. */
    private final class AttrValues implements Evaluator.Values {
        private RewriteCompiler.Rule rule;
        private final int[] idx = new int[64];

        AttrValues at(RewriteCompiler.Rule r) {
            rule = r;
            for (int i = 0; i < r.predicate.paths.length; i++) {
                NameTest t = r.predicate.paths[i].attr;
                idx[i] = -1;
                for (int a = 0, n = c.attributeCount(); a < n; a++) {
                    if (t.matches(c.attributeNamespaceUri(a), c.attributeLocalName(a))) {
                        idx[i] = a;
                        break;
                    }
                }
            }
            return this;
        }

        @Override
        public int count(int path) {
            return idx[path] < 0 ? 0 : 1;
        }

        @Override
        public boolean complete(int path) {
            return true;
        }

        @Override
        public int flags(int path, int i) {
            return 0;
        }

        @Override
        public byte[] array(int path, int i) {
            return c.valueArray(idx[path]);
        }

        @Override
        public int offset(int path, int i) {
            return c.valueOffset(idx[path]);
        }

        @Override
        public int length(int path, int i) {
            return c.valueLength(idx[path]);
        }
    }
}
