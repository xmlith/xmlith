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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import io.github.xmlith.XmlName;

/** Immutable compiled native schema: global element declarations and their component graph. */
public final class CompiledSchema {
    private final Map<String, Model.ElementDecl> roots;
    private final Map<String, Model.ElementDecl[]> byLocal = new HashMap<>();
    private final List<Model.ComplexType> types;
    private final List<SimpleType> simples;
    private final List<String> documents;
    private final long transitions;
    final int maxCounters;
    final int maxAttributes;

    CompiledSchema(Map<String, Model.ElementDecl> roots, List<Model.ComplexType> types, List<SimpleType> simples, List<String> documents,
                   long transitions) {
        this.roots = roots;
        this.types = types;
        this.simples = simples;
        this.documents = List.copyOf(documents);
        this.transitions = transitions;
        int mc = 0;
        int ma = 0;
        for (Model.ComplexType t : types) {
            if (t.model != null) {
                mc = Math.max(mc, t.model.counters);
            }
            ma = Math.max(ma, t.attrs.length);
        }
        maxCounters = mc;
        maxAttributes = ma;
        for (Model.ElementDecl d : roots.values()) {
            Model.ElementDecl[] old = byLocal.get(d.local);
            Model.ElementDecl[] n = old == null ? new Model.ElementDecl[1] : java.util.Arrays.copyOf(old, old.length + 1);
            n[n.length - 1] = d;
            byLocal.put(d.local, n);
        }
    }

    Model.ElementDecl root(String ns, String local) {
        Model.ElementDecl[] ds = byLocal.get(local);
        if (ds != null) {
            for (Model.ElementDecl d : ds) {
                if (d.ns.equals(ns)) {
                    return d;
                }
            }
        }
        return null;
    }

    public boolean declares(XmlName n) {
        return root(n.namespaceUri(), n.localName()) != null;
    }

    public List<XmlName> globalElements() {
        List<XmlName> r = new ArrayList<>();
        for (Model.ElementDecl d : roots.values()) {
            r.add(new XmlName(d.ns, d.local, ""));
        }
        return r;
    }

    public List<String> documents() {
        return documents;
    }

    /** Canonical deterministic description of the compiled plan (snapshot tests, Deliverable). */
    public String describe() {
        StringBuilder s = new StringBuilder("native-profile NP-1; documents=").append(documents.size()).append("; transitions=")
                .append(transitions).append('\n');
        for (Map.Entry<String, Model.ElementDecl> e : roots.entrySet()) {
            Model.ElementDecl d = e.getValue();
            s.append("element ").append(e.getKey()).append(" : ").append(typeName(d));
            if (d.nillable) {
                s.append(" nillable");
            }
            if (d.value != null) {
                s.append(d.value.fixed ? " fixed=" : " default=").append(d.value.text);
            }
            s.append('\n');
        }
        List<String> lines = new ArrayList<>();
        for (Model.ComplexType t : types) {
            StringBuilder l = new StringBuilder("complexType ").append(t.display()).append(" kind=")
                    .append(new String[] {"empty", "simple", "element", "mixed"}[t.kind]);
            if (t.simple != null) {
                l.append(" simple=").append(t.simple.display());
            }
            for (Model.AttrUse u : t.attrs) {
                l.append(" @{").append(u.ns).append('}').append(u.local).append(u.required ? "!" : "?").append(':').append(u.type.display());
                if (u.value != null) {
                    l.append(u.value.fixed ? "=fixed:" : "=default:").append(u.value.text);
                }
            }
            if (t.model != null) {
                Model.ContentModel m = t.model;
                if (m.all) {
                    l.append(" all(").append(m.allLocal.length).append(" required=").append(Long.bitCount(m.allRequired)).append(')');
                } else {
                    l.append(" automaton(states=").append(m.posDecl.length).append(" transitions=").append(m.transitions())
                            .append(" counters=").append(m.counters);
                    for (int i = 0; i < m.counters; i++) {
                        l.append(" [").append(m.cmin[i]).append(',').append(m.cmax[i] == Long.MAX_VALUE ? "*" : Long.toString(m.cmax[i])).append(']');
                    }
                    l.append(')');
                }
            }
            lines.add(l.toString());
        }
        for (SimpleType t : simples) {
            lines.add("simpleType " + t.describe());
        }
        lines.sort(Comparator.naturalOrder());
        for (String l : lines) {
            s.append(l).append('\n');
        }
        return s.toString();
    }

    private static String typeName(Model.ElementDecl d) {
        if (d.simple != null) {
            return d.simple.display();
        }
        return d.complex.display();
    }
}
