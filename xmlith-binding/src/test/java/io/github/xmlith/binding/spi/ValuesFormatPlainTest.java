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
package io.github.xmlith.binding.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A2: {@code Values.formatPlain} equals {@code BigDecimal.toPlainString} on every value it accepts. */
class ValuesFormatPlainTest {
    static void check(BigDecimal d, char[] buf) {
        int n = Values.formatPlain(d, buf);
        if (n >= 0) {
            assertEquals(d.toPlainString(), new String(buf, 0, n), () -> d.unscaledValue() + "E" + (-d.scale()));
        } else {
            assertEquals(true, d.scale() > 40 || d.scale() < -40 || d.precision() > 18, d::toString);
        }
    }

    @Test
    void equalsToPlainString() {
        char[] buf = new char[64];
        long[] edges = {0, 1, -1, 9, 10, -10, 99, 100, 123456789012345678L, -999999999999999999L, 999999999999999999L,
                1_000_000_000_000_000_000L, Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE + 1};
        for (long u : edges) {
            for (int scale = -45; scale <= 45; scale++) {
                check(new BigDecimal(BigInteger.valueOf(u), scale), buf);
                check(BigDecimal.valueOf(u, scale), buf);
            }
        }
        for (String s : new String[] {"0.00", "-0.5", "1E+3", "0E+5", "0E-5", "12.3400", "-0.000001", "1e-40", "1e+40", "123.45"}) {
            check(new BigDecimal(s), buf);
        }
        Random r = new Random(9);
        for (int i = 0; i < 1_000_000; i++) {
            long u = switch (r.nextInt(4)) {
                case 0 -> r.nextLong();
                case 1 -> r.nextInt();
                case 2 -> r.nextInt(1000) - 500;
                default -> r.nextLong() % 1_000_000_000_000L;
            };
            check(BigDecimal.valueOf(u, r.nextInt(97) - 48), buf);
        }
    }
}
