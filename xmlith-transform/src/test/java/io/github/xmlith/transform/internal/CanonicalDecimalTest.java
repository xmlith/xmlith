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
package io.github.xmlith.transform.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlException;
import io.github.xmlith.core.internal.ValueCodec;

/** The canonical-decimal fast path returns exactly what the converter would output, and only for valid input. */
class CanonicalDecimalTest {
    static final String ALPHA = "0123456789.-+ \t5a";

    @Test
    void fastPathEqualsConverter() {
        SplittableRandom r = new SplittableRandom(42);
        int fast = 0;
        for (int i = 0; i < 200_000; i++) {
            StringBuilder b = new StringBuilder();
            for (int k = 0, n = r.nextInt(9); k < n; k++) {
                b.append(ALPHA.charAt(r.nextInt(r.nextInt(4) == 0 ? ALPHA.length() : 11)));
            }
            String s = b.toString();
            byte[] u = ("xx" + s + "yy").getBytes(StandardCharsets.US_ASCII);
            long span = RecordRun.canonicalDecimal(u, 2, s.length());
            String want;
            try {
                want = ValueCodec.parseDecimal(u, 2, 2 + s.length()).toPlainString();
            } catch (XmlException e) {
                want = null;
            }
            if (span >= 0) {
                fast++;
                String got = new String(u, (int) (span >>> 32), (int) span, StandardCharsets.US_ASCII);
                assertEquals(want, got, "'" + s + "'");
            }
        }
        for (String c : new String[] {"473.33", "0", "0.00", "-1.5", " 12 ", "10", "0.5"}) {
            byte[] u = c.getBytes(StandardCharsets.US_ASCII);
            assertTrue(RecordRun.canonicalDecimal(u, 0, u.length) >= 0, c);
        }
        for (String c : new String[] {"-0", "-0.00", "+1", "01", ".5", "5.", "1e5", "", " ", "1.2.3"}) {
            byte[] u = c.getBytes(StandardCharsets.US_ASCII);
            assertEquals(-1, RecordRun.canonicalDecimal(u, 0, u.length), c);
        }
        assertTrue(fast > 10_000, "fast path taken " + fast);
    }
}
