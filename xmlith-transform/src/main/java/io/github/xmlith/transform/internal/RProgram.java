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

import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.query.internal.NameTest;
import io.github.xmlith.query.internal.Program;
import io.github.xmlith.query.internal.VPath;
import io.github.xmlith.transform.MissingPolicy;
import io.github.xmlith.transform.OnError;
import io.github.xmlith.transform.OutputShape;

/**
 * Compiled record transform ({@code RecordProgram}): immutable, shareable, no input or output state.
 * Captures are organized as a trie of child name steps relative to the record element; every captured value belongs to
 * a slot, every slot to a group (group 0 = the record itself).
 */
public final class RProgram {
    /** A capture slot: an output field or a hidden value path of an expression. */
    public static final class Slot {
        public final int id;
        public final String name;
        public final VPath path;
        public final FieldType type;
        public final int min;
        public final int max;
        public final boolean nillable;
        public final MissingPolicy missing;
        public final String defaultValue;
        public final boolean concat;
        public final String join;
        public final boolean first;
        public final int group;
        public final boolean output;

        Slot(int id, String name, VPath path, FieldType type, int min, int max, boolean nillable, MissingPolicy missing,
                String defaultValue, boolean concat, String join, boolean first, int group, boolean output) {
            this.id = id;
            this.name = name;
            this.path = path;
            this.type = type;
            this.min = min;
            this.max = max;
            this.nillable = nillable;
            this.missing = missing;
            this.defaultValue = defaultValue;
            this.concat = concat;
            this.join = join;
            this.first = first;
            this.group = group;
            this.output = output;
        }
    }

    /** A derived column evaluated per item of its group. */
    public static final class Derive {
        public final String name;
        public final Program program;
        public final int[] pathSlots;
        public final FieldType type;
        public final int group;

        Derive(String name, Program program, int[] pathSlots, FieldType type, int group) {
            this.name = name;
            this.program = program;
            this.pathSlots = pathSlots;
            this.type = type;
            this.group = group;
        }
    }

    /** Column kinds in a group's output order. */
    public static final int COL_FIELD = 0;
    public static final int COL_GROUP = 1;
    public static final int COL_DERIVE = 2;
    public static final int COL_CONST = 3;

    /** A record (id 0) or nested group. */
    public static final class Group {
        public final int id;
        public final String name;
        public final int parent;
        /** Child steps from the parent group's element (empty for the record). */
        public final NameTest[] steps;
        public final int min;
        public final int max;
        public final List<int[]> columns = new ArrayList<>(); // {kind, index}
        public final List<String> constValues = new ArrayList<>();
        public final List<String> constNames = new ArrayList<>();
        public OutputShape shape;

        Group(int id, String name, int parent, NameTest[] steps, int min, int max) {
            this.id = id;
            this.name = name;
            this.parent = parent;
            this.steps = steps;
            this.min = min;
            this.max = max;
        }
    }

    /** A trie node: one child name step relative to the record element. */
    public static final class Node {
        public final NameTest test;
        public final List<Node> children = new ArrayList<>();
        public final List<Integer> groupStarts = new ArrayList<>();
        /** {slot, attribute NameTest index into attrTests}. */
        public final List<int[]> attrCaptures = new ArrayList<>();
        public final List<NameTest> attrTests = new ArrayList<>();
        public final List<Integer> elementCaptures = new ArrayList<>();
        public final List<Integer> textCaptures = new ArrayList<>();
        public int id;

        Node(NameTest test) {
            this.test = test;
        }
    }

    public NameTest[] recordSteps;
    public final List<Slot> slots = new ArrayList<>();
    public final List<Group> groups = new ArrayList<>();
    public final List<Derive> derives = new ArrayList<>();
    public final List<Node> nodes = new ArrayList<>();
    public Node root;
    public Program filter;
    public int[] filterSlots;
    public OnError onError;
    public int explodeGroup = -1;
    public int maxPredicateValues;
    public int maxDecimalDigits;
    public boolean anyConcat;
    public OutputShape shape;
    public final List<String> lossyRules = new ArrayList<>();
}
