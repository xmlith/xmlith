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

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/** Gate: identical canonical semantic digests across supported encodings for corpus documents. */
class CrossEncodingCorpusTest {
    static final XmlEngine ENGINE = XmlEngine.secure();

    static String digest(XmlSource s) {
        try (XmlCursor c = ENGINE.open(s)) {
            return NativeEvents.digest(c);
        }
    }

    static String reencode(String utf8Doc, String encName) {
        return utf8Doc.replaceFirst("encoding=\"UTF-8\"", "encoding=\"" + encName + "\"");
    }

    static void allEncodingsMatch(byte[] utf8, String expected) {
        assertEquals(expected, digest(XmlSource.bytes(utf8)), "UTF-8");
        String text = new String(utf8, StandardCharsets.UTF_8);
        ByteArrayOutputStream be = new ByteArrayOutputStream();
        be.writeBytes(new byte[] {(byte) 0xFE, (byte) 0xFF});
        be.writeBytes(reencode(text, "UTF-16").getBytes(StandardCharsets.UTF_16BE));
        byte[] le = reencode(text, "UTF-16LE").getBytes(StandardCharsets.UTF_16LE);
        assertEquals(expected, digest(XmlSource.bytes(be.toByteArray())), "UTF-16 BOM BE");
        assertEquals(expected, digest(XmlSource.bytes(le)), "UTF-16LE declared");
        assertEquals(expected, digest(XmlSource.inputStream(new ChunkedInputStream(le, 4093, 1, 65536), true)), "UTF-16LE streamed");
        assertEquals(expected, digest(XmlSource.reader(new StringReader(text), true)), "Reader");
    }

    @ParameterizedTest
    @ValueSource(strings = {"C01-1K", "C01-10K", "C02-100K", "C02-1M", "C03-1M"})
    void corpusFixtures(String fixture) {
        allEncodingsMatch(Fixtures.load(fixture), Fixtures.entry(fixture).canonicalDigest());
    }

    /** C06 (Unicode mixed) shape at test size: the generator's own deterministic output. */
    @Test
    void unicodeMixedShape(@TempDir Path dir) throws Exception {
        for (long seed : new long[] {601, 602, 603}) {
            Path p = dir.resolve("c06-" + seed + ".xml");
            io.github.xmlith.testkit.FixtureGenerator.generate(io.github.xmlith.testkit.FixtureGenerator.Shape.C06_UNICODE_MIXED, seed, 200_000, p);
            byte[] b = Files.readAllBytes(p);
            allEncodingsMatch(b, digest(XmlSource.bytes(b)));
        }
    }
}
