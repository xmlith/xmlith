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
package io.github.xmlith.query;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.project.Field;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.project.Record;
import io.github.xmlith.project.RecordPlan;
import io.github.xmlith.project.RecordReader;

/**
 * PathExpr v2 preserves the semantics of the PathExpr subset, not only its syntax:
 * for an absolute record path R and a relative field path F, the projection's field values in document order equal
 * the results of the v2 query R/F, on random documents (namespaces, wildcards, attributes, entity references, CDATA).
 */
class PathExprCompatibilityTest {
    static final XmlEngine E = XmlEngine.secure();
    static final Namespaces NS = Namespaces.of("p", "urn:p");
    static final String[] V = {"1", "x y", "été", "a&amp;b", "", "  sp  ", "𝄞", "<![CDATA[c<d]]>"};

    static String doc(SplittableRandom r) {
        StringBuilder b = new StringBuilder("<r xmlns:p='urn:p'>");
        for (int i = 0, n = r.nextInt(6); i < n; i++) {
            String rec = r.nextInt(4) == 0 ? "p:a" : "a";
            b.append('<').append(rec).append(r.nextBoolean() ? " k='" + V[r.nextInt(V.length - 1)] + "'" : "").append('>');
            for (int k = 0, m = r.nextInt(5); k < m; k++) {
                switch (r.nextInt(4)) {
                    case 0 -> b.append("<b>").append(V[r.nextInt(V.length)]).append("</b>");
                    case 1 -> b.append("<c k='").append(V[r.nextInt(V.length - 1)]).append("'>").append(V[r.nextInt(V.length)]).append("</c>");
                    case 2 -> b.append("<x><b>").append(V[r.nextInt(V.length)]).append("</b></x>");
                    default -> b.append("<p:b>").append(V[r.nextInt(V.length)]).append("</p:b>");
                }
            }
            b.append("</").append(rec).append('>');
        }
        return b.append("</r>").toString();
    }

    @Test
    void v2EqualsM2OnTheSharedSubset() {
        String[] records = {"/r/a", "/r/p:a", "/r/*"};
        String[] fields = {"b", "@k", "c/@k", "x/b", "p:b", "c"};
        SplittableRandom r = new SplittableRandom(7101);
        int compared = 0;
        for (int i = 0; i < 400; i++) {
            byte[] x = doc(r).getBytes(StandardCharsets.UTF_8);
            for (String rec : records) {
                for (String f : fields) {
                    RecordPlan plan = RecordPlan.builder(NS).records(rec).field(Field.of("f", f, FieldType.STRING).repeated(64)).build();
                    List<String> m2 = new ArrayList<>();
                    try (RecordReader rr = plan.open(E, XmlSource.bytes(x))) {
                        while (rr.next()) {
                            Record rc = rr.record();
                            for (Object o : rc.getList(0)) {
                                m2.add((String) o);
                            }
                        }
                    }
                    List<String> v2 = new ArrayList<>();
                    Query.compile(rec + "/" + f, NS).stream(E, XmlSource.bytes(x), Bindings.none(), v -> v2.add(v.asString()));
                    assertEquals(m2, v2, rec + "/" + f + " on " + new String(x, StandardCharsets.UTF_8));
                    compared += m2.size();
                }
            }
        }
        assertEquals(true, compared > 1000, "values compared: " + compared);
    }
}
