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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Uncertainty evaluation (docs/performance/methodology.md). A fork-level percentile
 * bootstrap of the geometric-mean throughput ratio: for each resample, every fixture's NATIVE and
 * contender throughputs are the means of fork values drawn with replacement; the geomean of the
 * per-fixture ratios is recorded. Captures between-fork variance of one run only.
 */
final class Confirmation {
    private Confirmation() {
    }

    /** Packs native fork values, then contender fork values, with the native count first. */
    static double[] forkRatios(ReportTool.Row nat, ReportTool.Row ref) {
        List<Double> a = nat.forkMibps();
        List<Double> b = ref.forkMibps();
        double[] out = new double[1 + a.size() + b.size()];
        out[0] = a.size();
        for (int i = 0; i < a.size(); i++) {
            out[1 + i] = a.get(i);
        }
        for (int i = 0; i < b.size(); i++) {
            out[1 + a.size() + i] = b.get(i);
        }
        return out;
    }

    /** Returns {2.5th, 97.5th} percentile of the bootstrap geomean, or null if any engine has fewer than 2 forks. */
    static double[] bootstrapGeomean(Map<String, double[]> perFixture, int resamples, long seed) {
        if (perFixture.isEmpty()) {
            return null;
        }
        List<double[]> nat = new ArrayList<>();
        List<double[]> ref = new ArrayList<>();
        for (double[] p : perFixture.values()) {
            int na = (int) p[0];
            double[] a = Arrays.copyOfRange(p, 1, 1 + na);
            double[] b = Arrays.copyOfRange(p, 1 + na, p.length);
            if (a.length < 2 || b.length < 2) {
                return null;
            }
            nat.add(a);
            ref.add(b);
        }
        SplittableRandom rnd = new SplittableRandom(seed);
        double[] g = new double[resamples];
        for (int r = 0; r < resamples; r++) {
            double logSum = 0;
            for (int f = 0; f < nat.size(); f++) {
                logSum += Math.log(resampleMean(nat.get(f), rnd) / resampleMean(ref.get(f), rnd));
            }
            g[r] = Math.exp(logSum / nat.size());
        }
        Arrays.sort(g);
        return new double[] {g[(int) Math.floor(0.025 * (resamples - 1))], g[(int) Math.ceil(0.975 * (resamples - 1))]};
    }

    private static double resampleMean(double[] x, SplittableRandom rnd) {
        double s = 0;
        for (int i = 0; i < x.length; i++) {
            s += x[rnd.nextInt(x.length)];
        }
        return s / x.length;
    }
}
