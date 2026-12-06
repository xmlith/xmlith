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

import io.github.xmlith.bench.bind.P2Binders;

/** Profiling driver (not a benchmark): {@code P2ProfileLoop <read|write> <fixture> <binder> <seconds>}, for JFR sampling. */
public final class P2ProfileLoop {
    private P2ProfileLoop() {
    }

    public static void main(String[] args) throws Exception {
        byte[] xml = P2Fixtures.load(args[1]);
        Class<?> model = P2Binders.modelOf(args[1]);
        long end = System.nanoTime() + Long.parseLong(args[3]) * 1_000_000_000L;
        long n = 0;
        long t0 = System.nanoTime();
        if (args[0].equals("read")) {
            P2Binders.Reader r = P2Binders.reader(args[2], model);
            while (System.nanoTime() < end) {
                r.read(xml);
                n++;
            }
        } else {
            Object g = P2Binders.reader("HAND_WOODSTOX", model).read(xml);
            P2Binders.Writer w = P2Binders.writer(args[2], model);
            ByteSink s = new ByteSink(xml.length * 2);
            while (System.nanoTime() < end) {
                w.write(g, s.reset());
                n++;
            }
        }
        System.out.printf("%s %s %s: %d ops, %.1f us/op%n", args[0], args[1], args[2], n, (System.nanoTime() - t0) / 1e3 / n);
    }
}
