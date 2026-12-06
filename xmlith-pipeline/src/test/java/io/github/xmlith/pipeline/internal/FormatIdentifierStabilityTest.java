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
package io.github.xmlith.pipeline.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Persisted format identifiers keep their original names when the Java packages move to
 * {@code io.github.xmlith}, so data written by earlier builds keeps its meaning and identities are not re-keyed.
 */
class FormatIdentifierStabilityTest {

    @Test
    void checkpointFormatAndRunLockNameAreUnchanged() {
        assertEquals("xmlengine-checkpoint", Checkpoint.FORMAT);
        assertEquals(".xmlengine.lock", RunLock.NAME);
    }

    @Test
    void canonicalIdentityEncodingIsUnchanged() {
        // Golden value computed independently from the documented encoding: SHA-256 over the domain separator
        // "xmlengine-canonical-id", VERSION 2 as 8-byte big-endian, then tag + 8-byte length + bytes for
        // S"batch-run", F"k", S"v".
        assertEquals("d19a730a2ac9871642d459a483bfff399ae47b9d36899daaa84b3fc1ff1cd9a5",
                CanonicalId.of("batch-run").field("k").str("v").hex());
    }
}
