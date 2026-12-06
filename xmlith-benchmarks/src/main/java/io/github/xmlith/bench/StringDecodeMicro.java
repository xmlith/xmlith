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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;

/**
 * Evaluation (informational): JDK {@code new String(bytes, UTF_8)} versus a decoder that
 * relies on the scanner's prior UTF-8 validation, on the non-ASCII text and attribute values of
 * C06-10M... (first 200,000 values of C06-100M). Both variants run in the same JVM and trial.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 6, time = 1)
@State(Scope.Benchmark)
public class StringDecodeMicro {
    byte[][] values;
    char[] scratch = new char[1 << 20];

    @Setup
    public void setup() {
        List<byte[]> l = new ArrayList<>();
        try (var c = XmlEngine.secure().open(XmlSource.bytes(Fixtures.load("C06-100M")))) {
            for (XmlEvent e = c.next(); e != XmlEvent.END_DOCUMENT && l.size() < 200_000; e = c.next()) {
                if (e == XmlEvent.TEXT) {
                    byte[] b = c.text().copyUtf8();
                    if (hasHigh(b)) {
                        l.add(b);
                    }
                }
            }
        }
        values = l.toArray(new byte[0][]);
    }

    static boolean hasHigh(byte[] b) {
        for (byte x : b) {
            if (x < 0) {
                return true;
            }
        }
        return false;
    }

    @Benchmark
    public long jdk() {
        long h = 0;
        for (byte[] b : values) {
            h += new String(b, 0, b.length, StandardCharsets.UTF_8).hashCode();
        }
        return h;
    }

    @Benchmark
    public long prevalidated() {
        long h = 0;
        for (byte[] b : values) {
            h += decodeValid(b, 0, b.length, scratch).hashCode();
        }
        return h;
    }

    /** Decodes UTF-8 already validated by the scanner (no checks) into chars, then one String copy. */
    static String decodeValid(byte[] b, int off, int len, char[] out) {
        int n = 0;
        int i = off;
        int e = off + len;
        while (i < e) {
            int c = b[i];
            if (c >= 0) {
                out[n++] = (char) c;
                i++;
            } else if ((c & 0xE0) == 0xC0) {
                out[n++] = (char) (((c & 0x1F) << 6) | (b[i + 1] & 0x3F));
                i += 2;
            } else if ((c & 0xF0) == 0xE0) {
                out[n++] = (char) (((c & 0x0F) << 12) | ((b[i + 1] & 0x3F) << 6) | (b[i + 2] & 0x3F));
                i += 3;
            } else {
                int cp = ((c & 0x07) << 18) | ((b[i + 1] & 0x3F) << 12) | ((b[i + 2] & 0x3F) << 6) | (b[i + 3] & 0x3F);
                out[n++] = Character.highSurrogate(cp);
                out[n++] = Character.lowSurrogate(cp);
                i += 4;
            }
        }
        return new String(out, 0, n);
    }
}
