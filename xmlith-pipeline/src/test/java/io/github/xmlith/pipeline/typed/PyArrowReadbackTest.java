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
package io.github.xmlith.pipeline.typed;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

/**
 * On a host without a {@code docker} binary (the Linux verification container) the availability probe must report
 * "unavailable" so the readback tests skip (or fail with the "required" message), not error with "Cannot run program".
 */
class PyArrowReadbackTest {
    @Test
    void aMissingBinaryIsUnavailableNotAnError() throws Exception {
        assertFalse(PyArrowReadback.run("xmlith-d061-no-such-binary", "version"));
    }
}
