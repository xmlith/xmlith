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

import java.io.ByteArrayOutputStream;
import javax.xml.stream.XMLStreamReader;
import io.github.xmlith.bench.bind.P5Pipelines;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.CorpusTool;
import io.github.xmlith.testkit.StaxEvents;

/** P5-v1 output equivalence: SHA-256 of the bytes (JSON/NDJSON/CSV) or the canonical event digest (T3 XML). */
public final class P5Check {
    private P5Check() {
    }

    public static byte[] output(P5Pipelines.Op op, byte[] xml) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(xml.length);
        op.run(xml, bo);
        return bo.toByteArray();
    }

    public static String fingerprint(String workload, byte[] out) throws Exception {
        if (!workload.equals("T3")) {
            return "sha256:" + CorpusTool.sha256(out);
        }
        StaxEngine e = StaxEngine.WOODSTOX;
        XMLStreamReader r = e.open(e.newFactory(), out);
        CanonicalDigest d = new CanonicalDigest();
        StaxEvents.pump(r, d);
        r.close();
        return "events:" + d.hex();
    }
}
