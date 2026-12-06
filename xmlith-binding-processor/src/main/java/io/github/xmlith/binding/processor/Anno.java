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
import java.util.Map;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;

/** Annotation-mirror access by qualified name (no compile-time dependency on the annotation types). */
final class Anno {
    static final String NATIVE = "io.github.xmlith.binding.annotation.";
    static final String JAKARTA = "jakarta.xml.bind.annotation.";
    static final String LEGACY = "javax.xml.bind.";

    private Anno() {
    }

    static String name(AnnotationMirror m) {
        return ((TypeElement) m.getAnnotationType().asElement()).getQualifiedName().toString();
    }

    static AnnotationMirror find(Element e, String qualifiedName) {
        for (AnnotationMirror m : e.getAnnotationMirrors()) {
            if (name(m).equals(qualifiedName)) {
                return m;
            }
        }
        return null;
    }

    /** Mapping annotations on {@code e} whose type is in {@code pkgPrefix}. */
    static List<AnnotationMirror> in(Element e, String pkgPrefix) {
        List<AnnotationMirror> l = new ArrayList<>();
        for (AnnotationMirror m : e.getAnnotationMirrors()) {
            if (name(m).startsWith(pkgPrefix)) {
                l.add(m);
            }
        }
        return l;
    }

    static AnnotationValue raw(Elements el, AnnotationMirror m, String key) {
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> e : el.getElementValuesWithDefaults(m).entrySet()) {
            if (e.getKey().getSimpleName().contentEquals(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    /** True if {@code key} was written explicitly in the annotation. */
    static boolean explicit(AnnotationMirror m, String key) {
        for (ExecutableElement k : m.getElementValues().keySet()) {
            if (k.getSimpleName().contentEquals(key)) {
                return true;
            }
        }
        return false;
    }

    static String str(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        return v == null ? null : (String) v.getValue();
    }

    static boolean bool(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        return v != null && (Boolean) v.getValue();
    }

    static int integer(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        return v == null ? 0 : (Integer) v.getValue();
    }

    /** Enum constant name of an enum-valued member. */
    static String enumName(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        return v == null ? null : ((VariableElement) v.getValue()).getSimpleName().toString();
    }

    @SuppressWarnings("unchecked")
    static List<String> strings(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        List<String> out = new ArrayList<>();
        if (v != null) {
            for (AnnotationValue x : (List<? extends AnnotationValue>) v.getValue()) {
                out.add((String) x.getValue());
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static List<AnnotationMirror> annotations(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        List<AnnotationMirror> out = new ArrayList<>();
        if (v != null) {
            for (AnnotationValue x : (List<? extends AnnotationValue>) v.getValue()) {
                out.add((AnnotationMirror) x.getValue());
            }
        }
        return out;
    }

    /** Qualified name of a Class-valued member. */
    static String type(Elements el, AnnotationMirror m, String key) {
        AnnotationValue v = raw(el, m, key);
        if (v == null) {
            return null;
        }
        TypeMirror t = (TypeMirror) v.getValue();
        return t instanceof DeclaredType d ? ((TypeElement) d.asElement()).getQualifiedName().toString() : t.toString();
    }
}
