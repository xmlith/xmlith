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

/**
 * Compiled simple type: primitive, lexical class, whitespace rule and merged facets. Immutable.
 * Decimal-family bounds and enumerations are canonical {@link Dec} values; string-family enumerations are the
 * whitespace-normalized UTF-8 literals; float/double use IEEE values.
 */
public final class SimpleType {
    public enum Prim { STRING, BOOLEAN, DECIMAL, FLOAT, DOUBLE, DATE, DATETIME, TIME, ANY }

    /** Extra lexical constraint of a built-in derivation. */
    public enum Lex { NONE, LANGUAGE, NAME, NCNAME, NMTOKEN, INTEGER }

    public static final int PRESERVE = 0;
    public static final int REPLACE = 1;
    public static final int COLLAPSE = 2;

    final String ns;
    final String name;
    final SimpleType base;
    final Prim prim;
    final Lex lex;
    final int ws;
    final long length;
    final long minLength;
    final long maxLength;
    final long totalDigits;
    final long fractionDigits;
    final boolean fractionFixed;
    final Dec min;
    final boolean minInclusive;
    final Dec max;
    final boolean maxInclusive;
    final double dmin;
    final boolean hasDmin;
    final boolean dminInclusive;
    final double dmax;
    final boolean hasDmax;
    final boolean dmaxInclusive;
    final byte[][] enumBytes;
    final Dec[] enumDec;
    final double[] enumDbl;
    /** ID/IDREF/ENTITY/NOTATION family: document-wide semantics. */
    final boolean global;
    /** Name of the nearest built-in ancestor (constraint ids, describe). */
    final String builtin;

    SimpleType(Builder b) {
        this.ns = b.ns;
        this.name = b.name;
        this.base = b.base;
        this.prim = b.prim;
        this.lex = b.lex;
        this.ws = b.ws;
        this.length = b.length;
        this.minLength = b.minLength;
        this.maxLength = b.maxLength;
        this.totalDigits = b.totalDigits;
        this.fractionDigits = b.fractionDigits;
        this.fractionFixed = b.fractionFixed;
        this.min = b.min;
        this.minInclusive = b.minInclusive;
        this.max = b.max;
        this.maxInclusive = b.maxInclusive;
        this.dmin = b.dmin;
        this.hasDmin = b.hasDmin;
        this.dminInclusive = b.dminInclusive;
        this.dmax = b.dmax;
        this.hasDmax = b.hasDmax;
        this.dmaxInclusive = b.dmaxInclusive;
        this.enumBytes = b.enumBytes;
        this.enumDec = b.enumDec;
        this.enumDbl = b.enumDbl;
        this.global = b.global;
        this.builtin = b.builtin;
    }

    public boolean hasEnumeration() {
        return enumBytes != null || enumDec != null || enumDbl != null;
    }

    boolean hasLengthFacet() {
        return length >= 0 || minLength >= 0 || maxLength >= 0;
    }

    boolean isNumeric() {
        return prim == Prim.DECIMAL || prim == Prim.FLOAT || prim == Prim.DOUBLE;
    }

    /** Display name: {ns}local for named types, "anonymous restriction of X" otherwise. */
    public String display() {
        return name != null ? "{" + ns + "}" + name : "anonymous(" + builtin + ")";
    }

    /** Canonical facet description (deterministic). */
    String describe() {
        StringBuilder s = new StringBuilder(display()).append(" prim=").append(prim);
        if (lex != Lex.NONE) {
            s.append(" lex=").append(lex);
        }
        s.append(" ws=").append(ws == 0 ? "preserve" : ws == 1 ? "replace" : "collapse");
        if (length >= 0) {
            s.append(" length=").append(length);
        }
        if (minLength >= 0) {
            s.append(" minLength=").append(minLength);
        }
        if (maxLength >= 0) {
            s.append(" maxLength=").append(maxLength);
        }
        if (totalDigits >= 0) {
            s.append(" totalDigits=").append(totalDigits);
        }
        if (fractionDigits >= 0) {
            s.append(" fractionDigits=").append(fractionDigits);
        }
        if (min != null) {
            s.append(minInclusive ? " minInclusive=" : " minExclusive=").append(min);
        }
        if (max != null) {
            s.append(maxInclusive ? " maxInclusive=" : " maxExclusive=").append(max);
        }
        if (hasDmin) {
            s.append(dminInclusive ? " minInclusive=" : " minExclusive=").append(dmin);
        }
        if (hasDmax) {
            s.append(dmaxInclusive ? " maxInclusive=" : " maxExclusive=").append(dmax);
        }
        if (enumBytes != null) {
            s.append(" enumeration=").append(enumBytes.length);
        }
        if (enumDec != null) {
            s.append(" enumeration=").append(Arrays.toString(enumDec));
        }
        if (enumDbl != null) {
            s.append(" enumeration=").append(Arrays.toString(enumDbl));
        }
        return s.toString();
    }

    static Builder builder(SimpleType base) {
        return new Builder(base);
    }

    /** Mutable construction state; starts as a copy of the base's facets. */
    static final class Builder {
        String ns;
        String name;
        SimpleType base;
        Prim prim;
        Lex lex = Lex.NONE;
        int ws = PRESERVE;
        long length = -1;
        long minLength = -1;
        long maxLength = -1;
        long totalDigits = -1;
        long fractionDigits = -1;
        boolean fractionFixed;
        Dec min;
        boolean minInclusive;
        Dec max;
        boolean maxInclusive;
        double dmin;
        boolean hasDmin;
        boolean dminInclusive;
        double dmax;
        boolean hasDmax;
        boolean dmaxInclusive;
        byte[][] enumBytes;
        Dec[] enumDec;
        double[] enumDbl;
        boolean global;
        String builtin;

        Builder(SimpleType b) {
            if (b != null) {
                base = b;
                prim = b.prim;
                lex = b.lex;
                ws = b.ws;
                length = b.length;
                minLength = b.minLength;
                maxLength = b.maxLength;
                totalDigits = b.totalDigits;
                fractionDigits = b.fractionDigits;
                fractionFixed = b.fractionFixed;
                min = b.min;
                minInclusive = b.minInclusive;
                max = b.max;
                maxInclusive = b.maxInclusive;
                dmin = b.dmin;
                hasDmin = b.hasDmin;
                dminInclusive = b.dminInclusive;
                dmax = b.dmax;
                hasDmax = b.hasDmax;
                dmaxInclusive = b.dmaxInclusive;
                global = b.global;
                builtin = b.builtin;
                // enumerations are not inherited as a set to merge: a derived enumeration replaces (and must be a subset,
                // which value validation against the base enforces); without one, the base's applies
                enumBytes = b.enumBytes;
                enumDec = b.enumDec;
                enumDbl = b.enumDbl;
            }
        }

        SimpleType build() {
            return new SimpleType(this);
        }
    }
}
