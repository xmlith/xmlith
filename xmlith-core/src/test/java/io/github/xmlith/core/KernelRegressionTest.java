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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.OutputStream;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/**
 * Regression tests for owned streams and sinks (minimum budget, failing close) and for event locations on long lines.
 */
class KernelRegressionTest {

    /** Minimum working memory + small owned InputStream. */
    @Test
    void minimumBudgetOwnedStream() {
        XmlEngine e = XmlEngine.builder().limits(XmlLimits.builder().maxWorkingMemoryBytes(65536).build()).build();
        ChunkedInputStream in = new ChunkedInputStream("<r/>".getBytes(), 4);
        try (XmlCursor c = e.open(XmlSource.inputStream(in, true))) {
            NativeEvents.trace(c);
        } finally {
            assertEquals(1, in.closeCount(), "owned input must be closed exactly once");
        }
    }

    /** Owned OutputStream whose write fails inside close(). */
    @Test
    void ownedSinkClosedWhenCloseWriteFails() {
        int[] closes = {0};
        OutputStream out = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("write");
            }

            @Override
            public void write(byte[] b, int o, int l) throws IOException {
                throw new IOException("write");
            }

            @Override
            public void close() {
                closes[0]++;
            }
        };
        XmlWriter w = XmlEngine.secure().newWriter(out, XmlWriterOptions.defaults(), true);
        w.writeStartElement("r");
        w.writeText("buffered");
        assertThrows(XmlException.class, w::close);
        w.close();
        assertEquals(1, closes[0], "owned sink must be closed exactly once");
    }

    /** Location on every event of a single long line (time-bounded; quadratic baseline takes far longer). */
    @Test
    void locationOnEveryEventOfOneLongLine() {
        String doc = "<r>" + "<a>x</a>".repeat(200_000) + "</r>";
        long t0 = System.nanoTime();
        try (XmlCursor c = XmlEngine.secure().open(XmlSource.bytes(doc.getBytes()))) {
            for (XmlEvent ev = c.next(); ev != XmlEvent.END_DOCUMENT; ev = c.next()) {
                c.location();
            }
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        org.junit.jupiter.api.Assertions.assertTrue(ms < 5_000, "location() on every event took " + ms + " ms");
    }
}
