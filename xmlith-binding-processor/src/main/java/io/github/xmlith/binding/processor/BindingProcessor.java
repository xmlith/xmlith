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

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.FileObject;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import io.github.xmlith.binding.processor.Model.TypeModel;

/**
 * JSR 269 processor. For every type annotated with {@code @XmlBound} (native) or
 * {@code @XmlRootElement}/{@code @XmlType} (Jakarta subset) it validates the mapping and generates
 * {@code <Type>XmlCodec} in the type's package; per package it generates {@code XmlEngineCodecs} and lists it in
 * {@code META-INF/services/io.github.xmlith.binding.XmlCodecProvider}. Errors are reported at the offending element;
 * no source is generated for a type with errors. Output is deterministic (sorted, no timestamps).
 */
public final class BindingProcessor extends AbstractProcessor {
    private final Set<String> providers = new TreeSet<>();
    private final Set<String> providerPackages = new TreeSet<>();
    private int round;

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of("*");
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment env) {
        round++;
        if (env.processingOver()) {
            writeServices();
            return false;
        }
        List<TypeElement> types = new ArrayList<>();
        for (Element e : env.getRootElements()) {
            collect(e, types);
        }
        types.sort(Comparator.comparing(t -> t.getQualifiedName().toString()));
        Map<String, List<String>> byPackage = new TreeMap<>();
        for (TypeElement t : types) {
            FrontEnd fe = new FrontEnd(processingEnv);
            boolean nat = FrontEnd.isNativeBound(t);
            boolean jak = FrontEnd.isJakartaBound(t);
            TypeModel tm;
            if (nat && jak) {
                fe.error(t, "a type must use either native (@XmlBound) or Jakarta annotations, not both");
                continue;
            } else if (nat) {
                tm = fe.nativeModel(t);
            } else if (jak) {
                tm = fe.jakartaModel(t);
            } else {
                strayNative(fe, t);
                continue;
            }
            if (tm == null || fe.failed) {
                continue;
            }
            tm.rootNamespaces = List.copyOf(reachableNamespaces(tm));
            String source = new Generator(tm).generate();
            String qn = (tm.packageName.isEmpty() ? "" : tm.packageName + ".") + tm.codecName;
            try {
                JavaFileObject f = processingEnv.getFiler().createSourceFile(qn, t);
                try (Writer w = f.openWriter()) {
                    w.write(source);
                }
            } catch (IOException x) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "[xmlith-binding] cannot write " + qn + ": " + x, t);
                continue;
            }
            byPackage.computeIfAbsent(tm.packageName, k -> new ArrayList<>()).add(tm.codecName);
        }
        for (Map.Entry<String, List<String>> e : byPackage.entrySet()) {
            String pkg = e.getKey();
            String name = providerPackages.add(pkg) ? "XmlEngineCodecs" : "XmlEngineCodecs" + round;
            String qn = (pkg.isEmpty() ? "" : pkg + ".") + name;
            String src = Generator.provider(pkg, e.getValue()).replace("class XmlEngineCodecs ", "class " + name + " ");
            try {
                JavaFileObject f = processingEnv.getFiler().createSourceFile(qn);
                try (Writer w = f.openWriter()) {
                    w.write(src);
                }
                providers.add(qn);
            } catch (IOException x) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "[xmlith-binding] cannot write " + qn + ": " + x);
            }
        }
        return false;
    }

    /** Namespaces the graph reachable from {@code root} needs as attribute prefixes (xsi for nil; namespaced attributes). */
    private java.util.SortedSet<String> reachableNamespaces(TypeModel root) {
        java.util.SortedSet<String> out = new TreeSet<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<TypeModel> work = new java.util.ArrayDeque<>(List.of(root));
        seen.add(root.javaName);
        while (!work.isEmpty()) {
            TypeModel t = work.pop();
            for (Model.Member m : t.attributes) {
                if (!m.ns.isEmpty()) {
                    out.add(m.ns);
                }
            }
            for (Model.Member m : t.elements) {
                if (m.nillableBox || m.nilAsNull) {
                    out.add("http://www.w3.org/2001/XMLSchema-instance");
                }
                if (m.type.category == Model.Category.BOUND && seen.add(m.type.javaName)) {
                    FrontEnd q = new FrontEnd(processingEnv);
                    q.quiet = true;
                    TypeModel n = FrontEnd.isNativeBound(m.type.element) ? q.nativeModel(m.type.element) : q.jakartaModel(m.type.element);
                    if (n != null) {
                        work.push(n);
                    }
                }
            }
        }
        return out;
    }

    private static void collect(Element e, List<TypeElement> out) {
        if (e instanceof TypeElement t && (t.getKind() == ElementKind.CLASS || t.getKind() == ElementKind.RECORD
                || t.getKind() == ElementKind.INTERFACE || t.getKind() == ElementKind.ENUM)) {
            if (t.getKind() != ElementKind.ENUM) {
                out.add(t);
            }
            for (Element c : t.getEnclosedElements()) {
                collect(c, out);
            }
        }
    }

    /** Native mapping annotations on a type that is not @XmlBound would be ignored: report them. */
    private static void strayNative(FrontEnd fe, TypeElement t) {
        List<Element> scan = new ArrayList<>(t.getEnclosedElements());
        scan.add(t);
        if (t.getKind() == ElementKind.RECORD) {
            scan.addAll(t.getRecordComponents());
        }
        for (Element e : scan) {
            for (AnnotationMirror m : Anno.in(e, Anno.NATIVE)) {
                fe.error(e, m, "@" + FrontEnd.simple(m) + " is used in " + t.getQualifiedName() + ", which is not annotated @XmlBound");
            }
        }
    }

    private void writeServices() {
        if (providers.isEmpty()) {
            return;
        }
        try {
            FileObject f = processingEnv.getFiler().createResource(StandardLocation.CLASS_OUTPUT, "",
                    "META-INF/services/io.github.xmlith.binding.XmlCodecProvider");
            try (Writer w = f.openWriter()) {
                for (String p : providers) {
                    w.write(p);
                    w.write('\n');
                }
            }
        } catch (IOException x) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "[xmlith-binding] cannot write the provider service file: " + x);
        }
    }
}
