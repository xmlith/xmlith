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

/**
 * Availability and mode of the experimental SIMD scanners.
 * <ul>
 *   <li>{@code OFF} - never use SIMD.</li>
 *   <li>{@code AUTO} - use SIMD when {@code jdk.incubator.vector} is resolved in the boot layer, else the SWAR path.</li>
 *   <li>{@code REQUIRE} - fail fast ({@link IllegalStateException}) when the module is absent.</li>
 * </ul>
 * Selected with system property {@code xmlith.simd} (default OFF while experimental).
 */
public final class Simd {
    public enum Mode { OFF, AUTO, REQUIRE }

    private Simd() {
    }

    public static boolean available() {
        return ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent();
    }

    public static Mode configured() {
        return Mode.valueOf(System.getProperty("xmlith.simd", "OFF").toUpperCase(java.util.Locale.ROOT));
    }

    /** Whether the SIMD path is to be used under {@code mode}. */
    public static boolean use(Mode mode) {
        return switch (mode) {
            case OFF -> false;
            case AUTO -> available();
            case REQUIRE -> {
                if (!available()) {
                    throw new IllegalStateException("xmlith.simd=REQUIRE but jdk.incubator.vector is not resolved"
                            + " (start the JVM with --add-modules jdk.incubator.vector)");
                }
                yield true;
            }
        };
    }
}
