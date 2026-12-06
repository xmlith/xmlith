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
package io.github.xmlith.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.testkit.ChunkedInputStream;

/**
 * Experiment B: the fused projection lane against the per-event cursor execution ("compare fused, unfused reference executions").
 * Random valid and mutated (malformed) record documents, several plans and
 * record-size limits, in-memory and chunked input: records, errors, error locations and messages must be identical.
 */
class FusedProjectionDifferentialTest {
    static final Namespaces NS = Namespaces.of("t", "urn:t");

    static List<RecordPlan> plans() {
        return List.of(
                RecordPlan.builder(NS).records("/t:R/t:X").field(Field.of("id", "t:Id", FieldType.LONG).required())
                        .field(Field.of("a", "t:A", FieldType.DECIMAL)).field(Field.of("c", "@c", FieldType.STRING))
                        .filter(Filter.gt("a", Filter.dec("50"))).build(),
                RecordPlan.builder(NS).records("/t:R/t:X").field(Field.of("n", "t:M/t:N", FieldType.STRING))
                        .field(Field.of("tags", "t:T/t:G", FieldType.STRING).repeated(50))
                        .field(Field.of("m", "t:Mx", FieldType.STRING).mixedContent(Field.Mixed.CONCAT_TEXT)).build(),
                RecordPlan.builder(NS).records("/t:R/*").field(Field.of("any", "*", FieldType.STRING).repeated(100)).build());
    }

    static String doc(Random r) {
        StringBuilder sb = new StringBuilder("<?xml version='1.0'?>\n<!-- c -->\n<t:R xmlns:t='urn:t'>\n");
        int n = r.nextInt(6);
        for (int i = 0; i < n; i++) {
            if (r.nextInt(5) == 0) {
                sb.append("  <t:Skip a='1'><t:Deep>").append("z".repeat(r.nextInt(40))).append("<?pi x?></t:Deep></t:Skip>\n");
            }
            sb.append("  <t:X c='").append(r.nextInt(9)).append("'>\n    <t:Id>").append(r.nextInt(1000)).append("</t:Id>\n");
            if (r.nextBoolean()) {
                sb.append("    <t:A>").append(r.nextInt(100)).append('.').append(r.nextInt(10)).append("</t:A>");
            }
            sb.append(r.nextBoolean() ? "<!-- note -->" : "").append("\n    <t:M><t:N>n").append(i).append("</t:N><t:O>o</t:O></t:M>\n");
            sb.append("    <t:T>");
            for (int k = r.nextInt(4); k > 0; k--) {
                sb.append("<t:G>g").append(k).append("</t:G>").append(r.nextBoolean() ? "\n" : "");
            }
            sb.append("</t:T>\n");
            if (r.nextBoolean()) {
                sb.append("    <t:Mx>a<b>b<![CDATA[c]]></b>&amp;d</t:Mx>\n");
            }
            sb.append("    <t:U>").append("u".repeat(r.nextInt(30))).append("</t:U>\n  </t:X>\n");
        }
        return sb.append("</t:R>\n").toString();
    }

    static byte[] mutate(byte[] b, Random r) {
        byte[] m = b.clone();
        switch (r.nextInt(4)) {
            case 0 -> m[r.nextInt(m.length)] = (byte) "<>&/'\"x\u0001]".charAt(r.nextInt(9));
            case 1 -> m[r.nextInt(m.length)] = (byte) (0x80 + r.nextInt(0x80));
            case 2 -> {
                return java.util.Arrays.copyOf(m, r.nextInt(m.length));
            }
            default -> {
                byte[] x = new byte[m.length + 1];
                int at = r.nextInt(m.length);
                System.arraycopy(m, 0, x, 0, at);
                x[at] = '<';
                System.arraycopy(m, at, x, at + 1, m.length - at);
                return x;
            }
        }
        return m;
    }

    static String outcome(RecordPlan p, XmlEngine e, Supplier<XmlSource> src, boolean fused) {
        boolean before = RecordReader.fusedDefault;
        RecordReader.fusedDefault = fused;
        List<String> out = new ArrayList<>();
        try (RecordReader r = p.open(e, src.get())) {
            while (r.next()) {
                out.add(r.record().toString());
            }
            out.add("END scanned=" + r.recordsScanned());
        } catch (XmlException x) {
            out.add("ERROR " + x.code() + " " + x.location() + " " + x.getMessage());
        } finally {
            RecordReader.fusedDefault = before;
        }
        return String.join("\n", out);
    }

    @Test
    void fusedLaneEqualsPerEventExecution() {
        run(new Random(20261128), 400, Long.MAX_VALUE);
    }

    /**
     * Timed fuzz target: {@code -Dxmlith.projectionFuzzSeconds=N [-Dxmlith.fuzzSeed=S]}; skipped
     * otherwise. Writes target/fuzz/timed-projection.txt.
     */
    @Test
    void timedFusedDifferential() throws Exception {
        String secs = System.getProperty("xmlith.projectionFuzzSeconds");
        org.junit.jupiter.api.Assumptions.assumeTrue(secs != null, "timed projection fuzz not requested");
        long seed = Long.getLong("xmlith.fuzzSeed", 2402);
        long end = System.nanoTime() + Long.parseLong(secs) * 1_000_000_000L;
        long[] done = run(new Random(seed), Integer.MAX_VALUE, end);
        java.nio.file.Path out = java.nio.file.Path.of("target/fuzz/timed-projection.txt");
        java.nio.file.Files.createDirectories(out.getParent());
        java.nio.file.Files.writeString(out, "target=projection-fused-vs-unfused seed=" + seed + " documents=" + done[0] + " executions="
                + done[1] + " errors=" + done[2] + " failures=0\n");
    }

    /** Returns {documents, executions per path, error outcomes}; any difference fails the test. */
    static long[] run(Random r, int docs, long deadline) {
        List<RecordPlan> plans = plans();
        long errors = 0;
        long cases = 0;
        int i = 0;
        for (; i < docs && System.nanoTime() < deadline; i++) {
            byte[] valid = doc(r).getBytes(StandardCharsets.UTF_8);
            byte[] b = i % 3 == 0 ? valid : mutate(valid, r);
            long recLimit = r.nextBoolean() ? 16L << 20 : 40 + r.nextInt(400);
            XmlEngine e = XmlEngine.builder().limits(XmlLimits.builder().maxRecordBytes(recLimit).build()).build();
            for (RecordPlan p : plans) {
                for (int chunk : new int[] {0, 1, 7, 64}) {
                    Supplier<XmlSource> s = chunk == 0 ? () -> XmlSource.bytes(b)
                            : () -> XmlSource.inputStream(new ChunkedInputStream(b, chunk), true);
                    String f = outcome(p, e, s, true);
                    String u = outcome(p, e, s, false);
                    assertEquals(u, f, "case " + i + " chunk " + chunk + " limit " + recLimit);
                    errors += f.contains("ERROR") ? 1 : 0;
                    cases++;
                }
            }
        }
        assertTrue(errors > cases / 4 && errors < cases, "both outcomes exercised: " + errors + "/" + cases);
        return new long[] {i, cases, errors};
    }
}
