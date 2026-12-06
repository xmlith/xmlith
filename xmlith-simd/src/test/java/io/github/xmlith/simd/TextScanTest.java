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
package io.github.xmlith.simd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class TextScanTest {
    @Test
    void vectorEqualsSwarOnEveryStartAndLength() {
        SplittableRandom r = new SplittableRandom(2402);
        byte[] alphabet = {'a', 'b', ' ', '<', '&', '>', '\n', '\t', (byte) 0xC3, (byte) 0xA9, 0x1F, 0x7F, '"'};
        for (int round = 0; round < 2000; round++) {
            byte[] b = new byte[r.nextInt(1, 200)];
            int density = r.nextInt(1, 60);
            for (int i = 0; i < b.length; i++) {
                b[i] = r.nextInt(density) == 0 ? alphabet[r.nextInt(alphabet.length)] : (byte) ('a' + r.nextInt(26));
            }
            for (int p = 0; p <= b.length; p++) {
                assertEquals(TextScan.swar(b, p, b.length), TextScan.vector(b, p, b.length), "round " + round + " p " + p);
            }
        }
    }

    @Test
    void modes() {
        assertTrue(Simd.available(), "tests run with --add-modules jdk.incubator.vector");
        assertTrue(Simd.use(Simd.Mode.AUTO));
        assertTrue(Simd.use(Simd.Mode.REQUIRE));
        assertEquals(false, Simd.use(Simd.Mode.OFF));
        assertEquals(Simd.Mode.OFF, Simd.configured());
        assertThrows(IllegalArgumentException.class, () -> Simd.Mode.valueOf("BOGUS"));
    }
}
