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
package io.github.xmlith.jaxp.spi;

/** Name checks shared by the provider bridges. */
public final class Names {
    private Names() {
    }

    /**
     * True for an unprefixed XML name (NCName) under the XML 1.0 Fifth Edition rules of the native kernel
     * ({@link XmlText#isNcName}). Until this used {@code Character.isLetter}, which accepted U+00AA/U+00B5/U+00BA as
     * a first character and refused some XML name characters (Alignment).
     */
    public static boolean isNcName(String s) {
        return XmlText.isNcName(s);
    }

    public static String requireNcName(String s, String what) {
        if (!isNcName(s)) {
            throw new IllegalArgumentException(what + " is not an unprefixed XML name: " + s);
        }
        return s;
    }
}
