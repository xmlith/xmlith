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

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.validate.DocumentValidator;
import io.github.xmlith.validate.RecordSchema;
import io.github.xmlith.validate.RecordSelection;
import io.github.xmlith.validate.SchemaSource;
import io.github.xmlith.validate.ValidationOptions;
import io.github.xmlith.validate.ValidationReport;

/**
 * P4-v1 macro row (informational, docs/performance/methodology.md): one validation route over the frozen C03-100M
 * corpus streamed from the file system (warm OS cache), separate JVM per invocation so that peak RSS is measured
 * externally ({@code tools/p4-macro.sh}). Prints one CSV line per run and a summary with heap peak, managed
 * high-water (native) and GC counts. Usage: {@code P4Macro <NATIVE|PROVIDER_DIRECT> <fixture> <warmups> <runs>}.
 */
public final class P4Macro {
    private P4Macro() {
    }

    public static void main(String[] args) throws Exception {
        String row = args[0];
        String fixture = args[1];
        int warmups = Integer.parseInt(args[2]);
        int runs = Integer.parseInt(args[3]);
        Fixtures.ensure(fixture);
        Path p = Fixtures.path(fixture);
        long bytes = Files.size(p);
        byte[] xsd = P4Fixtures.schema(P4Fixtures.schemaOf(fixture));
        XmlEngine engine = XmlEngine.secure();
        RecordSchema nat = row.equals("NATIVE") ? RecordSchema.compile(SchemaSource.bytes(xsd, P4Fixtures.schemaOf(fixture) + ".xsd")) : null;
        DocumentValidator direct = row.equals("PROVIDER_DIRECT") ? DocumentValidator.compile(SchemaSource.bytes(xsd, P4Fixtures.schemaOf(fixture) + ".xsd")) : null;
        if (nat == null && direct == null) {
            throw new IllegalArgumentException("row must be NATIVE or PROVIDER_DIRECT: " + row);
        }
        long managed = -1;
        for (int i = 0; i < warmups + runs; i++) {
            long t0 = System.nanoTime();
            ValidationReport r = nat != null
                    ? nat.validate(engine, XmlSource.path(p), RecordSelection.document(), ValidationOptions.failFast())
                    : direct.validateWithProvider(XmlSource.path(p), ValidationOptions.failFast());
            long dt = System.nanoTime() - t0;
            if (!r.isValid()) {
                throw new IllegalStateException(row + " did not report " + fixture + " valid: " + r.status() + " " + r.errors());
            }
            if (nat != null) {
                managed = Math.max(managed, r.managedHighWater());
            }
            if (i >= warmups) {
                System.out.printf(Locale.ROOT, "p4macro,%s,%s,%d,%d,%.3f,%.1f%n", row, fixture, i - warmups, bytes, dt / 1e6,
                        bytes / 1048576.0 / (dt / 1e9));
            }
        }
        long peakHeap = 0;
        for (MemoryPoolMXBean mp : ManagementFactory.getMemoryPoolMXBeans()) {
            if (mp.getType() == MemoryType.HEAP && mp.getPeakUsage() != null) {
                peakHeap += mp.getPeakUsage().getUsed();
            }
        }
        long gcCount = 0;
        long gcMs = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcMs += Math.max(0, gc.getCollectionTime());
        }
        System.out.printf(Locale.ROOT, "p4macro-summary,%s,%s,peakHeapBytes=%d,managedHighWaterBytes=%s,gcCount=%d,gcTimeMs=%d%n", row,
                fixture, peakHeap, managed < 0 ? "n/a" : Long.toString(managed), gcCount, gcMs);
    }
}
