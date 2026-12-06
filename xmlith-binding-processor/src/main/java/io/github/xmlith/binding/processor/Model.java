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
package io.github.xmlith.binding.processor;

import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import io.github.xmlith.binding.spi.Values;

/** The validated mapping model both front-ends produce and the generator consumes. */
final class Model {
    private Model() {
    }

    enum Shape { ATTRIBUTE, ELEMENT, TEXT, IGNORED }

    enum Category { SIMPLE, ENUM, BOUND }

    /** Java value type of a member (or of a list item). */
    static final class ValueType {
        Category category;
        Values.Kind simple;
        /** primitive Java type ("long") or null for reference types */
        String primitive;
        /** canonical Java type name for source code */
        String javaName;
        /** enum or bound type element */
        TypeElement element;
        /** enum: lexical forms in ordinal order */
        List<String> enumConstants = new ArrayList<>();
        List<String> enumLexical = new ArrayList<>();
    }

    /** How generated code reads and writes a member. */
    enum Access { RECORD_COMPONENT, FIELD, PROPERTY }

    static final class Member {
        String javaName;
        Shape shape;
        ValueType type;
        boolean list;
        /** native: the member type is Nillable<T> */
        boolean nillableBox;
        /** Jakarta: nillable plain type (nil reads as null, null writes xsi:nil) */
        boolean nilAsNull;
        String ns = "";
        String local;
        boolean required;
        boolean nillable;
        int minOccurs;
        int maxOccurs = -1;
        String defaultLexical;
        String wrapNs;
        String wrapLocal;
        boolean wrapRequired;
        Access access;
        String getter;
        String setter;
        Element source;
        /** declared list type is java.util.List (for codegen of item type) */
        String itemJava;

        boolean wrapped() {
            return wrapLocal != null;
        }

        /** Name of the element in the element table: wrapper if wrapped, else the element itself. */
        String tableNs() {
            return wrapped() ? wrapNs : ns;
        }

        String tableLocal() {
            return wrapped() ? wrapLocal : local;
        }

        String display() {
            return shape == Shape.ATTRIBUTE ? "attribute '" + local + "'" : "element <" + tableLocal() + ">";
        }
    }

    static final class TypeModel {
        TypeElement element;
        boolean record;
        boolean jakarta;
        String packageName;
        String javaName;
        String codecName;
        String rootNs;
        String rootLocal;
        boolean sequence = true;
        boolean skipUnknownElements;
        boolean skipUnknownAttributes;
        final List<Member> attributes = new ArrayList<>();
        final List<Member> elements = new ArrayList<>();
        Member text;
        /** sorted namespace URIs the reachable graph needs as attribute prefixes (declared once on a root) */
        java.util.List<String> rootNamespaces = java.util.List.of();
        /** records: all components in canonical-constructor order (ignored ones with shape IGNORED) */
        final List<Member> components = new ArrayList<>();
    }
}
