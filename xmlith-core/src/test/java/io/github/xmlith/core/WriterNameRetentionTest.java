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

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import io.github.xmlith.XmlWriter;
import io.github.xmlith.XmlWriterOptions;

/**
 * Reproduction (public API only, so it runs unchanged on the candidate): names written by a closed writer must
 * not stay reachable from process-wide state. Before the fix the writer's process-wide name cache keeps up to 512 validated
 * names and their UTF-8 copies, whatever their length.
 */
class WriterNameRetentionTest {
    /** 1,024 code points (the default maxNameLength of the parser) outside the BMP: 2,048 chars, 4,096 UTF-8 bytes. */
    static String maxLengthName(int i) {
        StringBuilder b = new StringBuilder("n").append(i).append('_');
        while (b.codePointCount(0, b.length()) < 1024) {
            b.appendCodePoint(0x10000 + (b.length() % 500)); // LINEAR B: NameChar (XML 1.0 5th edition)
        }
        return b.toString();
    }

    private static void write(String name) {
        OutputStream out = OutputStream.nullOutputStream();
        try (XmlWriter w = Xml.ENGINE.newWriter(out, XmlWriterOptions.defaults(), false)) {
            w.writeStartElement(name);
            w.writeAttribute(name, "v");
            w.writeEndElement();
            w.writeEndDocument();
        }
    }

    private static long reachable(List<WeakReference<String>> refs) throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            System.gc();
            if (refs.stream().allMatch(r -> r.get() == null)) {
                return 0;
            }
            byte[][] pressure = new byte[64][];
            for (int k = 0; k < pressure.length; k++) {
                pressure[k] = new byte[1 << 16];
            }
            Thread.sleep(20);
        }
        return refs.stream().filter(r -> r.get() != null).count();
    }

    @Test
    void maxLengthNamesAreNotRetainedAfterTheWriterIsClosed() throws InterruptedException {
        List<WeakReference<String>> refs = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            String name = maxLengthName(i);
            refs.add(new WeakReference<>(name));
            write(name);
        }
        long kept = reachable(refs);
        // each kept name holds its String (2,048 UTF-16 chars) and its UTF-8 copy (4,096 bytes)
        assertEquals(0, kept, kept + " of 300 maximum-length names (≈ " + kept * 8192 / 1024 + " KiB) stay reachable after their "
                + "writers were closed");
    }

    @Test
    void namesAreNotRetainedWhateverTheirLength() throws InterruptedException {
        // the writer has no name-length limit: a 4-million-character name is valid and accepted
        List<WeakReference<String>> refs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String name = "big" + i + "_" + "x".repeat(4_000_000);
            refs.add(new WeakReference<>(name));
            write(name);
        }
        long kept = reachable(refs);
        assertEquals(0, kept, kept + " names of 4,000,000 characters (≈ " + kept * 8 + " MB with their UTF-8 copies) stay reachable "
                + "after their writers were closed");
    }

    @Test
    void writtenBytesAreUnchangedForLongNames() {
        String name = maxLengthName(7);
        ByteArrayOutputStream a = new ByteArrayOutputStream();
        try (XmlWriter w = Xml.ENGINE.newWriter(a, XmlWriterOptions.defaults(), false)) {
            w.writeStartElement(name);
            w.writeAttribute(name, "v");
            w.writeEndElement();
            w.writeEndDocument();
        }
        String expected = "<" + name + " " + name + "=\"v\"/>";
        assertEquals(expected, a.toString(java.nio.charset.StandardCharsets.UTF_8));
    }
}
