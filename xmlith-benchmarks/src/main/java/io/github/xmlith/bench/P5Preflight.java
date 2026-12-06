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
package io.github.xmlith.bench;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import io.github.xmlith.XmlSource;
import io.github.xmlith.bench.bind.P5Pipelines;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.testkit.CorpusTool;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;

/**
 * P5-v1 equivalence preflight (docs/performance/methodology.md): every row of every cell produces the NATIVE_FUSED
 * output (bytes, or canonical events for T3, which must also re-parse well-formed); the native report is COMMITTED with
 * the expected counts; negative inputs (truncated, trailing garbage, an invalid record for T5) commit nothing. Writes
 * preflight-p5.json and plan explains; exit 1 on any mismatch (no timing run).
 */
public final class P5Preflight {
    private P5Preflight() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        List<String> checks = new ArrayList<>();
        boolean ok = true;
        XmlEngine engine = XmlEngine.secure();
        for (String w : P5Pipelines.WORKLOADS) {
            Files.writeString(out.resolve("explain-" + w + ".txt"), P5Pipelines.plan(w).explain());
        }
        for (String cell : P5Pipelines.CELLS) {
            String w = cell.substring(0, 2);
            String f = cell.substring(3);
            byte[] xml = P2Fixtures.load(f);
            byte[] ref = P5Check.output(P5Pipelines.op("NATIVE_FUSED", w), xml);
            String refFp = P5Check.fingerprint(w, ref);
            TransformPlan plan = P5Pipelines.plan(w);
            PipelineOptions po = w.equals("T5") ? PipelineOptions.staged().validate(schema(), ValidationOptions.failFast())
                    : PipelineOptions.staged();
            TransformReport rep = Pipeline.run(engine, plan, XmlSource.bytes(xml), OutputTarget.stream(new java.io.ByteArrayOutputStream()), po);
            boolean committed = rep.committed() && (w.equals("T3") ? rep.removed() > 0 : rep.emitted() > 0 && rep.recordsSeen() >= rep.emitted());
            ok &= committed;
            checks.add("{\"cell\":\"" + cell + "\",\"row\":\"NATIVE_FUSED\",\"fingerprint\":\"" + refFp + "\",\"outputBytes\":" + ref.length
                    + ",\"recordsSeen\":" + rep.recordsSeen() + ",\"filtered\":" + rep.filtered() + ",\"emitted\":" + rep.emitted()
                    + ",\"removed\":" + rep.removed() + ",\"managedHighWater\":" + rep.managedHighWater() + ",\"pass\":" + committed + "}");
            System.out.println("P5 " + cell + " NATIVE_FUSED " + refFp + " bytes=" + ref.length + " seen=" + rep.recordsSeen() + " emitted="
                    + rep.emitted() + " removed=" + rep.removed() + (committed ? " PASS" : " FAIL " + rep.failure()));
            for (String row : P5Pipelines.rows(w)) {
                if (row.equals("NATIVE_FUSED")) {
                    continue;
                }
                String fp;
                try {
                    fp = P5Check.fingerprint(w, P5Check.output(P5Pipelines.op(row, w), xml));
                } catch (Exception e) {
                    fp = "error:" + e;
                }
                boolean pass = fp.equals(refFp);
                ok &= pass;
                checks.add("{\"cell\":\"" + cell + "\",\"row\":\"" + row + "\",\"fingerprint\":\"" + fp.replace("\"", "'") + "\",\"pass\":" + pass + "}");
                System.out.println("P5 " + cell + " " + row + " " + fp + (pass ? " PASS" : " FAIL"));
            }
            if (f.endsWith("-1M")) {
                ok &= negative(engine, cell, w, plan, po, xml, checks);
            }
        }
        Files.writeString(out.resolve("preflight-p5.json"), "{\"protocol\":\"P5-v1\",\"pass\":" + ok + ",\"checks\":[\n"
                + String.join(",\n", checks) + "\n]}\n");
        System.out.println(ok ? "P5 PREFLIGHT PASS" : "P5 PREFLIGHT FAIL");
        if (!ok) {
            System.exit(1);
        }
    }

    static RecordSchema schema() {
        return RecordSchema.compile(SchemaSource.bytes(P4Fixtures.schema("tx"), "tx.xsd"));
    }

    static boolean negative(XmlEngine engine, String cell, String w, TransformPlan plan, PipelineOptions po, byte[] xml, List<String> checks) {
        List<byte[]> bad = new ArrayList<>();
        bad.add(Arrays.copyOf(xml, xml.length / 2));
        byte[] tail = Arrays.copyOf(xml, xml.length + 7);
        System.arraycopy("<junk/>".getBytes(StandardCharsets.US_ASCII), 0, tail, xml.length, 7);
        bad.add(tail);
        if (w.equals("T5")) {
            String s = new String(xml, StandardCharsets.UTF_8);
            int k = s.lastIndexOf("<t:Amount>");
            bad.add((s.substring(0, k + 10) + "1.999" + s.substring(s.indexOf("</t:Amount>", k))).getBytes(StandardCharsets.UTF_8));
        }
        boolean ok = true;
        String[] names = {"truncated", "trailing", "invalidRecord"};
        for (int i = 0; i < bad.size(); i++) {
            java.io.ByteArrayOutputStream dest = new java.io.ByteArrayOutputStream();
            TransformReport r = Pipeline.run(engine, plan, XmlSource.bytes(bad.get(i)), OutputTarget.stream(dest), po);
            boolean pass = !r.committed() && dest.size() == 0;
            ok &= pass;
            checks.add("{\"cell\":\"" + cell + "\",\"negative\":\"" + names[i] + "\",\"status\":\"" + r.status() + "\",\"bytesReachingTarget\":"
                    + dest.size() + ",\"failure\":\"" + (r.failure() == null ? "" : r.failure().code()) + "\",\"pass\":" + pass + "}");
            System.out.println("P5 " + cell + " negative " + names[i] + " " + r.status() + " " + (r.failure() == null ? "" : r.failure().code())
                    + (pass ? " PASS" : " FAIL"));
        }
        return ok;
    }

    static final Class<?> SHA = CorpusTool.class;
}
