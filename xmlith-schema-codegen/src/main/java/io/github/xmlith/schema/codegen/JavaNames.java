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
package io.github.xmlith.schema.codegen;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import javax.lang.model.SourceVersion;

/**
 * Stable, collision-free Java identifiers from XML names: words are split at characters that are not Java
 * identifier parts (e.g. '-', '.', '·') and at underscores, joined in camel case; a leading digit gets a '_' prefix;
 * Java keywords, literals and restricted identifiers get a '_' suffix; collisions within one scope get 2, 3, ... in
 * declaration order. Results are always valid Java identifiers, so they cannot form paths.
 */
final class JavaNames {
    private JavaNames() {
    }

    private static final Set<String> RESERVED = Set.of("var", "yield", "record", "sealed", "permits", "when", "_", "Object", "String",
            "Class", "Override", "List", "Nillable");

    static String words(String xml, boolean upperFirst) {
        StringBuilder b = new StringBuilder();
        boolean up = upperFirst;
        for (int i = 0; i < xml.length(); ) {
            int cp = xml.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '_' || !Character.isJavaIdentifierPart(cp) || Character.isIdentifierIgnorable(cp)) {
                up = true;
                continue;
            }
            if (b.isEmpty() && !Character.isJavaIdentifierStart(cp)) {
                b.append('_');
            }
            b.appendCodePoint(up ? Character.toUpperCase(cp) : cp);
            up = false;
        }
        if (b.isEmpty()) {
            b.append(upperFirst ? "Value" : "value");
        }
        if (!upperFirst && Character.isUpperCase(b.codePointAt(0))) {
            int cp = b.codePointAt(0);
            b.replace(0, Character.charCount(cp), new String(Character.toChars(Character.toLowerCase(cp))));
        }
        String s = b.toString();
        if (SourceVersion.isKeyword(s) || RESERVED.contains(s)) {
            s = s + "_";
        }
        return s;
    }

    static String type(String xml) {
        return words(xml, true);
    }

    static String member(String xml) {
        return words(xml, false);
    }

    static String constant(String lexical) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < lexical.length(); ) {
            int cp = lexical.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isJavaIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp) && cp != '$') {
                b.appendCodePoint(Character.toUpperCase(cp));
            } else if (b.length() > 0 && b.charAt(b.length() - 1) != '_') {
                b.append('_');
            }
        }
        while (b.length() > 0 && b.charAt(b.length() - 1) == '_') {
            b.setLength(b.length() - 1);
        }
        if (b.isEmpty() || !Character.isJavaIdentifierStart(b.codePointAt(0))) {
            b.insert(0, "V_");
        }
        String s = b.toString();
        return SourceVersion.isKeyword(s) ? s + "_" : s;
    }

    /** Allocates unique names in one scope. */
    static final class Scope {
        private final Set<String> used = new HashSet<>();

        Scope(String... reserved) {
            for (String r : reserved) {
                used.add(r.toLowerCase(Locale.ROOT));
            }
        }

        /** Case-insensitive uniqueness (types become files: avoid case-only collisions on case-insensitive file systems). */
        String unique(String base) {
            String s = base;
            for (int n = 2; !used.add(s.toLowerCase(Locale.ROOT)); n++) {
                s = base + n;
            }
            return s;
        }
    }

    static boolean isPackage(String p) {
        if (p.isEmpty()) {
            return false;
        }
        for (String part : p.split("\\.", -1)) {
            if (!SourceVersion.isIdentifier(part) || SourceVersion.isKeyword(part)) {
                return false;
            }
        }
        return true;
    }
}
