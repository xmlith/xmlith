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
package io.github.xmlith.project;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Typed record filter (Expr subset): comparisons of a single-valued field with a constant,
 * {@code exists}, {@code isNull}, AND/OR/NOT. Missing values make comparisons false; {@code isNull}
 * is true only for nil; {@code exists} checks presence. No scripts, reflection or regular expressions.
 *
 * <p>STRING comparisons order values by Unicode scalar value (code point), lexicographically, which is the unsigned
 * byte order of their UTF-8 encodings; no normalization, case folding or collation is applied (this differs from
 * {@link String#compareTo} for supplementary characters versus U+E000...U+FFFF). A STRING constant must be
 * well-formed UTF-16: an unpaired surrogate is rejected when the plan is compiled, never replaced.
 */
public sealed interface Filter {
    enum Op { EQ, NE, LT, LE, GT, GE }

    record Compare(String field, Op op, Object value) implements Filter {
        public Compare {
            Objects.requireNonNull(field);
            Objects.requireNonNull(op);
            Objects.requireNonNull(value, "constant");
        }
    }

    record Exists(String field) implements Filter {
        public Exists {
            Objects.requireNonNull(field);
        }
    }

    record IsNull(String field) implements Filter {
        public IsNull {
            Objects.requireNonNull(field);
        }
    }

    /** Conjunction; the list is copied (immutable; null elements rejected). */
    record And(List<Filter> all) implements Filter {
        public And {
            all = List.copyOf(all);
        }
    }

    /** Disjunction; the list is copied (immutable; null elements rejected). */
    record Or(List<Filter> any) implements Filter {
        public Or {
            any = List.copyOf(any);
        }
    }

    record Not(Filter f) implements Filter {
        public Not {
            Objects.requireNonNull(f);
        }
    }

    static Filter eq(String f, Object v) {
        return new Compare(f, Op.EQ, v);
    }

    static Filter ne(String f, Object v) {
        return new Compare(f, Op.NE, v);
    }

    static Filter lt(String f, Object v) {
        return new Compare(f, Op.LT, v);
    }

    static Filter le(String f, Object v) {
        return new Compare(f, Op.LE, v);
    }

    static Filter gt(String f, Object v) {
        return new Compare(f, Op.GT, v);
    }

    static Filter ge(String f, Object v) {
        return new Compare(f, Op.GE, v);
    }

    static Filter exists(String f) {
        return new Exists(f);
    }

    static Filter isNull(String f) {
        return new IsNull(f);
    }

    static Filter and(Filter... f) {
        return new And(List.of(f));
    }

    static Filter or(Filter... f) {
        return new Or(List.of(f));
    }

    static Filter not(Filter f) {
        return new Not(Objects.requireNonNull(f));
    }

    /** Decimal constant helper. */
    static BigDecimal dec(String s) {
        return new BigDecimal(s);
    }
}
