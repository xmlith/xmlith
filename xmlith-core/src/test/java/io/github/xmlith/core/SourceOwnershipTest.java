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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Pipe;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLimits;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.internal.ByteInput;
import io.github.xmlith.core.internal.Parser;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;

/** Transactional source acquisition and parser initialization; quota and budget boundaries. */
class SourceOwnershipTest {

    static final XmlLimits MIN_MEMORY = XmlLimits.builder().maxWorkingMemoryBytes(64 * 1024).build();

    /** Regression: the minimum legal budget must open a small owned stream. */
    @Test
    void minimumWorkingMemoryOpensOwnedStream() {
        XmlEngine e = Xml.withLimits(MIN_MEMORY);
        byte[] doc = Xml.utf8("<r a='1'>t</r>");
        ChunkedInputStream in = new ChunkedInputStream(doc, 3);
        try (XmlCursor c = e.open(XmlSource.inputStream(in, true))) {
            assertEquals(Xml.trace(doc), trace(c));
        }
        assertEquals(1, in.closeCount());
    }

    @Test
    void minimumWorkingMemoryAllSourceKinds(@TempDir Path dir) throws IOException {
        XmlEngine e = Xml.withLimits(MIN_MEMORY);
        // many window refills; every token fits the budget-adapted window
        byte[] doc = Xml.utf8("<r>" + "<a b='&amp;'>x\r\n</a>".repeat(10_000) + "</r>");
        Path f = dir.resolve("d.xml");
        Files.write(f, doc);
        try (XmlCursor c = e.open(XmlSource.path(f))) {
            NativeEvents.trace(c);
        }
        try (XmlCursor c = e.open(XmlSource.bytes(doc))) {
            NativeEvents.trace(c);
        }
        try (XmlCursor c = e.open(XmlSource.byteBuffer(ByteBuffer.wrap(doc)))) {
            NativeEvents.trace(c);
        }
        try (XmlCursor c = e.open(XmlSource.channel(java.nio.channels.Channels.newChannel(
                new ChunkedInputStream(doc, 4096)), true))) {
            NativeEvents.trace(c);
        }
    }

    /** A token that cannot fit the budget fails with the budget limit, never IllegalStateException. */
    @Test
    void oversizedTokenAtMinimumBudgetIsAWorkingMemoryLimit() {
        XmlEngine e = Xml.withLimits(MIN_MEMORY.toBuilder().maxTextLength(16 * 1024 * 1024).build());
        ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<r>" + "x".repeat(300_000) + "</r>"), 4096);
        XmlException x = Xml.failure(() -> {
            try (XmlCursor c = e.open(XmlSource.inputStream(in, true))) {
                NativeEvents.trace(c);
            }
        });
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, x.code());
        assertEquals(64 * 1024, x.limit());
        assertEquals(1, in.closeCount());
    }

    @Test
    void impossibleInitialWindowIsRejectedAsLimitNotStateError() {
        XmlException x = assertThrows(XmlException.class,
                () -> new Parser(MIN_MEMORY, ByteInput.of(new ChunkedInputStream(new byte[0]), true), 1 << 20));
        assertEquals(XmlErrorCode.WORKING_MEMORY_LIMIT, x.code());
        assertEquals(64 * 1024, x.limit());
    }


    private static final BiFunction<XmlLimits, ByteInput, Parser> FAILING = (l, in) -> {
        throw new XmlException(XmlErrorCode.WORKING_MEMORY_LIMIT, "injected", io.github.xmlith.XmlLocation.UNKNOWN, 1, null);
    };

    @Test
    void initFailureClosesOwnedStreamExactlyOnce() {
        ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        XmlException x = assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.inputStream(in, true), FAILING));
        assertTrue(x.getMessage().endsWith("injected"), x.getMessage());
        assertEquals(1, in.closeCount());
    }

    @Test
    void initFailureNeverClosesBorrowedStream() {
        ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.inputStream(in, false), FAILING));
        assertEquals(0, in.closeCount());
    }

    @Test
    void initFailureClosesOwnedPathChannel(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("d.xml");
        Files.write(f, Xml.utf8("<r/>"));
        List<ByteInput> seen = new ArrayList<>();
        assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.path(f), (l, in) -> {
            seen.add(in);
            return FAILING.apply(l, in);
        }));
        assertEquals(1, seen.size());
        assertThrows(IOException.class, () -> seen.get(0).read(new byte[4], 0, 4)); // channel closed
    }

    @Test
    void initFailureChannelOwnership() throws IOException {
        CountingChannel owned = new CountingChannel();
        assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.channel(owned, true), FAILING));
        assertEquals(1, owned.closes);
        CountingChannel borrowed = new CountingChannel();
        assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.channel(borrowed, false), FAILING));
        assertEquals(0, borrowed.closes);
    }

    @Test
    void unexpectedRuntimeFailureDuringInitAlsoClosesOwnedInput() {
        ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        assertThrows(IllegalStateException.class, () -> Xml.ENGINE.open(XmlSource.inputStream(in, true), (l, b) -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals(1, in.closeCount());
    }

    @Test
    void initFailureCloseErrorIsSuppressedNotLost() {
        java.io.InputStream bad = new java.io.InputStream() {
            @Override
            public int read() {
                return -1;
            }

            @Override
            public void close() throws IOException {
                throw new IOException("close failed");
            }
        };
        XmlException x = assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.inputStream(bad, true), FAILING));
        assertTrue(x.getMessage().endsWith("injected"), x.getMessage());
        assertEquals(1, x.getSuppressed().length);
    }

    @Test
    void nonBlockingOwnedChannelIsRejectedAndClosed() throws IOException {
        Pipe pipe = Pipe.open();
        pipe.source().configureBlocking(false);
        XmlException x = assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.channel(pipe.source(), true)));
        assertEquals(XmlErrorCode.SOURCE_IO_ERROR, x.code());
        assertFalse(pipe.source().isOpen());
        pipe.sink().close();

        Pipe p2 = Pipe.open();
        p2.source().configureBlocking(false);
        assertThrows(XmlException.class, () -> Xml.ENGINE.open(XmlSource.channel(p2.source(), false)));
        assertTrue(p2.source().isOpen());
        p2.source().close();
        p2.sink().close();
    }

    @Test
    void ownedInputClosedExactlyOnceAcrossCompletionAndClose() {
        ChunkedInputStream in = new ChunkedInputStream(Xml.utf8("<r/>"), 2);
        XmlCursor c = Xml.ENGINE.open(XmlSource.inputStream(in, true));
        NativeEvents.trace(c);
        c.close();
        c.close();
        assertEquals(1, in.closeCount());

        ChunkedInputStream bad = new ChunkedInputStream(Xml.utf8("<r>"), 2);
        XmlCursor c2 = Xml.ENGINE.open(XmlSource.inputStream(bad, true));
        assertThrows(XmlException.class, () -> NativeEvents.trace(c2));
        c2.close();
        assertEquals(1, bad.closeCount());
    }


    @Test
    void distinctNameQuotaCountsDocumentNamesOnly() {
        XmlEngine one = Xml.withLimits(XmlLimits.builder().maxDistinctNames(1).build());
        LimitsTest.parses(one, "<a/>");
        LimitsTest.parses(one, "<a><a/></a>");
        LimitsTest.limitFails(one, "<a><b/></a>", XmlErrorCode.DISTINCT_NAMES_LIMIT, 1);

        XmlEngine three = Xml.withLimits(XmlLimits.builder().maxDistinctNames(3).build());
        LimitsTest.parses(three, "<a b='1'><c/></a>");
        LimitsTest.limitFails(three, "<a b='1'><c/><d/></a>", XmlErrorCode.DISTINCT_NAMES_LIMIT, 3);
        // predefined xml/xmlns names and the XML namespace URI are not document names
        LimitsTest.parses(three, "<a xml:lang='en'/>");
    }


    static List<String> trace(XmlCursor c) {
        return NativeEvents.trace(c);
    }

    static final class CountingChannel implements ReadableByteChannel {
        int closes;

        @Override
        public int read(ByteBuffer dst) {
            return -1;
        }

        @Override
        public boolean isOpen() {
            return closes == 0;
        }

        @Override
        public void close() {
            closes++;
        }
    }
}
