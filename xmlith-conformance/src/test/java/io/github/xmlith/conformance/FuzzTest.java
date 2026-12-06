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
package io.github.xmlith.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Short deterministic fuzz smoke in the default build (a few seconds per target); the timed campaign runs with
 * {@code ./mvnw -Pfuzz -pl xmlith-conformance test -Dxmlith.fuzzSeconds=1800} (tag "fuzz").
 */
class FuzzTest {
    static final long SMOKE_MS = 3_000;

    static void run(Fuzzer.Report r, String file) throws Exception {
        String d = Fuzzer.describe(r);
        System.out.println(d);
        Files.createDirectories(Fuzzer.failDir());
        Files.writeString(Fuzzer.failDir().resolve(file), d + "\n" + String.join("\n", r.failures()) + "\n");
        assertEquals(List.of(), r.failures());
    }

    @Test
    void parserSmoke() throws Exception {
        run(Fuzzer.fuzzParser(11, SMOKE_MS, Fuzzer.failDir()), "smoke-parser.txt");
    }

    @Test
    void writerSmoke() throws Exception {
        run(Fuzzer.fuzzWriter(12, SMOKE_MS, Fuzzer.failDir()), "smoke-writer.txt");
    }

    @Test
    void decoderSmoke() throws Exception {
        run(Fuzzer.fuzzDecoder(13, SMOKE_MS, Fuzzer.failDir()), "smoke-decoder.txt");
    }

    static long seconds() {
        return Long.getLong("xmlith.fuzzSeconds", 60);
    }

    @Test
    @Tag("fuzz")
    void timedParser() throws Exception {
        run(Fuzzer.fuzzParser(Long.getLong("xmlith.fuzzSeed", 101), seconds() * 1000, Fuzzer.failDir()), "timed-parser.txt");
    }

    @Test
    @Tag("fuzz")
    void timedWriter() throws Exception {
        run(Fuzzer.fuzzWriter(Long.getLong("xmlith.fuzzSeed", 102), seconds() * 1000, Fuzzer.failDir()), "timed-writer.txt");
    }

    @Test
    @Tag("fuzz")
    void timedDecoder() throws Exception {
        run(Fuzzer.fuzzDecoder(Long.getLong("xmlith.fuzzSeed", 103), seconds() * 1000, Fuzzer.failDir()), "timed-decoder.txt");
    }
}
