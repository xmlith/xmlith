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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;

/** Guaranteed owned-sink cleanup, exception preservation, idempotent close, output limit. */
class WriterCleanupTest {

    /** Sink with independent fault injection at write, flush and close. */
    static final class FaultySink extends OutputStream {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        boolean failWrite;
        boolean failFlush;
        boolean failClose;
        int closes;
        int writesAfterClose;

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (closes > 0) {
                writesAfterClose++;
            }
            if (failWrite) {
                throw new IOException("write");
            }
            data.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            if (failFlush) {
                throw new IOException("flush");
            }
        }

        @Override
        public void close() throws IOException {
            closes++;
            if (failClose) {
                throw new IOException("close");
            }
        }

        String text() {
            return data.toString(StandardCharsets.UTF_8);
        }
    }

    static XmlWriter writer(OutputStream out, boolean owned) {
        return Xml.ENGINE.newWriter(out, XmlWriterOptions.defaults(), owned);
    }

    static void smallDocument(XmlWriter w) {
        w.writeStartElement("r");
        w.writeText("hello");
        // document intentionally left for close() to flush
    }

    @ParameterizedTest(name = "write={0} flush={1} close={2}")
    @CsvSource({
        "true,false,false", "false,true,false", "false,false,true",
        "true,true,false", "true,false,true", "false,true,true", "true,true,true"})
    void closeFailureStillClosesOwnedSinkExactlyOnce(boolean w, boolean f, boolean c) {
        FaultySink sink = new FaultySink();
        XmlWriter xw = writer(sink, true);
        smallDocument(xw);
        sink.failWrite = w;
        sink.failFlush = f;
        sink.failClose = c;
        XmlException x = assertThrows(XmlException.class, xw::close);
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        // the primary failure is the first one in close order; later cleanup failures are suppressed
        String primary = w ? "write" : f ? "flush" : "close";
        assertEquals(primary, x.getCause().getMessage());
        int expectedSuppressed = (w || f) && c ? 1 : 0;
        if (w && f) {
            expectedSuppressed = c ? 1 : 0; // flush is not attempted after a failed write
        }
        assertEquals(expectedSuppressed, x.getSuppressed().length);
        assertEquals(1, sink.closes);
        xw.close(); // idempotent, does not retry or rethrow
        assertEquals(1, sink.closes);
        assertEquals(0, sink.writesAfterClose);
    }

    @ParameterizedTest(name = "write={0} flush={1}")
    @CsvSource({"true,false", "false,true", "true,true"})
    void borrowedSinkIsNeverClosedEvenOnFailure(boolean w, boolean f) {
        FaultySink sink = new FaultySink();
        XmlWriter xw = writer(sink, false);
        smallDocument(xw);
        sink.failWrite = w;
        sink.failFlush = f;
        assertThrows(XmlException.class, xw::close);
        assertEquals(0, sink.closes);
        xw.close();
        assertEquals(0, sink.closes);
    }

    @Test
    void writeFailureDuringDocumentIsTerminalAndCloseWritesNothingMore() {
        FaultySink sink = new FaultySink();
        XmlWriter xw = writer(sink, true);
        xw.writeStartElement("r");
        sink.failWrite = true;
        XmlException x = assertThrows(XmlException.class, () -> xw.writeText("x".repeat(20_000)));
        assertEquals(XmlErrorCode.SINK_IO_ERROR, x.code());
        int before = sink.data.size();
        sink.failWrite = false;
        assertThrows(IllegalStateException.class, () -> xw.writeText("more"));
        xw.close(); // owned sink closed; no buffered output emitted after the terminal failure
        assertEquals(before, sink.data.size());
        assertEquals(1, sink.closes);
    }

    @Test
    void flushFailureIsTerminal() {
        FaultySink sink = new FaultySink();
        XmlWriter xw = writer(sink, true);
        xw.writeStartElement("r");
        sink.failFlush = true;
        assertThrows(XmlException.class, xw::flush);
        sink.failFlush = false;
        int before = sink.data.size();
        assertThrows(IllegalStateException.class, xw::writeEndDocument);
        xw.close();
        assertEquals(before, sink.data.size());
        assertEquals(1, sink.closes);
    }

    @Test
    void successfulCloseFlushesAndClosesOnce() {
        FaultySink sink = new FaultySink();
        XmlWriter xw = writer(sink, true);
        xw.writeStartElement("r");
        xw.writeEndDocument();
        xw.close();
        xw.close();
        assertEquals("<r/>", sink.text());
        assertEquals(1, sink.closes);
    }


    @Test
    void outputLimitExactBoundary() {
        // "<r>" + n*"x" + "</r>" = n + 7 bytes
        for (int limit : new int[] {8, 100, 8191, 8192, 8193, 20_000}) {
            ByteArrayOutputStream ok = new ByteArrayOutputStream();
            try (XmlWriter w = Xml.ENGINE.newWriter(ok, XmlWriterOptions.defaults().withMaxOutputBytes(limit), false)) {
                w.writeStartElement("r");
                w.writeText("x".repeat(limit - 7));
                w.writeEndDocument();
            }
            assertEquals(limit, ok.size());

            FaultySink sink = new FaultySink();
            XmlWriter w = Xml.ENGINE.newWriter(sink, XmlWriterOptions.defaults().withMaxOutputBytes(limit), true);
            w.writeStartElement("r");
            // the limit is detected by the call that exceeds it, not deferred to a later drain
            XmlException x = assertThrows(XmlException.class, () -> {
                w.writeText("x".repeat(limit - 6));
                w.writeEndElement();
            });
            assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, x.code());
            assertEquals(limit, x.limit());
            assertTrue(sink.data.size() <= limit);
            w.close();
            assertTrue(sink.data.size() <= limit, "close must not emit past the limit");
            assertEquals(1, sink.closes);
        }
    }

    @Test
    void outputLimitDetectedByTheExceedingCall() {
        FaultySink sink = new FaultySink();
        XmlWriter w = Xml.ENGINE.newWriter(sink, XmlWriterOptions.defaults().withMaxOutputBytes(10), true);
        w.writeStartElement("r");
        XmlException x = assertThrows(XmlException.class, () -> w.writeText("12345678"));
        assertEquals(XmlErrorCode.OUTPUT_SIZE_LIMIT, x.code());
        assertEquals(10, x.limit());
        IllegalStateException s = assertThrows(IllegalStateException.class, () -> w.writeText("y"));
        assertSame(x, s.getCause());
        w.close();
        assertEquals(1, sink.closes);
        assertArrayEquals(new byte[0], sink.data.toByteArray());
    }
}
