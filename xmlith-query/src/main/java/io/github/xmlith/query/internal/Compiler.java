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
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.query.QueryLimits;
import io.github.xmlith.query.QueryOptions;
import io.github.xmlith.query.Variables;
import io.github.xmlith.query.internal.Lexer.K;
import io.github.xmlith.query.internal.Lexer.Tok;

/**
 * PathExpr v2 / Expr compiler. Expressions are parsed with an iterative shunting-yard algorithm
 * into a typed postfix {@link Program}; nesting is bounded by {@link QueryLimits#maxAstDepth()} and the program size
 * by {@link QueryLimits#maxAstNodes()}. Static type rules: a comparison with a DECIMAL operand is
 * numeric, otherwise string; booleans compare only with booleans; {@code and}/{@code or}/{@code not} need booleans; a
 * bare path is never a boolean (use {@code exists}).
 */
public final class Compiler {
    private final String text;
    private final Namespaces ns;
    private final QueryLimits lim;
    private final Variables vars;
    private final List<Tok> t;
    private int i;
    private int totalNodes;
    private final StringBuilder canon = new StringBuilder();

    private Compiler(String text, Namespaces ns, QueryOptions o) {
        this.text = Objects.requireNonNull(text, "expression");
        this.ns = Objects.requireNonNull(ns, "namespaces");
        this.lim = o.limits();
        this.vars = o.variables();
        long bytes = text.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > lim.maxExpressionBytes()) {
            throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, 0, "expression is " + bytes + " UTF-8 bytes; the limit is "
                    + lim.maxExpressionBytes(), lim.maxExpressionBytes());
        }
        this.t = Lexer.lex(text, lim.maxLiteralBytes());
    }

    /** Compiles an absolute query path. */
    public static PathSpec query(String text, Namespaces ns, QueryOptions o) {
        return new Compiler(text, ns, o).path();
    }

    /** Compiles a standalone expression evaluated in the context of one element (transform filters and derivations). */
    public static Program expression(String text, Namespaces ns, QueryOptions o) {
        Compiler c = new Compiler(text, ns, o);
        Builder b = c.new Builder();
        int type = c.expressionInto(b, K.END);
        c.expect(K.END, "end of expression");
        Program p = b.build();
        p.resultType = type;
        return p;
    }

    /** Compiles a relative value path (transform field paths). */
    public static VPath valuePath(String text, Namespaces ns, QueryOptions o) {
        Compiler c = new Compiler(text, ns, o);
        if (c.peek().k() == K.END) {
            throw c.err(XmlErrorCode.QUERY_INVALID, "empty value path");
        }
        VPath v = c.valuePathTokens();
        c.expect(K.END, "end of value path");
        return v;
    }


    private Tok peek() {
        return t.get(i);
    }

    private Tok peek(int ahead) {
        return t.get(Math.min(i + ahead, t.size() - 1));
    }

    private Tok next() {
        return t.get(i++);
    }

    private void expect(K k, String what) {
        if (peek().k() != k) {
            throw err(XmlErrorCode.QUERY_INVALID, "expected " + what + ", found '" + peek().text() + "'");
        }
        i++;
    }

    private io.github.xmlith.XmlException err(XmlErrorCode code, String msg) {
        return QueryErrors.at(code, text, peek().pos(), msg);
    }

    private io.github.xmlith.XmlException errAt(XmlErrorCode code, Tok at, String msg) {
        return QueryErrors.at(code, text, at.pos(), msg);
    }


    private NameTest element(Tok tok) {
        if (tok.k() == K.STAR) {
            return new NameTest(null, null);
        }
        return qname(tok, false);
    }

    private NameTest qname(Tok tok, boolean attribute) {
        String q = tok.text();
        int c = q.indexOf(':');
        if (c < 0) {
            return new NameTest("", q);
        }
        String prefix = q.substring(0, c);
        String local = q.substring(c + 1);
        String uri = ns.uriFor(prefix);
        if (uri == null) {
            throw errAt(XmlErrorCode.QUERY_INVALID, tok, "unbound prefix '" + prefix + "' (bind it in Namespaces)");
        }
        if (local.equals("*")) {
            if (attribute) {
                throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, tok, "attribute wildcards are not part of PathExpr v2");
            }
            return new NameTest(uri, null);
        }
        return new NameTest(uri, local);
    }


    private PathSpec path() {
        Tok first = peek();
        if (first.k() != K.SLASH && first.k() != K.DSLASH) {
            throw err(XmlErrorCode.QUERY_INVALID, "a query path must be absolute: start with '/' or '//'");
        }
        List<PathSpec.Step> steps = new ArrayList<>();
        int terminal = PathSpec.TERM_ELEMENT;
        NameTest attr = null;
        while (true) {
            Tok axis = next();
            boolean desc = axis.k() == K.DSLASH;
            Tok s = peek();
            if (s.k() == K.AT) {
                if (steps.isEmpty() || desc) {
                    throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, s, desc ? "descendant attribute selection '//@' is not part of PathExpr v2"
                            : "an attribute needs an element step first");
                }
                next();
                Tok a = peek();
                if (a.k() != K.NAME) {
                    throw err(a.k() == K.STAR ? XmlErrorCode.QUERY_UNSUPPORTED : XmlErrorCode.QUERY_INVALID,
                            a.k() == K.STAR ? "attribute wildcards are not part of PathExpr v2" : "expected an attribute name");
                }
                next();
                attr = qname(a, true);
                terminal = PathSpec.TERM_ATTRIBUTE;
                canon.append("/@").append(attr);
                break;
            }
            if (s.k() == K.NAME && s.text().equals("text") && peek(1).k() == K.LPAREN) {
                if (steps.isEmpty() || desc) {
                    throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, s, desc ? "descendant 'text()' is not part of PathExpr v2"
                            : "text() needs an element step first");
                }
                next();
                next();
                expect(K.RPAREN, "')'");
                terminal = PathSpec.TERM_TEXT;
                canon.append("/text()");
                break;
            }
            if (s.k() == K.DOT) {
                throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, s, "'.' steps are not part of PathExpr v2 query paths");
            }
            if (s.k() == K.NAME && peek(1).k() == K.LPAREN) {
                throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, s, "function '" + s.text() + "()' in a path step is not part of PathExpr v2");
            }
            if (s.k() != K.NAME && s.k() != K.STAR) {
                throw err(XmlErrorCode.QUERY_INVALID, "expected an element name or '*'");
            }
            next();
            if (steps.size() == lim.maxSteps()) {
                throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, s.pos(), "more than " + lim.maxSteps() + " steps", lim.maxSteps());
            }
            NameTest test = element(s);
            canon.append(desc ? "//" : "/").append(test);
            Program pred = null;
            if (peek().k() == K.LBRACK) {
                Builder b = new Builder();
                int count = 0;
                while (peek().k() == K.LBRACK) {
                    Tok open = next();
                    canon.append('[');
                    int type = expressionInto(b, K.RBRACK);
                    expect(K.RBRACK, "']'");
                    canon.append(']');
                    b.requireBoolean(open, type);
                    if (++count > 1) {
                        b.binary(Program.AND, 0, open);
                    }
                }
                pred = b.build();
            }
            steps.add(new PathSpec.Step(desc, test, pred));
            K k = peek().k();
            if (k == K.END) {
                break;
            }
            if (k != K.SLASH && k != K.DSLASH) {
                if (k == K.LPAREN || k == K.CMP || k == K.PLUS) {
                    throw err(XmlErrorCode.QUERY_UNSUPPORTED, "a query is a path; expressions are allowed only inside predicates");
                }
                throw err(XmlErrorCode.QUERY_INVALID, "unexpected '" + peek().text() + "' after a step");
            }
        }
        expect(K.END, "end of query");
        return new PathSpec(steps.toArray(new PathSpec.Step[0]), terminal, attr, canon.toString());
    }


    private Program expr(K terminator) {
        Builder b = new Builder();
        expressionInto(b, terminator);
        return b.build();
    }

    private static final int PAREN = 0;
    private static final int FUNC = 1;
    private static final int BINOP = 2;

    private record OpEntry(int kind, int code, int prec, String name, Tok tok, int[] argc) {
    }

    /** Parses one expression up to {@code terminator} (not consumed) into {@code b}; returns its static type. */
    private int expressionInto(Builder b, K terminator) {
        int typesBefore = b.types.size();
        List<OpEntry> ops = new ArrayList<>();
        boolean operand = true;
        int nest = 0;
        while (true) {
            Tok tok = peek();
            if (operand) {
                switch (tok.k()) {
                    case LPAREN -> {
                        next();
                        canon.append('(');
                        ops.add(new OpEntry(PAREN, 0, 0, "(", tok, null));
                        if (++nest > lim.maxAstDepth()) {
                            throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, tok.pos(), "expression nesting deeper than "
                                    + lim.maxAstDepth(), lim.maxAstDepth());
                        }
                    }
                    case STRING -> {
                        next();
                        b.string(tok.text());
                        canon.append(quote(tok.text()));
                        operand = false;
                    }
                    case NUMBER -> {
                        next();
                        b.decimal(tok, tok.text());
                        canon.append(tok.text());
                        operand = false;
                    }
                    case MINUS -> {
                        if (peek(1).k() != K.NUMBER) {
                            throw err(XmlErrorCode.QUERY_UNSUPPORTED, "unary minus is only allowed directly before a number literal");
                        }
                        next();
                        Tok num = next();
                        b.decimal(num, "-" + num.text());
                        canon.append('-').append(num.text());
                        operand = false;
                    }
                    case VAR -> {
                        next();
                        Variables.Type vt = vars.type(tok.text());
                        if (vt == null) {
                            throw errAt(XmlErrorCode.QUERY_INVALID, tok, "undeclared variable $" + tok.text() + " (declare it in Variables)");
                        }
                        b.variable(tok.text(), vt);
                        canon.append('$').append(tok.text());
                        operand = false;
                    }
                    case NAME -> {
                        if (peek(1).k() == K.LPAREN && !tok.text().equals("text")) {
                            function(b, ops, tok);
                            if (tok.text().equals("exists") || tok.text().equals("isNull")) {
                                operand = false;
                            } else {
                                if (++nest > lim.maxAstDepth()) {
                                    throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, tok.pos(), "expression nesting deeper than "
                                            + lim.maxAstDepth(), lim.maxAstDepth());
                                }
                            }
                        } else {
                            VPath p = valuePathTokens();
                            b.path(p);
                            canon.append(p);
                            operand = false;
                        }
                    }
                    case DOT, AT, STAR -> {
                        VPath p = valuePathTokens();
                        b.path(p);
                        canon.append(p);
                        operand = false;
                    }
                    case SLASH, DSLASH -> throw err(XmlErrorCode.QUERY_UNSUPPORTED,
                            "absolute paths and '//' are not allowed inside predicates (relative child paths only)");
                    default -> throw err(XmlErrorCode.QUERY_INVALID, "expected an operand, found '" + tok.text() + "'");
                }
            } else {
                K k = tok.k();
                if (k == terminator && nestOpen(ops) == 0) {
                    break;
                }
                switch (k) {
                    case CMP -> {
                        next();
                        int code = switch (tok.text()) {
                            case "=" -> Program.EQ;
                            case "!=" -> Program.NE;
                            case "<" -> Program.LT;
                            case "<=" -> Program.LE;
                            case ">" -> Program.GT;
                            default -> Program.GE;
                        };
                        pushBinary(b, ops, new OpEntry(BINOP, Program.CMP, 3, tok.text(), tok, new int[] {code}));
                        canon.append(' ').append(tok.text()).append(' ');
                        operand = true;
                    }
                    case PLUS, MINUS -> {
                        next();
                        pushBinary(b, ops, new OpEntry(BINOP, k == K.PLUS ? Program.ADD : Program.SUB, 4, tok.text(), tok, null));
                        canon.append(' ').append(tok.text()).append(' ');
                        operand = true;
                    }
                    case STAR -> {
                        next();
                        pushBinary(b, ops, new OpEntry(BINOP, Program.MUL, 5, "*", tok, null));
                        canon.append(" * ");
                        operand = true;
                    }
                    case NAME -> {
                        String w = tok.text();
                        if (w.equals("and") || w.equals("or")) {
                            next();
                            pushBinary(b, ops, new OpEntry(BINOP, w.equals("and") ? Program.AND : Program.OR, w.equals("and") ? 2 : 1, w,
                                    tok, null));
                            canon.append(' ').append(w).append(' ');
                            operand = true;
                        } else if (w.equals("div") || w.equals("mod") || w.equals("idiv")) {
                            throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, tok, "operator '" + w
                                    + "' is not part of PathExpr v2 (use divide(a, b, scale, mode))");
                        } else {
                            throw errAt(XmlErrorCode.QUERY_INVALID, tok, "expected an operator, found '" + w + "'");
                        }
                    }
                    case COMMA -> {
                        next();
                        OpEntry f = popToFunction(b, ops, tok);
                        f.argc()[0]++;
                        canon.append(", ");
                        if (roundTail(b, ops, f)) {
                            nest--;
                            operand = false;
                        } else {
                            operand = true;
                        }
                    }
                    case RPAREN -> {
                        next();
                        canon.append(')');
                        while (!ops.isEmpty() && ops.get(ops.size() - 1).kind() == BINOP) {
                            emitBinary(b, ops.remove(ops.size() - 1));
                        }
                        if (ops.isEmpty()) {
                            throw errAt(XmlErrorCode.QUERY_INVALID, tok, "unbalanced ')'");
                        }
                        OpEntry top = ops.remove(ops.size() - 1);
                        nest--;
                        if (top.kind() == FUNC) {
                            top.argc()[0]++;
                            finishFunction(b, top);
                        }
                        operand = false;
                    }
                    case LBRACK -> throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, tok, "predicates inside predicates are not part of PathExpr v2");
                    case RBRACK, END -> throw errAt(XmlErrorCode.QUERY_INVALID, tok, nestOpen(ops) > 0 ? "unbalanced '('" : "unexpected end");
                    default -> throw errAt(XmlErrorCode.QUERY_INVALID, tok, "expected an operator, found '" + tok.text() + "'");
                }
            }
        }
        if (operand) {
            throw err(XmlErrorCode.QUERY_INVALID, "expected an operand");
        }
        while (!ops.isEmpty()) {
            OpEntry e = ops.remove(ops.size() - 1);
            if (e.kind() != BINOP) {
                throw errAt(XmlErrorCode.QUERY_INVALID, e.tok(), "unbalanced '('");
            }
            emitBinary(b, e);
        }
        if (b.types.size() != typesBefore + 1) {
            throw err(XmlErrorCode.QUERY_INVALID, "malformed expression");
        }
        return b.types.get(b.types.size() - 1);
    }

    private static int nestOpen(List<OpEntry> ops) {
        int n = 0;
        for (OpEntry e : ops) {
            if (e.kind() != BINOP) {
                n++;
            }
        }
        return n;
    }

    private void pushBinary(Builder b, List<OpEntry> ops, OpEntry e) {
        while (!ops.isEmpty()) {
            OpEntry top = ops.get(ops.size() - 1);
            if (top.kind() != BINOP) {
                break;
            }
            if (top.code() == Program.CMP && e.code() == Program.CMP) {
                throw errAt(XmlErrorCode.QUERY_INVALID, e.tok(), "chained comparisons are not allowed; combine with 'and'");
            }
            if (top.prec() >= e.prec()) {
                emitBinary(b, ops.remove(ops.size() - 1));
            } else {
                break;
            }
        }
        ops.add(e);
    }

    private void emitBinary(Builder b, OpEntry e) {
        b.binary(e.code(), e.code() == Program.CMP ? e.argc()[0] : 0, e.tok());
    }

    private OpEntry popToFunction(Builder b, List<OpEntry> ops, Tok comma) {
        while (!ops.isEmpty() && ops.get(ops.size() - 1).kind() == BINOP) {
            emitBinary(b, ops.remove(ops.size() - 1));
        }
        if (ops.isEmpty() || ops.get(ops.size() - 1).kind() != FUNC) {
            throw errAt(XmlErrorCode.QUERY_INVALID, comma, "',' outside a function call");
        }
        return ops.get(ops.size() - 1);
    }

    private static final java.util.Set<String> FUNCTIONS = java.util.Set.of("not", "exists", "isNull", "startsWith", "endsWith",
            "contains", "length", "round", "divide");

    private void function(Builder b, List<OpEntry> ops, Tok name) {
        String f = name.text();
        if (!FUNCTIONS.contains(f)) {
            throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, name, "function '" + f + "()' is not part of PathExpr v2");
        }
        next();
        next(); // '('
        canon.append(f).append('(');
        if (f.equals("exists") || f.equals("isNull")) {
            Tok at = peek();
            if (at.k() != K.NAME && at.k() != K.AT && at.k() != K.DOT && at.k() != K.STAR) {
                throw err(XmlErrorCode.QUERY_INVALID, f + "() takes a relative value path");
            }
            VPath p = valuePathTokens();
            canon.append(p).append(')');
            expect(K.RPAREN, "')' after the value path of " + f + "()");
            b.pathTest(f.equals("exists") ? Program.EXISTS : Program.ISNULL, p, name);
            return;
        }
        ops.add(new OpEntry(FUNC, 0, 0, f, name, new int[] {0}));
    }

    /** After a comma: for round (1 arg) / divide (2 args) parse the trailing scale and rounding mode directly. */
    private boolean roundTail(Builder b, List<OpEntry> ops, OpEntry f) {
        int args = f.name().equals("round") ? 1 : f.name().equals("divide") ? 2 : -1;
        if (args < 0 || f.argc()[0] != args) {
            return false;
        }
        Tok scale = next();
        if (scale.k() != K.NUMBER || scale.text().indexOf('.') >= 0) {
            throw errAt(XmlErrorCode.QUERY_INVALID, scale, f.name() + "() needs an integer scale");
        }
        int sc;
        try {
            sc = Integer.parseInt(scale.text());
        } catch (NumberFormatException e) {
            throw errAt(XmlErrorCode.QUERY_INVALID, scale, "scale out of range");
        }
        if (sc > lim.maxDecimalDigits()) {
            throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, scale.pos(), "scale above " + lim.maxDecimalDigits(),
                    lim.maxDecimalDigits());
        }
        expect(K.COMMA, "',' before the rounding mode");
        Tok mode = next();
        RoundingMode rm;
        try {
            rm = mode.k() == K.NAME ? RoundingMode.valueOf(mode.text()) : null;
        } catch (IllegalArgumentException e) {
            rm = null;
        }
        if (rm == null) {
            throw errAt(XmlErrorCode.QUERY_INVALID, mode, "rounding mode must be one of HALF_UP, HALF_EVEN, DOWN, UP, FLOOR, CEILING, UNNECESSARY");
        }
        expect(K.RPAREN, "')'");
        canon.append(sc).append(", ").append(rm).append(')');
        ops.remove(ops.size() - 1);
        b.round(f.name().equals("round") ? Program.ROUND : Program.DIVIDE, sc, rm, f.tok());
        return true;
    }

    private void finishFunction(Builder b, OpEntry f) {
        int n = f.argc()[0];
        switch (f.name()) {
            case "not" -> {
                arity(f, n, 1);
                b.unary(Program.NOT, f.tok());
            }
            case "length" -> {
                arity(f, n, 1);
                b.unary(Program.LENGTH, f.tok());
            }
            case "startsWith", "endsWith", "contains" -> {
                arity(f, n, 2);
                b.binary(f.name().equals("startsWith") ? Program.STARTS : f.name().equals("endsWith") ? Program.ENDS : Program.CONTAINS,
                        0, f.tok());
            }
            case "round", "divide" -> throw errAt(XmlErrorCode.QUERY_INVALID, f.tok(), f.name()
                    + "() needs a scale and a rounding mode: " + (f.name().equals("round") ? "round(x, 2, HALF_EVEN)"
                            : "divide(a, b, 2, HALF_EVEN)"));
            default -> throw errAt(XmlErrorCode.QUERY_INVALID, f.tok(), "internal: unknown function");
        }
    }

    private void arity(OpEntry f, int n, int want) {
        if (n != want) {
            throw errAt(XmlErrorCode.QUERY_INVALID, f.tok(), f.name() + "() takes " + want + " argument" + (want == 1 ? "" : "s"));
        }
    }


    private VPath valuePathTokens() {
        Tok s = peek();
        if (s.k() == K.DOT) {
            next();
            if (peek().k() == K.SLASH || peek().k() == K.DSLASH) {
                throw err(XmlErrorCode.QUERY_UNSUPPORTED, "'./' paths are not part of PathExpr v2; write the relative path directly");
            }
            return new VPath(new NameTest[0], VPath.ELEMENT, null);
        }
        if (s.k() == K.AT) {
            next();
            Tok a = next();
            if (a.k() != K.NAME) {
                throw errAt(a.k() == K.STAR ? XmlErrorCode.QUERY_UNSUPPORTED : XmlErrorCode.QUERY_INVALID, a,
                        a.k() == K.STAR ? "attribute wildcards are not part of PathExpr v2" : "expected an attribute name");
            }
            return new VPath(new NameTest[0], VPath.ATTRIBUTE, qname(a, true));
        }
        if (s.k() == K.NAME && s.text().equals("text") && peek(1).k() == K.LPAREN) {
            next();
            next();
            expect(K.RPAREN, "')'");
            return new VPath(new NameTest[0], VPath.TEXT, null);
        }
        List<NameTest> steps = new ArrayList<>();
        while (true) {
            Tok n = peek();
            if (n.k() != K.NAME && n.k() != K.STAR) {
                throw err(XmlErrorCode.QUERY_INVALID, "expected an element name in a value path");
            }
            if (n.k() == K.NAME && peek(1).k() == K.LPAREN && !n.text().equals("text")) {
                throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, n, "function '" + n.text() + "()' in a value path");
            }
            next();
            if (steps.size() == lim.maxSteps()) {
                throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, n.pos(), "more than " + lim.maxSteps() + " steps", lim.maxSteps());
            }
            steps.add(element(n));
            if (peek().k() == K.DSLASH) {
                throw err(XmlErrorCode.QUERY_UNSUPPORTED, "'//' inside predicates and value paths is not part of PathExpr v2");
            }
            if (peek().k() != K.SLASH) {
                return new VPath(steps.toArray(new NameTest[0]), VPath.ELEMENT, null);
            }
            next();
            Tok after = peek();
            if (after.k() == K.AT) {
                next();
                Tok a = next();
                if (a.k() != K.NAME) {
                    throw errAt(XmlErrorCode.QUERY_INVALID, a, "expected an attribute name");
                }
                return new VPath(steps.toArray(new NameTest[0]), VPath.ATTRIBUTE, qname(a, true));
            }
            if (after.k() == K.NAME && after.text().equals("text") && peek(1).k() == K.LPAREN) {
                next();
                next();
                expect(K.RPAREN, "')'");
                return new VPath(steps.toArray(new NameTest[0]), VPath.TEXT, null);
            }
        }
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "''") + "'";
    }


    private final class Builder {
        final List<int[]> code = new ArrayList<>();
        final List<String> strings = new ArrayList<>();
        final List<BigDecimal> decimals = new ArrayList<>();
        final List<VPath> paths = new ArrayList<>();
        final List<String> varNames = new ArrayList<>();
        final List<Integer> varTypes = new ArrayList<>();
        final List<Integer> types = new ArrayList<>();
        final List<Integer> depths = new ArrayList<>();
        /** For each stack slot: the code index of its STR instruction when the operand is a string literal, else -1. */
        final List<Integer> strConst = new ArrayList<>();
        final int canonStart = canon.length();
        int maxStack;

        private void push(int type, int depth, int strIndex) {
            types.add(type);
            depths.add(depth);
            strConst.add(strIndex);
            if (depth > lim.maxAstDepth()) {
                throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, peek().pos(), "expression deeper than " + lim.maxAstDepth(),
                        lim.maxAstDepth());
            }
            maxStack = Math.max(maxStack, types.size());
        }

        private int[] pop() {
            int last = types.size() - 1;
            int[] r = {types.get(last), depths.get(last), strConst.get(last)};
            types.remove(last);
            depths.remove(last);
            strConst.remove(last);
            return r;
        }

        private void emit(int op, int a, int b) {
            if (++totalNodes > lim.maxAstNodes()) {
                throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, peek().pos(), "more than " + lim.maxAstNodes() + " expression nodes",
                        lim.maxAstNodes());
            }
            code.add(new int[] {op, a, b});
        }

        void string(String s) {
            int k = strings.indexOf(s);
            if (k < 0) {
                strings.add(s);
                k = strings.size() - 1;
            }
            emit(Program.STR, k, 0);
            push(Program.T_STR, 1, code.size() - 1);
        }

        void decimal(Tok at, String lit) {
            BigDecimal d = new BigDecimal(lit);
            if (d.precision() > lim.maxDecimalDigits()) {
                throw QueryErrors.limit(XmlErrorCode.QUERY_LIMIT, text, at.pos(), "decimal literal with more than " + lim.maxDecimalDigits()
                        + " digits", lim.maxDecimalDigits());
            }
            decimals.add(d);
            emit(Program.DEC, decimals.size() - 1, 0);
            push(Program.T_DEC, 1, -1);
        }

        void variable(String name, Variables.Type vt) {
            int k = varNames.indexOf(name);
            if (k < 0) {
                varNames.add(name);
                varTypes.add(vt == Variables.Type.STRING ? Program.T_STR : vt == Variables.Type.DECIMAL ? Program.T_DEC : Program.T_BOOL);
                k = varNames.size() - 1;
            }
            emit(Program.VAR, k, 0);
            push(varTypes.get(k), 1, -1);
        }

        void path(VPath p) {
            paths.add(p);
            emit(Program.PATH, paths.size() - 1, 0);
            push(Program.T_NODES, 1, -1);
        }

        void pathTest(int op, VPath p, Tok at) {
            paths.add(p);
            emit(op, paths.size() - 1, 0);
            push(Program.T_BOOL, 1, -1);
        }

        void unary(int op, Tok at) {
            int[] x = pop();
            if (op == Program.NOT && x[0] != Program.T_BOOL) {
                throw errAt(XmlErrorCode.QUERY_INVALID, at, x[0] == Program.T_NODES ? "not() needs a boolean; use not(exists(path))"
                        : "not() needs a boolean");
            }
            if (op == Program.LENGTH && x[0] != Program.T_STR && x[0] != Program.T_NODES) {
                throw errAt(XmlErrorCode.QUERY_INVALID, at, "length() needs a string or a value path");
            }
            emit(op, 0, 0);
            push(op == Program.NOT ? Program.T_BOOL : Program.T_DEC, x[1] + 1, -1);
        }

        void round(int op, int scale, RoundingMode rm, Tok at) {
            int argc = op == Program.ROUND ? 1 : 2;
            int depth = 0;
            for (int k = 0; k < argc; k++) {
                int[] x = pop();
                if (x[0] != Program.T_DEC && x[0] != Program.T_NODES) {
                    throw errAt(XmlErrorCode.QUERY_INVALID, at, (op == Program.ROUND ? "round" : "divide") + "() needs decimal operands");
                }
                depth = Math.max(depth, x[1]);
            }
            emit(op, scale, rm.ordinal());
            push(Program.T_DEC, depth + 1, -1);
        }

        void binary(int op, int arg, Tok at) {
            int[] r = pop();
            int[] l = pop();
            int depth = Math.max(l[1], r[1]) + 1;
            switch (op) {
                case Program.AND, Program.OR -> {
                    if (l[0] != Program.T_BOOL || r[0] != Program.T_BOOL) {
                        throw errAt(XmlErrorCode.QUERY_INVALID, at, "'" + (op == Program.AND ? "and" : "or")
                                + "' needs boolean operands (use exists(path) to test presence)");
                    }
                    emit(op, 0, 0);
                    push(Program.T_BOOL, depth, -1);
                }
                case Program.CMP -> {
                    int mode;
                    if (l[0] == Program.T_BOOL || r[0] == Program.T_BOOL) {
                        if (l[0] != r[0] || (arg != Program.EQ && arg != Program.NE)) {
                            throw errAt(XmlErrorCode.QUERY_INVALID, at, "booleans compare only with booleans, using = or !=");
                        }
                        mode = Program.BOOLEAN_MODE;
                    } else if (l[0] == Program.T_DEC || r[0] == Program.T_DEC) {
                        mode = Program.NUMERIC_MODE;
                        numericConstant(l, at);
                        numericConstant(r, at);
                    } else {
                        mode = Program.STRING_MODE;
                    }
                    emit(Program.CMP, arg, mode);
                    push(Program.T_BOOL, depth, -1);
                }
                case Program.ADD, Program.SUB, Program.MUL -> {
                    for (int[] x : new int[][] {l, r}) {
                        if (x[0] != Program.T_DEC && x[0] != Program.T_NODES) {
                            throw errAt(XmlErrorCode.QUERY_INVALID, at, "arithmetic needs decimal operands or value paths");
                        }
                    }
                    emit(op, 0, 0);
                    push(Program.T_DEC, depth, -1);
                }
                case Program.STARTS, Program.ENDS, Program.CONTAINS -> {
                    for (int[] x : new int[][] {l, r}) {
                        if (x[0] != Program.T_STR && x[0] != Program.T_NODES) {
                            throw errAt(XmlErrorCode.QUERY_INVALID, at, "string functions need strings or value paths");
                        }
                    }
                    emit(op, 0, 0);
                    push(Program.T_BOOL, depth, -1);
                }
                default -> throw errAt(XmlErrorCode.QUERY_INVALID, at, "internal: operator");
            }
        }

        /** A string literal compared numerically must be a decimal lexical form; it is converted at compile time. */
        private void numericConstant(int[] x, Tok at) {
            if (x[0] != Program.T_STR) {
                return;
            }
            if (x[2] < 0) {
                throw errAt(XmlErrorCode.QUERY_INVALID, at, "a string variable cannot be compared numerically");
            }
            int[] c = code.get(x[2]);
            String s = strings.get(c[1]);
            byte[] u = s.getBytes(StandardCharsets.UTF_8);
            BigDecimal d = DecimalText.parse(u, 0, u.length);
            if (d == null) {
                throw errAt(XmlErrorCode.QUERY_INVALID, at, "string literal " + quote(s) + " compared with a number is not a decimal");
            }
            decimals.add(d); // the literal's own instruction becomes a decimal constant
            c[0] = Program.DEC;
            c[1] = decimals.size() - 1;
        }

        void requireBoolean(Tok at, int type) {
            if (type == Program.T_BOOL) {
                return;
            }
            if (type == Program.T_NODES) {
                throw errAt(XmlErrorCode.QUERY_INVALID, at, "a value path is not a boolean predicate; use [exists(path)]");
            }
            if (type == Program.T_DEC) {
                throw errAt(XmlErrorCode.QUERY_UNSUPPORTED, at, "positional or numeric predicates are not part of PathExpr v2");
            }
            throw errAt(XmlErrorCode.QUERY_INVALID, at, "a predicate must be a boolean expression");
        }

        Program build() {
            int n = code.size();
            int[] op = new int[n];
            int[] a = new int[n];
            int[] b = new int[n];
            for (int k = 0; k < n; k++) {
                op[k] = code.get(k)[0];
                a[k] = code.get(k)[1];
                b[k] = code.get(k)[2];
            }
            byte[][] sb = new byte[strings.size()][];
            for (int k = 0; k < sb.length; k++) {
                sb[k] = strings.get(k).getBytes(StandardCharsets.UTF_8);
            }
            int[] vt = new int[varTypes.size()];
            for (int k = 0; k < vt.length; k++) {
                vt[k] = varTypes.get(k);
            }
            return new Program(op, a, b, sb, strings.toArray(new String[0]), decimals.toArray(new BigDecimal[0]),
                    paths.toArray(new VPath[0]), varNames.toArray(new String[0]), vt, Math.max(1, maxStack), canon.substring(canonStart));
        }
    }
}
