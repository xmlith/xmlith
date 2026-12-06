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

/**
 * Compiled native schema components. Fields are assigned once by {@link NativeCompiler} (recursive types
 * need shells registered before their content is compiled) and never modified after compilation.
 */
final class Model {
    private Model() {
    }

    /** A value constraint (default or fixed): normalized literal and its value-space form. */
    static final class Value {
        final boolean fixed;
        final byte[] norm;
        final Dec dec;
        final double dbl;
        final int bool;
        final String text;

        Value(boolean fixed, byte[] norm, Dec dec, double dbl, int bool, String text) {
            this.fixed = fixed;
            this.norm = norm;
            this.dec = dec;
            this.dbl = dbl;
            this.bool = bool;
            this.text = text;
        }
    }

    static final class ElementDecl {
        String ns;
        String local;
        boolean global;
        SimpleType simple;
        ComplexType complex;
        boolean nillable;
        Value value;
        /** Named type QName for xsi:type identity, or null for anonymous types. */
        String typeNs;
        String typeLocal;

        /** Simple value type: the simple type, or the complex type's simple content type; null otherwise. */
        SimpleType valueType() {
            return simple != null ? simple : complex != null ? complex.simple : null;
        }

        String display() {
            return "{" + ns + "}" + local;
        }
    }

    static final class AttrUse {
        String ns;
        String local;
        SimpleType type;
        boolean required;
        Value value;
    }

    static final class ComplexType {
        static final int EMPTY = 0;
        static final int SIMPLE = 1;
        static final int ELEMENT = 2;
        static final int MIXED = 3;

        String ns;
        String name;
        int kind;
        SimpleType simple;
        AttrUse[] attrs = new AttrUse[0];
        int required;
        ContentModel model;
        boolean complete;

        String display() {
            return name != null ? "{" + ns + "}" + name : "anonymous complexType";
        }
    }

    /**
     * Compiled content model: a strongly deterministic counter automaton (state 0 = start, state p = after the
     * element particle at position p), or an {@code xs:all} bitset model.
     */
    static final class ContentModel {
        int counters;
        long[] cmin;
        long[] cmax;
        String[][] tLocal;
        String[][] tNs;
        int[][] tTarget;
        int[][] tAction;
        ElementDecl[] posDecl;
        int[][] aExit;
        int[] aIter;
        int[][] aEnter;
        boolean[] fin;
        int[][] finExit;
        boolean all;
        String[] allLocal;
        String[] allNs;
        ElementDecl[] allDecl;
        long allRequired;
        boolean allEmptiable;

        int transitions() {
            int n = 0;
            if (tTarget != null) {
                for (int[] t : tTarget) {
                    n += t.length;
                }
            }
            return n;
        }
    }
}
