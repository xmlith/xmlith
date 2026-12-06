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

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import io.github.xmlith.core.XmlEngine;

/** Gate: native projection output is independently equal to every StAX baseline (3-of-20 and 20-of-20). */
class NativeProjectionEquivalenceTest {
    @ParameterizedTest
    @ValueSource(strings = {"C03-1M", "C03-10M"})
    void nativeEqualsEveryStaxBaseline(String fixture) throws Exception {
        byte[] xml = Fixtures.load(fixture);
        XmlEngine e = XmlEngine.secure();
        Projections.Result n3 = NativeProjections.threeOfTwenty(e, xml);
        Projections.Result n3b = NativeProjections.threeOfTwentyNoPushdown(e, xml);
        Projections.Result n20 = NativeProjections.twentyOfTwenty(e, xml);
        assertEquals(n3, n3b, "pushdown does not change results");
        for (StaxEngine s : StaxEngine.values()) {
            assertEquals(Projections.threeOfTwenty(s, s.newFactory(), xml), n3, s + " 3-of-20");
            assertEquals(Projections.twentyOfTwenty(s, s.newFactory(), xml), n20, s + " 20-of-20");
        }
        // the unchanged StAX baseline consumer code over the opt-in adapter
        javax.xml.stream.XMLInputFactory adapter = StaxEngine.configure(new io.github.xmlith.stax.XmlEngineInputFactory());
        assertEquals(n3, Projections.threeOfTwenty(StaxEngine.JDK, adapter, xml), "3-of-20 via StAX adapter");
        assertEquals(n20, Projections.twentyOfTwenty(StaxEngine.JDK, adapter, xml), "20-of-20 via StAX adapter");
        System.out.println(fixture + " " + n3 + " / 20-of-20 accepted " + n20.accepted);
    }
}
