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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import io.github.xmlith.binding.processor.Model.Access;
import io.github.xmlith.binding.processor.Model.Category;
import io.github.xmlith.binding.processor.Model.Member;
import io.github.xmlith.binding.processor.Model.Shape;
import io.github.xmlith.binding.processor.Model.TypeModel;
import io.github.xmlith.binding.processor.Model.ValueType;
import io.github.xmlith.binding.spi.Values;

/**
 * Native and Jakarta front-ends: validate the annotations of one bound type and build its {@link TypeModel}.
 * Every unsupported or inconsistent mapping is an error at the offending element; nothing is ignored silently.
 */
final class FrontEnd {
    static final String INHERIT = "\u0000inherit";
    static final String NO_DEFAULT = "\u0000none";
    static final String JDEFAULT = "##default";
    static final String JNO_DEFAULT = "\u0000";

    /** Native annotations allowed on members. */
    static final Set<String> NATIVE_MEMBER = Set.of("XmlChild", "XmlWrapper", "XmlAttr", "XmlText", "XmlIgnore");
    /** Jakarta annotations supported on members / types / packages / enum constants. */
    static final Set<String> JAKARTA_MEMBER = Set.of("XmlElement", "XmlAttribute", "XmlValue", "XmlTransient", "XmlElementWrapper");
    static final Set<String> JAKARTA_TYPE = Set.of("XmlRootElement", "XmlType", "XmlAccessorType", "XmlEnum", "XmlTransient");
    static final Set<String> JAKARTA_PACKAGE = Set.of("XmlSchema", "XmlAccessorType");

    private final Elements el;
    private final javax.lang.model.util.Types tu;
    private final Messager msg;
    boolean failed;
    /** Quiet front-ends build models of referenced types for graph analysis without re-reporting their errors. */
    boolean quiet;

    FrontEnd(ProcessingEnvironment env) {
        this.el = env.getElementUtils();
        this.tu = env.getTypeUtils();
        this.msg = env.getMessager();
    }

    void error(Element e, String text) {
        failed = true;
        if (quiet) {
            return;
        }
        // javac cannot position diagnostics on record components: report at the record declaration, naming the component
        if (e.getKind() == ElementKind.RECORD_COMPONENT) {
            msg.printMessage(Diagnostic.Kind.ERROR, "[xmlith-binding] component '" + e.getSimpleName() + "': " + text, e.getEnclosingElement());
            return;
        }
        msg.printMessage(Diagnostic.Kind.ERROR, "[xmlith-binding] " + text, e);
    }

    void error(Element e, AnnotationMirror m, String text) {
        failed = true;
        if (quiet) {
            failed = true;
            return;
        }
        if (m == null || e.getKind() == ElementKind.RECORD_COMPONENT) {
            failed = false;
            error(e, text);
        } else {
            msg.printMessage(Diagnostic.Kind.ERROR, "[xmlith-binding] " + text, e, m);
        }
    }

    static String simple(AnnotationMirror m) {
        String n = Anno.name(m);
        return n.substring(n.lastIndexOf('.') + 1);
    }


    static boolean isNativeBound(TypeElement t) {
        return Anno.find(t, Anno.NATIVE + "XmlBound") != null;
    }

    static boolean isJakartaBound(TypeElement t) {
        return t.getKind() != ElementKind.ENUM && (Anno.find(t, Anno.JAKARTA + "XmlType") != null
                || Anno.find(t, Anno.JAKARTA + "XmlRootElement") != null);
    }

    static String codecName(TypeElement t) {
        StringBuilder b = new StringBuilder();
        Element e = t;
        while (e instanceof TypeElement te) {
            b.insert(0, b.isEmpty() ? te.getSimpleName() : te.getSimpleName() + "_");
            e = te.getEnclosingElement();
        }
        return b + "XmlCodec";
    }

    private static final Map<String, Values.Kind> BOXED = Map.ofEntries(Map.entry("java.lang.String", Values.Kind.STRING),
            Map.entry("java.lang.Boolean", Values.Kind.BOOLEAN), Map.entry("java.lang.Byte", Values.Kind.BYTE),
            Map.entry("java.lang.Short", Values.Kind.SHORT), Map.entry("java.lang.Integer", Values.Kind.INT),
            Map.entry("java.lang.Long", Values.Kind.LONG), Map.entry("java.lang.Float", Values.Kind.FLOAT),
            Map.entry("java.lang.Double", Values.Kind.DOUBLE), Map.entry("java.math.BigInteger", Values.Kind.BIG_INTEGER),
            Map.entry("java.math.BigDecimal", Values.Kind.BIG_DECIMAL), Map.entry("java.time.LocalDate", Values.Kind.LOCAL_DATE),
            Map.entry("java.time.LocalDateTime", Values.Kind.LOCAL_DATE_TIME),
            Map.entry("java.time.OffsetDateTime", Values.Kind.OFFSET_DATE_TIME));

    private static final Map<TypeKind, Values.Kind> PRIMITIVE = Map.of(TypeKind.BOOLEAN, Values.Kind.BOOLEAN, TypeKind.BYTE,
            Values.Kind.BYTE, TypeKind.SHORT, Values.Kind.SHORT, TypeKind.INT, Values.Kind.INT, TypeKind.LONG, Values.Kind.LONG,
            TypeKind.FLOAT, Values.Kind.FLOAT, TypeKind.DOUBLE, Values.Kind.DOUBLE);

    /** Item type of {@code java.util.List<X>}, or null if {@code t} is not a List. */
    TypeMirror listItem(TypeMirror t, Element src) {
        if (!(t instanceof DeclaredType d)) {
            return null;
        }
        String n = ((TypeElement) d.asElement()).getQualifiedName().toString();
        if (!n.equals("java.util.List")) {
            if (n.startsWith("java.util.") && (n.endsWith("List") || n.endsWith("Set") || n.endsWith("Collection") || n.endsWith("Map"))) {
                error(src, "collection type " + n + " is not supported (use java.util.List<T>)");
            }
            return null;
        }
        if (d.getTypeArguments().size() != 1 || d.getTypeArguments().get(0).getKind() != TypeKind.DECLARED) {
            error(src, "raw or wildcard List is not supported (use List<T> with a concrete T)");
            return null;
        }
        return d.getTypeArguments().get(0);
    }

    TypeMirror nillableItem(TypeMirror t, Element src) {
        if (t instanceof DeclaredType d && ((TypeElement) d.asElement()).getQualifiedName().contentEquals("io.github.xmlith.binding.Nillable")) {
            if (d.getTypeArguments().size() != 1 || d.getTypeArguments().get(0).getKind() != TypeKind.DECLARED) {
                error(src, "raw or wildcard Nillable is not supported");
                return null;
            }
            return d.getTypeArguments().get(0);
        }
        return null;
    }

    /** Value type of a simple, enum or bound type; null (error reported) otherwise. */
    ValueType classify(TypeMirror t, Element src, boolean jakarta) {
        ValueType v = new ValueType();
        if (t.getKind().isPrimitive()) {
            Values.Kind k = PRIMITIVE.get(t.getKind());
            if (k == null) {
                error(src, "type " + t + " is not supported (char: use String)");
                return null;
            }
            v.category = Category.SIMPLE;
            v.simple = k;
            v.primitive = t.toString();
            v.javaName = t.toString();
            return v;
        }
        if (!(t instanceof DeclaredType d)) {
            error(src, "type " + t + " is not supported (arrays, type variables and wildcards cannot be bound)");
            return null;
        }
        TypeElement te = (TypeElement) d.asElement();
        String qn = te.getQualifiedName().toString();
        Values.Kind k = BOXED.get(qn);
        if (k != null) {
            v.category = Category.SIMPLE;
            v.simple = k;
            v.javaName = qn;
            return v;
        }
        if (te.getKind() == ElementKind.ENUM) {
            return enumType(v, te, src, jakarta);
        }
        if (isNativeBound(te) || isJakartaBound(te)) {
            if (isNativeBound(te) == jakarta) {
                error(src, "type " + qn + " uses the " + (jakarta ? "native" : "Jakarta") + " annotation model; a model must use one front-end");
                return null;
            }
            if (!d.getTypeArguments().isEmpty()) {
                error(src, "generic bound type " + qn + " is not supported");
                return null;
            }
            v.category = Category.BOUND;
            v.element = te;
            v.javaName = te.getQualifiedName().toString();
            return v;
        }
        error(src, "type " + qn + " is not bindable: supported are String, primitives and wrappers, BigInteger, BigDecimal, "
                + "LocalDate, LocalDateTime, OffsetDateTime, enums, List<T>, " + (jakarta ? "" : "Nillable<T>, ")
                + "and types annotated with " + (jakarta ? "@XmlType or @XmlRootElement" : "@XmlBound"));
        return null;
    }

    private ValueType enumType(ValueType v, TypeElement te, Element src, boolean jakarta) {
        v.category = Category.ENUM;
        v.element = te;
        v.javaName = te.getQualifiedName().toString();
        if (jakarta) {
            AnnotationMirror xe = Anno.find(te, Anno.JAKARTA + "XmlEnum");
            if (xe != null && !"java.lang.String".equals(Anno.type(el, xe, "value"))) {
                error(te, xe, "@XmlEnum(value = " + Anno.type(el, xe, "value") + ") is not supported (String only)");
            }
        }
        checkForeign(te, jakarta);
        Set<String> seen = new HashSet<>();
        for (Element e : te.getEnclosedElements()) {
            if (e.getKind() != ElementKind.ENUM_CONSTANT) {
                continue;
            }
            String lexical = e.getSimpleName().toString();
            for (AnnotationMirror m : e.getAnnotationMirrors()) {
                String n = Anno.name(m);
                if (!jakarta && n.equals(Anno.NATIVE + "XmlEnumName")) {
                    lexical = Anno.str(el, m, "value");
                } else if (jakarta && n.equals(Anno.JAKARTA + "XmlEnumValue")) {
                    lexical = Anno.str(el, m, "value");
                } else if (n.startsWith(Anno.NATIVE) || n.startsWith(Anno.JAKARTA) || n.startsWith(Anno.LEGACY)) {
                    error(e, m, "@" + simple(m) + " is not supported on an enum constant of a " + (jakarta ? "Jakarta" : "native") + " model");
                }
            }
            if (!seen.add(lexical)) {
                error(e, "duplicate enum lexical form '" + lexical + "' in " + te.getQualifiedName());
            }
            v.enumConstants.add(e.getSimpleName().toString());
            v.enumLexical.add(lexical);
        }
        return v;
    }

    /** Errors for annotations of the other front-end, legacy JAXB, or unsupported ones on the type itself. */
    private void checkForeign(Element e, boolean jakarta) {
        // record components list propagated annotations that have no source position on the component itself
        boolean located = e.getKind() != ElementKind.RECORD_COMPONENT;
        for (AnnotationMirror am : e.getAnnotationMirrors()) {
            AnnotationMirror m = located ? am : null;
            String n = Anno.name(am);
            if (n.startsWith(Anno.LEGACY)) {
                error(e, m, "legacy javax.xml.bind annotations are not supported (use jakarta.xml.bind or native annotations)");
            } else if (!jakarta && n.startsWith(Anno.JAKARTA)) {
                error(e, m, "Jakarta annotation @" + simple(am) + " on a native (@XmlBound) model");
            } else if (jakarta && n.startsWith(Anno.NATIVE)) {
                error(e, m, "native annotation @" + simple(am) + " on a Jakarta model");
            }
        }
    }


    private boolean checkShape(TypeElement t, boolean jakarta) {
        boolean ok = true;
        if (t.getModifiers().contains(Modifier.PRIVATE)) {
            error(t, "a bound type must not be private (generated codecs access it directly)");
            ok = false;
        }
        if (t.getNestingKind() == NestingKind.MEMBER && !t.getModifiers().contains(Modifier.STATIC) && t.getKind() == ElementKind.CLASS) {
            error(t, "inner (non-static) classes cannot be bound");
            ok = false;
        }
        if (t.getNestingKind() == NestingKind.LOCAL || t.getNestingKind() == NestingKind.ANONYMOUS) {
            error(t, "local or anonymous classes cannot be bound");
            ok = false;
        }
        if (t.getKind() != ElementKind.CLASS && t.getKind() != ElementKind.RECORD) {
            error(t, "only classes and records can be bound (" + t.getKind().toString().toLowerCase(Locale.ROOT) + " given)");
            return false;
        }
        if (!t.getTypeParameters().isEmpty()) {
            error(t, "generic types cannot be bound");
            ok = false;
        }
        if (t.getKind() == ElementKind.CLASS) {
            if (t.getModifiers().contains(Modifier.ABSTRACT)) {
                error(t, "abstract classes cannot be bound (no polymorphism)");
                ok = false;
            }
            TypeMirror sup = t.getSuperclass();
            if (!(sup instanceof DeclaredType sd) || !((TypeElement) sd.asElement()).getQualifiedName().contentEquals("java.lang.Object")) {
                error(t, "inheritance is not supported: " + t.getSimpleName() + " extends " + sup);
                ok = false;
            }
            boolean ctor = false;
            for (ExecutableElement c : ElementFilter.constructorsIn(t.getEnclosedElements())) {
                if (c.getParameters().isEmpty() && !c.getModifiers().contains(Modifier.PRIVATE)) {
                    ctor = true;
                }
            }
            if (!ctor) {
                error(t, "a bound class needs a non-private no-argument constructor");
                ok = false;
            }
        }
        return ok;
    }

    static boolean accessible(Element e) {
        return !e.getModifiers().contains(Modifier.PRIVATE);
    }

    String propertyOf(ExecutableElement m) {
        String n = m.getSimpleName().toString();
        if (m.getParameters().isEmpty() && m.getReturnType().getKind() != TypeKind.VOID) {
            if (n.startsWith("get") && n.length() > 3) {
                return decapitalize(n.substring(3));
            }
            if (n.startsWith("is") && n.length() > 2 && m.getReturnType().getKind() == TypeKind.BOOLEAN) {
                return decapitalize(n.substring(2));
            }
        }
        return null;
    }

    ExecutableElement setter(TypeElement t, String property, TypeMirror type) {
        String n = "set" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
        for (ExecutableElement m : ElementFilter.methodsIn(t.getEnclosedElements())) {
            if (m.getSimpleName().contentEquals(n) && m.getParameters().size() == 1 && !m.getModifiers().contains(Modifier.STATIC)
                    && tu.isSameType(m.getParameters().get(0).asType(), type)) {
                return m;
            }
        }
        return null;
    }

    ExecutableElement getter(TypeElement t, String property, TypeMirror type) {
        String cap = Character.toUpperCase(property.charAt(0)) + property.substring(1);
        for (ExecutableElement m : ElementFilter.methodsIn(t.getEnclosedElements())) {
            String n = m.getSimpleName().toString();
            if ((n.equals("get" + cap) || (n.equals("is" + cap) && type.getKind() == TypeKind.BOOLEAN)) && m.getParameters().isEmpty()
                    && !m.getModifiers().contains(Modifier.STATIC) && tu.isSameType(m.getReturnType(), type)) {
                return m;
            }
        }
        return null;
    }

    /** Sets the access expressions of a POJO member; error if the generated codec cannot access it. */
    boolean access(TypeElement t, Member m, Element src, String property, TypeMirror type) {
        if (src.getKind() == ElementKind.FIELD && accessible(src) && !src.getModifiers().contains(Modifier.FINAL)) {
            m.access = Access.FIELD;
            m.getter = src.getSimpleName().toString();
            m.setter = m.getter;
            return true;
        }
        ExecutableElement g = getter(t, property, type);
        ExecutableElement s = setter(t, property, type);
        if (g == null || s == null || !accessible(g) || !accessible(s)) {
            error(src, "member '" + property + "' is not accessible to the generated codec: make the field non-private and non-final, "
                    + "or provide a non-private getter and setter (no reflection is used)");
            return false;
        }
        m.access = Access.PROPERTY;
        m.getter = g.getSimpleName().toString();
        m.setter = s.getSimpleName().toString();
        return true;
    }


    /** Fills type, list and nillable information; false on error. */
    boolean type(Member m, TypeMirror t, Element src, boolean jakarta) {
        TypeMirror item = listItem(t, src);
        if (item != null) {
            m.list = true;
            if (nillableItem(item, src) != null) {
                error(src, "List<Nillable<T>> is not supported (list items cannot be nil)");
                return false;
            }
            m.type = classify(item, src, jakarta);
            m.itemJava = item.toString();
            return m.type != null;
        }
        if (failed && t instanceof DeclaredType dd && ((TypeElement) dd.asElement()).getQualifiedName().toString().startsWith("java.util.")) {
            return false;
        }
        TypeMirror boxed = jakarta ? null : nillableItem(t, src);
        if (boxed != null) {
            m.nillableBox = true;
            m.type = classify(boxed, src, false);
            return m.type != null;
        }
        m.type = classify(t, src, jakarta);
        return m.type != null;
    }

    void checkName(Element src, String local, String what) {
        if (!io.github.xmlith.core.internal.XmlChars.isNCName(local)) {
            error(src, "'" + local + "' is not a valid XML local name (NCName) for " + what);
        }
        if (io.github.xmlith.core.internal.Utf8.firstUnpairedSurrogate(local) >= 0) {
            error(src, "name contains an unpaired surrogate");
        }
    }

    void checkUri(Element src, String uri) {
        if (io.github.xmlith.core.internal.Utf8.firstUnpairedSurrogate(uri) >= 0) {
            error(src, "namespace URI contains an unpaired surrogate");
        }
        if (uri.equals("http://www.w3.org/2000/xmlns/") || uri.equals("http://www.w3.org/XML/1998/namespace")) {
            error(src, "reserved namespace URI " + uri + " cannot be used for bound names");
        }
    }

    /** Validates a default lexical value against the member type with the runtime converter. */
    void checkDefault(Member m, Element src) {
        if (m.defaultLexical == null) {
            return;
        }
        if (m.list || m.nillableBox || m.type.category == Category.BOUND) {
            error(src, "defaultValue is only supported for single simple or enum values");
            m.defaultLexical = null;
            return;
        }
        if (m.type.category == Category.ENUM) {
            if (!m.type.enumLexical.contains(m.defaultLexical)) {
                error(src, "defaultValue '" + m.defaultLexical + "' is not a lexical form of " + m.type.javaName);
            }
            return;
        }
        try {
            Values.parse(m.type.simple, m.defaultLexical);
        } catch (RuntimeException x) {
            error(src, "defaultValue '" + m.defaultLexical + "' is not a valid " + m.type.simple + ": " + x.getMessage());
        }
    }


    TypeModel nativeModel(TypeElement t) {
        AnnotationMirror bound = Anno.find(t, Anno.NATIVE + "XmlBound");
        TypeModel tm = new TypeModel();
        tm.element = t;
        tm.record = t.getKind() == ElementKind.RECORD;
        tm.packageName = el.getPackageOf(t).getQualifiedName().toString();
        tm.javaName = t.getQualifiedName().toString();
        tm.codecName = codecName(t);
        checkForeign(t, false);
        for (AnnotationMirror m : Anno.in(t, Anno.NATIVE)) {
            if (!simple(m).equals("XmlBound") && !simple(m).equals("XmlRoot")) {
                error(t, m, "@" + simple(m) + " is not allowed on a type");
            }
        }
        if (!checkShape(t, false)) {
            return null;
        }
        String typeNs = Anno.str(el, bound, "namespace");
        checkUri(t, typeNs);
        tm.sequence = "SEQUENCE".equals(Anno.enumName(el, bound, "order"));
        tm.skipUnknownElements = "SKIP".equals(Anno.enumName(el, bound, "unknownElements"));
        tm.skipUnknownAttributes = "SKIP".equals(Anno.enumName(el, bound, "unknownAttributes"));
        List<String> prefixes = Anno.strings(el, bound, "prefixes");
        if (!prefixes.isEmpty()) {
            error(t, bound, "@XmlBound(prefixes) is reserved and not supported yet (the writer chooses prefixes deterministically)");
        }
        AnnotationMirror root = Anno.find(t, Anno.NATIVE + "XmlRoot");
        if (root != null) {
            String n = Anno.str(el, root, "name");
            tm.rootLocal = n.isEmpty() ? t.getSimpleName().toString() : n;
            String ns = Anno.str(el, root, "namespace");
            tm.rootNs = ns.equals(INHERIT) ? typeNs : ns;
            checkName(t, tm.rootLocal, "the root element");
            checkUri(t, tm.rootNs);
        }
        if (tm.record) {
            // annotations without RECORD_COMPONENT target propagate only to the implicit field or accessor: check them too
            for (Element e : t.getEnclosedElements()) {
                if (el.getOrigin(e) != Elements.Origin.EXPLICIT || isComponentField(t, e)
                        || (e.getKind() == ElementKind.METHOD && isAccessor(t, (ExecutableElement) e))) {
                    continue; // implicit members: their propagated annotations are reported at the component below
                }
                if (e.getKind() == ElementKind.FIELD || e.getKind() == ElementKind.METHOD) {
                    checkForeign(e, false);
                    for (AnnotationMirror m : Anno.in(e, Anno.NATIVE)) {
                        if (e.getKind() == ElementKind.METHOD && !isAccessor(t, (ExecutableElement) e)) {
                            error(e, m, "mapping annotations on record methods are not supported (annotate the record component)");
                        }
                    }
                }
            }
            for (RecordComponentElement rc : t.getRecordComponents()) {
                for (Element impl : t.getEnclosedElements()) {
                    boolean mine = (impl.getKind() == ElementKind.FIELD && impl.getSimpleName().equals(rc.getSimpleName())
                            && !impl.getModifiers().contains(Modifier.STATIC)) || impl.equals(rc.getAccessor());
                    if (!mine) {
                        continue;
                    }
                    for (AnnotationMirror am : impl.getAnnotationMirrors()) {
                        String an = Anno.name(am);
                        if (an.startsWith(Anno.LEGACY)) {
                            error(rc, "legacy javax.xml.bind annotations are not supported (@" + simple(am) + ")");
                        } else if (an.startsWith(Anno.JAKARTA)) {
                            error(rc, "Jakarta annotation @" + simple(am) + " on a native (@XmlBound) model");
                        }
                    }
                }
                Member m = nativeMember(t, tm, rc, rc.getSimpleName().toString(), rc.asType(), typeNs, true);
                if (m != null) {
                    tm.components.add(m);
                }
            }
        } else {
            Set<String> mapped = new HashSet<>();
            for (Element e : t.getEnclosedElements()) {
                if (e.getModifiers().contains(Modifier.STATIC)) {
                    if (!Anno.in(e, Anno.NATIVE).isEmpty()) {
                        error(e, "static members cannot be mapped");
                    }
                    continue;
                }
                if (e.getKind() == ElementKind.FIELD) {
                    VariableElement f = (VariableElement) e;
                    boolean annotated = !Anno.in(f, Anno.NATIVE).isEmpty();
                    checkForeign(f, false);
                    if (!annotated) {
                        if (f.getModifiers().contains(Modifier.PUBLIC) && !f.getModifiers().contains(Modifier.TRANSIENT)) {
                            error(f, "public field '" + f.getSimpleName() + "' is not mapped: annotate it (@XmlChild, @XmlAttr, @XmlText) "
                                    + "or mark it @XmlIgnore");
                        }
                        continue;
                    }
                    if (mapped.add(f.getSimpleName().toString())) {
                        nativeMember(t, tm, f, f.getSimpleName().toString(), f.asType(), typeNs, false);
                    }
                } else if (e.getKind() == ElementKind.METHOD) {
                    ExecutableElement me = (ExecutableElement) e;
                    checkForeign(me, false);
                    String prop = propertyOf(me);
                    boolean annotated = !Anno.in(me, Anno.NATIVE).isEmpty();
                    if (annotated && prop == null) {
                        error(me, "mapping annotations on methods are only allowed on getters");
                        continue;
                    }
                    if (prop == null) {
                        continue;
                    }
                    if (annotated) {
                        if (!mapped.add(prop)) {
                            error(me, "property '" + prop + "' is mapped twice (field and getter)");
                            continue;
                        }
                        nativeMember(t, tm, me, prop, me.getReturnType(), typeNs, false);
                    } else if (me.getModifiers().contains(Modifier.PUBLIC) && !mapped.contains(prop)
                            && setter(t, prop, me.getReturnType()) != null && !privateMappedField(t, prop)
                            && !ignoredField(t, prop)) {
                        error(me, "public property '" + prop + "' is not mapped: annotate the getter or field, or mark it @XmlIgnore");
                    }
                }
            }
        }
        finish(tm);
        return tm;
    }

    private static boolean isComponentField(TypeElement t, Element e) {
        if (e.getKind() != ElementKind.FIELD || e.getModifiers().contains(Modifier.STATIC)) {
            return false;
        }
        for (RecordComponentElement rc : t.getRecordComponents()) {
            if (rc.getSimpleName().equals(e.getSimpleName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAccessor(TypeElement t, ExecutableElement m) {
        for (RecordComponentElement rc : t.getRecordComponents()) {
            if (m.equals(rc.getAccessor())) {
                return true;
            }
        }
        return false;
    }

    private boolean privateMappedField(TypeElement t, String prop) {
        for (VariableElement f : ElementFilter.fieldsIn(t.getEnclosedElements())) {
            if (f.getSimpleName().contentEquals(prop) && !Anno.in(f, Anno.NATIVE).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private boolean ignoredField(TypeElement t, String prop) {
        for (VariableElement f : ElementFilter.fieldsIn(t.getEnclosedElements())) {
            if (f.getSimpleName().contentEquals(prop) && Anno.find(f, Anno.NATIVE + "XmlIgnore") != null) {
                return true;
            }
        }
        return false;
    }

    private Member nativeMember(TypeElement t, TypeModel tm, Element src, String name, TypeMirror type, String typeNs, boolean record) {
        checkForeign(src, false);
        AnnotationMirror child = Anno.find(src, Anno.NATIVE + "XmlChild");
        AnnotationMirror wrap = Anno.find(src, Anno.NATIVE + "XmlWrapper");
        AnnotationMirror attr = Anno.find(src, Anno.NATIVE + "XmlAttr");
        AnnotationMirror text = Anno.find(src, Anno.NATIVE + "XmlText");
        AnnotationMirror ign = Anno.find(src, Anno.NATIVE + "XmlIgnore");
        for (AnnotationMirror m : Anno.in(src, Anno.NATIVE)) {
            if (!NATIVE_MEMBER.contains(simple(m))) {
                error(src, m, "@" + simple(m) + " is not allowed on a member");
            }
        }
        Member m = new Member();
        m.javaName = name;
        m.source = src;
        int kinds = (attr != null ? 1 : 0) + (text != null ? 1 : 0) + (child != null || wrap != null ? 1 : 0) + (ign != null ? 1 : 0);
        if (kinds > 1) {
            error(src, "conflicting mapping annotations on '" + name + "' (choose one of @XmlChild/@XmlWrapper, @XmlAttr, @XmlText, @XmlIgnore)");
            return null;
        }
        if (record) {
            m.access = Access.RECORD_COMPONENT;
            m.getter = name;
        } else if (ign == null && !access(t, m, src, name, type)) {
            return null;
        }
        if (ign != null) {
            m.shape = Shape.IGNORED;
            m.type = new ValueType();
            m.type.primitive = type.getKind().isPrimitive() ? type.toString() : null;
            m.type.javaName = type.toString();
            return m;
        }
        if (!type(m, type, src, false)) {
            return null;
        }
        if (attr != null || text != null) {
            m.shape = attr != null ? Shape.ATTRIBUTE : Shape.TEXT;
            if (m.list || m.nillableBox || m.type.category == Category.BOUND) {
                error(src, (attr != null ? "an attribute" : "@XmlText") + " must have a simple or enum type");
                return null;
            }
            if (attr != null) {
                String n = Anno.str(el, attr, "name");
                m.local = n.isEmpty() ? name : n;
                m.ns = Anno.str(el, attr, "namespace");
                m.required = Anno.bool(el, attr, "required");
                String d = Anno.str(el, attr, "defaultValue");
                m.defaultLexical = d.equals(NO_DEFAULT) ? null : d;
                checkName(src, m.local, "attribute " + name);
                checkUri(src, m.ns);
                tm.attributes.add(m);
            } else {
                if (tm.text != null) {
                    error(src, "more than one @XmlText member");
                    return null;
                }
                m.required = false;
                tm.text = m;
            }
        } else {
            m.shape = Shape.ELEMENT;
            String n = child == null ? "" : Anno.str(el, child, "name");
            m.local = n.isEmpty() ? name : n;
            String ns = child == null ? INHERIT : Anno.str(el, child, "namespace");
            m.ns = ns.equals(INHERIT) ? typeNs : ns;
            if (child != null) {
                m.required = Anno.bool(el, child, "required");
                m.nillable = Anno.bool(el, child, "nillable");
                m.minOccurs = Anno.integer(el, child, "minOccurs");
                m.maxOccurs = Anno.integer(el, child, "maxOccurs");
                String d = Anno.str(el, child, "defaultValue");
                m.defaultLexical = d.equals(NO_DEFAULT) ? null : d;
            }
            checkName(src, m.local, "element " + name);
            checkUri(src, m.ns);
            if (wrap != null) {
                if (!m.list) {
                    error(src, wrap, "@XmlWrapper requires a List<T> member");
                    return null;
                }
                m.wrapLocal = Anno.str(el, wrap, "name");
                String wns = Anno.str(el, wrap, "namespace");
                m.wrapNs = wns.equals(INHERIT) ? typeNs : wns;
                m.wrapRequired = Anno.bool(el, wrap, "required");
                checkName(src, m.wrapLocal, "wrapper of " + name);
                checkUri(src, m.wrapNs);
            }
            if (m.list) {
                if (m.required) {
                    error(src, "required is not supported on a List member (use minOccurs, or @XmlWrapper(required = true))");
                }
                if (m.nillable) {
                    error(src, "list items cannot be nillable");
                }
                if (m.minOccurs < 0 || (m.maxOccurs != -1 && (m.maxOccurs < 1 || m.maxOccurs < m.minOccurs))) {
                    error(src, "invalid minOccurs/maxOccurs " + m.minOccurs + "/" + m.maxOccurs);
                }
            } else {
                if (child != null && (Anno.explicit(child, "minOccurs") || Anno.explicit(child, "maxOccurs"))) {
                    error(src, child, "minOccurs/maxOccurs apply to List members only (use required for a single element)");
                }
                if (m.nillable != m.nillableBox) {
                    error(src, m.nillable ? "nillable = true requires the member type Nillable<T> (absent and nil must stay distinct)"
                            : "a Nillable<T> member requires @XmlChild(nillable = true)");
                    return null;
                }
            }
            tm.elements.add(m);
        }
        checkDefault(m, src);
        if (m.type.primitive != null && !m.required && m.defaultLexical == null && m.shape != Shape.TEXT) {
            error(src, "primitive " + m.type.primitive + " member '" + name + "' must be required or have a defaultValue "
                    + "(an absent value is not 0/false; use a wrapper type for optional values)");
        }
        if (m.required && m.defaultLexical != null) {
            error(src, "a required member cannot have a defaultValue");
        }
        return m;
    }

    private void finish(TypeModel tm) {
        if (tm.text != null && !tm.elements.isEmpty()) {
            error(tm.element, "@XmlText cannot be combined with child elements (no mixed content)");
        }
        checkDuplicates(tm);
    }

    private void checkDuplicates(TypeModel tm) {
        Set<String> names = new HashSet<>();
        for (Member m : tm.elements) {
            if (!names.add("{" + m.tableNs() + "}" + m.tableLocal())) {
                error(m.source, "element {" + m.tableNs() + "}" + m.tableLocal() + " is mapped twice in " + tm.element.getSimpleName());
            }
        }
        Set<String> attrs = new HashSet<>();
        for (Member m : tm.attributes) {
            if (!attrs.add("{" + m.ns + "}" + m.local)) {
                error(m.source, "attribute {" + m.ns + "}" + m.local + " is mapped twice in " + tm.element.getSimpleName());
            }
            if (m.ns.equals("http://www.w3.org/2001/XMLSchema-instance")) {
                error(m.source, "xsi attributes cannot be mapped");
            }
        }
    }


    TypeModel jakartaModel(TypeElement t) {
        TypeModel tm = new TypeModel();
        tm.element = t;
        tm.jakarta = true;
        tm.record = t.getKind() == ElementKind.RECORD;
        tm.packageName = el.getPackageOf(t).getQualifiedName().toString();
        tm.javaName = t.getQualifiedName().toString();
        tm.codecName = codecName(t);
        tm.sequence = false;
        tm.skipUnknownElements = true;
        tm.skipUnknownAttributes = true;
        checkForeign(t, true);
        if (tm.record) {
            error(t, "Jakarta-annotated records are not supported (JAXB RI binds JavaBeans; use native annotations for records)");
            return null;
        }
        for (AnnotationMirror m : Anno.in(t, Anno.JAKARTA)) {
            if (!JAKARTA_TYPE.contains(simple(m))) {
                error(t, m, "@" + simple(m) + " is not supported (see the declared Jakarta subset in docs/interop/jaxb.md)");
            }
        }
        if (Anno.find(t, Anno.JAKARTA + "XmlTransient") != null) {
            error(t, "@XmlTransient on a type is not supported (no inheritance)");
        }
        if (!checkShape(t, true)) {
            return null;
        }
        PackageElement pkg = el.getPackageOf(t);
        checkForeign(pkg, true);
        for (AnnotationMirror m : Anno.in(pkg, Anno.JAKARTA)) {
            if (!JAKARTA_PACKAGE.contains(simple(m))) {
                error(pkg, m, "@" + simple(m) + " on a package is not supported");
            }
        }
        AnnotationMirror schema = Anno.find(pkg, Anno.JAKARTA + "XmlSchema");
        String pkgNs = "";
        boolean elemQualified = false;
        boolean attrQualified = false;
        if (schema != null) {
            pkgNs = Anno.str(el, schema, "namespace");
            elemQualified = "QUALIFIED".equals(Anno.enumName(el, schema, "elementFormDefault"));
            attrQualified = "QUALIFIED".equals(Anno.enumName(el, schema, "attributeFormDefault"));
            checkUri(pkg, pkgNs);
        }
        AnnotationMirror type = Anno.find(t, Anno.JAKARTA + "XmlType");
        String typeNs = pkgNs;
        List<String> propOrder = null;
        if (type != null) {
            String ns = Anno.str(el, type, "namespace");
            if (!ns.equals(JDEFAULT)) {
                typeNs = ns;
            }
            for (String k : List.of("factoryClass", "factoryMethod")) {
                if (Anno.explicit(type, k)) {
                    error(t, type, "@XmlType(" + k + ") is not supported");
                }
            }
            List<String> po = Anno.strings(el, type, "propOrder");
            if (!(po.isEmpty() || (po.size() == 1 && po.get(0).isEmpty()))) {
                propOrder = po;
            }
        }
        AnnotationMirror root = Anno.find(t, Anno.JAKARTA + "XmlRootElement");
        if (root != null) {
            String n = Anno.str(el, root, "name");
            tm.rootLocal = n.equals(JDEFAULT) ? decapitalize(t.getSimpleName().toString()) : n;
            String ns = Anno.str(el, root, "namespace");
            tm.rootNs = ns.equals(JDEFAULT) ? pkgNs : ns;
            checkName(t, tm.rootLocal, "the root element");
        }
        String accessType = accessType(t, pkg);
        Map<String, Member> byProperty = new LinkedHashMap<>();
        for (Element e : t.getEnclosedElements()) {
            if (e.getKind() == ElementKind.FIELD) {
                VariableElement f = (VariableElement) e;
                checkForeign(f, true);
                boolean annotated = !Anno.in(f, Anno.JAKARTA).isEmpty();
                if (f.getModifiers().contains(Modifier.STATIC)) {
                    if (annotated) {
                        error(f, "static fields cannot be mapped");
                    }
                    continue;
                }
                if (Anno.find(f, Anno.JAKARTA + "XmlTransient") != null) {
                    if (Anno.in(f, Anno.JAKARTA).size() > 1) {
                        error(f, "@XmlTransient cannot be combined with other mapping annotations");
                    }
                    continue;
                }
                boolean bound = annotated || (!f.getModifiers().contains(Modifier.TRANSIENT)
                        && (accessType.equals("FIELD") || (accessType.equals("PUBLIC_MEMBER") && f.getModifiers().contains(Modifier.PUBLIC))));
                if (!bound) {
                    continue;
                }
                String prop = f.getSimpleName().toString();
                Member m = jakartaMember(t, tm, f, prop, f.asType(), typeNs, elemQualified, attrQualified);
                if (m != null && byProperty.put(prop, m) != null) {
                    error(f, "property '" + prop + "' is mapped twice");
                }
            } else if (e.getKind() == ElementKind.METHOD) {
                ExecutableElement me = (ExecutableElement) e;
                checkForeign(me, true);
                boolean annotated = !Anno.in(me, Anno.JAKARTA).isEmpty();
                String prop = propertyOf(me);
                if (me.getModifiers().contains(Modifier.STATIC) || prop == null) {
                    if (annotated) {
                        error(me, "mapping annotations on methods are only supported on getters");
                    }
                    continue;
                }
                if (Anno.find(me, Anno.JAKARTA + "XmlTransient") != null) {
                    continue;
                }
                boolean pair = setter(t, prop, me.getReturnType()) != null;
                boolean bound = annotated || (pair && (accessType.equals("PROPERTY")
                        || (accessType.equals("PUBLIC_MEMBER") && me.getModifiers().contains(Modifier.PUBLIC))));
                if (!bound) {
                    continue;
                }
                if (byProperty.containsKey(prop)) {
                    if (annotated || accessType.equals("PROPERTY")) {
                        error(me, "property '" + prop + "' is mapped both as a field and as a property");
                    }
                    continue;
                }
                Member m = jakartaMember(t, tm, me, prop, me.getReturnType(), typeNs, elemQualified, attrQualified);
                if (m != null) {
                    byProperty.put(prop, m);
                }
            }
        }
        for (Member m : byProperty.values()) {
            switch (m.shape) {
                case ATTRIBUTE -> tm.attributes.add(m);
                case TEXT -> {
                    if (tm.text != null) {
                        error(m.source, "more than one @XmlValue member");
                    }
                    tm.text = m;
                }
                default -> tm.elements.add(m);
            }
        }
        if (propOrder != null) {
            List<Member> ordered = new ArrayList<>();
            for (String p : propOrder) {
                Member m = byProperty.get(p);
                if (m == null || m.shape != Shape.ELEMENT) {
                    error(t, type, "@XmlType.propOrder names '" + p + "', which is not a mapped element property");
                } else {
                    ordered.add(m);
                }
            }
            for (Member m : tm.elements) {
                if (!ordered.contains(m)) {
                    error(m.source, "element property '" + m.javaName + "' is missing from @XmlType.propOrder");
                }
            }
            if (ordered.size() == tm.elements.size()) {
                tm.elements.clear();
                tm.elements.addAll(ordered);
            }
        }
        finish(tm);
        return tm;
    }

    private String accessType(TypeElement t, PackageElement pkg) {
        AnnotationMirror a = Anno.find(t, Anno.JAKARTA + "XmlAccessorType");
        if (a == null) {
            a = Anno.find(pkg, Anno.JAKARTA + "XmlAccessorType");
        }
        return a == null ? "PUBLIC_MEMBER" : Anno.enumName(el, a, "value");
    }

    private Member jakartaMember(TypeElement t, TypeModel tm, Element src, String prop, TypeMirror type, String typeNs, boolean elemQ,
                                 boolean attrQ) {
        for (AnnotationMirror m : Anno.in(src, Anno.JAKARTA)) {
            if (!JAKARTA_MEMBER.contains(simple(m))) {
                error(src, m, "@" + simple(m) + " is not supported (see the declared Jakarta subset in docs/interop/jaxb.md)");
            }
        }
        AnnotationMirror xe = Anno.find(src, Anno.JAKARTA + "XmlElement");
        AnnotationMirror xa = Anno.find(src, Anno.JAKARTA + "XmlAttribute");
        AnnotationMirror xv = Anno.find(src, Anno.JAKARTA + "XmlValue");
        AnnotationMirror xw = Anno.find(src, Anno.JAKARTA + "XmlElementWrapper");
        if ((xa != null ? 1 : 0) + (xv != null ? 1 : 0) + (xe != null || xw != null ? 1 : 0) > 1) {
            error(src, "conflicting mapping annotations on '" + prop + "'");
            return null;
        }
        Member m = new Member();
        m.javaName = prop;
        m.source = src;
        if (!access(t, m, src, prop, type)) {
            return null;
        }
        if (!type(m, type, src, true)) {
            return null;
        }
        if (xa != null || xv != null) {
            m.shape = xa != null ? Shape.ATTRIBUTE : Shape.TEXT;
            if (m.list || m.type.category == Category.BOUND) {
                error(src, (xa != null ? "@XmlAttribute" : "@XmlValue") + " requires a simple or enum type (lists: @XmlList is not supported)");
                return null;
            }
            if (xa != null) {
                String n = Anno.str(el, xa, "name");
                m.local = n.equals(JDEFAULT) ? prop : n;
                String ns = Anno.str(el, xa, "namespace");
                m.ns = ns.equals(JDEFAULT) ? (attrQ ? typeNs : "") : ns;
                m.required = Anno.bool(el, xa, "required");
                checkName(src, m.local, "attribute " + prop);
                checkUri(src, m.ns);
            }
            return m;
        }
        m.shape = Shape.ELEMENT;
        m.local = prop;
        m.ns = elemQ ? typeNs : "";
        if (xe != null) {
            String n = Anno.str(el, xe, "name");
            if (!n.equals(JDEFAULT)) {
                m.local = n;
            }
            String ns = Anno.str(el, xe, "namespace");
            if (!ns.equals(JDEFAULT)) {
                m.ns = ns;
            }
            m.required = Anno.bool(el, xe, "required");
            m.nillable = Anno.bool(el, xe, "nillable");
            if (!JNO_DEFAULT.equals(Anno.str(el, xe, "defaultValue"))) {
                error(src, xe, "@XmlElement(defaultValue) is not supported (JAXB applies it to empty elements; semantics not certified)");
            }
            if (Anno.explicit(xe, "type")) {
                error(src, xe, "@XmlElement(type) is not supported");
            }
        }
        checkName(src, m.local, "element " + prop);
        checkUri(src, m.ns);
        if (xw != null) {
            if (!m.list) {
                error(src, xw, "@XmlElementWrapper requires a List<T> property");
                return null;
            }
            String n = Anno.str(el, xw, "name");
            m.wrapLocal = n.equals(JDEFAULT) ? prop : n;
            String ns = Anno.str(el, xw, "namespace");
            m.wrapNs = ns.equals(JDEFAULT) ? (elemQ ? typeNs : "") : ns;
            m.wrapRequired = Anno.bool(el, xw, "required");
            if (Anno.bool(el, xw, "nillable")) {
                error(src, xw, "@XmlElementWrapper(nillable = true) is not supported");
            }
            checkName(src, m.wrapLocal, "wrapper of " + prop);
        }
        if (m.list) {
            if (m.nillable) {
                error(src, "nillable list items are not supported");
            }
            if (m.required && !m.wrapped()) {
                m.minOccurs = 1;
            }
            m.required = false;
        } else if (m.nillable) {
            if (m.type.primitive != null) {
                error(src, "a primitive property cannot be nillable");
            }
            m.nilAsNull = true;
        }
        return m;
    }

    /** JavaBeans decapitalization (as java.beans.Introspector, without depending on java.desktop). */
    static String decapitalize(String s) {
        if (s.isEmpty() || (s.length() > 1 && Character.isUpperCase(s.charAt(1)) && Character.isUpperCase(s.charAt(0)))) {
            return s;
        }
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    static boolean isJavaKeyword(String s) {
        return SourceVersion.isKeyword(s);
    }
}
