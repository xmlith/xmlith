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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import io.github.xmlith.core.internal.Utf8;

/**
 * Lexical forms of one enum type, indexed by ordinal. Matching is exact (no trimming or case folding).
 * Immutable; a static constant of generated codecs.
 */
public final class EnumTable<E extends Enum<E>> {
    final E[] constants;
    final String[] lexical;
    final byte[][] utf8;
    final String typeName;

    private EnumTable(E[] constants, String[] lexical) {
        if (constants.length != lexical.length) {
            throw new IllegalArgumentException("one lexical form per constant expected");
        }
        Set<String> seen = new HashSet<>();
        this.utf8 = new byte[lexical.length][];
        for (int i = 0; i < constants.length; i++) {
            if (constants[i].ordinal() != i) {
                throw new IllegalArgumentException("constants must be in ordinal order");
            }
            if (!seen.add(lexical[i])) {
                throw new IllegalArgumentException("duplicate enum lexical form '" + lexical[i] + "'");
            }
            utf8[i] = Utf8.encodeStrict(lexical[i], "enum lexical form");
        }
        this.constants = constants.clone();
        this.lexical = lexical.clone();
        this.typeName = constants.length == 0 ? "?" : constants[0].getDeclaringClass().getName();
    }

    public static <E extends Enum<E>> EnumTable<E> of(E[] constantsInOrdinalOrder, String... lexical) {
        return new EnumTable<>(constantsInOrdinalOrder, lexical);
    }

    public String lexical(E value) {
        return lexical[value.ordinal()];
    }

    /** The constant whose lexical form equals the UTF-8 bytes, or null. */
    E find(byte[] b, int off, int len) {
        for (int i = 0; i < utf8.length; i++) {
            byte[] u = utf8[i];
            if (u.length == len && Arrays.equals(u, 0, len, b, off, off + len)) {
                return constants[i];
            }
        }
        return null;
    }

    /** As {@link #find(byte[], int, int)} for a Java string (default values). */
    public E find(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        return find(b, 0, b.length);
    }
}
