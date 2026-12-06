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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Classifies one run's host evidence (start, during, end snapshots of {@code tools/host-info.sh}) with the shared
 * fail-closed rules of {@link Qualification#host}: FORMAL only on the dedicated bare-metal Linux x86-64 host without
 * interference, otherwise SCREENING with the reasons. Used by {@code tools/qualification-scorecard.sh} for the protocols
 * whose report tools have no formal path of their own (P4–P9); it records the class and never judges a gate.
 *
 * <pre>java -cp benchmarks.jar io.github.xmlith.bench.HostEvidence &lt;start&gt; &lt;during&gt; &lt;end&gt;</pre>
 */
public final class HostEvidence {
    private HostEvidence() {
    }

    record Classification(boolean formal, List<String> reasons) {
        String text() {
            return formal ? "FORMAL (dedicated host evidence complete)" : "SCREENING (" + String.join("; ", reasons) + ")";
        }
    }

    static Classification classify(Path start, Path during, Path end) throws java.io.IOException {
        Qualification.HostResult h = Qualification.host(List.of(start), List.of(during), List.of(end));
        List<String> reasons = new ArrayList<>(h.campaign());
        reasons.addAll(h.dedicated());
        return new Classification(reasons.isEmpty(), List.copyOf(reasons));
    }

    public static void main(String[] a) throws Exception {
        if (a.length != 3) {
            System.err.println("usage: HostEvidence <host-start.txt> <host-during.txt> <host-end.txt>");
            System.exit(2);
        }
        Classification c = classify(Path.of(a[0]), Path.of(a[1]), Path.of(a[2]));
        System.out.println(c.text());
        System.exit(c.formal() ? 0 : 3);
    }
}
