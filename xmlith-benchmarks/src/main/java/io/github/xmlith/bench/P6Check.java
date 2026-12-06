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
import java.util.concurrent.ConcurrentHashMap;

/**
 * P6-v1 result equivalence (in-process, before timing): for every query of the dataset the row returns the identical
 * ordered list of values as NATIVE_INDEXED, which equals NATIVE_STREAMING.
 */
public final class P6Check {
    private P6Check() {
    }

    private static final ConcurrentHashMap<String, List<String>> REF = new ConcurrentHashMap<>();

    public static List<String> values(P6Rows.Row r, byte[] xml, int q) throws Exception {
        P6Rows.Collect c = new P6Rows.Collect();
        Object s = r.build(xml);
        try {
            r.query(s, xml, r.compile(q), c);
        } finally {
            r.close(s);
        }
        return c.values;
    }

    static List<String> reference(String dataset, int q) throws Exception {
        String k = dataset + "/" + q;
        List<String> v = REF.get(k);
        if (v == null) {
            v = values(P6Rows.row("NATIVE_INDEXED"), P2Fixtures.load(dataset), q);
            REF.put(k, v);
        }
        return v;
    }

    public static void require(String row, String dataset) throws Exception {
        P6Rows.Row r = P6Rows.row(row);
        byte[] xml = P2Fixtures.load(dataset);
        for (int q : P6Rows.queries(dataset)) {
            if (!r.supports(q)) {
                continue;
            }
            if (!values(r, xml, q).equals(reference(dataset, q))) {
                throw new IllegalStateException(row + " Q" + (q + 1) + " results differ from NATIVE_INDEXED on " + dataset);
            }
        }
    }
}
