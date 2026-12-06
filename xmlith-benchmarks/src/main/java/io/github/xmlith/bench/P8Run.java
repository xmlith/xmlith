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

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.pipeline.OutputTarget;
import io.github.xmlith.pipeline.Pipeline;
import io.github.xmlith.pipeline.PipelineOptions;
import io.github.xmlith.pipeline.TransformReport;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.project.Namespaces;
import io.github.xmlith.transform.ParallelOptions;
import io.github.xmlith.transform.RecordTransform;
import io.github.xmlith.transform.Transform;
import io.github.xmlith.transform.TransformPlan;
import io.github.xmlith.transform.internal.ParallelRun;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;

/**
 * P8 parallel-records runner (P789-v1, wall clock): {@code W1} = C08 validated + filtered NDJSON of all 24 fields, {@code W2}
 * = C03 T2 CSV. For workers 1, 2, 4, 8 (ordered) and 8 unordered, {@code runs} runs each (median reported), output to a
 * SHA-256 hashing stream (PROVISIONAL); every digest must equal the 1-worker digest (unordered: same record count; its
 * bytes differ by order). The coordinator-only scan (records sealed and dropped) is the scanner ceiling.
 *
 * <pre>java -Xmx4g -cp benchmarks.jar io.github.xmlith.bench.P8Run &lt;out-dir&gt; &lt;W1|W2&gt; &lt;fixture.xml&gt; [runs=5]</pre>
 */
public final class P8Run {
    private P8Run() {
    }

    static final class Hashing extends OutputStream {
        final MessageDigest md;
        long n;

        Hashing() throws Exception {
            md = MessageDigest.getInstance("SHA-256");
        }

        @Override
        public void write(int b) {
            md.update((byte) b);
            n++;
        }

        @Override
        public void write(byte[] b, int o, int l) {
            md.update(b, o, l);
            n += l;
        }

        String hex() {
            return HexFormat.of().formatHex(md.digest());
        }
    }

    public static TransformPlan w1() {
        Namespaces ns = Namespaces.of("f", C08Feed.NS);
        RecordTransform t = Transform.records("/f:feed/f:rec", ns).filter("f:active = 'true'").required("id", "@id", FieldType.LONG)
                .required("seq", "@seq", FieldType.LONG);
        for (int k = 1; k <= 8; k++) {
            t.required("s" + k, "f:s" + k, FieldType.STRING);
        }
        FieldType[] it = {FieldType.LONG, FieldType.LONG, FieldType.INT, FieldType.INT, FieldType.LONG, FieldType.INT};
        for (int k = 1; k <= 6; k++) {
            t.required("i" + k, "f:i" + k, it[k - 1]);
        }
        for (int k = 1; k <= 5; k++) {
            t.required("d" + k, "f:d" + k, FieldType.DECIMAL);
        }
        t.required("date1", "f:date1", FieldType.DATE).required("date2", "f:date2", FieldType.DATE).required("ts", "f:ts",
                FieldType.OFFSET_DATE_TIME).required("active", "f:active", FieldType.BOOLEAN).required("flag", "f:flag", FieldType.BOOLEAN);
        return t.toNdjson();
    }

    public static void main(String[] a) throws Exception {
        Path outDir = Path.of(a[0]);
        String workload = a[1];
        Path fixture = Path.of(a[2]);
        int runs = a.length > 3 ? Integer.parseInt(a[3]) : 5;
        Files.createDirectories(outDir);
        byte[] xml = Files.readAllBytes(fixture);
        XmlEngine engine = XmlEngine.builder().limits(XmlLimits.secureDefaults().toBuilder().maxInputBytes(Long.MAX_VALUE / 4)
                .maxOutputBytes(Long.MAX_VALUE / 4).build()).build();
        TransformPlan plan;
        PipelineOptions base = PipelineOptions.provisional().withMaxOutputBytes(Long.MAX_VALUE / 4);
        if (workload.equals("W1")) {
            plan = w1();
            RecordSchema schema = RecordSchema.compile(SchemaSource.bytes(C08Feed.schema(), "feed.xsd"));
            base = base.validate(schema, ValidationOptions.failFast());
        } else {
            plan = io.github.xmlith.bench.bind.P5Pipelines.plan("T2");
        }
        List<String> lines = new ArrayList<>();
        lines.add("config,run,ms,mib_per_s,records,bytes,sha256,execution");
        String ref = null;
        double ref1 = 0;
        StringBuilder sum = new StringBuilder("# P8 screening — " + workload + " on " + fixture.getFileName() + " (" + xml.length
                + " bytes), runs=" + runs + "\n\n| config | median ms | MiB/s | speedup vs 1 | digest |\n|---|---:|---:|---:|---|\n");
        String[] configs = {"coordinator-only", "1", "2", "4", "8", "8-unordered"};
        for (String cfg : configs) {
            double[] ms = new double[runs];
            String digest = null;
            for (int r = -1; r < runs; r++) { // run -1 warms up
                ParallelRun.benchCoordinatorOnly = cfg.equals("coordinator-only");
                ParallelOptions po = switch (cfg) {
                    case "coordinator-only" -> ParallelOptions.workers(2);
                    case "8-unordered" -> ParallelOptions.workers(8).unordered();
                    default -> ParallelOptions.workers(Integer.parseInt(cfg));
                };
                Hashing h = new Hashing();
                long t0 = System.nanoTime();
                TransformReport rep = Pipeline.run(engine, plan, XmlSource.bytes(xml), OutputTarget.stream(h), base.parallel(po));
                long t = System.nanoTime() - t0;
                ParallelRun.benchCoordinatorOnly = false;
                if (!cfg.equals("coordinator-only") && !rep.committed()) {
                    throw new IllegalStateException(cfg + ": " + rep.failure());
                }
                digest = h.hex();
                if (r >= 0) {
                    ms[r] = t / 1e6;
                    lines.add(cfg + "," + r + "," + ms[r] + "," + (xml.length / 1048576.0) / (ms[r] / 1000) + "," + rep.emitted() + "," + h.n
                            + "," + digest + ",\"" + rep.execution() + "\"");
                }
            }
            double med = median(ms);
            double mibs = (xml.length / 1048576.0) / (med / 1000);
            if (cfg.equals("1")) {
                ref = digest;
                ref1 = med;
            }
            String check = cfg.equals("coordinator-only") ? "n/a" : cfg.equals("8-unordered") ? "order-free" : digest.equals(ref) ? "= 1-worker"
                    : "DIFFERS";
            if (check.equals("DIFFERS")) {
                throw new IllegalStateException(cfg + " digest differs from the 1-worker digest");
            }
            sum.append("| ").append(cfg).append(" | ").append(String.format("%.1f", med)).append(" | ").append(String.format("%.1f", mibs))
                    .append(" | ").append(ref1 > 0 && !cfg.equals("coordinator-only") ? String.format("%.2f", ref1 / med) : "—").append(" | ")
                    .append(check).append(" |\n");
            System.out.println(cfg + " median " + String.format("%.1f", med) + " ms " + String.format("%.1f", mibs) + " MiB/s " + check);
        }
        sum.append("\nHost: ").append(Runtime.getRuntime().availableProcessors()).append(" logical CPUs; JDK ").append(Runtime.version())
                .append(". SCREENING unless run on the dedicated host (P789-v1).\n");
        Files.write(outDir.resolve(workload + "-runs.csv"), lines, StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve(workload + "-summary.md"), sum.toString());
    }

    static double median(double[] v) {
        double[] c = v.clone();
        Arrays.sort(c);
        return c.length % 2 == 1 ? c[c.length / 2] : (c[c.length / 2 - 1] + c[c.length / 2]) / 2;
    }
}
