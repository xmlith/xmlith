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
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.bench.bind.P2Binders;
import io.github.xmlith.core.XmlEngine;

/**
 * P2-v1 equivalence preflight (docs/performance/methodology.md): every read row's digest equals the hand-Woodstox
 * reference on every dataset; every write row's output is well-formed for the native secure parser and reads back
 * (hand-Woodstox and native) to the digest of the source graph. Writes {@code preflight-p2.json}; exit 1 on mismatch.
 *
 * <p>Usage: {@code P2Preflight <out-dir> [fixture...]}
 */
public final class P2Preflight {
    private P2Preflight() {
    }

    public record Check(String workload, String fixture, String row, boolean ok, String detail) {
    }

    public static List<Check> run(List<String> fixtures) throws Exception {
        List<Check> checks = new ArrayList<>();
        for (String fx : fixtures) {
            byte[] xml = P2Fixtures.load(fx);
            Class<?> model = P2Binders.modelOf(fx);
            Object ref = P2Binders.reader("HAND_WOODSTOX", model).read(xml);
            String refDigest = P2Binders.digest(ref);
            for (String row : P2Binders.ROWS) {
                String d;
                try {
                    d = P2Binders.digest(P2Binders.reader(row, model).read(xml));
                } catch (Exception e) {
                    d = "FAILED: " + e;
                }
                checks.add(new Check("read", fx, row, d.equals(refDigest), d.equals(refDigest) ? "digest " + d.substring(0, 12) : d));
            }
            for (String row : P2Binders.ROWS) {
                String detail;
                boolean ok;
                try {
                    ByteSink sink = new ByteSink(1 << 16);
                    P2Binders.writer(row, model).write(ref, sink);
                    byte[] out = sink.toByteArray();
                    String viaHand = P2Binders.digest(P2Binders.reader("HAND_WOODSTOX", model).read(out));
                    String viaNative = P2Binders.digest(P2Binders.reader("NATIVE", model).read(out));
                    boolean wf = wellFormed(out);
                    ok = wf && viaHand.equals(refDigest) && viaNative.equals(refDigest);
                    detail = "bytes " + out.length + ", well-formed " + wf + ", read-back hand " + viaHand.equals(refDigest) + ", native "
                            + viaNative.equals(refDigest);
                } catch (Exception e) {
                    ok = false;
                    detail = "FAILED: " + e;
                }
                checks.add(new Check("write", fx, row, ok, detail));
            }
        }
        return checks;
    }

    static boolean wellFormed(byte[] doc) {
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(doc))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                // drain
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        List<String> fixtures = args.length > 1 ? List.of(args).subList(1, args.length) : P2Fixtures.ALL;
        List<Check> checks = run(fixtures);
        boolean passed = checks.stream().allMatch(Check::ok);
        StringBuilder j = new StringBuilder("{\"preflightVersion\": \"P2-v1\", \"passed\": ").append(passed).append(", \"checks\": [");
        for (int i = 0; i < checks.size(); i++) {
            Check c = checks.get(i);
            j.append(i == 0 ? "" : ",").append("\n  {\"workload\": \"").append(c.workload()).append("\", \"fixture\": \"").append(c.fixture())
                    .append("\", \"row\": \"").append(c.row()).append("\", \"ok\": ").append(c.ok()).append(", \"detail\": \"")
                    .append(c.detail().replace("\\", "\\\\").replace("\"", "'")).append("\"}");
            System.out.println((c.ok() ? "ok   " : "FAIL ") + c.workload() + " " + c.fixture() + " " + c.row() + ": " + c.detail());
        }
        j.append("\n]}\n");
        Files.createDirectories(out);
        Files.writeString(out.resolve("preflight-p2.json"), j.toString());
        if (!passed) {
            System.exit(1);
        }
    }
}
