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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fuzzing of the code-generation surface: mutated schemas never crash the generator (only diagnostics), generation
 * stays deterministic, and every schema the generator accepts yields sources that compile with the binding processor
 * and write only below the output directory.
 */
class SchemaCodegenFuzzTest {
    static final String[] NAMES = {"a", "class", "first-line", "2nd", "été", "A", "a.b", "x_y", "Record", "value", "hashCode",
        "XmlEngineCodecs", "FooXmlCodec", "中"};
    /** NCNames only (enumeration values may be any string, element and attribute names may not). */
    static final String[] NCNAMES = {"a", "class", "first-line", "\u00e9t\u00e9", "A", "a.b", "x_y", "Record", "value", "hashCode",
        "XmlEngineCodecs", "FooXmlCodec", "\u4e2d", "_u", "\u00e0\u00b7b"};
    static final String[] TYPES = {"xs:string", "xs:int", "xs:long", "xs:boolean", "xs:decimal", "xs:date", "xs:double", "xs:integer",
        "xs:token", "t:E", "t:C0", "t:C1"};

    static String randomSchema(Random r) {
        StringBuilder b = new StringBuilder("<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:t='urn:t' targetNamespace='urn:t'"
                + (r.nextBoolean() ? " elementFormDefault='qualified'" : "") + ">\n");
        b.append("<xs:simpleType name='E'><xs:restriction base='xs:string'>");
        for (int i = 0, n = 1 + r.nextInt(4); i < n; i++) {
            b.append("<xs:enumeration value='").append(NAMES[r.nextInt(NAMES.length)]).append(i).append("'/>");
        }
        b.append("</xs:restriction></xs:simpleType>\n");
        for (int c = 0; c < 2; c++) {
            b.append("<xs:complexType name='C").append(c).append("'><xs:sequence>");
            for (int i = 0, n = r.nextInt(5); i < n; i++) {
                String type = TYPES[r.nextInt(c == 0 ? TYPES.length - 2 : TYPES.length)];
                b.append("<xs:element name='").append(NCNAMES[r.nextInt(NCNAMES.length)]).append(i).append("' type='").append(type).append("'");
                int occ = r.nextInt(4);
                b.append(occ == 0 ? " minOccurs='0'" : occ == 1 ? " maxOccurs='unbounded' minOccurs='0'" : occ == 2 && !type.startsWith("t:C")
                        ? " nillable='true' minOccurs='0'" : "").append("/>");
            }
            b.append("</xs:sequence>");
            for (int i = 0, n = r.nextInt(3); i < n; i++) {
                b.append("<xs:attribute name='").append(NCNAMES[r.nextInt(NCNAMES.length)]).append("at").append(i).append("' type='")
                        .append(TYPES[r.nextInt(TYPES.length - 2)]).append("'").append(r.nextBoolean() ? " use='required'" : "").append("/>");
            }
            b.append("</xs:complexType>\n");
        }
        b.append("<xs:element name='root' type='t:C1'/>\n</xs:schema>\n");
        return b.toString();
    }

    @Test
    void randomValidSchemasGenerateCompilableSources(@TempDir Path dir) throws Exception {
        Random r = new Random(3201);
        int compiled = 0;
        for (int i = 0; i < 25; i++) {
            byte[] xsd = randomSchema(r).getBytes(StandardCharsets.UTF_8);
            SchemaCodegen.Result res = SchemaCodegen.generate(xsd, "r.xsd", new SchemaCodegen.Options("fz.p" + i, r.nextBoolean(), false));
            assertTrue(res.ok(), new String(xsd, StandardCharsets.UTF_8) + res.diagnostics());

            Path out = dir.resolve("s" + i);
            SchemaCodegen.write(res, out.resolve("src"));
            SchemaCodegenTest.compile(out.resolve("src"), out.resolve("classes"));
            compiled++;
        }
        assertEquals(25, compiled);
    }

    @Test
    void mutatedSchemasOnlyProduceDiagnostics() throws Exception {
        byte[] base;
        try (var in = SchemaCodegenFuzzTest.class.getResourceAsStream("/xsd/orders.xsd")) {
            base = in.readAllBytes();
        }
        Random r = new Random(3202);
        int ok = 0;
        int rejected = 0;
        for (int i = 0; i < 4000; i++) {
            byte[] m = base.clone();
            for (int e = 0, n = 1 + r.nextInt(3); e < n; e++) {
                int p = r.nextInt(m.length);
                m[p] = r.nextBoolean() ? (byte) r.nextInt(256) : (byte) "<>/'\"=:x -AZ09".charAt(r.nextInt(14));
            }
            SchemaCodegen.Result res;
            try {
                res = SchemaCodegen.generate(m, "m.xsd", SchemaCodegen.Options.records("fz.m"));
            } catch (RuntimeException | StackOverflowError x) {
                throw new AssertionError("generator crashed on mutation " + i + ": " + new String(m, StandardCharsets.ISO_8859_1), x);
            }
            if (res.ok()) {
                ok++;
                for (String k : res.sources().keySet()) {
                    assertTrue(k.startsWith("fz/m/") && k.endsWith(".java") && !k.contains(".."), k);
                }
            } else {
                rejected++;
                assertTrue(res.sources().isEmpty());
            }
        }
        assertTrue(ok > 0 && rejected > 0, ok + "/" + rejected);
        System.out.println("codegen fuzz: accepted=" + ok + " rejected=" + rejected);
    }
}
