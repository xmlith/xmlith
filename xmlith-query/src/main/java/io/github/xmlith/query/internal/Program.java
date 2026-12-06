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

/**
 * A compiled typed expression in postfix form: evaluated with an explicit stack, never recursively.
 * Immutable after construction.
 */
public final class Program {
    // opcodes
    public static final int STR = 1;      // a = string constant
    public static final int DEC = 2;      // a = decimal constant
    public static final int VAR = 3;      // a = variable slot
    public static final int PATH = 4;     // a = value path
    public static final int CMP = 5;      // a = operator, b = mode
    public static final int AND = 6;
    public static final int OR = 7;
    public static final int NOT = 8;
    public static final int ADD = 9;
    public static final int SUB = 10;
    public static final int MUL = 11;
    public static final int ROUND = 12;   // a = scale, b = rounding mode ordinal
    public static final int DIVIDE = 13;  // a = scale, b = rounding mode ordinal
    public static final int EXISTS = 14;  // a = value path
    public static final int ISNULL = 15;  // a = value path
    public static final int STARTS = 16;
    public static final int ENDS = 17;
    public static final int CONTAINS = 18;
    public static final int LENGTH = 19;
    // comparison operators
    public static final int EQ = 0, NE = 1, LT = 2, LE = 3, GT = 4, GE = 5;
    public static final String[] OP_TEXT = {"=", "!=", "<", "<=", ">", ">="};
    // comparison modes
    public static final int STRING_MODE = 0, NUMERIC_MODE = 1, BOOLEAN_MODE = 2;
    // static types
    public static final int T_BOOL = 1, T_DEC = 2, T_STR = 3, T_NODES = 4;

    public final int[] op;
    public final int[] a;
    public final int[] b;
    public final byte[][] strings;
    public final String[] stringText;
    public final BigDecimal[] decimals;
    public final DecimalText.Lit[] decimalLits;
    public final VPath[] paths;
    /** Variable slots: names and static types (Variables.Type ordinal mapped to T_*). */
    public final String[] varNames;
    public final int[] varTypes;
    public final int maxStack;
    /** True when every value path is an attribute of the predicated element (evaluable at the start tag). */
    public final boolean attributeOnly;
    /** Canonical source form. */
    public final String canonical;
    /**
     * True when no operation can raise a run-time error (arithmetic, rounding, division, length, string functions):
     * only then may a predicate be decided before all its values are seen, so that streaming and indexed execution
     * raise exactly the same errors.
     */
    public final boolean earlySafe;
    /** Static result type (T_BOOL, T_DEC, T_STR, T_NODES); set by the compiler for standalone expressions. */
    public int resultType;

    Program(int[] op, int[] a, int[] b, byte[][] strings, String[] stringText, BigDecimal[] decimals, VPath[] paths,
            String[] varNames, int[] varTypes, int maxStack, String canonical) {
        this.op = op;
        this.a = a;
        this.b = b;
        this.strings = strings;
        this.stringText = stringText;
        this.decimals = decimals;
        this.decimalLits = new DecimalText.Lit[decimals.length];
        for (int i = 0; i < decimals.length; i++) {
            decimalLits[i] = DecimalText.Lit.of(decimals[i]);
        }
        this.paths = paths;
        this.varNames = varNames;
        this.varTypes = varTypes;
        this.maxStack = maxStack;
        boolean ao = true;
        for (VPath p : paths) {
            ao &= p.selfAttribute();
        }
        this.attributeOnly = ao;
        this.canonical = canonical;
        boolean safe = true;
        for (int o : op) {
            safe &= o != ADD && o != SUB && o != MUL && o != ROUND && o != DIVIDE && o != LENGTH && o != STARTS && o != ENDS
                    && o != CONTAINS;
        }
        this.earlySafe = safe;
    }

    public int length() {
        return op.length;
    }

    static RoundingMode mode(int ordinal) {
        return RoundingMode.values()[ordinal];
    }
}
