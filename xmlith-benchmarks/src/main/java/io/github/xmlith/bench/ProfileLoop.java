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

import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Profiling driver (not a benchmark): repeatedly runs the B01 native consumer on one fixture for a fixed time so
 * that JFR can sample it. Usage: {@code ProfileLoop <fixture> <seconds> [NATIVE|AALTO|WOODSTOX|JDK]}.
 */
public final class ProfileLoop {
    private ProfileLoop() {
    }

    public static void main(String[] args) throws Exception {
        byte[] xml = Fixtures.load(args[0]);
        long end = System.nanoTime() + Long.parseLong(args[1]) * 1_000_000_000L;
        String engine = args.length > 2 ? args[2] : "NATIVE";
        XmlEngine e = XmlEngine.secure();
        StaxEngine stax = engine.equals("NATIVE") ? null : StaxEngine.valueOf(engine);
        var f = stax == null ? null : stax.newFactory();
        long sink = 0;
        long n = 0;
        long t0 = System.nanoTime();
        while (System.nanoTime() < end) {
            sink += stax == null ? NativeConsumers.rawEvents(e.open(XmlSource.bytes(xml)))
                    : LightConsumers.rawEvents(stax.open(f, xml));
            n++;
        }
        double s = (System.nanoTime() - t0) / 1e9;
        System.out.printf("%s %s: %d docs, %.1f MiB/s (sink %d)%n", engine, args[0], n, n * (double) xml.length / 1048576 / s, sink);
    }
}
