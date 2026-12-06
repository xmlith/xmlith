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
package io.github.xmlith.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class XmlEmitterTest {
    /** Regression: "]]" at the end of one text() call followed by ">" in the next must not form "]]>". */
    @Test
    void bracketsAcrossConsecutiveTextCallsAreEscaped() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        CanonicalDigest d = new CanonicalDigest();
        try (XmlEmitter e = new XmlEmitter(bos, d, new SplittableRandom(1), XmlEmitter.Style.PLAIN)) {
            e.startDocument();
            e.start("a", List.of());
            e.text("x]]");
            e.text(">y]");
            e.text("]>");
            e.end();
            e.endDocument();
        }
        String xml = bos.toString(StandardCharsets.UTF_8);
        assertEquals("<a>x]]&gt;y]]&gt;</a>", xml);
        assertEquals(d.hex(), GeneratorOracleTest.jdkDigest(bos.toByteArray()));
    }
}
