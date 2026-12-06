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

import java.math.BigDecimal;
import java.math.MathContext;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlLocation;

/**
 * Evaluates a {@link Program} over captured values with three-valued (Kleene) logic, so that a predicate can be
 * decided as soon as the values seen so far determine it. One instance per run and program;
 * not thread-safe. Allocation-free for comparisons of value paths with constants; decimal arithmetic uses
 * {@link BigDecimal}.
 *
 * <p>The same evaluator serves streaming and indexed execution; only the {@link Values} source differs.
 */
public final class Evaluator {
    public static final int FALSE = 0;
    public static final int TRUE = 1;
    public static final int UNKNOWN = 2;

    public static final int NIL = 1;
    public static final int COMPLEX = 2;

    /** Captured values of the program's value paths. */
    public interface Values {
        int count(int path);

        /** No further values of {@code path} can arrive. */
        boolean complete(int path);

        int flags(int path, int i);

        byte[] array(int path, int i);

        int offset(int path, int i);

        int length(int path, int i);
    }

    private static final int K_BOOL = 0;
    private static final int K_DEC = 1;
    private static final int K_STR = 2;
    private static final int K_NODES = 3;
    private static final int D_VALUE = 0;
    private static final int D_MISSING = 1;
    private static final int D_UNKNOWN = 2;

    private final Program p;
    private final boolean strict;
    private final int maxDigits;
    private final int[] kind;
    private final int[] iv;
    private final int[] lit;
    private final BigDecimal[] dv;
    /** B1: when {@code fast[s]}, slot s holds the decimal {@code fu[s] * 10^-fs[s]} and {@code dv[s]} is stale. */
    private final long[] fu;
    private final int[] fs;
    private final boolean[] fast;
    private final boolean fastDecimals;
    private final byte[][] sv;
    private byte[][] varStr;
    private BigDecimal[] varDec;
    private boolean[] varBool;
    private long mismatches;
    private boolean deciding;
    private XmlLocation where = XmlLocation.UNKNOWN;

    public Evaluator(Program p, boolean strict, int maxDigits) {
        this(p, strict, maxDigits, true);
    }

    /** {@code fastDecimals = false}: every decimal through BigDecimal (the path, test oracle for B1). */
    Evaluator(Program p, boolean strict, int maxDigits, boolean fastDecimals) {
        this.fastDecimals = fastDecimals;
        this.p = p;
        this.strict = strict;
        this.maxDigits = maxDigits;
        int n = p.maxStack + 1;
        kind = new int[n];
        iv = new int[n];
        lit = new int[n];
        dv = new BigDecimal[n];
        fu = new long[n];
        fs = new int[n];
        fast = new boolean[n];
        sv = new byte[n][];
        int vn = p.varNames.length;
        varStr = new byte[vn][];
        varDec = new BigDecimal[vn];
        varBool = new boolean[vn];
    }

    /** Binds the variables by slot (values already type-checked by the plan). */
    public void bind(java.util.Map<String, Object> values) {
        for (int k = 0; k < p.varNames.length; k++) {
            Object v = values.get(p.varNames[k]);
            switch (p.varTypes[k]) {
                case Program.T_STR -> varStr[k] = ((String) v).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                case Program.T_DEC -> varDec[k] = (BigDecimal) v;
                default -> varBool[k] = (Boolean) v;
            }
        }
    }

    /** Mismatches counted since the last call (drains the counter). */
    public long drainMismatches() {
        long m = mismatches;
        mismatches = 0;
        return m;
    }

    /**
     * Evaluates the program.
     *
     * @param deciding true for an evaluation whose result is used (mismatches are counted and, in strict mode,
     *        thrown); false for a tentative partial evaluation
     */
    public int eval(Values v, boolean deciding, XmlLocation at) {
        this.deciding = deciding;
        this.where = at;
        int sp = -1;
        int[] op = p.op;
        for (int pc = 0; pc < op.length; pc++) {
            int o = op[pc];
            switch (o) {
                case Program.STR -> {
                    sp++;
                    kind[sp] = K_STR;
                    sv[sp] = p.strings[p.a[pc]];
                }
                case Program.DEC -> {
                    sp++;
                    kind[sp] = K_DEC;
                    iv[sp] = D_VALUE;
                    dv[sp] = p.decimals[p.a[pc]];
                    fast[sp] = false;
                    lit[sp] = p.a[pc];
                }
                case Program.VAR -> {
                    sp++;
                    int k = p.a[pc];
                    switch (p.varTypes[k]) {
                        case Program.T_STR -> {
                            kind[sp] = K_STR;
                            sv[sp] = varStr[k];
                        }
                        case Program.T_DEC -> {
                            kind[sp] = K_DEC;
                            iv[sp] = D_VALUE;
                            dv[sp] = varDec[k];
                            fast[sp] = false;
                            lit[sp] = -1;
                        }
                        default -> {
                            kind[sp] = K_BOOL;
                            iv[sp] = varBool[k] ? TRUE : FALSE;
                        }
                    }
                }
                case Program.PATH -> {
                    sp++;
                    kind[sp] = K_NODES;
                    iv[sp] = p.a[pc];
                }
                case Program.EXISTS -> {
                    sp++;
                    int path = p.a[pc];
                    kind[sp] = K_BOOL;
                    iv[sp] = v.count(path) > 0 ? TRUE : v.complete(path) ? FALSE : UNKNOWN;
                }
                case Program.ISNULL -> {
                    sp++;
                    int path = p.a[pc];
                    int r = v.complete(path) ? FALSE : UNKNOWN;
                    for (int i = 0, n = v.count(path); i < n; i++) {
                        if ((v.flags(path, i) & NIL) != 0) {
                            r = TRUE;
                            break;
                        }
                    }
                    kind[sp] = K_BOOL;
                    iv[sp] = r;
                }
                case Program.NOT -> iv[sp] = iv[sp] == UNKNOWN ? UNKNOWN : 1 - iv[sp];
                case Program.AND -> {
                    int r = iv[sp];
                    int l = iv[sp - 1];
                    sp--;
                    iv[sp] = l == FALSE || r == FALSE ? FALSE : l == TRUE && r == TRUE ? TRUE : UNKNOWN;
                }
                case Program.OR -> {
                    int r = iv[sp];
                    int l = iv[sp - 1];
                    sp--;
                    iv[sp] = l == TRUE || r == TRUE ? TRUE : l == FALSE && r == FALSE ? FALSE : UNKNOWN;
                }
                case Program.CMP -> {
                    int r = compare(v, sp - 1, sp, p.a[pc], p.b[pc]);
                    sp--;
                    kind[sp] = K_BOOL;
                    iv[sp] = r;
                }
                case Program.ADD, Program.SUB, Program.MUL -> {
                    arith(v, sp - 1, sp, o);
                    sp--;
                }
                case Program.ROUND -> {
                    toDecimal(v, sp);
                    if (iv[sp] == D_VALUE) {
                        try {
                            dv[sp] = dec(sp).setScale(p.a[pc], Program.mode(p.b[pc]));
                            fast[sp] = false;
                        } catch (ArithmeticException e) {
                            throw QueryErrors.run(XmlErrorCode.QUERY_ARITHMETIC, "round(): " + e.getMessage(), where);
                        }
                        lit[sp] = -1;
                        checkDigits(dv[sp]);
                    }
                }
                case Program.DIVIDE -> {
                    toDecimal(v, sp - 1);
                    toDecimal(v, sp);
                    int a = iv[sp - 1];
                    int b = iv[sp];
                    sp--;
                    if (a == D_MISSING || b == D_MISSING) {
                        iv[sp] = D_MISSING;
                    } else if (a == D_UNKNOWN || b == D_UNKNOWN) {
                        iv[sp] = D_UNKNOWN;
                    } else {
                        if (dec(sp + 1).signum() == 0) {
                            throw QueryErrors.run(XmlErrorCode.QUERY_ARITHMETIC, "divide(): division by zero", where);
                        }
                        preCheckDivide(dec(sp), dec(sp + 1), p.a[pc]);
                        try {
                            dv[sp] = dec(sp).divide(dec(sp + 1), p.a[pc], Program.mode(p.b[pc]));
                            fast[sp] = false;
                        } catch (ArithmeticException e) {
                            throw QueryErrors.run(XmlErrorCode.QUERY_ARITHMETIC, "divide(): " + e.getMessage(), where);
                        }
                        iv[sp] = D_VALUE;
                        lit[sp] = -1;
                        checkDigits(dv[sp]);
                    }
                    kind[sp] = K_DEC;
                }
                case Program.LENGTH -> length(v, sp);
                case Program.STARTS, Program.ENDS, Program.CONTAINS -> {
                    int r = stringOp(v, sp - 1, sp, o);
                    sp--;
                    kind[sp] = K_BOOL;
                    iv[sp] = r;
                }
                default -> throw new IllegalStateException("opcode " + o);
            }
        }
        return iv[0];
    }

    /**
     * Evaluates the program as a value (derived columns): Boolean, BigDecimal, String, or null when missing, nil or
     * not convertible (non-strict). A value path result must be single-valued (else QUERY_CARDINALITY).
     */
    public Object evalValue(Values v, XmlLocation at) {
        int r = eval(v, true, at);
        switch (kind[0]) {
            case K_BOOL -> {
                return r == UNKNOWN ? null : r == TRUE;
            }
            case K_DEC -> {
                return iv[0] == D_VALUE ? dec(0) : null;
            }
            case K_STR -> {
                return new String(sv[0], java.nio.charset.StandardCharsets.UTF_8);
            }
            default -> {
                int path = iv[0];
                int n = v.count(path);
                if (n > 1) {
                    throw QueryErrors.run(XmlErrorCode.QUERY_CARDINALITY, p.paths[path] + " has " + n + " values", at);
                }
                if (n == 0 || (v.flags(path, 0) & (NIL | COMPLEX)) != 0) {
                    return null;
                }
                return new String(v.array(path, 0), v.offset(path, 0), v.length(path, 0), java.nio.charset.StandardCharsets.UTF_8);
            }
        }
    }

    private void mismatch(String what) {
        if (!deciding) {
            return;
        }
        if (strict) {
            throw QueryErrors.run(XmlErrorCode.QUERY_TYPE_ERROR, "strict query: " + what, where);
        }
        mismatches++;
    }

    /**
     * Rejects, before computing, an addition, subtraction or multiplication whose exact result is provably wider than
     * {@code maxDigits} (No huge intermediate allocation for operands like {@code 0.000...01}). Exact: it rejects
     * only results that {@link #checkDigits} would reject after computing.
     */
    private void preCheck(BigDecimal x, BigDecimal y, int o) {
        if (o == Program.ADD || o == Program.SUB) {
            if (x.signum() != 0 && y.signum() != 0 || x.signum() == 0 && y.signum() == 0) {
                if (x.signum() != 0 && Math.abs((long) x.scale() - y.scale()) > maxDigits + 1L) {
                    throw tooWide();
                }
            } else {
                BigDecimal nz = x.signum() != 0 ? x : y;
                BigDecimal zero = x.signum() != 0 ? y : x;
                if ((long) zero.scale() - nz.scale() + nz.precision() > maxDigits) {
                    throw tooWide();
                }
            }
        } else if (x.signum() != 0 && y.signum() != 0 && (long) x.precision() + y.precision() - 1 > maxDigits) {
            throw tooWide();
        }
    }

    /** As {@link #preCheck} for a division to {@code scale} fraction digits (quotient magnitude bound). */
    private void preCheckDivide(BigDecimal x, BigDecimal y, int scale) {
        if (x.signum() == 0) {
            return;
        }
        long mag = ((long) x.precision() - x.scale()) - ((long) y.precision() - y.scale()) - 1;
        if (mag + scale > maxDigits) {
            throw tooWide();
        }
    }

    private io.github.xmlith.XmlException tooWide() {
        return new io.github.xmlith.XmlException(XmlErrorCode.QUERY_LIMIT, "decimal result with more than " + maxDigits + " digits", where,
                maxDigits, null);
    }

    /** The decimal of slot {@code s}, materialized from its unscaled form when needed (B1). */
    private BigDecimal dec(int s) {
        if (fast[s]) {
            dv[s] = BigDecimal.valueOf(fu[s], fs[s]);
            fast[s] = false;
        }
        return dv[s];
    }

    /** BigDecimal.precision() of an unscaled long (1 for zero). */
    private static int precision(long u) {
        int d = 1;
        for (long x = u < 0 ? u : -u; x <= -10; x /= 10) {
            d++;
        }
        return d;
    }

    /**
     * Exact long arithmetic for two unscaled operands, with the same pre-checks and digit limit (same errors) as the
     * BigDecimal path; false on long overflow or a scale outside int, leaving both operands for the BigDecimal path.
     */
    private boolean fastArith(int l, int r, int o) {
        long ux = fu[l];
        long uy = fu[r];
        int sx = fs[l];
        int sy = fs[r];
        int gx = Long.signum(ux);
        int gy = Long.signum(uy);
        // preCheck(x, y, o) on (unscaled, scale): precision is the digit count, signum the sign of the unscaled value
        if (o == Program.ADD || o == Program.SUB) {
            if (gx != 0 && gy != 0 || gx == 0 && gy == 0) {
                if (gx != 0 && Math.abs((long) sx - sy) > maxDigits + 1L) {
                    throw tooWide();
                }
            } else {
                boolean xnz = gx != 0;
                long nzScale = xnz ? sx : sy;
                long zeroScale = xnz ? sy : sx;
                if (zeroScale - nzScale + precision(xnz ? ux : uy) > maxDigits) {
                    throw tooWide();
                }
            }
        } else if (gx != 0 && gy != 0 && (long) precision(ux) + precision(uy) - 1 > maxDigits) {
            throw tooWide();
        }
        long u;
        int sc;
        try {
            if (o == Program.MUL) {
                u = Math.multiplyExact(ux, uy);
                long scl = (long) sx + sy;
                if (scl > Integer.MAX_VALUE) {
                    return false;
                }
                sc = (int) scl;
            } else {
                sc = Math.max(sx, sy);
                long ax = scaleUp(ux, sc - sx);
                long ay = scaleUp(uy, sc - sy);
                u = o == Program.ADD ? Math.addExact(ax, ay) : Math.subtractExact(ax, ay);
            }
        } catch (ArithmeticException overflow) {
            return false;
        }
        if (precision(u) > maxDigits) { // checkDigits on the exact result
            throw new io.github.xmlith.XmlException(XmlErrorCode.QUERY_LIMIT, "decimal result with more than " + maxDigits + " digits",
                    where, maxDigits, null);
        }
        fu[l] = u;
        fs[l] = sc;
        fast[l] = true;
        iv[l] = D_VALUE;
        return true;
    }

    private static long scaleUp(long u, int k) {
        for (int i = 0; i < k; i++) {
            u = Math.multiplyExact(u, 10L);
        }
        return u;
    }

    private void checkDigits(BigDecimal d) {
        if (d.precision() > maxDigits) {
            throw new io.github.xmlith.XmlException(XmlErrorCode.QUERY_LIMIT, "decimal result with more than " + maxDigits + " digits",
                    where, maxDigits, null);
        }
    }


    private static int flip(int op) {
        return switch (op) {
            case Program.LT -> Program.GT;
            case Program.LE -> Program.GE;
            case Program.GT -> Program.LT;
            case Program.GE -> Program.LE;
            default -> op;
        };
    }

    private static boolean holds(int op, int c) {
        return switch (op) {
            case Program.EQ -> c == 0;
            case Program.NE -> c != 0;
            case Program.LT -> c < 0;
            case Program.LE -> c <= 0;
            case Program.GT -> c > 0;
            default -> c >= 0;
        };
    }

    private int compare(Values v, int l, int r, int op, int mode) {
        if (mode == Program.BOOLEAN_MODE) {
            if (iv[l] == UNKNOWN || iv[r] == UNKNOWN) {
                return UNKNOWN;
            }
            return holds(op, Integer.compare(iv[l], iv[r])) ? TRUE : FALSE;
        }
        if (kind[l] == K_NODES && kind[r] == K_NODES) {
            return nodesNodes(v, iv[l], iv[r], op);
        }
        if (kind[l] != K_NODES && kind[r] != K_NODES) {
            if (mode == Program.NUMERIC_MODE) {
                if (iv[l] == D_MISSING || iv[r] == D_MISSING) {
                    return FALSE;
                }
                if (iv[l] == D_UNKNOWN || iv[r] == D_UNKNOWN) {
                    return UNKNOWN;
                }
                return holds(op, dec(l).compareTo(dec(r))) ? TRUE : FALSE;
            }
            return holds(op, java.util.Arrays.compareUnsigned(sv[l], sv[r])) ? TRUE : FALSE;
        }
        int nodes = kind[l] == K_NODES ? l : r;
        int other = nodes == l ? r : l;
        int o = nodes == l ? op : flip(op);
        int path = iv[nodes];
        if (mode == Program.NUMERIC_MODE) {
            if (iv[other] == D_MISSING) {
                return FALSE;
            }
            if (iv[other] == D_UNKNOWN) {
                return v.complete(path) && v.count(path) == 0 ? FALSE : UNKNOWN;
            }
            DecimalText.Lit c = lit[other] >= 0 ? p.decimalLits[lit[other]] : DecimalText.Lit.of(dec(other));
            boolean hit = false;
            for (int i = 0, n = v.count(path); i < n; i++) {
                int f = v.flags(path, i);
                if ((f & NIL) != 0) {
                    continue;
                }
                if ((f & COMPLEX) != 0) {
                    mismatch("element with element children compared numerically (" + p.paths[path] + ")");
                    continue;
                }
                int cmp = DecimalText.compare(v.array(path, i), v.offset(path, i), v.length(path, i), c);
                if (cmp == DecimalText.NOT_DECIMAL) {
                    mismatch("value of " + p.paths[path] + " is not a decimal");
                    continue;
                }
                if (holds(o, cmp)) {
                    if (!fullScan()) {
                        return TRUE;
                    }
                    hit = true;
                }
            }
            return hit ? TRUE : v.complete(path) ? FALSE : UNKNOWN;
        }
        byte[] s = sv[other];
        boolean hit = false;
        for (int i = 0, n = v.count(path); i < n; i++) {
            int f = v.flags(path, i);
            if ((f & NIL) != 0) {
                continue;
            }
            if ((f & COMPLEX) != 0) {
                mismatch("element with element children compared as a string (" + p.paths[path] + ")");
                continue;
            }
            if (holds(o, compareBytes(v.array(path, i), v.offset(path, i), v.length(path, i), s, 0, s.length))) {
                if (!fullScan()) {
                    return TRUE;
                }
                hit = true;
            }
        }
        return hit ? TRUE : v.complete(path) ? FALSE : UNKNOWN;
    }

    /** Strict deciding evaluations type-check every value (as the reference semantics do), not only up to a match. */
    private boolean fullScan() {
        return strict && deciding;
    }

    private int nodesNodes(Values v, int pl, int pr, int op) {
        if (fullScan()) {
            for (int side = 0; side < 2; side++) {
                int pp = side == 0 ? pl : pr;
                for (int i = 0, n = v.count(pp); i < n; i++) {
                    if ((v.flags(pp, i) & (NIL | COMPLEX)) == COMPLEX) {
                        mismatch("element with element children compared (" + p.paths[pp] + ")");
                    }
                }
            }
        }
        for (int i = 0, n = v.count(pl); i < n; i++) {
            int fi = v.flags(pl, i);
            if ((fi & (NIL | COMPLEX)) != 0) {
                if ((fi & (NIL | COMPLEX)) == COMPLEX && !fullScan()) {
                    mismatch("element with element children compared (" + p.paths[pl] + ")");
                }
                continue;
            }
            for (int j = 0, m = v.count(pr); j < m; j++) {
                int fj = v.flags(pr, j);
                if ((fj & (NIL | COMPLEX)) != 0) {
                    continue;
                }
                if (holds(op, compareBytes(v.array(pl, i), v.offset(pl, i), v.length(pl, i), v.array(pr, j), v.offset(pr, j),
                        v.length(pr, j)))) {
                    return TRUE;
                }
            }
        }
        return v.complete(pl) && v.complete(pr) ? FALSE : UNKNOWN;
    }

    /** Unsigned byte order of well-formed UTF-8 = code point order. */
    static int compareBytes(byte[] a, int ao, int al, byte[] b, int bo, int bl) {
        return java.util.Arrays.compareUnsigned(a, ao, ao + al, b, bo, bo + bl);
    }


    /** Converts slot {@code s} to a decimal operand (value, missing or unknown); value paths must be single-valued. */
    private void toDecimal(Values v, int s) {
        if (kind[s] == K_DEC) {
            return;
        }
        int path = iv[s];
        kind[s] = K_DEC;
        lit[s] = -1;
        int n = v.count(path);
        if (n > 1) {
            throw QueryErrors.run(XmlErrorCode.QUERY_CARDINALITY, "arithmetic over " + p.paths[path] + " with " + n + " values", where);
        }
        if (!v.complete(path)) {
            iv[s] = D_UNKNOWN;
            return;
        }
        if (n == 0) {
            iv[s] = D_MISSING;
            return;
        }
        int f = v.flags(path, 0);
        if ((f & NIL) != 0) {
            iv[s] = D_MISSING;
            return;
        }
        if ((f & COMPLEX) != 0) {
            mismatch("element with element children used as a number (" + p.paths[path] + ")");
            iv[s] = D_MISSING;
            return;
        }
        if (fastDecimals && DecimalText.parseUnscaled(v.array(path, 0), v.offset(path, 0), v.length(path, 0), fu, fs, s)) {
            iv[s] = D_VALUE; // B1: no String / BigDecimal for a simple lexical
            fast[s] = true;
            return;
        }
        BigDecimal d = DecimalText.parse(v.array(path, 0), v.offset(path, 0), v.length(path, 0));
        if (d == null) {
            mismatch("value of " + p.paths[path] + " is not a decimal");
            iv[s] = D_MISSING;
            return;
        }
        iv[s] = D_VALUE;
        dv[s] = d;
        fast[s] = false;
    }

    private void arith(Values v, int l, int r, int o) {
        toDecimal(v, l);
        toDecimal(v, r);
        int a = iv[l];
        int b = iv[r];
        if (a == D_MISSING || b == D_MISSING) {
            iv[l] = D_MISSING;
        } else if (a == D_UNKNOWN || b == D_UNKNOWN) {
            iv[l] = D_UNKNOWN;
        } else {
            if (fast[l] && fast[r] && fastArith(l, r, o)) {
                kind[l] = K_DEC;
                lit[l] = -1;
                return;
            }
            BigDecimal x = dec(l);
            BigDecimal y = dec(r);
            preCheck(x, y, o);
            BigDecimal z = switch (o) {
                case Program.ADD -> x.add(y, MathContext.UNLIMITED);
                case Program.SUB -> x.subtract(y, MathContext.UNLIMITED);
                default -> x.multiply(y, MathContext.UNLIMITED);
            };
            checkDigits(z);
            dv[l] = z;
            fast[l] = false;
            iv[l] = D_VALUE;
        }
        kind[l] = K_DEC;
        lit[l] = -1;
    }

    private void length(Values v, int s) {
        if (kind[s] == K_STR) {
            dv[s] = BigDecimal.valueOf(codePoints(sv[s], 0, sv[s].length));
            fast[s] = false;
            kind[s] = K_DEC;
            iv[s] = D_VALUE;
            lit[s] = -1;
            return;
        }
        int path = iv[s];
        kind[s] = K_DEC;
        lit[s] = -1;
        int n = v.count(path);
        if (n > 1) {
            throw QueryErrors.run(XmlErrorCode.QUERY_CARDINALITY, "length() over " + p.paths[path] + " with " + n + " values", where);
        }
        if (!v.complete(path)) {
            iv[s] = D_UNKNOWN;
        } else if (n == 0 || (v.flags(path, 0) & NIL) != 0) {
            iv[s] = D_MISSING;
        } else if ((v.flags(path, 0) & COMPLEX) != 0) {
            mismatch("length() of an element with element children (" + p.paths[path] + ")");
            iv[s] = D_MISSING;
        } else {
            iv[s] = D_VALUE;
            dv[s] = BigDecimal.valueOf(codePoints(v.array(path, 0), v.offset(path, 0), v.length(path, 0)));
            fast[s] = false;
        }
    }

    static int codePoints(byte[] b, int off, int len) {
        int n = 0;
        for (int i = off; i < off + len; i++) {
            if ((b[i] & 0xC0) != 0x80) {
                n++;
            }
        }
        return n;
    }

    private int stringOp(Values v, int l, int r, int o) {
        byte[] nb;
        int no;
        int nl;
        if (kind[r] == K_STR) {
            nb = sv[r];
            no = 0;
            nl = nb.length;
        } else {
            int path = iv[r];
            int n = v.count(path);
            if (n > 1) {
                throw QueryErrors.run(XmlErrorCode.QUERY_CARDINALITY, "second argument " + p.paths[path] + " has " + n + " values", where);
            }
            if (!v.complete(path)) {
                return UNKNOWN;
            }
            if (n == 0 || (v.flags(path, 0) & NIL) != 0) {
                return FALSE;
            }
            if ((v.flags(path, 0) & COMPLEX) != 0) {
                mismatch("element with element children used as a string (" + p.paths[path] + ")");
                return FALSE;
            }
            nb = v.array(path, 0);
            no = v.offset(path, 0);
            nl = v.length(path, 0);
        }
        if (kind[l] == K_STR) {
            return test(sv[l], 0, sv[l].length, nb, no, nl, o) ? TRUE : FALSE;
        }
        int path = iv[l];
        boolean hit = false;
        for (int i = 0, n = v.count(path); i < n; i++) {
            int f = v.flags(path, i);
            if ((f & NIL) != 0) {
                continue;
            }
            if ((f & COMPLEX) != 0) {
                mismatch("element with element children used as a string (" + p.paths[path] + ")");
                continue;
            }
            if (test(v.array(path, i), v.offset(path, i), v.length(path, i), nb, no, nl, o)) {
                if (!fullScan()) {
                    return TRUE;
                }
                hit = true;
            }
        }
        return hit ? TRUE : v.complete(path) ? FALSE : UNKNOWN;
    }

    private static boolean test(byte[] h, int ho, int hl, byte[] n, int no, int nl, int o) {
        if (nl > hl) {
            return false;
        }
        if (o == Program.STARTS) {
            return java.util.Arrays.equals(h, ho, ho + nl, n, no, no + nl);
        }
        if (o == Program.ENDS) {
            return java.util.Arrays.equals(h, ho + hl - nl, ho + hl, n, no, no + nl);
        }
        // contains: naive search bounded by the value length (maxTextLength); UTF-8 is self-synchronizing
        outer:
        for (int i = 0; i <= hl - nl; i++) {
            for (int j = 0; j < nl; j++) {
                if (h[ho + i + j] != n[no + j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
