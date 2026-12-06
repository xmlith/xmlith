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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.Modifier;
import io.github.xmlith.binding.processor.Model.Access;
import io.github.xmlith.binding.processor.Model.Category;
import io.github.xmlith.binding.processor.Model.Member;
import io.github.xmlith.binding.processor.Model.Shape;
import io.github.xmlith.binding.processor.Model.TypeModel;
import io.github.xmlith.binding.processor.Model.ValueType;

/**
 * Java source generator for one {@link TypeModel}. Output is a pure function of the model: no timestamps,
 * no hash-order iteration, every string literal escaped with {@link #lit}.
 */
final class Generator {
    static final String R = "io.github.xmlith.binding.spi.BindingReader";
    static final String W = "io.github.xmlith.binding.spi.BindingWriter";
    static final String NT = "io.github.xmlith.binding.spi.NameTable";
    static final String ET = "io.github.xmlith.binding.spi.EnumTable";
    static final String VALUES = "io.github.xmlith.binding.spi.Values";
    static final String NIL = "io.github.xmlith.binding.Nillable";
    static final String LIST = "java.util.ArrayList";

    private final TypeModel t;
    private final StringBuilder sb = new StringBuilder(8192);
    private final Map<String, String> enumTables = new LinkedHashMap<>();
    private final Map<String, ValueType> enumTypes = new LinkedHashMap<>();
    private int indent;

    Generator(TypeModel t) {
        this.t = t;
    }

    /**
     * Java string literal for any string: quote and backslash escaped, C0 controls as octal escapes (a Unicode
     * escape such as \\u000a would be translated before lexing and break the source), everything outside printable
     * ASCII as Unicode escapes.
     */
    static String lit(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20) {
                b.append('\\').append(String.format("%03o", (int) c));
            } else if (c > 0x7E) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }

    private Generator line(String s) {
        sb.append("    ".repeat(indent)).append(s).append('\n');
        return this;
    }

    private void open(String s) {
        line(s + " {");
        indent++;
    }

    private void close() {
        indent--;
        line("}");
    }

    private void close(String suffix) {
        indent--;
        line("}" + suffix);
    }

    String enumTable(ValueType v) {
        return enumTables.computeIfAbsent(v.javaName, k -> {
            enumTypes.put(k, v);
            return "E" + enumTables.size();
        });
    }

    static String codecRef(ValueType v) {
        javax.lang.model.element.Element e = v.element;
        while (e.getEnclosingElement() instanceof javax.lang.model.element.TypeElement te) {
            e = te;
        }
        String p = ((javax.lang.model.element.PackageElement) e.getEnclosingElement()).getQualifiedName().toString();
        return (p.isEmpty() ? "" : p + ".") + FrontEnd.codecName(v.element) + ".INSTANCE";
    }


    private static String readCall(ValueType v) {
        return switch (v.simple) {
            case STRING -> "in.readString()";
            case BOOLEAN -> "in.readBoolean()";
            case BYTE -> "in.readByte()";
            case SHORT -> "in.readShort()";
            case INT -> "in.readInt()";
            case LONG -> "in.readLong()";
            case FLOAT -> "in.readFloat()";
            case DOUBLE -> "in.readDouble()";
            case BIG_INTEGER -> "in.readBigInteger()";
            case BIG_DECIMAL -> "in.readDecimal()";
            case LOCAL_DATE -> "in.readDate()";
            case LOCAL_DATE_TIME -> "in.readDateTime()";
            case OFFSET_DATE_TIME -> "in.readOffsetDateTime()";
        };
    }

    private static String attrCall(ValueType v) {
        return switch (v.simple) {
            case STRING -> "in.attributeString(i)";
            case BOOLEAN -> "in.attributeBoolean(i)";
            case BYTE -> "in.attributeByte(i)";
            case SHORT -> "in.attributeShort(i)";
            case INT -> "in.attributeInt(i)";
            case LONG -> "in.attributeLong(i)";
            case FLOAT -> "in.attributeFloat(i)";
            case DOUBLE -> "in.attributeDouble(i)";
            case BIG_INTEGER -> "in.attributeBigInteger(i)";
            case BIG_DECIMAL -> "in.attributeDecimal(i)";
            case LOCAL_DATE -> "in.attributeDate(i)";
            case LOCAL_DATE_TIME -> "in.attributeDateTime(i)";
            case OFFSET_DATE_TIME -> "in.attributeOffsetDateTime(i)";
        };
    }

    /** Statement(s) reading the current element's value of type {@code v} into {@code target} (an expression consumer). */
    private String readValue(ValueType v) {
        return switch (v.category) {
            case SIMPLE -> readCall(v);
            case ENUM -> "in.readEnum(" + enumTable(v) + ")";
            case BOUND -> codecRef(v) + ".read(in)";
        };
    }

    private String attrValue(ValueType v) {
        return v.category == Category.ENUM ? "in.attributeEnum(i, " + enumTable(v) + ")" : attrCall(v);
    }

    /** Lexical (String) form of value expression {@code x} of type {@code v} (attributes). */
    private String lexical(ValueType v, String x) {
        if (v.category == Category.ENUM) {
            return enumTable(v) + ".lexical(" + x + ")";
        }
        return switch (v.simple) {
            case STRING -> x;
            case BOOLEAN, BYTE, SHORT, INT, LONG -> "java.lang.String.valueOf(" + x + ")";
            default -> VALUES + ".format(" + x + ")";
        };
    }

    /** Argument for BindingWriter.element/text overloads. */
    private String writeArg(ValueType v, String x) {
        if (v.category == Category.ENUM) {
            return enumTable(v) + ".lexical(" + x + ")";
        }
        return x; // overloads: integral types resolve to long, Float to float, Double to double (most specific)
    }

    private String writeElement(ValueType v, String x, String ns, String local) {
        if (v.category == Category.BOUND) {
            return codecRef(v) + ".write(" + x + ", out, " + lit(ns) + ", " + lit(local) + ");";
        }
        return "out.element(" + lit(ns) + ", " + lit(local) + ", " + writeArg(v, x) + ");";
    }

    private String javaType(Member m) {
        if (m.list) {
            return LIST + "<" + m.type.javaName + ">";
        }
        if (m.nillableBox) {
            return NIL + "<" + m.type.javaName + ">";
        }
        return m.type.primitive != null ? m.type.primitive : m.type.javaName;
    }

    private static String zero(String primitive) {
        if (primitive == null) {
            return "null";
        }
        return switch (primitive) {
            case "boolean" -> "false";
            case "char" -> "'\\0'";
            case "int" -> "0";
            case "long" -> "0L";
            case "float" -> "0.0f";
            case "double" -> "0.0d";
            default -> "(" + primitive + ") 0";
        };
    }

    private String get(Member m, String obj) {
        return switch (m.access) {
            case RECORD_COMPONENT, PROPERTY -> obj + "." + m.getter + "()";
            case FIELD -> obj + "." + m.getter;
        };
    }

    private String set(Member m, String obj, String value) {
        return m.access == Access.PROPERTY ? obj + "." + m.setter + "(" + value + ");" : obj + "." + m.setter + " = " + value + ";";
    }


    String generate() {
        String type = t.javaName;
        boolean pub = t.element.getModifiers().contains(Modifier.PUBLIC);
        List<Member> attrs = t.attributes;
        List<Member> elems = t.elements;
        // collect enum tables first (stable numbering in member order)
        for (Member m : attrs) {
            if (m.type.category == Category.ENUM) {
                enumTable(m.type);
            }
        }
        if (t.text != null && t.text.type.category == Category.ENUM) {
            enumTable(t.text.type);
        }
        for (Member m : elems) {
            if (m.type.category == Category.ENUM) {
                enumTable(m.type);
            }
        }
        if (!t.packageName.isEmpty()) {
            line("package " + t.packageName + ";").line("");
        }
        line("/**");
        line(" * Generated by xmlith-binding-processor from {@code " + type + "} (" + (t.jakarta ? "Jakarta" : "native")
                + " annotations). Do not edit: regenerate.");
        line(" */");
        line("@javax.annotation.processing.Generated(\"io.github.xmlith.binding.processor.BindingProcessor\")");
        open((pub ? "public " : "") + "final class " + t.codecName + " implements io.github.xmlith.binding.XmlCodec<" + type + ">");
        line("public static final " + t.codecName + " INSTANCE = new " + t.codecName + "();");
        open("static");
        line(R + ".checkAbi(1);");
        close();
        line("private static final io.github.xmlith.XmlName ROOT = " + (t.rootLocal == null ? "null"
                : "new io.github.xmlith.XmlName(" + lit(t.rootNs) + ", " + lit(t.rootLocal) + ", \"\")") + ";");
        line("private static final boolean SKIP_ELEMENTS = " + t.skipUnknownElements + ";");
        line("private static final boolean SKIP_ATTRIBUTES = " + t.skipUnknownAttributes + ";");
        if (!attrs.isEmpty()) {
            line("private static final " + NT + " ATTRS = " + NT + ".of(" + pairs(attrs, false) + ");");
        }
        if (!elems.isEmpty()) {
            line("private static final " + NT + " ELEMS = " + NT + ".of(" + pairs(elems, true) + ");");
        }
        for (int k = 0; k < elems.size(); k++) {
            Member m = elems.get(k);
            if (m.wrapped()) {
                line("private static final " + NT + " W" + k + " = " + NT + ".of(" + lit(m.ns) + ", " + lit(m.local) + ");");
            }
        }
        for (Map.Entry<String, String> e : enumTables.entrySet()) {
            ValueType v = enumTypes.get(e.getKey());
            StringBuilder lex = new StringBuilder();
            for (String l : v.enumLexical) {
                lex.append(", ").append(lit(l));
            }
            line("private static final " + ET + "<" + v.javaName + "> " + e.getValue() + " = " + ET + ".of(" + v.javaName + ".values()"
                    + lex + ");");
        }
        defaults(attrs, "DA");
        defaults(elems, "D");
        List<String> rn = new ArrayList<>();
        for (String u : t.rootNamespaces) {
            rn.add(lit(u));
        }
        line("private static final java.util.List<String> ROOT_NAMESPACES = java.util.List.of(" + String.join(", ", rn) + ");");
        line("private static final String DESCRIPTION = " + lit(description()) + ";");
        line("");
        line("private " + t.codecName + "() {");
        line("}");
        line("");
        line("@Override");
        open("public Class<" + type + "> type()");
        line("return " + type + ".class;");
        close();
        line("");
        line("@Override");
        open("public io.github.xmlith.XmlName elementName()");
        line("return ROOT;");
        close();
        line("");
        line("@Override");
        open("public java.util.List<String> rootNamespaces()");
        line("return ROOT_NAMESPACES;");
        close();
        line("");
        line("@Override");
        open("public String mappingDescription()");
        line("return DESCRIPTION;");
        close();
        line("");
        generateRead();
        line("");
        generateWrite();
        close();
        return sb.toString();
    }

    private String pairs(List<Member> ms, boolean table) {
        List<String> l = new ArrayList<>();
        for (Member m : ms) {
            l.add(lit(table ? m.tableNs() : m.ns));
            l.add(lit(table ? m.tableLocal() : m.local));
        }
        return String.join(", ", l);
    }

    private void defaults(List<Member> ms, String prefix) {
        for (int k = 0; k < ms.size(); k++) {
            Member m = ms.get(k);
            if (m.defaultLexical == null) {
                continue;
            }
            String expr;
            if (m.type.category == Category.ENUM) {
                expr = enumTable(m.type) + ".find(" + lit(m.defaultLexical) + ")";
            } else if (m.type.simple == io.github.xmlith.binding.spi.Values.Kind.STRING) {
                expr = lit(m.defaultLexical);
            } else {
                String boxed = m.type.primitive == null ? m.type.javaName : box(m.type.primitive);
                expr = "(" + boxed + ") " + VALUES + ".parse(" + VALUES + ".Kind." + m.type.simple + ", " + lit(m.defaultLexical) + ")";
            }
            line("private static final " + (m.type.primitive != null ? m.type.primitive : m.type.javaName) + " " + prefix + k + " = "
                    + expr + ";");
        }
    }

    static String box(String p) {
        return switch (p) {
            case "int" -> "java.lang.Integer";
            case "char" -> "java.lang.Character";
            default -> "java.lang." + Character.toUpperCase(p.charAt(0)) + p.substring(1);
        };
    }

    String description() {
        StringBuilder d = new StringBuilder();
        d.append("type ").append(t.javaName).append(t.record ? " record" : " class").append(t.jakarta ? " jakarta" : " native");
        d.append(t.rootLocal == null ? " root=-" : " root={" + t.rootNs + "}" + t.rootLocal);
        d.append(" order=").append(t.sequence ? "SEQUENCE" : "ANY").append(" unknownElements=")
                .append(t.skipUnknownElements ? "SKIP" : "REJECT").append(" unknownAttributes=")
                .append(t.skipUnknownAttributes ? "SKIP" : "REJECT").append('\n');
        for (Member m : t.attributes) {
            d.append(" attribute {").append(m.ns).append('}').append(m.local).append(" -> ").append(m.javaName).append(": ")
                    .append(javaType(m)).append(m.required ? " required" : "").append(m.defaultLexical != null ? " default=" + m.defaultLexical : "")
                    .append('\n');
        }
        if (t.text != null) {
            d.append(" text -> ").append(t.text.javaName).append(": ").append(javaType(t.text)).append('\n');
        }
        for (Member m : t.elements) {
            d.append(" element ");
            if (m.wrapped()) {
                d.append('{').append(m.wrapNs).append('}').append(m.wrapLocal).append(m.wrapRequired ? "(required)" : "").append('/');
            }
            d.append('{').append(m.ns).append('}').append(m.local).append(" -> ").append(m.javaName).append(": ").append(javaType(m))
                    .append(m.required ? " required" : "").append(m.nillable ? " nillable" : "")
                    .append(m.list ? " occurs=" + m.minOccurs + ".." + (m.maxOccurs < 0 ? "unbounded" : m.maxOccurs) : "")
                    .append(m.defaultLexical != null ? " default=" + m.defaultLexical : "").append('\n');
        }
        return d.toString();
    }


    private void generateRead() {
        String type = t.javaName;
        line("@Override");
        open("public " + type + " read(" + R + " in)");
        line("in.enter();");
        List<Member> attrs = t.attributes;
        List<Member> elems = t.elements;
        for (int k = 0; k < attrs.size(); k++) {
            Member m = attrs.get(k);
            line(javaType(m) + " a" + k + " = " + zero(m.type.primitive) + ";");
            line("boolean ha" + k + " = false;");
        }
        if (attrs.isEmpty()) {
            open("if (in.attributeCount() != 0)");
            line("in.simpleAttributes(SKIP_ATTRIBUTES);");
            close();
        } else {
            open("if (in.attributeCount() != 0)");
            line(R + ".Names an = in.resolve(ATTRS);");
            open("for (int i = 0, n = in.attributeCount(); i < n; i++)");
            open("switch (in.attribute(an, i))");
            for (int k = 0; k < attrs.size(); k++) {
                Member m = attrs.get(k);
                open("case " + k + ":");
                line("a" + k + " = " + attrValue(m.type) + ";");
                line("ha" + k + " = true;");
                line("break;");
                close();
            }
            open("default:");
            line("in.otherAttribute(i, SKIP_ATTRIBUTES);");
            close();
            close();
            close();
            close();
        }
        for (int k = 0; k < attrs.size(); k++) {
            Member m = attrs.get(k);
            if (m.required) {
                open("if (!ha" + k + ")");
                line("throw in.required(" + lit(m.display()) + ", " + lit(t.element.getSimpleName().toString()) + ");");
                close();
            } else if (m.defaultLexical != null) {
                open("if (!ha" + k + ")");
                line("a" + k + " = DA" + k + ";");
                line("ha" + k + " = true;");
                close();
            }
        }
        if (t.text != null) {
            line(javaType(t.text) + " tx = " + readValue(t.text.type) + ";");
        } else {
            for (int k = 0; k < elems.size(); k++) {
                Member m = elems.get(k);
                if (m.list) {
                    line(javaType(m) + " l" + k + " = null;");
                } else {
                    line(javaType(m) + " v" + k + " = " + zero(m.type.primitive) + ";");
                }
                if (!m.list || m.wrapped()) {
                    line("boolean h" + k + " = false;");
                }
            }
            if (elems.isEmpty()) {
                open("while (in.nextChild())");
                line("in.unknownElement(SKIP_ELEMENTS);");
                close();
            } else {
                line(R + ".Names en = in.resolve(ELEMS);");
                if (t.sequence) {
                    line("int pos = 0;");
                }
                open("while (in.nextChild())");
                line("int k = in.element(en, " + (t.sequence ? "pos" : "-1") + ");");
                if (t.sequence) {
                    open("if (k >= 0)");
                    open("if (k < pos)");
                    line("throw in.order(\"element <\" + in.cursor().localName() + \">\");");
                    close();
                    line("pos = k;");
                    close();
                }
                open("switch (k)");
                for (int k = 0; k < elems.size(); k++) {
                    open("case " + k + ":");
                    readElement(elems.get(k), k);
                    line("break;");
                    close();
                }
                open("default:");
                line("in.unknownElement(SKIP_ELEMENTS);");
                close();
                close();
                close();
                for (int k = 0; k < elems.size(); k++) {
                    afterElement(elems.get(k), k);
                }
            }
        }
        construct();
        close();
    }

    private void readItem(Member m, String list, int k) {
        line("in.listItem(" + list + ".size(), " + m.maxOccurs + ", " + lit("element <" + m.local + ">") + ");");
        if (m.type.category != Category.BOUND) {
            open("if (in.attributeCount() != 0)");
            line("in.simpleAttributes(SKIP_ATTRIBUTES);");
            close();
        }
        line(list + ".add(" + readValue(m.type) + ");");
    }

    private void readElement(Member m, int k) {
        if (m.list && m.wrapped()) {
            open("if (h" + k + ")");
            line("throw in.duplicate(" + lit("element <" + m.wrapLocal + ">") + ");");
            close();
            line("h" + k + " = true;");
            line("l" + k + " = new " + LIST + "<>();");
            open("if (in.attributeCount() != 0)");
            line("in.simpleAttributes(SKIP_ATTRIBUTES);");
            close();
            line(R + ".Names wn = in.resolve(W" + k + ");");
            open("while (in.nextChild())");
            open("if (in.element(wn, 0) == 0)");
            readItem(m, "l" + k, k);
            close("");
            open("else");
            line("in.unknownElement(SKIP_ELEMENTS);");
            close();
            close();
            return;
        }
        if (m.list) {
            open("if (l" + k + " == null)");
            line("l" + k + " = new " + LIST + "<>();");
            close();
            readItem(m, "l" + k, k);
            return;
        }
        open("if (h" + k + ")");
        line("throw in.duplicate(" + lit(m.display()) + ");");
        close();
        line("h" + k + " = true;");
        boolean nil = m.nillableBox || m.nilAsNull;
        if (nil) {
            open("if (in.nil())");
            line("in.nilContent(SKIP_ATTRIBUTES);");
            line("v" + k + " = " + (m.nillableBox ? NIL + ".nil()" : "null") + ";");
            close("");
            open("else");
        }
        if (m.type.category != Category.BOUND) {
            open("if (in.attributeCount() != 0)");
            line("in.simpleAttributes(SKIP_ATTRIBUTES);");
            close();
        }
        line("v" + k + " = " + (m.nillableBox ? NIL + ".of(" + readValue(m.type) + ")" : readValue(m.type)) + ";");
        if (nil) {
            close();
        }
    }

    private void afterElement(Member m, int k) {
        String type = lit(t.element.getSimpleName().toString());
        if (m.list) {
            if (m.wrapped() && m.wrapRequired) {
                open("if (!h" + k + ")");
                line("throw in.required(" + lit("element <" + m.wrapLocal + ">") + ", " + type + ");");
                close();
            }
            if (!m.wrapped() && !t.jakarta) {
                open("if (l" + k + " == null)");
                line("l" + k + " = new " + LIST + "<>(0);");
                close();
            }
            if (m.minOccurs > 0) {
                open("if (l" + k + " != null ? l" + k + ".size() < " + m.minOccurs + " : " + !m.wrapped() + ")");
                line("throw in.tooFew(" + lit("element <" + m.local + ">") + ", " + m.minOccurs + ", l" + k + " == null ? 0 : l" + k
                        + ".size());");
                close();
            }
            return;
        }
        if (m.required) {
            open("if (!h" + k + ")");
            line("throw in.required(" + lit(m.display()) + ", " + type + ");");
            close();
        } else if (m.defaultLexical != null) {
            open("if (!h" + k + ")");
            line("v" + k + " = D" + k + ";");
            line("h" + k + " = true;");
            close();
        }
    }

    private void construct() {
        String type = t.javaName;
        if (t.record) {
            List<String> args = new ArrayList<>();
            for (Member c : t.components) {
                if (c.shape == Shape.IGNORED) {
                    args.add(zero(c.type.primitive));
                } else if (c.shape == Shape.ATTRIBUTE) {
                    args.add("a" + t.attributes.indexOf(c));
                } else if (c.shape == Shape.TEXT) {
                    args.add("tx");
                } else {
                    int k = t.elements.indexOf(c);
                    args.add((c.list ? "l" : "v") + k);
                }
            }
            line("in.exit();");
            line("return new " + type + "(" + String.join(", ", args) + ");");
            return;
        }
        line(type + " o = new " + type + "();");
        for (int k = 0; k < t.attributes.size(); k++) {
            Member m = t.attributes.get(k);
            open("if (ha" + k + ")");
            line(set(m, "o", "a" + k));
            close();
        }
        if (t.text != null) {
            line(set(t.text, "o", "tx"));
        }
        for (int k = 0; k < t.elements.size(); k++) {
            Member m = t.elements.get(k);
            if (m.list && t.jakarta) {
                // JAXB RI semantics: items are added to the property's existing list, created if null
                open("if (l" + k + " != null)");
                line("java.util.List<" + m.type.javaName + "> cur" + k + " = " + get(m, "o") + ";");
                open("if (cur" + k + " == null)");
                line(set(m, "o", "l" + k));
                close("");
                open("else");
                line("cur" + k + ".addAll(l" + k + ");");
                close();
                close();
            } else if (m.list) {
                line(set(m, "o", "l" + k));
            } else {
                open("if (h" + k + ")");
                line(set(m, "o", "v" + k));
                close();
            }
        }
        line("in.exit();");
        line("return o;");
    }


    private void generateWrite() {
        String type = t.javaName;
        String tname = lit(t.element.getSimpleName().toString());
        line("@Override");
        open("public void write(" + type + " v, " + W + " out, String namespaceUri, String localName)");
        line("out.start(namespaceUri, localName);");
        for (int ai = 0; ai < t.attributes.size(); ai++) {
            Member m = t.attributes.get(ai);
            String x = get(m, "v");
            if (m.type.primitive != null) {
                line("out.attribute(" + lit(m.ns) + ", " + lit(m.local) + ", " + lexical(m.type, x) + ");");
            } else {
                String var = "x" + ai;
                line(m.type.javaName + " " + var + " = " + x + ";");
                open("if (" + var + " != null)");
                line("out.attribute(" + lit(m.ns) + ", " + lit(m.local) + ", " + lexical(m.type, var) + ");");
                close("");
                if (m.required) {
                    open("else");
                    line("throw out.requiredNull(" + lit(m.display()) + ", " + tname + ");");
                    close();
                }
            }
        }
        if (t.text != null) {
            Member m = t.text;
            String x = get(m, "v");
            if (m.type.primitive != null) {
                line("out.text(" + writeArg(m.type, x) + ");");
            } else {
                line(m.type.javaName + " tx = " + x + ";");
                open("if (tx != null)");
                line("out.text(" + writeArg(m.type, "tx") + ");");
                close();
            }
        }
        int n = 0;
        for (Member m : t.elements) {
            String var = "e" + (n++);
            String x = get(m, "v");
            if (m.list) {
                line("java.util.List<" + m.type.javaName + "> " + var + " = " + x + ";");
                open("if (" + var + " != null)");
                if (m.wrapped()) {
                    line("out.start(" + lit(m.wrapNs) + ", " + lit(m.wrapLocal) + ");");
                }
                open("for (" + m.type.javaName + " it : " + var + ")");
                open("if (it == null)");
                line("throw out.nullItem(" + lit(m.javaName) + ", " + tname + ");");
                close();
                line(writeElement(m.type, "it", m.ns, m.local));
                close();
                if (m.wrapped()) {
                    line("out.end();");
                }
                close("");
                if (m.wrapped() && m.wrapRequired) {
                    open("else");
                    line("throw out.requiredNull(" + lit("element <" + m.wrapLocal + ">") + ", " + tname + ");");
                    close();
                }
                continue;
            }
            if (m.type.primitive != null) {
                line(writeElement(m.type, x, m.ns, m.local));
                continue;
            }
            line(javaType(m) + " " + var + " = " + x + ";");
            open("if (" + var + " != null)");
            if (m.nillableBox) {
                open("if (" + var + ".isNil())");
                line("out.nilElement(" + lit(m.ns) + ", " + lit(m.local) + ");");
                close("");
                open("else");
                line(writeElement(m.type, var + ".value()", m.ns, m.local));
                close();
            } else {
                line(writeElement(m.type, var, m.ns, m.local));
            }
            close("");
            if (m.nilAsNull) {
                open("else");
                line("out.nilElement(" + lit(m.ns) + ", " + lit(m.local) + ");");
                close();
            } else if (m.required) {
                open("else");
                line("throw out.requiredNull(" + lit(m.display()) + ", " + tname + ");");
                close();
            }
        }
        line("out.end();");
        close();
    }


    static String provider(String pkg, List<String> codecs) {
        StringBuilder b = new StringBuilder();
        if (!pkg.isEmpty()) {
            b.append("package ").append(pkg).append(";\n\n");
        }
        b.append("/** Generated codec provider for package {@code ").append(pkg).append("}. Do not edit. */\n");
        b.append("@javax.annotation.processing.Generated(\"io.github.xmlith.binding.processor.BindingProcessor\")\n");
        b.append("public final class XmlEngineCodecs implements io.github.xmlith.binding.XmlCodecProvider {\n");
        b.append("    @Override\n    public java.util.List<io.github.xmlith.binding.XmlCodec<?>> codecs() {\n");
        b.append("        return java.util.List.of(");
        for (int i = 0; i < codecs.size(); i++) {
            b.append(i == 0 ? "" : ", ").append(codecs.get(i)).append(".INSTANCE");
        }
        b.append(");\n    }\n}\n");
        return b.toString();
    }
}
