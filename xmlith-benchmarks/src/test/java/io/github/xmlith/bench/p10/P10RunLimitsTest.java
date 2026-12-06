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
package io.github.xmlith.bench.p10;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlLimits;

/**
 * The P10 engine must accept the C10-1M fixture (≈ 344 MB > the 256 MiB secure default, which failed every 1M row with
 * INPUT_SIZE_LIMIT) while every other limit stays at its secure default (precedent: ExtractionRun, LargeFileRun).
 */
class P10RunLimitsTest {
    @Test
    void acceptsTheOneMillionRecordFixtureAndKeepsEveryOtherSecureDefault() {
        XmlLimits l = P10Run.E.limits();
        assertTrue(l.maxInputBytes() >= 4L << 30, "maxInputBytes " + l.maxInputBytes());
        assertEquals(XmlLimits.secureDefaults().toBuilder().maxInputBytes(l.maxInputBytes()).build().toString(), l.toString());
    }
}
