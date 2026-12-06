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

import java.util.Arrays;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.core.internal.CursorImpl;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.ValidationPolicy;

/**
 * Per-execution native validation state. Consumes the events of one cursor (validation-only driver or the
 * binding reader's tap). Frames are struct-of-arrays reused across elements and records; growth is reserved in the
 * shared budget. Single-threaded.
 */
public final class RecordValidator {
    /** Stop the whole run (FAIL_FAST, error limit). */
    public static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public Stop() {
            super("validation stopped by policy", null, false, false);
        }
    }

    /** RECORD_QUARANTINE: the current record is invalid; the caller skips its remainder and continues. */
    public static final class Rejected extends XmlException {
        private static final long serialVersionUID = 1L;

        Rejected(XmlLocation at) {
            super(XmlErrorCode.RECORD_INVALID, "record rejected by validation", at);
        }
    }

    static final String XSI = NativeCompiler.XSI;

    private final CompiledSchema schema;
    private final ErrorSink sink;
    private final Reservation mem;
    private XmlCursor c;
    private CursorImpl ci;
    private final ValueChecker checker = new ValueChecker();
    private final int maxText;
    private final boolean quarantine;

    private Model.ElementDecl[] fDecl = new Model.ElementDecl[16];
    private Model.ComplexType[] fType = new Model.ComplexType[16];
    private int[] fState = new int[16];
    private int[] fCtr = new int[16];
    private long[] fAll = new long[16];
    private byte[] fFlags = new byte[16];
    private String[] fPrefix = new String[16];
    private String[] fLocal = new String[16];
    private long[] counters = new long[64];
    private int ctrTop;
    private int top = -1;
    private int skip;
    private byte[] text = new byte[256];
    private int textLen;
    private long[] seen = new long[2];

    private static final byte NIL = 1;
    private static final byte BROKEN = 2;
    private static final byte HAD_TEXT = 4;
    private static final byte TEXT_REPORTED = 8;

    private Model.ElementDecl pendingRoot;
    private boolean documentMode;
    private long ordinal = -1;
    private long recordErrors;

    public RecordValidator(CompiledSchema schema, ErrorSink sink, Reservation mem, XmlCursor c, int maxTextLength) {
        this.schema = schema;
        this.sink = sink;
        this.mem = mem;
        this.c = c;
        this.ci = c instanceof CursorImpl x ? x : null;
        this.maxText = maxTextLength;
        this.quarantine = sink.options().policy() == ValidationPolicy.RECORD_QUARANTINE;
        mem.reserve(16 * 64L + 64 * 8 + 256 + 16, XmlLocation.UNKNOWN);
        if (schema.maxAttributes > 128) {
            seen = new long[(schema.maxAttributes + 63) / 64 * 2];
        }
    }

    /** Binds the next record's fragment cursor (parallel workers). */
    public void rebind(XmlCursor cursor) {
        this.c = cursor;
        this.ci = cursor instanceof CursorImpl x ? x : null;
    }


    /** The next START_ELEMENT is the document element, matched against the global declarations. */
    public void beginDocument() {
        reset();
        documentMode = true;
        ordinal = -1;
    }

    /** The next START_ELEMENT is record {@code ordinal} (1-based) declared by {@code decl}. */
    public void beginRecord(Model.ElementDecl decl, long ordinal) {
        reset();
        documentMode = false;
        pendingRoot = decl;
        this.ordinal = ordinal;
    }

    public void reset() {
        top = -1;
        skip = 0;
        ctrTop = 0;
        textLen = 0;
        recordErrors = 0;
        pendingRoot = null;
    }

    /** Errors reported in the current record (or document). */
    public long recordErrors() {
        return recordErrors;
    }

    /** True once the record root's END_ELEMENT was processed. */
    public boolean idle() {
        return top < 0 && skip == 0;
    }

    Model.ElementDecl rootFor(String ns, String local) {
        return schema.root(ns, local);
    }

    /** True if {@code {ns}local} is a global element declaration (possible record element). */
    public boolean declares(String ns, String local) {
        return schema.root(ns, local) != null;
    }

    /** Fusion framing: the next START_ELEMENT is record {@code ordinal} declared by the global element {@code {ns}local}. */
    public void beginRecord(String ns, String local, long ordinal) {
        Model.ElementDecl d = schema.root(ns, local);
        if (d == null) {
            throw new IllegalArgumentException("{" + ns + "}" + local + " is not a global element");
        }
        beginRecord(d, ordinal);
    }


    private String path(String extra) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i <= top; i++) {
            b.append('/');
            if (!fPrefix[i].isEmpty()) {
                b.append(fPrefix[i]).append(':');
            }
            b.append(fLocal[i]);
        }
        if (extra != null) {
            b.append('/').append(extra);
        }
        return b.toString();
    }

    private void error(ValidationCode code, String extra, String constraint, String diagnostic) {
        recordErrors++;
        boolean cont = sink.add(code, ordinal, path(extra), c.location(), constraint, diagnostic);
        if (quarantine) {
            throw new Rejected(c.location());
        }
        if (!cont) {
            throw new Stop();
        }
    }

    private static String qn(String prefix, String local) {
        return prefix.isEmpty() ? local : prefix + ':' + local;
    }


    private boolean hasXsiType() {
        for (int i = 0, n = c.attributeCount(); i < n; i++) {
            if ("type".equals(c.attributeLocalName(i)) && XSI.equals(c.attributeNamespaceUri(i))) {
                return true;
            }
        }
        return false;
    }

    public void start() {
        if (skip > 0) {
            skip++;
            return;
        }
        Model.ElementDecl d;
        String local = c.localName();
        String ns = c.namespaceUri();
        if (top < 0) {
            d = documentMode ? schema.root(ns, local) : pendingRoot;
            if (d == null && documentMode && hasXsiType()) {
                // validation by xsi:type of an undeclared root is outside the profile: refuse, never INVALID
                error(ValidationCode.UNSUPPORTED_INSTANCE_FEATURE, "@xsi:type", "xsi:type on an undeclared root",
                        "validation of an undeclared root by xsi:type is outside native profile NP-1");
                skip = 1;
                return;
            }
            if (d == null) {
                error(ValidationCode.ROOT_NOT_DECLARED, qn(c.prefix(), local), "global element {" + ns + "}" + local,
                        "element is not declared as a global element");
                skip = 1;
                return;
            }
        } else {
            d = child(local, ns);
            if (d == null) {
                skip = 1;
                return;
            }
        }
        push(d, c.prefix(), local);
        attributes(d);
    }

    private Model.ElementDecl child(String local, String ns) {
        int t = top;
        fFlags[t] |= 0; // parent known
        Model.ComplexType pt = fType[t];
        if ((fFlags[t] & NIL) != 0) {
            error(ValidationCode.NIL_HAS_CONTENT, qn(c.prefix(), local), "xsi:nil", "nil element has an element child");
            return null;
        }
        if ((fFlags[t] & BROKEN) != 0) {
            return null;
        }
        if (pt == null || pt.kind == Model.ComplexType.SIMPLE || pt.model == null) {
            fFlags[t] |= BROKEN;
            error(ValidationCode.ELEMENT_UNEXPECTED, qn(c.prefix(), local), pt == null || pt.kind == Model.ComplexType.SIMPLE
                    ? "simple content" : "empty content", "element not allowed here");
            return null;
        }
        Model.ContentModel m = pt.model;
        if (m.all) {
            for (int i = 0; i < m.allLocal.length; i++) {
                if (m.allLocal[i].equals(local) && m.allNs[i].equals(ns)) {
                    if ((fAll[t] & (1L << i)) != 0) {
                        fFlags[t] |= BROKEN;
                        error(ValidationCode.ELEMENT_UNEXPECTED, qn(c.prefix(), local), "xs:all maxOccurs=1", "element repeated in xs:all");
                        return null;
                    }
                    fAll[t] |= 1L << i;
                    return m.allDecl[i];
                }
            }
            fFlags[t] |= BROKEN;
            error(ValidationCode.ELEMENT_UNEXPECTED, qn(c.prefix(), local), expectedAll(m, fAll[t]), "element not allowed here");
            return null;
        }
        int s = fState[t];
        String[] ls = m.tLocal[s];
        for (int k = 0; k < ls.length; k++) {
            if (ls[k].equals(local) && m.tNs[s][k].equals(ns)) {
                int a = m.tAction[s][k];
                int base = fCtr[t];
                for (int x : m.aExit[a]) {
                    if (counters[base + x] < m.cmin[x]) {
                        fFlags[t] |= BROKEN;
                        error(ValidationCode.ELEMENT_UNEXPECTED, qn(c.prefix(), local), "minOccurs=" + m.cmin[x], "element too early: a preceding particle occurs too few times");
                        return null;
                    }
                }
                int it = m.aIter[a];
                if (it >= 0) {
                    if (counters[base + it] >= m.cmax[it]) {
                        fFlags[t] |= BROKEN;
                        error(ValidationCode.ELEMENT_UNEXPECTED, qn(c.prefix(), local), "maxOccurs=" + m.cmax[it], "element occurs too many times");
                        return null;
                    }
                    counters[base + it]++;
                }
                for (int x : m.aEnter[a]) {
                    counters[base + x] = 1;
                }
                int to = m.tTarget[s][k];
                fState[t] = to;
                return m.posDecl[to];
            }
        }
        fFlags[t] |= BROKEN;
        error(ValidationCode.ELEMENT_UNEXPECTED, qn(c.prefix(), local), expected(m, s), "element not allowed here");
        return null;
    }

    private static String expected(Model.ContentModel m, int s) {
        StringBuilder b = new StringBuilder("expected one of [");
        for (int k = 0; k < m.tLocal[s].length && k < 16; k++) {
            b.append(k == 0 ? "" : ", ").append('{').append(m.tNs[s][k]).append('}').append(m.tLocal[s][k]);
        }
        if (m.fin[s]) {
            b.append(m.tLocal[s].length == 0 ? "" : ", ").append("end");
        }
        return b.append(']').toString();
    }

    private static String expectedAll(Model.ContentModel m, long seenMask) {
        StringBuilder b = new StringBuilder("expected one of [");
        boolean first = true;
        for (int i = 0; i < m.allLocal.length; i++) {
            if ((seenMask & (1L << i)) == 0) {
                b.append(first ? "" : ", ").append('{').append(m.allNs[i]).append('}').append(m.allLocal[i]);
                first = false;
            }
        }
        return b.append(']').toString();
    }

    private void push(Model.ElementDecl d, String prefix, String local) {
        int t = ++top;
        if (t == fDecl.length) {
            int n = t * 2;
            mem.reserve(t * 64L, c.location());
            fDecl = Arrays.copyOf(fDecl, n);
            fType = Arrays.copyOf(fType, n);
            fState = Arrays.copyOf(fState, n);
            fCtr = Arrays.copyOf(fCtr, n);
            fAll = Arrays.copyOf(fAll, n);
            fFlags = Arrays.copyOf(fFlags, n);
            fPrefix = Arrays.copyOf(fPrefix, n);
            fLocal = Arrays.copyOf(fLocal, n);
        }
        fDecl[t] = d;
        Model.ComplexType ct = d.complex;
        fType[t] = ct;
        fState[t] = 0;
        fAll[t] = 0;
        fFlags[t] = 0;
        fPrefix[t] = prefix;
        fLocal[t] = local;
        fCtr[t] = ctrTop;
        int nc = ct != null && ct.model != null && !ct.model.all ? ct.model.counters : 0;
        if (ctrTop + nc > counters.length) {
            int cap = Math.max(ctrTop + nc, counters.length * 2);
            mem.reserve((cap - counters.length) * 8L, c.location());
            counters = Arrays.copyOf(counters, cap);
        }
        for (int i = 0; i < nc; i++) {
            counters[ctrTop + i] = 0;
        }
        ctrTop += nc;
        textLen = 0;
    }


    private byte[] ab;
    private int ao;
    private int al;
    private byte[] attrScratch;

    private void attrValue(int i) {
        if (ci != null) {
            ab = ci.valueArray(i);
            ao = ci.valueOffset(i);
            al = ci.valueLength(i);
            return;
        }
        byte[] v = c.attributeValue(i).copyUtf8();
        attrScratch = v;
        ab = v;
        ao = 0;
        al = v.length;
    }

    private void attributes(Model.ElementDecl d) {
        int n = c.attributeCount();
        Model.ComplexType ct = d.complex;
        int t = top;
        int uses = ct == null ? 0 : ct.attrs.length;
        if (uses > 0) {
            Arrays.fill(seen, 0, (uses + 63) >>> 6, 0L);
        }
        for (int i = 0; i < n; i++) {
            String ns = c.attributeNamespaceUri(i);
            String local = c.attributeLocalName(i);
            if (ns.length() == XSI.length() && ns.equals(XSI)) {
                xsi(d, i, local);
                continue;
            }
            int u = -1;
            for (int k = 0; k < uses; k++) {
                Model.AttrUse au = ct.attrs[k];
                if (au.local.equals(local) && au.ns.equals(ns)) {
                    u = k;
                    break;
                }
            }
            if (u < 0) {
                error(ValidationCode.ATTRIBUTE_UNEXPECTED, "@" + qn(c.attributePrefix(i), local), "attribute not declared", "attribute not allowed here");
                continue;
            }
            seen[u >>> 6] |= 1L << (u & 63);
            Model.AttrUse au = ct.attrs[u];
            attrValue(i);
            ValidationCode vc = checker.check(au.type, ab, ao, al);
            if (vc != null) {
                error(vc, "@" + qn(c.attributePrefix(i), local), checker.constraint, "attribute value (" + Utf8.codePoints(ab, ao, al)
                        + " characters) not valid for " + au.type.display());
            } else if (au.value != null && au.value.fixed && !sameAsValue(au.type, au.value)) {
                error(ValidationCode.FIXED_MISMATCH, "@" + qn(c.attributePrefix(i), local), "fixed=" + au.value.text,
                        "attribute value differs from the fixed value");
            }
        }
        if (ct != null && ct.required > 0) {
            for (int k = 0; k < uses; k++) {
                if (ct.attrs[k].required && (seen[k >>> 6] & (1L << (k & 63))) == 0) {
                    Model.AttrUse au = ct.attrs[k];
                    error(ValidationCode.ATTRIBUTE_MISSING, "@" + au.local, "required attribute {" + au.ns + "}" + au.local,
                            "required attribute missing");
                }
            }
        }
        if ((fFlags[t] & NIL) != 0 && d.value != null && d.value.fixed) {
            error(ValidationCode.NIL_NOT_ALLOWED, "@xsi:nil", "fixed=" + d.value.text, "xsi:nil on an element with a fixed value");
        }
    }

    /** Compares the last checked value (checker state) with a value constraint in the type's value space. */
    private boolean sameAsValue(SimpleType t, Model.Value v) {
        return switch (t.prim) {
            case DECIMAL -> Dec.equal(checker.lastDecimal(), v.dec);
            case FLOAT, DOUBLE -> ValueChecker.sameFloat(ValueChecker.floatValue(checker.vb, checker.vo, checker.vl, t.prim == SimpleType.Prim.FLOAT), v.dbl);
            case BOOLEAN -> checker.bool() == v.bool;
            default -> v.norm.length == checker.vl && Arrays.equals(v.norm, 0, v.norm.length, checker.vb, checker.vo, checker.vo + checker.vl);
        };
    }

    private void xsi(Model.ElementDecl d, int i, String local) {
        switch (local) {
            case "nil" -> {
                if (!d.nillable) {
                    // cvc-elt 3.1: no xsi:nil at all (even "false") on a non-nillable element
                    error(ValidationCode.NIL_NOT_ALLOWED, "@xsi:nil", "nillable=false", "xsi:nil on a non-nillable element");
                    return;
                }
                attrValue(i);
                checker.normalize(SimpleType.COLLAPSE, ab, ao, al);
                int b = checker.bool();
                if (b < 0) {
                    error(ValidationCode.VALUE_LEXICAL, "@xsi:nil", "lexical boolean", "xsi:nil is not a boolean");
                } else if (b == 1) {
                    fFlags[top] |= NIL;
                }
            }
            case "type" -> {
                attrValue(i);
                checker.normalize(SimpleType.COLLAPSE, ab, ao, al);
                String v = new String(checker.vb, checker.vo, checker.vl, java.nio.charset.StandardCharsets.UTF_8);
                int colon = v.indexOf(':');
                String prefix = colon < 0 ? "" : v.substring(0, colon);
                String tl = colon < 0 ? v : v.substring(colon + 1);
                String uri = c.namespaceUriForPrefix(prefix);
                if (uri == null && prefix.isEmpty()) {
                    uri = "";
                }
                if (uri == null || tl.isEmpty() || tl.indexOf(':') >= 0) {
                    error(ValidationCode.VALUE_LEXICAL, "@xsi:type", "lexical QName", "xsi:type is not a resolvable QName");
                } else if (d.typeLocal == null || !d.typeLocal.equals(tl) || !d.typeNs.equals(uri)) {
                    error(ValidationCode.UNSUPPORTED_INSTANCE_FEATURE, "@xsi:type", "xsi:type substitution",
                            "xsi:type other than the declared type is outside native profile NP-1");
                }
            }
            case "schemaLocation", "noNamespaceSchemaLocation" -> {
                // hints are never resolved
            }
            default -> error(ValidationCode.ATTRIBUTE_UNEXPECTED, "@xsi:" + local, "schema-instance attribute", "unknown xsi attribute");
        }
    }


    /** TEXT or CDATA event. */
    public void text() {
        if (skip > 0 || top < 0) {
            return;
        }
        int t = top;
        byte[] b;
        int o;
        int l;
        if (ci != null) {
            b = ci.valueArray(-1);
            o = ci.valueOffset(-1);
            l = ci.valueLength(-1);
        } else {
            b = c.text().copyUtf8();
            o = 0;
            l = b.length;
        }
        if (l == 0) {
            return;
        }
        byte f = fFlags[t];
        fFlags[t] = (byte) (f | HAD_TEXT);
        if ((f & NIL) != 0) {
            if ((f & TEXT_REPORTED) == 0) {
                fFlags[t] |= TEXT_REPORTED;
                error(ValidationCode.NIL_HAS_CONTENT, null, "xsi:nil", "nil element has character content");
            }
            return;
        }
        Model.ComplexType ct = fType[t];
        if (ct == null || ct.kind == Model.ComplexType.SIMPLE) {
            int need = textLen + l;
            if (need < 0 || need > maxText) {
                throw new XmlException(XmlErrorCode.TEXT_LENGTH_LIMIT, "simple content longer than maxTextLength", c.location(), maxText, null);
            }
            if (need > text.length) {
                int cap = Math.max(need, text.length * 2);
                mem.reserve(cap - text.length, c.location());
                text = Arrays.copyOf(text, cap);
            }
            System.arraycopy(b, o, text, textLen, l);
            textLen = need;
            return;
        }
        if (ct.kind == Model.ComplexType.MIXED || (f & TEXT_REPORTED) != 0) {
            return;
        }
        if (ct.kind == Model.ComplexType.EMPTY || !whitespace(b, o, l)) {
            fFlags[t] |= TEXT_REPORTED;
            error(ValidationCode.TEXT_NOT_ALLOWED, null, ct.kind == Model.ComplexType.EMPTY ? "empty content" : "element-only content",
                    "character content not allowed");
        }
    }

    private static boolean whitespace(byte[] b, int o, int l) {
        for (int i = o, e = o + l; i < e; i++) {
            byte x = b[i];
            if (x != ' ' && x != '\n' && x != '\t' && x != '\r') {
                return false;
            }
        }
        return true;
    }


    public void end() {
        if (skip > 0) {
            skip--;
            return;
        }
        if (top < 0) {
            return;
        }
        int t = top;
        byte f = fFlags[t];
        Model.ElementDecl d = fDecl[t];
        Model.ComplexType ct = fType[t];
        if ((f & NIL) == 0) {
            SimpleType vt = ct == null ? d.simple : ct.kind == Model.ComplexType.SIMPLE ? ct.simple : null;
            if (vt != null) {
                if (textLen == 0 && d.value != null) {
                    // empty content takes the default/fixed value, which was validated at compile time
                } else {
                    ValidationCode vc = checker.check(vt, text, 0, textLen);
                    if (vc != null) {
                        error(vc, null, checker.constraint, "value (" + Utf8.codePoints(text, 0, textLen) + " characters) not valid for "
                                + vt.display());
                    } else if (d.value != null && d.value.fixed && !sameAsValue(vt, d.value)) {
                        error(ValidationCode.FIXED_MISMATCH, null, "fixed=" + d.value.text, "value differs from the fixed value");
                    }
                }
            } else if (ct.model != null && (f & BROKEN) == 0) {
                complete(t, ct.model);
            }
        }
        ctrTop = fCtr[t];
        top--;
        textLen = 0;
    }

    private void complete(int t, Model.ContentModel m) {
        if (m.all) {
            long s = fAll[t];
            if (!(s == 0 && m.allEmptiable) && (m.allRequired & ~s) != 0) {
                error(ValidationCode.ELEMENT_INCOMPLETE, null, expectedAll(m, s), "required content missing");
            }
            return;
        }
        int s = fState[t];
        if (!m.fin[s]) {
            error(ValidationCode.ELEMENT_INCOMPLETE, null, expected(m, s), "required content missing");
            return;
        }
        int base = fCtr[t];
        for (int x : m.finExit[s]) {
            if (counters[base + x] < m.cmin[x]) {
                error(ValidationCode.ELEMENT_INCOMPLETE, null, "minOccurs=" + m.cmin[x], "a particle occurs too few times");
                return;
            }
        }
    }
}
