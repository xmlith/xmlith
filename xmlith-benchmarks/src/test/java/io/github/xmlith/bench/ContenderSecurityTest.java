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
package io.github.xmlith.bench;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Security settings of contenders: with the frozen configuration no contender reads a
 * local canary file through an external entity. Observed behavior (reject vs. unresolved) is
 * recorded
 */
class ContenderSecurityTest {
    @TempDir
    Path tmp;

    @ParameterizedTest
    @EnumSource(StaxEngine.class)
    void externalEntityCanaryIsNeverRead(StaxEngine engine) throws Exception {
        Path canary = tmp.resolve("canary.txt");
        Files.writeString(canary, "CANARY-SECRET-7f3a");
        String doc = "<?xml version=\"1.0\"?>\n<!DOCTYPE r [<!ENTITY e SYSTEM \"" + canary.toUri() + "\">]>\n<r>&e;</r>";
        // The harness (StaxEvents) rejects DTD events; here we deliberately continue past the DTD
        // event to observe whether the provider itself would expand the external entity.
        StringBuilder seen = new StringBuilder();
        String outcome;
        try {
            var f = engine.newFactory();
            var r = engine.open(f, doc.getBytes(StandardCharsets.UTF_8));
            while (r.hasNext()) {
                int ev = r.next();
                seen.append(ev).append(' ');
                if (ev == javax.xml.stream.XMLStreamConstants.CHARACTERS) {
                    seen.append('[').append(r.getText()).append("] ");
                }
                if (ev == javax.xml.stream.XMLStreamConstants.ENTITY_REFERENCE) {
                    seen.append("[entity-ref ").append(r.getLocalName()).append("] ");
                }
            }
            outcome = "events: " + seen;
        } catch (Exception e) {
            outcome = "rejected: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        System.out.println("[contender-security] " + engine + " -> " + outcome);
        assertFalse(outcome.contains("CANARY-SECRET"), engine + " leaked canary: " + outcome);
    }
}
