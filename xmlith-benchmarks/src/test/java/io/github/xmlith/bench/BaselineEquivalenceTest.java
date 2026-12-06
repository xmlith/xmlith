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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import io.github.xmlith.bench.bind.Binders;
import io.github.xmlith.bench.bind.Model;
import io.github.xmlith.testkit.Corpus;

/**
 * Gate evidence: every competitor produces the generator's canonical digest on every
 * valid fixture, rejects every invalid fixture, and all binders/projections agree.
 */
class BaselineEquivalenceTest {

    static Stream<Arguments> validFixtures() {
        return Corpus.VALID.stream().flatMap(d -> Stream.of(StaxEngine.values()).map(e -> Arguments.of(d.id(), e)));
    }

    static Stream<Arguments> invalidFixtures() {
        return Corpus.INVALID.stream().flatMap(d -> Stream.of(StaxEngine.values()).map(e -> Arguments.of(d.id(), e)));
    }

    @ParameterizedTest(name = "{1} digest {0}")
    @MethodSource("validFixtures")
    void competitorDigestMatchesGeneratorOracle(String fixture, StaxEngine engine) throws Exception {
        byte[] xml = Fixtures.load(fixture);
        assertEquals(Fixtures.entry(fixture).canonicalDigest(), Digests.stax(engine, xml));
    }

    @ParameterizedTest(name = "{1} rejects {0}")
    @MethodSource("invalidFixtures")
    void competitorRejectsInvalidFixture(String fixture, StaxEngine engine) {
        byte[] xml = Fixtures.load(fixture);
        assertThrows(Exception.class, () -> Digests.stax(engine, xml));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("binders")
    void bindersProduceIdenticalModel(String binder) throws Exception {
        for (String f : new String[]{"C03-1M", "C03-10M"}) {
            byte[] xml = Fixtures.load(f);
            String ref = Model.digest(Binders.hand(StaxEngine.WOODSTOX).read(xml));
            assertEquals(ref, Model.digest(B02Bind.create(binder).read(xml)), binder + " on " + f);
        }
    }

    static Stream<String> binders() {
        return Stream.of("JAXB_SAX_JDK", "JAXB_STAX_WOODSTOX", "JACKSON_XML", "HAND_WOODSTOX", "HAND_AALTO", "HAND_JDK");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("engines")
    void projectionsAgreeAcrossEngines(StaxEngine engine) throws Exception {
        byte[] xml = Fixtures.load("C03-10M");
        var ref3 = Projections.threeOfTwenty(StaxEngine.WOODSTOX, StaxEngine.WOODSTOX.newFactory(), xml);
        var ref20 = Projections.twentyOfTwenty(StaxEngine.WOODSTOX, StaxEngine.WOODSTOX.newFactory(), xml);
        assertEquals(ref3, Projections.threeOfTwenty(engine, engine.newFactory(), xml));
        assertEquals(ref20, Projections.twentyOfTwenty(engine, engine.newFactory(), xml));
        assertEquals(ref3.records, ref20.records);
        assertEquals(ref3.accepted, ref20.accepted);
        assertEquals(Fixtures.entry("C03-10M").records(), ref3.records);
    }

    static Stream<StaxEngine> engines() {
        return Stream.of(StaxEngine.values());
    }
}
