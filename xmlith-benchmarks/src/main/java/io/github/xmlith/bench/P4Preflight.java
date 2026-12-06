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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.bench.bind.P2Binders;
import io.github.xmlith.bench.bind.P4Binders;

/**
 * P4-v1 equivalence preflight (docs/performance/methodology.md): every validation row returns the same verdict and the
 * same error sites as NATIVE on every dataset, the expected verdict (valid / invalid), and every validation+binding
 * row the same digest as BIND_ONLY. Writes preflight-p4.json; exit 1 on any mismatch (no timing run).
 */
public final class P4Preflight {
    private P4Preflight() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        Files.createDirectories(out);
        List<String> checks = new ArrayList<>();
        boolean ok = true;
        List<String> all = new ArrayList<>(P4Fixtures.VALID);
        all.addAll(P4Fixtures.INVALID);
        for (String f : all) {
            byte[] xml = P4Fixtures.load(f);
            P4Rows.Result ref = P4Rows.row("NATIVE", f).validate(xml);
            for (String row : P4Rows.ROWS) {
                P4Rows.Result got = P4Rows.row(row, f).validate(xml);
                boolean pass = got.valid() == P4Fixtures.valid(f) && got.valid() == ref.valid() && got.lines().equals(ref.lines());
                ok &= pass;
                checks.add("{\"bench\":\"B04Validate\",\"fixture\":\"" + f + "\",\"row\":\"" + row + "\",\"valid\":" + got.valid()
                        + ",\"errorSites\":" + got.lines().size() + ",\"pass\":" + pass + "}");
                System.out.println("B04Validate " + f + " " + row + " valid=" + got.valid() + " sites=" + got.lines().size()
                        + (got.managedHighWater() >= 0 ? " managedHighWater=" + got.managedHighWater() : "") + (pass ? " PASS" : " FAIL"));
            }
        }
        for (String f : P4Fixtures.BIND) {
            byte[] xml = P4Fixtures.load(f);
            String ref = P2Binders.digest(P4Binders.reader("BIND_ONLY", f).read(xml));
            for (String row : P4Binders.ROWS) {
                boolean pass = ref.equals(P2Binders.digest(P4Binders.reader(row, f).read(xml)));
                ok &= pass;
                checks.add("{\"bench\":\"B04ValidateBind\",\"fixture\":\"" + f + "\",\"row\":\"" + row + "\",\"pass\":" + pass + "}");
                System.out.println("B04ValidateBind " + f + " " + row + (pass ? " PASS" : " FAIL"));
            }
        }
        Files.writeString(out.resolve("preflight-p4.json"), "{\"protocol\":\"P4-v1\",\"passed\":" + ok + ",\"checks\":[\n" + String.join(",\n", checks)
                + "\n]}\n");
        System.out.println(ok ? "P4 PREFLIGHT PASSED" : "P4 PREFLIGHT FAILED");
        if (!ok) {
            System.exit(1);
        }
    }
}
