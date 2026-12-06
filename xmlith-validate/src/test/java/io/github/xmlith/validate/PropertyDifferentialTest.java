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
package io.github.xmlith.validate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import javax.xml.validation.Schema;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;

/**
 * Property-based differential tests: random schemas and instances against the JDK oracle.
 * Properties: (1) native compiles ⇒ JDK compiles; (2) for every instance, native VALID ⇔ JDK VALID and native
 * INVALID ⇒ JDK INVALID (refusals are counted, never validity claims); (3) no unchecked exception escapes.
 * {@code xmlith.fuzzSeconds} turns the seeded run into a timed fuzz campaign; a summary goes to target/fuzz.
 */
class PropertyDifferentialTest {
    static final class Stats {
        long schemas;
        long nativeAccepted;
        long jdkAccepted;
        long instances;
        long valid;
        long invalid;
        long refused;
        final Map<String, Long> rejections = new TreeMap<>();
    }

    static void one(long seed, Stats st) {
        RandomSchemas g = new RandomSchemas(seed);
        RandomSchemas.P root = g.root();
        String xsd = g.schema(root);
        st.schemas++;
        Schema ref = Oracle.jdk(xsd);
        RecordSchema nat;
        try {
            nat = RecordSchema.compile(SchemaSource.bytes(xsd.getBytes(java.nio.charset.StandardCharsets.UTF_8), "p.xsd"));
        } catch (SchemaException e) {
            st.rejections.merge(e.code().name(), 1L, Long::sum);
            if (ref != null) {
                st.jdkAccepted++;
            }
            return;
        } catch (RuntimeException e) {
            throw new AssertionError("seed " + seed + ": compiler threw " + e + "\n" + xsd, e);
        }
        st.nativeAccepted++;
        if (ref == null) {
            fail("seed " + seed + ": native accepted a schema the JDK rejects\n" + xsd);
        }
        st.jdkAccepted++;
        for (int i = 0; i < 12; i++) {
            String doc = g.instance(root);
            boolean j = Oracle.jdkValid(ref, doc);
            Oracle.Verdict n;
            try {
                n = Oracle.nativeVerdict(nat, doc);
            } catch (XmlException | AssertionError e) {
                throw e;
            } catch (RuntimeException e) {
                throw new AssertionError("seed " + seed + ": validator threw " + e + "\n" + xsd + "\n" + doc, e);
            }
            st.instances++;
            if (n == Oracle.Verdict.REFUSED) {
                st.refused++;
                continue;
            }
            if (n == Oracle.Verdict.FAILED) {
                fail("seed " + seed + ": well-formed generated document reported FAILED\n" + doc);
            }
            if ((n == Oracle.Verdict.VALID) != j) {
                fail("seed " + seed + ": native " + n + " but JDK " + (j ? "VALID" : "INVALID") + "\nschema: " + xsd + "\ndoc: " + doc);
            }
            if (j) {
                st.valid++;
            } else {
                st.invalid++;
            }
        }
    }

    @Test
    void randomSchemasAndInstances() throws IOException {
        long secs = Long.getLong("xmlith.fuzzSeconds", 0);
        long base = Long.getLong("xmlith.fuzzSeed", 4400);
        Stats st = new Stats();
        long end = System.nanoTime() + secs * 1_000_000_000L;
        long seed = base;
        int fixed = secs > 0 ? Integer.MAX_VALUE : 1500;
        for (int i = 0; i < fixed && (secs == 0 || System.nanoTime() < end); i++) {
            one(seed++, st);
        }
        String summary = "target=validationDifferential seed=" + base + " schemas=" + st.schemas + " nativeAccepted=" + st.nativeAccepted
                + " jdkAccepted=" + st.jdkAccepted + " instances=" + st.instances + " valid=" + st.valid + " invalid=" + st.invalid + " refused="
                + st.refused + " nativeRejections=" + st.rejections + " failures=0";
        Path out = Path.of("target/fuzz");
        Files.createDirectories(out);
        Files.writeString(out.resolve(secs > 0 ? "timed-validation.txt" : "property-validation.txt"), summary + "\n");
        System.out.println(summary);
        assertTrue(st.nativeAccepted > st.schemas / 4, "generator must exercise the native profile: " + summary);
        assertTrue(st.valid > 100 && st.invalid > 100, "both verdicts must be exercised: " + summary);
        assertEquals(st.instances, st.valid + st.invalid + st.refused);
    }
}
