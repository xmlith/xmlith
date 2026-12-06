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
package io.github.xmlith.query.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.core.internal.MemoryBudget;
import io.github.xmlith.query.IndexOptions;

/** C2: the 32-bit aux column round-trips offsets and arena references, and a chunk widens exactly when needed. */
class IndexAuxTest {
    @Test
    void encodingRoundTripsAndWidensWithoutLoss() {
        StringBuilder b = new StringBuilder("<r>");
        for (int i = 0; i < 3000; i++) {
            b.append("<i>v").append(i).append("</i>");
        }
        b.append("</r>");
        byte[] src = b.toString().getBytes(StandardCharsets.UTF_8);
        IndexData d = IndexData.build(XmlEngine.secure(), src, new MemoryBudget(1L << 30), IndexOptions.defaults());
        long[] before = new long[d.nodes()];
        for (int n = 0; n < before.length; n++) {
            before[n] = d.offsetOf(n);
        }
        long structure = d.memory().structureBytes();
        // values that fit stay narrow: arena references at the edges of the encodable range
        long[] narrow = {0, 1, Integer.MAX_VALUE, IndexData.ARENA | (2047L << 32) | (IndexData.ARENA_CHUNK - 1), IndexData.ARENA};
        for (long v : narrow) {
            d.setAuxForTest(5, v);
            assertEquals(v, d.offsetOf(5));
        }
        assertEquals(structure, d.memory().structureBytes(), "no widening for encodable values");
        // values that do not fit widen the chunk; every other entry keeps its value
        for (long v : new long[] {Integer.MAX_VALUE + 1L, 5L << 32, -1L, IndexData.ARENA | (2048L << 32)}) {
            d.setAuxForTest(7, v);
            assertEquals(v, d.offsetOf(7));
        }
        for (int n = 0; n < before.length; n++) {
            if (n != 5 && n != 7) {
                assertEquals(before[n], d.offsetOf(n), "node " + n);
            }
        }
        assertEquals(true, d.memory().structureBytes() > structure, "the widened chunk is charged");
    }
}
