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

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.SchemaDiagnostic;
import io.github.xmlith.validate.SchemaException;
import io.github.xmlith.validate.SchemaLimits;
import io.github.xmlith.validate.SchemaResolver;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationCode;
import io.github.xmlith.validate.internal.ContentModelBuilder.Particle;
import io.github.xmlith.validate.internal.ContentModelBuilder.Reject;
import io.github.xmlith.validate.internal.SimpleType.Lex;
import io.github.xmlith.validate.internal.SimpleType.Prim;

/**
 * Native profile NP-1 compiler (docs/guides/xsd-validation.md). Whitelist reader: every XSD
 * construct outside the profile is reported; nothing is ignored except annotations and foreign attributes.
 * Single-threaded; one instance per compilation.
 */
public final class NativeCompiler {
    static final String XS = XsdNode.XS;
    static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    /** One schema document's context. */
    static final class SchemaDoc {
        XsdNode root;
        String tns;
        boolean qualifiedElements;
        boolean qualifiedAttributes;
        final Set<String> imports = new HashSet<>();
    }

    private final SchemaLoader loader;
    private final SchemaLimits limits;
    private final XmlEngine engine;
    private final ValueChecker checker = new ValueChecker();
    private final List<SchemaDoc> docs = new ArrayList<>();
    private final Map<XsdNode, SchemaDoc> docOf = new IdentityHashMap<>();
    private final Map<String, XsdNode> gElements = new LinkedHashMap<>();
    private final Map<String, XsdNode> gAttributes = new LinkedHashMap<>();
    private final Map<String, XsdNode> gComplex = new LinkedHashMap<>();
    private final Map<String, XsdNode> gSimple = new LinkedHashMap<>();
    private final Map<String, XsdNode> gGroups = new LinkedHashMap<>();
    private final Map<String, XsdNode> gAttrGroups = new LinkedHashMap<>();
    private final Map<XsdNode, Object> memo = new IdentityHashMap<>();
    private final Set<XsdNode> inProgress = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Runnable> post = new ArrayList<>();
    private final Map<Model.ComplexType, Particle> particles = new IdentityHashMap<>();
    private int components;
    private long totalTransitions;

    private NativeCompiler(SchemaResolver resolver, SchemaLimits limits) {
        this.loader = new SchemaLoader(resolver, limits);
        this.limits = limits;
        this.engine = XmlEngine.builder().limits(XmlLimits.builder().maxInputBytes(limits.maxDocumentBytes()).build()).build();
    }

    public static CompiledSchema compile(SchemaSource source, SchemaResolver resolver, SchemaLimits limits) {
        return new NativeCompiler(resolver, limits).run(source);
    }


    private static SchemaException err(XmlErrorCode code, XsdNode n, String msg) {
        return err(code, n, msg, -1);
    }

    private static SchemaException err(XmlErrorCode code, XsdNode n, String msg, long limit) {
        return new SchemaException(List.of(diag(code, n, msg)), limit, null);
    }

    private static SchemaDiagnostic diag(XmlErrorCode code, XsdNode n, String msg) {
        if (n == null) {
            return new SchemaDiagnostic(code, "", -1, -1, "", msg);
        }
        return new SchemaDiagnostic(code, n.doc.systemId(), n.line, n.column, n.where(), msg);
    }

    private static SchemaException invalid(XsdNode n, String msg) {
        return err(XmlErrorCode.SCHEMA_INVALID, n, msg);
    }

    private static SchemaException unsupported(XsdNode n, String msg) {
        return err(XmlErrorCode.SCHEMA_UNSUPPORTED, n, msg);
    }

    private void count(XsdNode n) {
        if (++components > limits.maxComponents()) {
            throw err(XmlErrorCode.SCHEMA_LIMIT, n, "more than " + limits.maxComponents() + " schema components", limits.maxComponents());
        }
    }


    private CompiledSchema run(SchemaSource source) {
        SchemaLoader.Doc main = loader.loadMain(source);
        loadAll(main);
        prescan();
        for (SchemaDoc sd : docs) {
            index(sd);
        }
        try {
            for (XsdNode n : gSimple.values()) {
                simpleType(n);
            }
            for (XsdNode n : gComplex.values()) {
                complexType(n);
            }
            for (XsdNode n : gAttributes.values()) {
                attribute(n, true);
            }
            for (XsdNode n : gAttrGroups.values()) {
                attributeGroup(n, new HashSet<>());
            }
            for (XsdNode n : gGroups.values()) {
                groupDefinition(n, new HashSet<>());
            }
            for (XsdNode n : gElements.values()) {
                element(n, true);
            }
            for (int i = 0; i < post.size(); i++) {
                post.get(i).run();
            }
        } catch (Reject r) {
            throw err(r.code, r.node, r.getMessage(), r.limit);
        }
        Map<String, Model.ElementDecl> roots = new TreeMap<>();
        for (Map.Entry<String, XsdNode> e : gElements.entrySet()) {
            roots.put(e.getKey(), (Model.ElementDecl) memo.get(e.getValue()));
        }
        List<Model.ComplexType> types = new ArrayList<>();
        List<SimpleType> simples = new ArrayList<>();
        for (Object o : memo.values()) {
            if (o instanceof Model.ComplexType ct) {
                types.add(ct);
            } else if (o instanceof SimpleType st) {
                simples.add(st);
            }
        }
        List<String> ids = new ArrayList<>();
        for (SchemaLoader.Doc d : loader.documents()) {
            ids.add(d.systemId());
        }
        return new CompiledSchema(roots, types, simples, ids, totalTransitions);
    }


    private void loadAll(SchemaLoader.Doc main) {
        record Pending(SchemaLoader.Doc doc, String expectTns, boolean include, XsdNode ref) {
        }
        ArrayDeque<Pending> work = new ArrayDeque<>();
        work.add(new Pending(main, null, false, null));
        Map<SchemaLoader.Doc, SchemaDoc> parsed = new IdentityHashMap<>();
        while (!work.isEmpty()) {
            Pending p = work.poll();
            SchemaDoc sd = parsed.get(p.doc);
            if (sd == null) {
                XsdNode root;
                try {
                    root = XsdNode.parse(p.doc, engine);
                } catch (XmlException x) {
                    throw new SchemaException(List.of(new SchemaDiagnostic(x.code(), p.doc.systemId(), x.location().line(), x.location().column(),
                            "", "schema document rejected by the secure parser: " + x.getMessage())), x.limit(), x);
                }
                if (root == null || !root.isXs("schema")) {
                    throw invalid(root, "document element is not xs:schema");
                }
                sd = new SchemaDoc();
                sd.root = root;
                String tns = root.attr("targetNamespace");
                if (tns != null && tns.isEmpty()) {
                    throw invalid(root, "targetNamespace must not be empty");
                }
                sd.tns = tns == null ? "" : tns;
                sd.qualifiedElements = form(root, "elementFormDefault");
                sd.qualifiedAttributes = form(root, "attributeFormDefault");
                allowed(root, "targetNamespace", "elementFormDefault", "attributeFormDefault", "version", "blockDefault", "finalDefault");
                parsed.put(p.doc, sd);
                docs.add(sd);
                mark(root, sd);
                for (XsdNode c : root.children) {
                    if (c.isXs("include")) {
                        allowed(c, "schemaLocation");
                        String loc = c.attr("schemaLocation");
                        if (loc == null) {
                            throw invalid(c, "xs:include requires schemaLocation");
                        }
                        work.add(new Pending(resolve(p.doc, "include", null, loc, c), sd.tns, true, c));
                    } else if (c.isXs("import")) {
                        allowed(c, "namespace", "schemaLocation");
                        String ns = c.attr("namespace");
                        String nsv = ns == null ? "" : ns;
                        if (ns != null && ns.isEmpty()) {
                            throw invalid(c, "import namespace must not be empty");
                        }
                        if (nsv.equals(sd.tns)) {
                            throw invalid(c, "import of the document's own target namespace");
                        }
                        sd.imports.add(nsv);
                        work.add(new Pending(resolve(p.doc, "import", ns, c.attr("schemaLocation"), c), nsv, false, c));
                    }
                }
            }
            if (p.expectTns != null && !sd.tns.equals(p.expectTns)) {
                if (p.include && sd.tns.isEmpty()) {
                    throw unsupported(p.ref, "chameleon include (included document has no target namespace)");
                }
                throw invalid(p.ref, (p.include ? "included" : "imported") + " document's target namespace does not match");
            }
        }
    }

    private SchemaLoader.Doc resolve(SchemaLoader.Doc from, String kind, String ns, String loc, XsdNode at) {
        try {
            return loader.resolve(from, kind, ns, loc);
        } catch (SchemaException e) {
            SchemaDiagnostic d = e.diagnostics().get(0);
            throw new SchemaException(List.of(new SchemaDiagnostic(d.code(), at.doc.systemId(), at.line, at.column, at.where(), d.message())),
                    e.limit(), e);
        }
    }

    private static boolean form(XsdNode n, String attr) {
        String v = n.attr(attr);
        if (v == null) {
            return false;
        }
        v = v.strip();
        if (v.equals("qualified")) {
            return true;
        }
        if (v.equals("unqualified")) {
            return false;
        }
        throw invalid(n, attr + " must be qualified or unqualified");
    }

    private void mark(XsdNode root, SchemaDoc sd) {
        ArrayDeque<XsdNode> st = new ArrayDeque<>();
        st.push(root);
        while (!st.isEmpty()) {
            XsdNode n = st.pop();
            docOf.put(n, sd);
            if (n.depth > limits.maxNestingDepth()) {
                throw err(XmlErrorCode.SCHEMA_LIMIT, n, "schema nesting deeper than " + limits.maxNestingDepth(), limits.maxNestingDepth());
            }
            for (XsdNode c : n.children) {
                st.push(c);
            }
        }
    }


    private static final Set<String> GLOBAL_TYPES = Set.of("ID", "IDREF", "IDREFS", "ENTITY", "ENTITIES", "NOTATION");
    private static final Set<String> UNSUPPORTED_ELEMENTS = Set.of("any", "anyAttribute", "redefine", "notation", "list", "union", "pattern",
            "override", "assert", "assertion", "alternative", "openContent", "defaultOpenContent", "explicitTimezone");
    private static final Set<String> UNSUPPORTED_ATTRIBUTES = Set.of("abstract", "substitutionGroup", "block", "final", "blockDefault",
            "finalDefault", "defaultAttributes", "xpathDefaultNamespace", "targetNamespace@local", "inheritable");
    private static final Set<String> FACETS = Set.of("length", "minLength", "maxLength", "pattern", "enumeration", "whiteSpace",
            "maxInclusive", "maxExclusive", "minInclusive", "minExclusive", "totalDigits", "fractionDigits");

    static final String XML_NS = "http://www.w3.org/XML/1998/namespace";

    /**
     * Attributes the schema for schemas constrains on every schema element: {@code id} (NCName, unique per
     * document), no attributes in the XML Schema namespace, {@code xml:lang} (xs:language) on schema and documentation;
     * documentation and appinfo allow only {@code source}. Content inside documentation/appinfo is not schema content.
     */
    private void schemaAttributes(SchemaDoc sd) {
        Set<String> ids = new HashSet<>();
        ArrayDeque<XsdNode> st = new ArrayDeque<>();
        st.push(sd.root);
        while (!st.isEmpty()) {
            XsdNode n = st.pop();
            if (!n.isXs()) {
                continue;
            }
            for (int i = 0; i < n.attrLocal.length; i++) {
                String ans = n.attrNs[i];
                String a = n.attrLocal[i];
                String v = n.attrValue[i];
                if (ans.equals(XS)) {
                    throw invalid(n, "attribute xs:" + a + " in the XML Schema namespace is not allowed on xs:" + n.local);
                } else if (ans.equals(XML_NS)) {
                    // the schema for schemas declares xml:lang (xs:language) on schema and documentation; elsewhere
                    // xml:* attributes are lax wildcard content, which the reference does not assess
                    if (a.equals("lang") && (n.isXs("schema") || n.isXs("documentation")) && !language(XsdNode.collapse(v))) {
                        throw invalid(n, "xml:lang '" + v + "' is not an xs:language");
                    }
                } else if (ans.isEmpty() && a.equals("id")) {
                    ncname(n, v);
                    if (!ids.add(v)) {
                        throw invalid(n, "duplicate id '" + v + "'");
                    }
                }
            }
            if (n.isXs("documentation") || n.isXs("appinfo")) {
                allowed(n, "source");
                continue;
            }
            for (int i = n.children.size() - 1; i >= 0; i--) {
                st.push(n.children.get(i));
            }
        }
    }

    /** xs:language: [a-zA-Z]{1,8}(-[a-zA-Z0-9]{1,8})* (collapsed). */
    static boolean language(String v) {
        int n = v.length();
        int i = 0;
        boolean first = true;
        while (true) {
            int s = i;
            while (i < n && (asciiLetter(v.charAt(i)) || !first && v.charAt(i) >= '0' && v.charAt(i) <= '9')) {
                i++;
            }
            if (i - s < 1 || i - s > 8) {
                return false;
            }
            if (i == n) {
                return true;
            }
            if (v.charAt(i) != '-') {
                return false;
            }
            i++;
            first = false;
        }
    }

    private static boolean asciiLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private void prescan() {
        for (SchemaDoc sd : docs) {
            schemaAttributes(sd);
        }
        List<SchemaDiagnostic> global = new ArrayList<>();
        List<SchemaDiagnostic> unsup = new ArrayList<>();
        for (SchemaDoc sd : docs) {
            ArrayDeque<XsdNode> st = new ArrayDeque<>();
            st.push(sd.root);
            List<XsdNode> order = new ArrayList<>();
            while (!st.isEmpty()) {
                XsdNode n = st.pop();
                order.add(n);
                if (n.isXs("annotation")) {
                    continue;
                }
                for (int i = n.children.size() - 1; i >= 0; i--) {
                    st.push(n.children.get(i));
                }
            }
            for (XsdNode n : order) {
                if (!n.isXs()) {
                    continue;
                }
                if (n.local.equals("key") || n.local.equals("keyref") || n.local.equals("unique")) {
                    global.add(diag(XmlErrorCode.SCHEMA_NATIVE_REQUIRES_DOCUMENT, n, "identity constraint xs:" + n.local
                            + " is document-wide: use DocumentValidator"));
                    continue;
                }
                if (UNSUPPORTED_ELEMENTS.contains(n.local)) {
                    unsup.add(diag(XmlErrorCode.SCHEMA_UNSUPPORTED, n, "xs:" + n.local + " is outside native profile NP-1"));
                }
                if (n.local.equals("restriction") && n.parent != null && (n.parent.isXs("complexContent") || n.parent.isXs("simpleContent"))) {
                    unsup.add(diag(XmlErrorCode.SCHEMA_UNSUPPORTED, n, "derivation by restriction of a complex type is outside native profile NP-1"));
                }
                for (int i = 0; i < n.attrLocal.length; i++) {
                    if (!n.attrNs[i].isEmpty()) {
                        continue;
                    }
                    String a = n.attrLocal[i];
                    if (UNSUPPORTED_ATTRIBUTES.contains(a)) {
                        unsup.add(diag(XmlErrorCode.SCHEMA_UNSUPPORTED, n, "attribute '" + a + "' is outside native profile NP-1"));
                    }
                    if (a.equals("fixed") && FACETS.contains(n.local)) {
                        unsup.add(diag(XmlErrorCode.SCHEMA_UNSUPPORTED, n, "fixed facets are outside native profile NP-1"));
                    }
                    if (a.equals("type") || a.equals("base") || a.equals("itemType") || a.equals("memberTypes")) {
                        for (String q : n.attrValue[i].strip().split("[ \t\r\n]+")) {
                            String[] qn = qnameOrNull(n, q);
                            if (qn != null && XS.equals(qn[0]) && GLOBAL_TYPES.contains(qn[1])) {
                                global.add(diag(XmlErrorCode.SCHEMA_NATIVE_REQUIRES_DOCUMENT, n, "xs:" + qn[1]
                                        + " has document-wide semantics: use DocumentValidator"));
                            }
                        }
                    }
                }
            }
        }
        if (!global.isEmpty() || !unsup.isEmpty()) {
            List<SchemaDiagnostic> all = new ArrayList<>(global);
            all.addAll(unsup);
            throw new SchemaException(all, -1, null);
        }
    }


    private static String key(String ns, String local) {
        return "{" + ns + "}" + local;
    }

    private void index(SchemaDoc sd) {
        checkNode(sd.root);
        int phase = 0; // 0: includes/imports allowed; 1: definitions
        for (XsdNode c : sd.root.children) {
            checkNode(c);
            if (c.isXs("annotation")) {
                continue;
            }
            if (c.isXs("include") || c.isXs("import")) {
                if (phase > 0) {
                    throw invalid(c, "xs:" + c.local + " must precede all definitions");
                }
                continue;
            }
            phase = 1;
            Map<String, XsdNode> target = switch (c.isXs() ? c.local : "") {
                case "element" -> gElements;
                case "attribute" -> gAttributes;
                case "complexType" -> gComplex;
                case "simpleType" -> gSimple;
                case "group" -> gGroups;
                case "attributeGroup" -> gAttrGroups;
                default -> throw invalid(c, "element <" + c.local + "> is not allowed at the top level of a schema");
            };
            String name = c.attr("name");
            if (name == null) {
                throw invalid(c, "global " + c.local + " requires a name");
            }
            ncname(c, name);
            Map<String, XsdNode> typeSpace = target == gSimple ? gComplex : target == gComplex ? gSimple : null;
            String k = key(sd.tns, name);
            if (target.containsKey(k) || (typeSpace != null && typeSpace.containsKey(k))) {
                throw invalid(c, "duplicate global " + c.local + " '" + name + "'");
            }
            target.put(k, c);
            count(c);
        }
    }

    /** Text and foreign-element checks shared by every schema element. */
    private void checkNode(XsdNode n) {
        if (!n.isXs()) {
            throw invalid(n, "foreign element in schema content");
        }
        if (n.isXs("documentation") || n.isXs("appinfo")) {
            return;
        }
        if (n.text) {
            throw invalid(n, "character content is not allowed in xs:" + n.local);
        }
        if (n.isXs("annotation")) {
            allowed(n);
            for (XsdNode c : n.children) {
                if (!(c.isXs("documentation") || c.isXs("appinfo"))) {
                    throw invalid(c, "xs:annotation may contain only documentation and appinfo");
                }
            }
        }
    }

    private static void allowed(XsdNode n, String... names) {
        outer:
        for (int i = 0; i < n.attrLocal.length; i++) {
            if (!n.attrNs[i].isEmpty() || n.attrLocal[i].equals("id")) {
                continue; // foreign attributes and id: schemaAttributes()
            }
            for (String a : names) {
                if (a.equals(n.attrLocal[i])) {
                    continue outer;
                }
            }
            throw invalid(n, "attribute '" + n.attrLocal[i] + "' is not allowed on xs:" + n.local);
        }
    }

    private static void ncname(XsdNode n, String v) {
        if (v.isEmpty()) {
            throw invalid(n, "empty name");
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c >= 0x80) {
                throw unsupported(n, "non-ASCII component names are outside native profile NP-1");
            }
            boolean start = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
            boolean ok = start || (i > 0 && ((c >= '0' && c <= '9') || c == '.' || c == '-'));
            if (!ok) {
                throw invalid(n, "'" + v + "' is not an NCName");
            }
        }
    }

    private static String[] qnameOrNull(XsdNode n, String v) {
        String s = v.strip();
        int colon = s.indexOf(':');
        String prefix = colon < 0 ? "" : s.substring(0, colon);
        String local = colon < 0 ? s : s.substring(colon + 1);
        String uri = n.scope.get(prefix);
        if (uri == null) {
            if (!prefix.isEmpty()) {
                return null;
            }
            uri = "";
        }
        return new String[] {uri, local};
    }

    /** Resolves a QName-valued attribute (src-resolve: foreign namespaces must be imported). */
    private String[] qname(XsdNode n, String v) {
        String[] q = qnameOrNull(n, v);
        if (q == null) {
            throw invalid(n, "QName '" + v.strip() + "' uses an undeclared prefix");
        }
        ncname(n, q[1]);
        SchemaDoc sd = docOf.get(n);
        if (!q[0].equals(XS) && !q[0].equals(sd.tns) && !sd.imports.contains(q[0])) {
            throw invalid(n, "reference to namespace '" + q[0] + "' without xs:import (src-resolve.4.2)");
        }
        return q;
    }

    private List<XsdNode> content(XsdNode n) {
        List<XsdNode> r = new ArrayList<>(n.children.size());
        for (int i = 0; i < n.children.size(); i++) {
            XsdNode c = n.children.get(i);
            checkNode(c);
            if (c.isXs("annotation")) {
                if (i != 0) {
                    throw invalid(c, "xs:annotation must be the first child");
                }
                continue;
            }
            r.add(c);
        }
        return r;
    }


    private static final Map<String, SimpleType> BUILTINS = new HashMap<>();
    private static final Set<String> UNSUPPORTED_BUILTINS = Set.of("anyURI", "QName", "duration", "gYear", "gYearMonth", "gMonth",
            "gMonthDay", "gDay", "hexBinary", "base64Binary", "NMTOKENS", "dateTimeStamp", "dayTimeDuration", "yearMonthDuration");

    private static SimpleType bi(String name, SimpleType base, Prim prim, Lex lex, int ws, String min, String max) {
        SimpleType.Builder b = SimpleType.builder(base);
        b.ns = XS;
        b.name = name;
        b.builtin = name;
        if (base == null) {
            b.prim = prim;
        }
        if (lex != null) {
            b.lex = lex;
        }
        b.ws = ws;
        if (lex == Lex.INTEGER) {
            b.fractionDigits = 0;
            b.fractionFixed = true;
        }
        if (min != null) {
            b.min = Dec.of(min);
            b.minInclusive = true;
        }
        if (max != null) {
            b.max = Dec.of(max);
            b.maxInclusive = true;
        }
        SimpleType t = b.build();
        BUILTINS.put(name, t);
        return t;
    }

    static {
        int c = SimpleType.COLLAPSE;
        bi("anySimpleType", null, Prim.ANY, null, SimpleType.PRESERVE, null, null);
        SimpleType str = bi("string", null, Prim.STRING, null, SimpleType.PRESERVE, null, null);
        SimpleType ns = bi("normalizedString", str, null, null, SimpleType.REPLACE, null, null);
        SimpleType tok = bi("token", ns, null, null, c, null, null);
        bi("language", tok, null, Lex.LANGUAGE, c, null, null);
        bi("NMTOKEN", tok, null, Lex.NMTOKEN, c, null, null);
        SimpleType name = bi("Name", tok, null, Lex.NAME, c, null, null);
        bi("NCName", name, null, Lex.NCNAME, c, null, null);
        bi("boolean", null, Prim.BOOLEAN, null, c, null, null);
        SimpleType dec = bi("decimal", null, Prim.DECIMAL, null, c, null, null);
        SimpleType integer = bi("integer", dec, null, Lex.INTEGER, c, null, null);
        SimpleType npi = bi("nonPositiveInteger", integer, null, null, c, null, "0");
        bi("negativeInteger", npi, null, null, c, null, "-1");
        SimpleType lng = bi("long", integer, null, null, c, "-9223372036854775808", "9223372036854775807");
        SimpleType in = bi("int", lng, null, null, c, "-2147483648", "2147483647");
        SimpleType sh = bi("short", in, null, null, c, "-32768", "32767");
        bi("byte", sh, null, null, c, "-128", "127");
        SimpleType nni = bi("nonNegativeInteger", integer, null, null, c, "0", null);
        SimpleType ul = bi("unsignedLong", nni, null, null, c, "0", "18446744073709551615");
        SimpleType ui = bi("unsignedInt", ul, null, null, c, "0", "4294967295");
        SimpleType us = bi("unsignedShort", ui, null, null, c, "0", "65535");
        bi("unsignedByte", us, null, null, c, "0", "255");
        bi("positiveInteger", nni, null, null, c, "1", null);
        bi("float", null, Prim.FLOAT, null, c, null, null);
        bi("double", null, Prim.DOUBLE, null, c, null, null);
        bi("date", null, Prim.DATE, null, c, null, null);
        bi("dateTime", null, Prim.DATETIME, null, c, null, null);
        bi("time", null, Prim.TIME, null, c, null, null);
    }

    static SimpleType builtin(String local) {
        return BUILTINS.get(local);
    }


    /** A SimpleType or a ComplexType (possibly a shell under construction). */
    private Object type(XsdNode at, String qnameValue) {
        String[] q = qname(at, qnameValue);
        if (q[0].equals(XS)) {
            SimpleType b = BUILTINS.get(q[1]);
            if (b != null) {
                return b;
            }
            if (q[1].equals("anyType")) {
                throw unsupported(at, "xs:anyType (unconstrained content) is outside native profile NP-1");
            }
            if (UNSUPPORTED_BUILTINS.contains(q[1])) {
                throw unsupported(at, "built-in type xs:" + q[1] + " is outside native profile NP-1");
            }
            throw invalid(at, "unknown built-in type xs:" + q[1]);
        }
        XsdNode s = gSimple.get(key(q[0], q[1]));
        if (s != null) {
            return simpleType(s);
        }
        XsdNode c = gComplex.get(key(q[0], q[1]));
        if (c != null) {
            return complexType(c);
        }
        throw invalid(at, "type '" + qnameValue.strip() + "' is not defined");
    }

    private SimpleType simpleTypeRef(XsdNode at, String qnameValue) {
        Object t = type(at, qnameValue);
        if (!(t instanceof SimpleType st)) {
            throw invalid(at, "'" + qnameValue.strip() + "' is a complex type where a simple type is required");
        }
        return st;
    }


    SimpleType simpleType(XsdNode n) {
        Object m = memo.get(n);
        if (m != null) {
            return (SimpleType) m;
        }
        if (!inProgress.add(n)) {
            throw invalid(n, "circular simple type derivation");
        }
        boolean global = n.parent != null && n.parent.isXs("schema");
        if (global) {
            allowed(n, "name");
        } else {
            allowed(n);
            count(n);
        }
        List<XsdNode> cs = content(n);
        if (cs.size() != 1 || !cs.get(0).isXs("restriction")) {
            throw invalid(n, "xs:simpleType requires exactly one xs:restriction (list/union are outside NP-1)");
        }
        XsdNode r = cs.get(0);
        allowed(r, "base");
        List<XsdNode> rc = content(r);
        SimpleType base;
        int fi = 0;
        if (r.has("base")) {
            if (!rc.isEmpty() && rc.get(0).isXs("simpleType")) {
                throw invalid(r, "restriction has both a base attribute and an anonymous base type");
            }
            base = simpleTypeRef(r, r.attr("base"));
        } else {
            if (rc.isEmpty() || !rc.get(0).isXs("simpleType")) {
                throw invalid(r, "restriction requires a base type");
            }
            base = simpleType(rc.get(0));
            fi = 1;
        }
        if (base.prim == Prim.ANY) {
            throw unsupported(r, "restriction of xs:anySimpleType is outside native profile NP-1");
        }
        SimpleType.Builder b = SimpleType.builder(base);
        if (global) {
            b.ns = docOf.get(n).tns;
            b.name = n.attr("name");
        }
        facets(b, base, rc.subList(fi, rc.size()));
        SimpleType t = b.build();
        memo.put(n, t);
        inProgress.remove(n);
        return t;
    }

    private static boolean applicable(Prim p, String facet) {
        return switch (facet) {
            case "whiteSpace", "enumeration" -> p != Prim.BOOLEAN || facet.equals("whiteSpace");
            case "length", "minLength", "maxLength" -> p == Prim.STRING;
            case "totalDigits", "fractionDigits" -> p == Prim.DECIMAL;
            case "minInclusive", "maxInclusive", "minExclusive", "maxExclusive" -> p == Prim.DECIMAL || p == Prim.FLOAT || p == Prim.DOUBLE
                    || p == Prim.DATE || p == Prim.DATETIME || p == Prim.TIME;
            default -> false;
        };
    }

    private void facets(SimpleType.Builder b, SimpleType base, List<XsdNode> fs) {
        Map<String, XsdNode> seen = new HashMap<>();
        List<XsdNode> enums = new ArrayList<>();
        for (XsdNode f : fs) {
            if (!f.isXs() || !FACETS.contains(f.local)) {
                throw invalid(f, "xs:" + f.local + " is not a facet");
            }
            allowed(f, "value", "fixed");
            content(f).forEach(x -> {
                throw invalid(x, "facets contain only annotations");
            });
            if (f.attr("value") == null) {
                throw invalid(f, "facet requires a value");
            }
            if (!applicable(base.prim, f.local)) {
                throw invalid(f, "facet " + f.local + " does not apply to " + base.builtin);
            }
            if ((base.prim == Prim.DATE || base.prim == Prim.DATETIME || base.prim == Prim.TIME) && !f.local.equals("whiteSpace")) {
                throw unsupported(f, "facet " + f.local + " on date/time types is outside native profile NP-1");
            }
            if (f.local.equals("enumeration")) {
                enums.add(f);
            } else if (seen.put(f.local, f) != null) {
                throw invalid(f, "facet " + f.local + " specified twice");
            }
        }
        XsdNode ws = seen.get("whiteSpace");
        if (ws != null) {
            String v = ws.attr("value").strip();
            int w = switch (v) {
                case "preserve" -> SimpleType.PRESERVE;
                case "replace" -> SimpleType.REPLACE;
                case "collapse" -> SimpleType.COLLAPSE;
                default -> throw invalid(ws, "whiteSpace must be preserve, replace or collapse");
            };
            if (base.prim != Prim.STRING && base.prim != Prim.ANY && w != SimpleType.COLLAPSE) {
                throw invalid(ws, "whiteSpace of " + base.builtin + " is fixed to collapse");
            }
            if (w < base.ws) {
                throw invalid(ws, "whiteSpace cannot be weaker than the base type's");
            }
            b.ws = w;
        }
        XsdNode len = seen.get("length");
        XsdNode minL = seen.get("minLength");
        XsdNode maxL = seen.get("maxLength");
        if (len != null && (minL != null || maxL != null || base.minLength >= 0 || base.maxLength >= 0)
                || (len == null && base.length >= 0 && (minL != null || maxL != null))) {
            throw unsupported(len != null ? len : minL != null ? minL : maxL, "length combined with minLength/maxLength is outside NP-1");
        }
        if (len != null) {
            long v = nonNegative(len);
            if (base.length >= 0 && v != base.length) {
                throw invalid(len, "length differs from the base type's length");
            }
            b.length = v;
        }
        if (minL != null) {
            long v = nonNegative(minL);
            if (base.minLength >= 0 && v < base.minLength) {
                throw invalid(minL, "minLength below the base type's minLength");
            }
            if (base.maxLength >= 0 && v > base.maxLength) {
                throw invalid(minL, "minLength above the base type's maxLength");
            }
            b.minLength = v;
        }
        if (maxL != null) {
            long v = nonNegative(maxL);
            if (base.maxLength >= 0 && v > base.maxLength) {
                throw invalid(maxL, "maxLength above the base type's maxLength");
            }
            if (base.minLength >= 0 && v < base.minLength) {
                throw invalid(maxL, "maxLength below the base type's minLength");
            }
            b.maxLength = v;
        }
        if (b.minLength >= 0 && b.maxLength >= 0 && b.minLength > b.maxLength) {
            throw invalid(minL != null ? minL : maxL, "minLength greater than maxLength");
        }
        XsdNode td = seen.get("totalDigits");
        XsdNode fd = seen.get("fractionDigits");
        if (td != null) {
            long v = nonNegative(td);
            if (v == 0) {
                throw invalid(td, "totalDigits must be positive");
            }
            if (base.totalDigits >= 0 && v > base.totalDigits) {
                throw invalid(td, "totalDigits above the base type's totalDigits");
            }
            b.totalDigits = v;
        }
        if (fd != null) {
            long v = nonNegative(fd);
            if (base.fractionFixed && v != base.fractionDigits) {
                throw invalid(fd, "fractionDigits of " + base.builtin + " is fixed to " + base.fractionDigits);
            }
            if (base.fractionDigits >= 0 && v > base.fractionDigits) {
                throw invalid(fd, "fractionDigits above the base type's fractionDigits");
            }
            b.fractionDigits = v;
        }
        if (b.totalDigits >= 0 && b.fractionDigits > b.totalDigits) {
            throw invalid(fd != null ? fd : td, "fractionDigits greater than totalDigits");
        }
        bounds(b, base, seen);
        if (!enums.isEmpty()) {
            if (enums.size() > limits.maxEnumerationValues()) {
                throw err(XmlErrorCode.SCHEMA_LIMIT, enums.get(0), "more than " + limits.maxEnumerationValues() + " enumeration values",
                        limits.maxEnumerationValues());
            }
            List<byte[]> eb = new ArrayList<>();
            List<Dec> ed = new ArrayList<>();
            List<Double> ef = new ArrayList<>();
            // enumeration literals are values of the base type: normalized by the base's whitespace rule, not by a
            // stricter whiteSpace facet of the type being defined
            SimpleType wsBase = base;
            for (XsdNode e : enums) {
                String lit = e.attr("value");
                literal(e, lit);
                byte[] raw = lit.getBytes(StandardCharsets.UTF_8);
                ValidationCode vc = checker.check(wsBase, raw, 0, raw.length);
                if (vc != null) {
                    if (vc.isRefusal()) {
                        throw unsupported(e, "enumeration value outside the native value range (" + checker.constraint + ")");
                    }
                    throw invalid(e, "enumeration value is not valid for the base type (" + checker.constraint + ")");
                }
                switch (base.prim) {
                    case DECIMAL -> ed.add(checker.lastDecimal().freeze());
                    case FLOAT, DOUBLE -> ef.add(ValueChecker.floatValue(checker.vb, checker.vo, checker.vl, base.prim == Prim.FLOAT));
                    default -> eb.add(java.util.Arrays.copyOfRange(checker.vb, checker.vo, checker.vo + checker.vl));
                }
            }
            b.enumBytes = null;
            b.enumDec = null;
            b.enumDbl = null;
            switch (base.prim) {
                case DECIMAL -> b.enumDec = ed.toArray(new Dec[0]);
                case FLOAT, DOUBLE -> {
                    b.enumDbl = new double[ef.size()];
                    for (int i = 0; i < ef.size(); i++) {
                        b.enumDbl[i] = ef.get(i);
                    }
                }
                default -> b.enumBytes = eb.toArray(new byte[0][]);
            }
        }
    }

    private void literal(XsdNode n, String v) {
        if (v.codePointCount(0, v.length()) > limits.maxLiteralLength()) {
            throw err(XmlErrorCode.SCHEMA_LIMIT, n, "literal longer than " + limits.maxLiteralLength() + " characters", limits.maxLiteralLength());
        }
    }

    private long nonNegative(XsdNode f) {
        String v = f.attr("value").strip();
        literal(f, v);
        if (v.startsWith("+")) {
            v = v.substring(1);
        }
        if (v.isEmpty()) {
            throw invalid(f, f.local + " must be a non-negative integer");
        }
        long r = 0;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                throw invalid(f, f.local + " must be a non-negative integer");
            }
            r = r > (Long.MAX_VALUE - 9) / 10 ? Long.MAX_VALUE : r * 10 + (c - '0');
        }
        return r;
    }

    private void bounds(SimpleType.Builder b, SimpleType base, Map<String, XsdNode> seen) {
        XsdNode minI = seen.get("minInclusive");
        XsdNode minE = seen.get("minExclusive");
        XsdNode maxI = seen.get("maxInclusive");
        XsdNode maxE = seen.get("maxExclusive");
        if (minI != null && minE != null) {
            throw invalid(minE, "minInclusive and minExclusive together");
        }
        if (maxI != null && maxE != null) {
            throw invalid(maxE, "maxInclusive and maxExclusive together");
        }
        XsdNode mn = minI != null ? minI : minE;
        XsdNode mx = maxI != null ? maxI : maxE;
        if (mn == null && mx == null) {
            return;
        }
        boolean dec = base.prim == Prim.DECIMAL;
        if (mn != null) {
            Object v = bound(base, mn);
            if (dec) {
                b.min = (Dec) v;
                b.minInclusive = minI != null;
            } else {
                b.dmin = (Double) v;
                b.hasDmin = true;
                b.dminInclusive = minI != null;
            }
        }
        if (mx != null) {
            Object v = bound(base, mx);
            if (dec) {
                b.max = (Dec) v;
                b.maxInclusive = maxI != null;
            } else {
                b.dmax = (Double) v;
                b.hasDmax = true;
                b.dmaxInclusive = maxI != null;
            }
        }
        // min <= max rules (minInclusive <= maxInclusive; any exclusive pairing strict except minExclusive <= maxExclusive)
        // only between facets of the same derivation step; a new bound is checked against inherited ones by being a
        // valid value of the base type (bound()), as XSD 1.0 maxExclusive-valid-restriction etc. and the reference
        if (mn != null && mx != null) {
            int c = dec ? Dec.compare(b.min, b.max) : Double.compare(b.dmin, b.dmax);
            boolean minInc = dec ? b.minInclusive : b.dminInclusive;
            boolean maxInc = dec ? b.maxInclusive : b.dmaxInclusive;
            boolean bad = (minInc && maxInc) || (!minInc && !maxInc) ? c > 0 : c >= 0;
            if (bad) {
                throw invalid(mn != null ? mn : mx, "lower bound greater than upper bound");
            }
        }
    }

    private Object bound(SimpleType base, XsdNode f) {
        String lit = f.attr("value");
        literal(f, lit);
        byte[] raw = lit.getBytes(StandardCharsets.UTF_8);
        ValidationCode vc = checker.check(base, raw, 0, raw.length);
        if (vc != null) {
            throw vc.isRefusal() ? unsupported(f, "bound outside the native value range")
                    : invalid(f, f.local + " value is not valid for the base type (" + checker.constraint + ")");
        }
        if (base.prim == Prim.DECIMAL) {
            return checker.lastDecimal().freeze();
        }
        double d = ValueChecker.floatValue(checker.vb, checker.vo, checker.vl, base.prim == Prim.FLOAT);
        if (Double.isNaN(d)) {
            throw unsupported(f, "NaN bounds are outside native profile NP-1");
        }
        return d;
    }


    private Model.Value value(SimpleType t, String literal, boolean fixed, XsdNode n) {
        literal(n, literal);
        if (fixed && (t.prim == Prim.DATE || t.prim == Prim.DATETIME || t.prim == Prim.TIME || t.prim == Prim.ANY)) {
            throw unsupported(n, "fixed values of " + t.builtin + " are outside native profile NP-1");
        }
        byte[] raw = literal.getBytes(StandardCharsets.UTF_8);
        ValidationCode vc = checker.check(t, raw, 0, raw.length);
        if (vc != null) {
            throw vc.isRefusal() ? unsupported(n, "default/fixed value outside the native value range")
                    : invalid(n, (fixed ? "fixed" : "default") + " value is not valid for its type (" + checker.constraint + ")");
        }
        byte[] norm = java.util.Arrays.copyOfRange(checker.vb, checker.vo, checker.vo + checker.vl);
        Dec d = t.prim == Prim.DECIMAL ? checker.lastDecimal().freeze() : null;
        double dbl = t.prim == Prim.FLOAT || t.prim == Prim.DOUBLE ? ValueChecker.floatValue(norm, 0, norm.length, t.prim == Prim.FLOAT) : 0;
        int bool = t.prim == Prim.BOOLEAN ? checker.bool() : -1;
        return new Model.Value(fixed, norm, d, dbl, bool, literal);
    }

    private static boolean booleanAttr(XsdNode n, String name) {
        String v = n.attr(name);
        if (v == null) {
            return false;
        }
        return switch (v.strip()) {
            case "true", "1" -> true;
            case "false", "0" -> false;
            default -> throw invalid(n, name + " must be a boolean");
        };
    }


    private long occurs(XsdNode n, String attr, boolean max) {
        String v = n.attr(attr);
        if (v == null) {
            return 1;
        }
        v = v.strip();
        if (max && v.equals("unbounded")) {
            return Long.MAX_VALUE;
        }
        if (v.startsWith("+")) {
            v = v.substring(1);
        }
        if (v.isEmpty()) {
            throw invalid(n, attr + " must be a non-negative integer" + (max ? " or unbounded" : ""));
        }
        long r = 0;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                throw invalid(n, attr + " must be a non-negative integer" + (max ? " or unbounded" : ""));
            }
            r = r > (Long.MAX_VALUE - 10) / 10 ? Long.MAX_VALUE - 1 : r * 10 + (c - '0');
        }
        if (r > Integer.MAX_VALUE) {
            throw unsupported(n, attr + " above 2147483647 (the reference provider rejects it; oracle difference OD-V04)");
        }
        return r;
    }

    Model.ElementDecl element(XsdNode n, boolean global) {
        Object m = memo.get(n);
        if (m != null) {
            return (Model.ElementDecl) m;
        }
        SchemaDoc sd = docOf.get(n);
        if (global) {
            allowed(n, "name", "type", "nillable", "default", "fixed");
        } else if (n.has("ref")) {
            allowed(n, "ref", "minOccurs", "maxOccurs");
            if (!content(n).isEmpty()) {
                throw invalid(n, "element reference with content");
            }
            String[] q = qname(n, n.attr("ref"));
            XsdNode g = gElements.get(key(q[0], q[1]));
            if (g == null) {
                throw invalid(n, "referenced element is not declared");
            }
            Model.ElementDecl d = element(g, true);
            memo.put(n, d);
            return d;
        } else {
            allowed(n, "name", "type", "minOccurs", "maxOccurs", "nillable", "default", "fixed", "form");
            count(n);
        }
        String name = n.attr("name");
        if (name == null) {
            throw invalid(n, "element requires a name");
        }
        ncname(n, name);
        Model.ElementDecl d = new Model.ElementDecl();
        d.local = name;
        d.global = global;
        boolean q = global || (n.has("form") ? form(n, "form") : sd.qualifiedElements);
        d.ns = q ? sd.tns : "";
        memo.put(n, d);
        d.nillable = booleanAttr(n, "nillable");
        List<XsdNode> cs = content(n);
        XsdNode anon = null;
        for (XsdNode c : cs) {
            if ((c.isXs("simpleType") || c.isXs("complexType")) && anon == null) {
                anon = c;
            } else {
                throw invalid(c, "unexpected xs:" + c.local + " in an element declaration");
            }
        }
        if (anon != null && n.has("type")) {
            throw invalid(n, "element has both a type attribute and an anonymous type");
        }
        Object t;
        if (anon != null) {
            t = anon.isXs("simpleType") ? simpleType(anon) : complexType(anon);
        } else if (n.has("type")) {
            t = type(n, n.attr("type"));
            String[] tq = qname(n, n.attr("type"));
            d.typeNs = tq[0];
            d.typeLocal = tq[1];
        } else {
            throw unsupported(n, "element without a type (xs:anyType content) is outside native profile NP-1");
        }
        if (t instanceof SimpleType st) {
            d.simple = st;
        } else {
            d.complex = (Model.ComplexType) t;
        }
        String def = n.attr("default");
        String fix = n.attr("fixed");
        if (def != null && fix != null) {
            throw invalid(n, "element has both default and fixed");
        }
        if (def != null || fix != null) {
            post.add(() -> {
                SimpleType vt = d.valueType();
                if (vt == null) {
                    if (d.complex.kind == Model.ComplexType.MIXED) {
                        throw unsupported(n, "default/fixed on mixed content is outside native profile NP-1");
                    }
                    throw invalid(n, "default/fixed requires simple content");
                }
                d.value = value(vt, def != null ? def : fix, fix != null, n);
            });
        }
        return d;
    }


    private Model.AttrUse attribute(XsdNode n, boolean global) {
        Object m = memo.get(n);
        if (m != null) {
            return m == PROHIBITED ? null : (Model.AttrUse) m;
        }
        SchemaDoc sd = docOf.get(n);
        Model.AttrUse u = new Model.AttrUse();
        String use = n.attr("use");
        String def = n.attr("default");
        String fix = n.attr("fixed");
        if (global) {
            allowed(n, "name", "type", "default", "fixed");
        } else if (n.has("ref")) {
            allowed(n, "ref", "use", "default", "fixed");
        } else {
            allowed(n, "name", "type", "use", "default", "fixed", "form");
            count(n);
        }
        if (def != null && fix != null) {
            throw invalid(n, "attribute has both default and fixed");
        }
        String useV = use == null ? "optional" : use.strip();
        if (!useV.equals("optional") && !useV.equals("required") && !useV.equals("prohibited")) {
            throw invalid(n, "use must be optional, required or prohibited");
        }
        if (def != null && !useV.equals("optional")) {
            throw invalid(n, "an attribute with a default must be optional");
        }
        u.required = useV.equals("required");
        List<XsdNode> cs = content(n);
        if (n.has("ref")) {
            if (!cs.isEmpty()) {
                throw invalid(n, "attribute reference with content");
            }
            String[] q = qname(n, n.attr("ref"));
            XsdNode g = gAttributes.get(key(q[0], q[1]));
            if (g == null) {
                throw invalid(n, "referenced attribute is not declared");
            }
            Model.AttrUse gu = attribute(g, true);
            u.ns = gu.ns;
            u.local = gu.local;
            u.type = gu.type;
            u.value = gu.value;
            if (gu.value != null && gu.value.fixed) {
                if (def != null) {
                    throw invalid(n, "default on a reference to a fixed attribute");
                }
                if (fix != null) {
                    Model.Value lv = value(u.type, fix, true, n);
                    if (!java.util.Arrays.equals(lv.norm, gu.value.norm) && !sameValue(u.type, lv, gu.value)) {
                        throw invalid(n, "fixed value differs from the referenced attribute's fixed value");
                    }
                }
            } else if (def != null || fix != null) {
                u.value = value(u.type, def != null ? def : fix, fix != null, n);
            }
        } else {
            String name = n.attr("name");
            if (name == null) {
                throw invalid(n, "attribute requires a name");
            }
            ncname(n, name);
            if (name.equals("xmlns")) {
                throw invalid(n, "attribute name xmlns is reserved");
            }
            boolean q = global || (n.has("form") ? form(n, "form") : sd.qualifiedAttributes);
            u.ns = q ? sd.tns : "";
            if (XSI.equals(u.ns)) {
                throw invalid(n, "attributes in the schema-instance namespace cannot be declared");
            }
            u.local = name;
            XsdNode anon = null;
            for (XsdNode c : cs) {
                if (c.isXs("simpleType") && anon == null) {
                    anon = c;
                } else {
                    throw invalid(c, "unexpected xs:" + c.local + " in an attribute declaration");
                }
            }
            if (anon != null && n.has("type")) {
                throw invalid(n, "attribute has both a type attribute and an anonymous type");
            }
            u.type = anon != null ? simpleType(anon) : n.has("type") ? simpleTypeRef(n, n.attr("type")) : BUILTINS.get("anySimpleType");
            if (def != null || fix != null) {
                u.value = value(u.type, def != null ? def : fix, fix != null, n);
            }
        }
        memo.put(n, useV.equals("prohibited") ? PROHIBITED : u);
        return useV.equals("prohibited") ? null : u;
    }

    private static final Model.AttrUse PROHIBITED = new Model.AttrUse();

    private static boolean sameValue(SimpleType t, Model.Value a, Model.Value b) {
        return switch (t.prim) {
            case DECIMAL -> Dec.compare(a.dec, b.dec) == 0;
            case FLOAT, DOUBLE -> ValueChecker.sameFloat(a.dbl, b.dbl);
            case BOOLEAN -> a.bool == b.bool;
            default -> java.util.Arrays.equals(a.norm, b.norm);
        };
    }

    private void attributeGroup(XsdNode n, Set<XsdNode> stack) {
        attributeGroupUses(n, stack, new ArrayList<>());
    }

    private void attributeGroupUses(XsdNode n, Set<XsdNode> stack, List<Model.AttrUse> out) {
        boolean global = n.parent != null && n.parent.isXs("schema");
        if (!global) {
            allowed(n, "ref");
            if (!content(n).isEmpty()) {
                throw invalid(n, "attributeGroup reference with content");
            }
            String[] q = qname(n, n.attr("ref") == null ? "" : n.attr("ref"));
            XsdNode g = gAttrGroups.get(key(q[0], q[1]));
            if (g == null) {
                throw invalid(n, "referenced attributeGroup is not defined");
            }
            attributeGroupUses(g, stack, out);
            return;
        }
        allowed(n, "name");
        if (!stack.add(n)) {
            throw invalid(n, "circular attributeGroup reference");
        }
        attributeChildren(content(n), stack, out, n);
        stack.remove(n);
    }

    private void attributeChildren(List<XsdNode> cs, Set<XsdNode> stack, List<Model.AttrUse> out, XsdNode owner) {
        for (XsdNode c : cs) {
            if (c.isXs("attribute")) {
                Model.AttrUse u = attribute(c, false);
                if (u != null) {
                    out.add(u);
                }
            } else if (c.isXs("attributeGroup")) {
                attributeGroupUses(c, stack, out);
            } else {
                throw invalid(c, "unexpected xs:" + c.local + " where attributes are expected");
            }
        }
    }


    private Particle groupDefinition(XsdNode g, Set<XsdNode> stack) {
        allowed(g, "name");
        if (!stack.add(g)) {
            throw invalid(g, "circular model group reference");
        }
        List<XsdNode> cs = content(g);
        if (cs.size() != 1 || !(cs.get(0).isXs("sequence") || cs.get(0).isXs("choice") || cs.get(0).isXs("all"))) {
            throw invalid(g, "a model group definition contains exactly one sequence, choice or all");
        }
        XsdNode m = cs.get(0);
        if (m.has("minOccurs") || m.has("maxOccurs")) {
            throw invalid(m, "the model group of a group definition cannot have minOccurs/maxOccurs");
        }
        Particle p = particle(m, stack, 1, 1);
        stack.remove(g);
        return p;
    }

    private Particle particle(XsdNode n, Set<XsdNode> groups, long minOverride, long maxOverride) {
        long min = minOverride >= 0 ? minOverride : occurs(n, "minOccurs", false);
        long max = maxOverride >= 0 ? maxOverride : occurs(n, "maxOccurs", true);
        if (min > max) {
            throw invalid(n, "minOccurs greater than maxOccurs");
        }
        if (n.isXs("element")) {
            return new Particle(ContentModelBuilder.LEAF, min, max, List.of(), element(n, false), n);
        }
        if (n.isXs("group")) {
            allowed(n, "ref", "minOccurs", "maxOccurs");
            if (!content(n).isEmpty()) {
                throw invalid(n, "group reference with content");
            }
            if (n.attr("ref") == null) {
                throw invalid(n, "local group requires ref");
            }
            String[] q = qname(n, n.attr("ref"));
            XsdNode g = gGroups.get(key(q[0], q[1]));
            if (g == null) {
                throw invalid(n, "referenced group is not defined");
            }
            Particle body = groupDefinition(g, groups);
            return new Particle(body.kind, min, max, body.kids, null, n);
        }
        int kind = n.isXs("sequence") ? ContentModelBuilder.SEQ : n.isXs("choice") ? ContentModelBuilder.CHOICE : n.isXs("all")
                ? ContentModelBuilder.ALL : -1;
        if (kind < 0) {
            throw invalid(n, "xs:" + n.local + " is not a particle");
        }
        allowed(n, "minOccurs", "maxOccurs");
        List<Particle> kids = new ArrayList<>();
        for (XsdNode c : content(n)) {
            if (kind == ContentModelBuilder.ALL && !c.isXs("element")) {
                throw invalid(c, "xs:all may contain only element declarations");
            }
            if (!(c.isXs("element") || c.isXs("group") || c.isXs("sequence") || c.isXs("choice"))) {
                throw invalid(c, "xs:" + c.local + " is not allowed in a model group");
            }
            kids.add(particle(c, groups, -1, -1));
        }
        return new Particle(kind, min, max, kids, null, n);
    }


    Model.ComplexType complexType(XsdNode n) {
        Object m = memo.get(n);
        if (m != null) {
            return (Model.ComplexType) m;
        }
        boolean global = n.parent != null && n.parent.isXs("schema");
        if (global) {
            allowed(n, "name", "mixed");
        } else {
            allowed(n, "mixed");
            count(n);
        }
        Model.ComplexType t = new Model.ComplexType();
        if (global) {
            t.ns = docOf.get(n).tns;
            t.name = n.attr("name");
        }
        memo.put(n, t);
        inProgress.add(n);
        boolean mixed = booleanAttr(n, "mixed");
        List<XsdNode> cs = content(n);
        List<Model.AttrUse> attrs = new ArrayList<>();
        Particle particle = null;
        if (!cs.isEmpty() && (cs.get(0).isXs("simpleContent") || cs.get(0).isXs("complexContent"))) {
            if (cs.size() > 1) {
                throw invalid(cs.get(1), "nothing may follow simpleContent/complexContent");
            }
            XsdNode cc = cs.get(0);
            List<XsdNode> ccs = content(cc);
            if (ccs.size() != 1 || !ccs.get(0).isXs("extension")) {
                throw invalid(cc, "xs:" + cc.local + " requires one xs:extension (restriction is outside NP-1)");
            }
            XsdNode ext = ccs.get(0);
            allowed(ext, "base");
            if (ext.attr("base") == null) {
                throw invalid(ext, "extension requires a base");
            }
            if (cc.isXs("simpleContent")) {
                allowed(cc);
                Object base = type(ext, ext.attr("base"));
                if (base instanceof SimpleType st) {
                    t.simple = st;
                } else {
                    Model.ComplexType bt = completed((Model.ComplexType) base, ext);
                    if (bt.kind != Model.ComplexType.SIMPLE) {
                        throw invalid(ext, "simpleContent extension of a type without simple content");
                    }
                    t.simple = bt.simple;
                    attrs.addAll(java.util.Arrays.asList(bt.attrs));
                }
                attributeChildren(content(ext), new HashSet<>(), attrs, ext);
                t.kind = Model.ComplexType.SIMPLE;
            } else {
                allowed(cc, "mixed");
                if (cc.has("mixed")) {
                    mixed = booleanAttr(cc, "mixed");
                }
                Object base = type(ext, ext.attr("base"));
                if (!(base instanceof Model.ComplexType)) {
                    throw invalid(ext, "complexContent extension of a simple type");
                }
                Model.ComplexType bt = completed((Model.ComplexType) base, ext);
                if (bt.kind == Model.ComplexType.SIMPLE) {
                    // XSD 1.0 leaves this case to the processor (the reference accepts it when no particles are added): refused
                    throw unsupported(ext, "complexContent extension of a type with simple content is outside native profile NP-1");
                }
                attrs.addAll(java.util.Arrays.asList(bt.attrs));
                List<XsdNode> ecs = content(ext);
                Particle extP = null;
                int i = 0;
                if (!ecs.isEmpty() && isModel(ecs.get(0))) {
                    extP = particle(ecs.get(0), new HashSet<>(), -1, -1);
                    i = 1;
                }
                attributeChildren(ecs.subList(i, ecs.size()), new HashSet<>(), attrs, ext);
                Particle baseP = particles.get(bt);
                if (baseP != null && ContentModelBuilder.simplify(baseP) == null) {
                    baseP = null;
                }
                if (extP != null && ContentModelBuilder.simplify(extP) == null) {
                    extP = null;
                }
                boolean baseMixed = bt.kind == Model.ComplexType.MIXED;
                if (baseP != null && baseMixed != mixed) {
                    throw invalid(ext, "extension must keep the base type's mixed/element-only content");
                }
                if (baseP == null && baseMixed && !mixed) {
                    throw invalid(ext, "extension must keep the base type's mixed content");
                }
                if (baseP != null && extP != null) {
                    if (baseP.kind == ContentModelBuilder.ALL || extP.kind == ContentModelBuilder.ALL) {
                        throw unsupported(ext, "extension involving xs:all is outside native profile NP-1");
                    }
                    particle = new Particle(ContentModelBuilder.SEQ, 1, 1, List.of(baseP, extP), null, ext);
                } else {
                    particle = baseP != null ? baseP : extP;
                }
            }
        } else {
            int i = 0;
            if (!cs.isEmpty() && isModel(cs.get(0))) {
                particle = particle(cs.get(0), new HashSet<>(), -1, -1);
                i = 1;
            }
            attributeChildren(cs.subList(i, cs.size()), new HashSet<>(), attrs, n);
        }
        // attribute uses: unique expanded names
        for (int i = 0; i < attrs.size(); i++) {
            for (int j = 0; j < i; j++) {
                if (attrs.get(i).local.equals(attrs.get(j).local) && attrs.get(i).ns.equals(attrs.get(j).ns)) {
                    throw invalid(n, "duplicate attribute use '" + attrs.get(i).local + "'");
                }
            }
        }
        t.attrs = attrs.toArray(new Model.AttrUse[0]);
        for (Model.AttrUse u : t.attrs) {
            if (u.required) {
                t.required++;
            }
        }
        if (t.kind != Model.ComplexType.SIMPLE) {
            if (particle != null) {
                particles.put(t, particle);
                consistent(particle, new HashMap<>());
                t.model = ContentModelBuilder.build(particle, limits.maxParticlesPerModel(), limits.maxTransitionsPerModel(), n);
                if (t.model != null) {
                    totalTransitions += t.model.transitions();
                    if (totalTransitions > limits.maxTotalTransitions()) {
                        throw err(XmlErrorCode.SCHEMA_LIMIT, n, "schema automata exceed " + limits.maxTotalTransitions() + " transitions",
                                limits.maxTotalTransitions());
                    }
                }
            }
            t.kind = t.model == null ? (mixed ? Model.ComplexType.MIXED : Model.ComplexType.EMPTY)
                    : (mixed ? Model.ComplexType.MIXED : Model.ComplexType.ELEMENT);
        }
        t.complete = true;
        inProgress.remove(n);
        return t;
    }

    private static boolean isModel(XsdNode c) {
        return c.isXs("sequence") || c.isXs("choice") || c.isXs("all") || c.isXs("group");
    }

    private Model.ComplexType completed(Model.ComplexType bt, XsdNode at) {
        if (!bt.complete) {
            throw invalid(at, "circular complex type derivation");
        }
        return bt;
    }

    /** Element Declarations Consistent: one type per expanded name within a content model. */
    private static void consistent(Particle p, Map<String, Model.ElementDecl> seen) {
        if (p.kind == ContentModelBuilder.LEAF) {
            Model.ElementDecl d = p.decl;
            Model.ElementDecl o = seen.putIfAbsent(key(d.ns, d.local), d);
            if (o != null && o != d && (o.simple != d.simple || o.complex != d.complex)) {
                throw invalid(p.node, "element " + d.display() + " declared with two different types in one content model");
            }
            return;
        }
        for (Particle k : p.kids) {
            consistent(k, seen);
        }
    }
}
