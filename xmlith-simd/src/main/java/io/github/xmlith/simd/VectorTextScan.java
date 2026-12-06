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

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/** Loaded only when the Vector API path is used (keeps TextScan.swar usable without the module). */
final class VectorTextScan {
    private VectorTextScan() {
    }

    static final VectorSpecies<Byte> S = ByteVector.SPECIES_PREFERRED;

    static int scan(byte[] b, int p, int lim) {
        int vl = S.length();
        for (; p + vl <= lim; p += vl) {
            ByteVector v = ByteVector.fromArray(S, b, p);
            VectorMask<Byte> m = v.compare(VectorOperators.LT, (byte) 0x20) // controls and (signed) bytes >= 0x80
                    .or(v.compare(VectorOperators.EQ, (byte) '<'))
                    .or(v.compare(VectorOperators.EQ, (byte) '&'))
                    .or(v.compare(VectorOperators.EQ, (byte) '>'));
            if (m.anyTrue()) {
                return p + m.firstTrue();
            }
        }
        for (; p < lim; p++) {
            byte c = b[p];
            if (c < 0x20 || c == '<' || c == '&' || c == '>') {
                return p;
            }
        }
        return lim;
    }
}
