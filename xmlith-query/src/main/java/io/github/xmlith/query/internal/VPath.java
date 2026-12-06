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
 * A value path inside a predicate, relative to the predicated element (Grammar {@code value-path}): child
 * element steps followed by an optional terminal. Values: attribute value, element simple value, or text nodes.
 */
public final class VPath {
    /** Terminal kinds. */
    public static final int ELEMENT = 0;
    public static final int ATTRIBUTE = 1;
    public static final int TEXT = 2;

    public final NameTest[] steps;
    public final int terminal;
    /** Attribute name when terminal == ATTRIBUTE. */
    public final NameTest attr;

    public VPath(NameTest[] steps, int terminal, NameTest attr) {
        this.steps = steps;
        this.terminal = terminal;
        this.attr = attr;
    }

    /** Attribute of the predicated element itself: known at its start tag. */
    public boolean selfAttribute() {
        return steps.length == 0 && terminal == ATTRIBUTE;
    }

    /** The predicated element's own simple value or text: known at its end. */
    public boolean self() {
        return steps.length == 0 && terminal != ATTRIBUTE;
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        for (NameTest s : steps) {
            b.append(b.length() > 0 ? "/" : "").append(s);
        }
        String t = terminal == ATTRIBUTE ? "@" + attr : terminal == TEXT ? "text()" : "";
        if (steps.length == 0) {
            return terminal == ELEMENT ? "." : t;
        }
        return t.isEmpty() ? b.toString() : b + "/" + t;
    }
}
