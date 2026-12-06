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

/**
 * A compiled absolute PathExpr v2 query path: element steps, each with an axis (child or descendant), a
 * name test and an optional predicate program (all predicates of the step combined with {@code and}), and an
 * optional terminal (attribute or {@code text()}).
 */
public final class PathSpec {
    /** One element step. */
    public static final class Step {
        public final boolean descendant;
        public final NameTest test;
        /** Combined predicate, or null. */
        public final Program predicate;

        public Step(boolean descendant, NameTest test, Program predicate) {
            this.descendant = descendant;
            this.test = test;
            this.predicate = predicate;
        }
    }

    public static final int TERM_ELEMENT = 0;
    public static final int TERM_ATTRIBUTE = 1;
    public static final int TERM_TEXT = 2;

    public final Step[] steps;
    public final int terminal;
    public final NameTest terminalAttr;
    public final String canonical;

    public PathSpec(Step[] steps, int terminal, NameTest terminalAttr, String canonical) {
        this.steps = steps;
        this.terminal = terminal;
        this.terminalAttr = terminalAttr;
        this.canonical = canonical;
    }

    /** Index of the first step with a predicate, or -1. */
    public int firstPredicated() {
        for (int i = 0; i < steps.length; i++) {
            if (steps[i].predicate != null) {
                return i;
            }
        }
        return -1;
    }

    public boolean anyDescendant() {
        for (Step s : steps) {
            if (s.descendant) {
                return true;
            }
        }
        return false;
    }
}
