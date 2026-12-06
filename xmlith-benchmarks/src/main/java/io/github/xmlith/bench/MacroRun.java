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

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Macro harness: one engine, one fixture, read from the file system per run
 * (warm OS cache), B01 raw-event consumption, separate JVM per invocation so that process RSS
 * can be measured externally ({@code /usr/bin/time -l} on macOS). Prints one CSV line per run.
 *
 * <p>Usage: {@code MacroRun <engine> <fixture> <warmups> <runs>}.
 */
public final class MacroRun {
    private MacroRun() {
    }

    public static void main(String[] args) throws Exception {
        String engine = args[0];
        String fixture = args[1];
        int warmups = Integer.parseInt(args[2]);
        int runs = Integer.parseInt(args[3]);
        Fixtures.ensure(fixture);
        Path p = Fixtures.path(fixture);
        long bytes = Files.size(p);
        boolean nat = engine.equals("NATIVE");
        StaxEngine stax = nat ? null : StaxEngine.valueOf(engine);
        var factory = nat ? null : stax.newFactory();
        io.github.xmlith.core.XmlEngine nativeEngine = io.github.xmlith.core.XmlEngine.secure();
        long sink = 0;
        long managedHighWater = -1;
        for (int i = 0; i < warmups + runs; i++) {
            long t0 = System.nanoTime();
            if (nat) {
                // streaming from the file through the engine's own 64 KiB window (bounded memory)
                io.github.xmlith.XmlCursor c = nativeEngine.open(io.github.xmlith.XmlSource.path(p));
                sink += NativeConsumers.rawEvents(c);
                managedHighWater = Math.max(managedHighWater, ((io.github.xmlith.core.internal.CursorImpl) c).managedHighWater());
            } else {
                try (InputStream in = new BufferedInputStream(Files.newInputStream(p), 1 << 16)) {
                    sink += LightConsumers.rawEvents(factory.createXMLStreamReader(in));
                }
            }
            long dt = System.nanoTime() - t0;
            if (i >= warmups) {
                System.out.printf(Locale.ROOT, "macro,%s,%s,%d,%d,%.3f,%.1f%n", engine, fixture, i - warmups, bytes,
                        dt / 1e6, bytes / 1048576.0 / (dt / 1e9));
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
        // managed = engine working-memory reservation high-water (native only); heap = JVM heap pools; RSS is measured externally
        System.out.printf(Locale.ROOT, "macro-summary,%s,%s,peakHeapBytes=%d,managedHighWaterBytes=%s,gcCount=%d,gcTimeMs=%d,checksum=%d%n",
                engine, fixture, peakHeap, managedHighWater < 0 ? "n/a" : Long.toString(managedHighWater), gcCount, gcMs, sink);
    }
}
