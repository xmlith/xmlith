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

import com.ctc.wstx.stax.WstxInputFactory;
import com.fasterxml.aalto.stax.InputFactoryImpl;
import java.io.ByteArrayInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.codehaus.stax2.XMLInputFactory2;
import org.codehaus.stax2.io.Stax2ByteArraySource;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlSource;
import io.github.xmlith.core.XmlEngine;
import io.github.xmlith.testkit.CanonicalDigest;
import io.github.xmlith.testkit.ChunkedInputStream;
import io.github.xmlith.testkit.NativeEvents;
import io.github.xmlith.testkit.StaxEvents;

/** Independent reference parsers with the frozen semantic configuration, and the native engine. */
final class Oracles {
    static final XmlEngine ENGINE = XmlEngine.secure();

    enum Oracle { JDK, WOODSTOX, AALTO }

    /** Result: digest when accepted, or the failure description. */
    record Result(boolean accepted, String digest, String error) {
        static Result ok(String d) {
            return new Result(true, d, null);
        }

        static Result fail(String e) {
            return new Result(false, null, e);
        }
    }

    private static final ThreadLocal<XMLInputFactory[]> FACTORIES = ThreadLocal.withInitial(() -> new XMLInputFactory[]{
        configure(XMLInputFactory.newDefaultFactory()), configure(new WstxInputFactory()), configure(new InputFactoryImpl())});

    private Oracles() {
    }

    static XMLInputFactory configure(XMLInputFactory f) {
        f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, false);
        f.setXMLResolver((p, s, b, n) -> {
            throw new XMLStreamException("external resolution denied");
        });
        return f;
    }

    static Result oracle(Oracle o, byte[] xml) {
        XMLInputFactory f = FACTORIES.get()[o.ordinal()];
        try {
            XMLStreamReader r = f instanceof XMLInputFactory2 f2
                    ? f2.createXMLStreamReader(new Stax2ByteArraySource(xml, 0, xml.length))
                    : f.createXMLStreamReader(new ByteArrayInputStream(xml));
            CanonicalDigest d = new CanonicalDigest();
            StaxEvents.pump(r, d);
            r.close();
            return Result.ok(d.hex());
        } catch (XMLStreamException | RuntimeException e) {
            return Result.fail(e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).split("\n")[0]);
        }
    }

    static Result nativeBytes(byte[] xml) {
        try (XmlCursor c = ENGINE.open(XmlSource.bytes(xml))) {
            return Result.ok(NativeEvents.digest(c));
        } catch (XmlException e) {
            return Result.fail(e.code().name());
        }
    }

    /** Streaming parse with an explicit (small) initial window to force compaction/growth at many positions. */
    static Result nativeWindow(byte[] xml, int window, int... chunks) {
        try (XmlCursor c = new io.github.xmlith.core.internal.CursorImpl(io.github.xmlith.core.internal.Sources.parser(
                io.github.xmlith.XmlLimits.secureDefaults(),
                io.github.xmlith.core.internal.ByteInput.of(new ChunkedInputStream(xml, chunks), true), window))) {
            return Result.ok(NativeEvents.digest(c));
        } catch (XmlException e) {
            return Result.fail(e.code().name());
        } catch (java.io.IOException e) {
            return Result.fail("SOURCE_IO_ERROR");
        }
    }

    static Result nativeChunked(byte[] xml, int... chunks) {
        try (XmlCursor c = ENGINE.open(XmlSource.inputStream(new ChunkedInputStream(xml, chunks), true))) {
            return Result.ok(NativeEvents.digest(c));
        } catch (XmlException e) {
            return Result.fail(e.code().name());
        }
    }

    /** Nonblocking feeder fed in the chunk pattern: must equal the blocking parse (events or error code). */
    static Result nativeAsync(byte[] xml, int... chunks) {
        try (io.github.xmlith.core.AsyncXmlFeeder f = ENGINE.openAsync()) {
            io.github.xmlith.testkit.CanonicalDigest d = new io.github.xmlith.testkit.CanonicalDigest();
            java.util.List<io.github.xmlith.testkit.EventSink.Attr> attrs = new java.util.ArrayList<>();
            int at = 0;
            int k = 0;
            for (;;) {
                switch (f.poll()) {
                    case EVENT, END -> {
                        XmlCursor c = f.cursor();
                        switch (c.event()) {
                            case START_DOCUMENT -> d.startDocument();
                            case START_ELEMENT -> {
                                attrs.clear();
                                for (int i = 0, n = c.attributeCount(); i < n; i++) {
                                    attrs.add(new io.github.xmlith.testkit.EventSink.Attr(c.attributeNamespaceUri(i), c.attributeLocalName(i),
                                            c.attributeValue(i).asString()));
                                }
                                d.startElement(c.namespaceUri(), c.localName(), attrs);
                            }
                            case TEXT, CDATA -> d.characters(c.text().asString());
                            case COMMENT -> d.comment(c.text().asString());
                            case PROCESSING_INSTRUCTION -> d.processingInstruction(c.piTarget(), c.text().asString());
                            case END_ELEMENT -> d.endElement(c.namespaceUri(), c.localName());
                            case END_DOCUMENT -> {
                                d.endDocument();
                                return Result.ok(d.hex());
                            }
                        }
                    }
                    case NEED_INPUT -> {
                        while (f.needsInput()) {
                            if (at == xml.length) {
                                f.endOfInput();
                                break;
                            }
                            at += f.feed(xml, at, Math.min(chunks[k++ % chunks.length], xml.length - at));
                        }
                    }
                    case ERROR -> {
                        return Result.fail(f.failure().code().name());
                    }
                }
            }
        }
    }
}
