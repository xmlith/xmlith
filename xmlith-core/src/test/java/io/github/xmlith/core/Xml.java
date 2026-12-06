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
package io.github.xmlith.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/** Test helpers: parse to canonical trace, expect failure codes, in-memory and chunked. */
final class Xml {
    static final XmlEngine ENGINE = XmlEngine.secure();

    private Xml() {
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static List<String> trace(byte[] xml) {
        return trace(ENGINE, xml);
    }

    static List<String> trace(XmlEngine engine, byte[] xml) {
        try (XmlCursor c = engine.open(XmlSource.bytes(xml))) {
            return NativeEvents.trace(c);
        }
    }

    static List<String> traceChunked(byte[] xml, int... chunks) {
        try (XmlCursor c = ENGINE.open(XmlSource.inputStream(new ChunkedInputStream(xml, chunks), true))) {
            return NativeEvents.trace(c);
        }
    }

    /** Asserts the trace between D and Z (exclusive). */
    static void ok(String xml, String... expected) {
        List<String> t = trace(utf8(xml));
        assertEquals("D", t.get(0));
        assertEquals(Arrays.asList(expected), t.subList(1, t.size() - 1), xml);
        // the same through a 1-byte chunked stream
        assertEquals(t, traceChunked(utf8(xml), 1), "chunked: " + xml);
    }

    static XmlException fails(byte[] xml, XmlErrorCode code) {
        return fails(ENGINE, xml, code);
    }

    static XmlException fails(XmlEngine engine, byte[] xml, XmlErrorCode code) {
        XmlException e1 = failure(() -> trace(engine, xml));
        assertEquals(code, e1.code(), () -> "bytes source: " + e1.getMessage());
        XmlException e2 = failure(() -> {
            try (XmlCursor c = engine.open(XmlSource.inputStream(new ChunkedInputStream(xml, 1, 3, 7), true))) {
                NativeEvents.trace(c);
            }
        });
        assertEquals(code, e2.code(), () -> "chunked source: " + e2.getMessage());
        return e1;
    }

    static XmlException fails(String xml, XmlErrorCode code) {
        return fails(utf8(xml), code);
    }

    static XmlException failure(Runnable r) {
        try {
            r.run();
        } catch (XmlException e) {
            return e;
        }
        return fail("expected XmlException");
    }

    static XmlEngine withLimits(XmlLimits limits) {
        return XmlEngine.builder().limits(limits).build();
    }
}
