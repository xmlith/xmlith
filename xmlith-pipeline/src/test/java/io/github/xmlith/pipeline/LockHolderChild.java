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
package io.github.xmlith.pipeline;

import java.nio.file.Path;
import io.github.xmlith.pipeline.internal.RunLock;

/** Child JVM for {@code BatchHardeningTest}: owns a directory lock, prints LOCKED, holds it until stdin closes. */
public final class LockHolderChild {
    public static void main(String[] a) throws Exception {
        try (RunLock l = RunLock.acquire(Path.of(a[0]), "test directory")) {
            System.out.println("LOCKED");
            System.out.flush();
            while (System.in.read() != -1) {
                // hold
            }
        }
    }
}
