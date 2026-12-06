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

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import io.github.xmlith.bench.bind.orders.OrdersModel;
import io.github.xmlith.testkit.CorpusTool;

/**
 * P2-v1 datasets (docs/performance/methodology.md): C03 from the frozen corpus (manifest SHA-256 checked by
 * {@link Fixtures#load}); ORD generated in memory from a fixed seed and checked against the SHA-256 frozen here.
 */
public final class P2Fixtures {
    private P2Fixtures() {
    }

    public static final List<String> TX = List.of("C03-1M", "C03-10M");
    public static final List<String> ORD = List.of("ORD-1M", "ORD-10M");
    public static final List<String> ALL = List.of("C03-1M", "C03-10M", "ORD-1M", "ORD-10M");

    /** id -> {seed, target bytes}. */
    static final Map<String, long[]> ORD_DEFS = Map.of("ORD-1M", new long[] {2101, 1L << 20}, "ORD-10M", new long[] {2102, 10L << 20});
    /** Frozen at protocol P2-v1 (before any measurement). */
    static final Map<String, String> ORD_SHA256 = Map.of(
            "ORD-1M", "7729a3ef435829c5105067ba2454d69ef94e628c51173e2d226e9f6c30c74858",
            "ORD-10M", "8e8542274fa3040b529a086190eb972287a12190c974f3762707c4eb7ace5fc0");

    private static final Map<String, byte[]> CACHE = new ConcurrentHashMap<>();

    public static boolean isOrd(String id) {
        return ORD_DEFS.containsKey(id);
    }

    public static byte[] load(String id) {
        if (!isOrd(id)) {
            return Fixtures.load(id);
        }
        return CACHE.computeIfAbsent(id, k -> {
            long[] d = ORD_DEFS.get(k);
            byte[] b = OrdersModel.generate(d[0], d[1]);
            String sha = CorpusTool.sha256(b);
            if (!sha.equals(ORD_SHA256.get(k))) {
                throw new IllegalStateException("generated " + k + " does not match the frozen SHA-256 (" + sha + ")");
            }
            return b;
        }).clone();
    }

    public static long bytes(String id) {
        return isOrd(id) ? load(id).length : Fixtures.entry(id).bytes();
    }
}
