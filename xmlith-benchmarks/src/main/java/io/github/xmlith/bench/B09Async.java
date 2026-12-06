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

import com.fasterxml.aalto.AsyncByteArrayFeeder;
import com.fasterxml.aalto.AsyncXMLInputFactory;
import com.fasterxml.aalto.AsyncXMLStreamReader;
import com.fasterxml.aalto.stax.InputFactoryImpl;
import java.util.concurrent.TimeUnit;
import javax.xml.stream.XMLStreamConstants;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.AsyncXmlFeeder;
import io.github.xmlith.core.XmlEngine;

/**
 * B09 ASYNC (P9, protocol P789-v1): an in-memory fixture fed in chunks of exactly {@code chunk} bytes to a nonblocking
 * parser; the consumer counts element/comment/PI events and sums name, namespace, attribute-value and in-root text
 * lengths (text events may be split by Aalto's non-coalescing mode, lengths are not). The preflight requires equal
 * results for every row before any timing. Frozen defaults: 3 forks, 5x2s warmup, 8x2s measurement.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 3, jvmArgsAppend = {"-Xms2g", "-Xmx2g", "-XX:+UseParallelGC"})
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 8, time = 2)
@State(Scope.Benchmark)
public class B09Async {
    @Param({"C03-10M", "C03-100M"})
    public String fixture;

    @Param({"4096", "65536"})
    public int chunk;

    @Param({"NATIVE_ASYNC", "AALTO_ASYNC", "NATIVE_BLOCKING"})
    public String row;

    private byte[] xml;
    private XmlEngine engine;
    private AsyncXMLInputFactory aalto;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        xml = Fixtures.load(fixture);
        engine = XmlEngine.secure();
        aalto = new InputFactoryImpl();
        long a = nativeAsync(engine, xml, chunk);
        long b = aaltoAsync(aalto, xml, chunk);
        long c = nativeBlocking(engine, xml);
        if (a != b || a != c) {
            throw new IllegalStateException("P9 preflight: results differ (native async " + a + ", aalto " + b + ", blocking " + c + ")");
        }
    }

    @Benchmark
    public long run() throws Exception {
        return switch (row) {
            case "NATIVE_ASYNC" -> nativeAsync(engine, xml, chunk);
            case "AALTO_ASYNC" -> aaltoAsync(aalto, xml, chunk);
            default -> nativeBlocking(engine, xml);
        };
    }

    static long fold(long events, long sum) {
        return events * 1_000_003L + sum;
    }

    /** Per-event work of the native rows. */
    static final class NativeCounter {
        long events;
        long sum;
        int depth;

        void accept(XmlCursor c) {
            switch (c.event()) {
                case START_ELEMENT -> {
                    events++;
                    depth++;
                    sum += c.localName().length() + c.namespaceUri().length();
                    for (int i = 0, n = c.attributeCount(); i < n; i++) {
                        sum += c.attributeValue(i).utf8Length(); // C03 is ASCII: UTF-8 length = char length (checked)
                    }
                }
                case END_ELEMENT -> {
                    events++;
                    depth--;
                }
                case TEXT, CDATA -> {
                    if (depth > 0) {
                        sum += c.text().utf8Length();
                    }
                }
                case COMMENT, PROCESSING_INSTRUCTION -> events++;
                default -> {
                }
            }
        }
    }

    public static long nativeAsync(XmlEngine e, byte[] xml, int chunk) {
        NativeCounter k = new NativeCounter();
        try (AsyncXmlFeeder f = e.openAsync()) {
            int at = 0;
            int sliceEnd = 0;
            for (;;) {
                switch (f.poll()) {
                    case EVENT -> k.accept(f.cursor());
                    case NEED_INPUT -> {
                        while (f.needsInput()) {
                            if (at == sliceEnd) {
                                if (at == xml.length) {
                                    f.endOfInput();
                                    break;
                                }
                                sliceEnd = Math.min(xml.length, at + chunk);
                            }
                            at += f.feed(xml, at, sliceEnd - at);
                        }
                    }
                    case END -> {
                        return fold(k.events, k.sum);
                    }
                    case ERROR -> throw f.failure();
                }
            }
        }
    }

    public static long nativeBlocking(XmlEngine e, byte[] xml) {
        NativeCounter k = new NativeCounter();
        try (XmlCursor c = e.open(XmlSource.bytes(xml))) {
            while (c.next() != XmlEvent.END_DOCUMENT) {
                k.accept(c);
            }
        }
        return fold(k.events, k.sum);
    }

    public static long aaltoAsync(AsyncXMLInputFactory factory, byte[] xml, int chunk) throws Exception {
        AsyncXMLStreamReader<AsyncByteArrayFeeder> r = factory.createAsyncForByteArray();
        AsyncByteArrayFeeder feeder = r.getInputFeeder();
        long events = 0;
        long sum = 0;
        int depth = 0;
        int at = 0;
        try {
            for (;;) {
                int ev = r.next();
                switch (ev) {
                    case AsyncXMLStreamReader.EVENT_INCOMPLETE -> {
                        if (at == xml.length) {
                            feeder.endOfInput();
                        } else {
                            int n = Math.min(chunk, xml.length - at);
                            feeder.feedInput(xml, at, n); // Aalto borrows the slice (the fixture is immutable)
                            at += n;
                        }
                    }
                    case XMLStreamConstants.START_ELEMENT -> {
                        events++;
                        depth++;
                        sum += r.getLocalName().length();
                        String ns = r.getNamespaceURI();
                        sum += ns == null ? 0 : ns.length();
                        for (int i = 0, n = r.getAttributeCount(); i < n; i++) {
                            sum += r.getAttributeValue(i).length();
                        }
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        events++;
                        depth--;
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                        if (depth > 0) {
                            sum += r.getTextLength();
                        }
                    }
                    case XMLStreamConstants.COMMENT, XMLStreamConstants.PROCESSING_INSTRUCTION -> events++;
                    case XMLStreamConstants.END_DOCUMENT -> {
                        return fold(events, sum);
                    }
                    default -> {
                    }
                }
            }
        } finally {
            r.close();
        }
    }
}
