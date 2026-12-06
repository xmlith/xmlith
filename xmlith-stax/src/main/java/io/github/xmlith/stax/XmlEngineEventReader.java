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
package io.github.xmlith.stax;

import java.util.NoSuchElementException;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.events.XMLEvent;

/**
 * {@link XMLEventReader} over an {@link XMLStreamReader}: normally the adapter's native stream reader, but any
 * namespace-aware reader works through its public interface (for example a filtered reader). Events are immutable
 * copies ({@link StaxEvents}). Not thread-safe.
 *
 * <ul>
 * <li>The first event is the stream reader's current event (START_DOCUMENT for a fresh reader).</li>
 * <li>The stream reader is advanced only when an event is requested ({@link #nextEvent()}, {@link #peek()},
 *     {@link #nextTag()}, {@link #getElementText()}); {@link #hasNext()} never advances it.</li>
 * <li>{@link #nextTag()} and {@link #getElementText()} work on events: an offending event (non-whitespace text,
 *     a nested start tag, the document end) is left unconsumed and the reader stays usable.</li>
 * <li>A failure while reading (malformed input, limits, encoding) is terminal: {@link #hasNext()} becomes false and
 *     every later read rethrows the same {@link XMLStreamException}.</li>
 * <li>{@link #next()} (Iterator) reports a read failure as {@link NoSuchElementException} whose cause is the
 *     {@link XMLStreamException} (JDK behaviour, with the location kept in the cause).</li>
 * <li>{@link #close()} closes the stream reader, which never closes the caller's input.</li>
 * </ul>
 */
final class XmlEngineEventReader implements XMLEventReader {
    private final XMLStreamReader r;
    /** Bound for text assembled by {@link #getElementText()}, in UTF-8 bytes (the factory's {@code maxTextLength}). */
    private final long maxTextLength;
    /** The stream reader's current event when it has not been delivered yet (allocated, not consumed). */
    private XMLEvent peeked;
    /** The most recently delivered event. */
    private XMLEvent last;
    private XMLStreamException failure;
    private boolean closed;

    XmlEngineEventReader(XMLStreamReader r, long maxTextLength) throws XMLStreamException {
        this.r = r;
        this.maxTextLength = maxTextLength;
        this.peeked = StaxEvents.allocate(r);
    }

    private void check() throws XMLStreamException {
        if (failure != null) {
            throw failure;
        }
        if (closed) {
            throw new XMLStreamException("event reader closed");
        }
    }

    /** Advances the stream reader by one event and allocates it; failures are latched. */
    private XMLEvent advance() throws XMLStreamException {
        try {
            r.next();
            return StaxEvents.allocate(r);
        } catch (XMLStreamException e) {
            failure = e;
            throw e;
        }
    }

    private boolean more() throws XMLStreamException {
        return peeked != null || last == null || last.getEventType() != XMLStreamConstants.END_DOCUMENT && r.hasNext();
    }

    @Override
    public boolean hasNext() {
        if (failure != null || closed) {
            return false;
        }
        try {
            return more();
        } catch (XMLStreamException e) { // a look-ahead reader failed: report it from the next read
            failure = e;
            return true;
        }
    }

    @Override
    public XMLEvent peek() throws XMLStreamException {
        check();
        if (peeked == null && more()) {
            peeked = advance();
        }
        return peeked;
    }

    @Override
    public XMLEvent nextEvent() throws XMLStreamException {
        check();
        XMLEvent e = peeked;
        if (e != null) {
            peeked = null;
        } else if (more()) {
            e = advance();
        } else {
            throw new NoSuchElementException("END_DOCUMENT reached");
        }
        return last = e;
    }

    @Override
    public Object next() {
        try {
            return nextEvent();
        } catch (XMLStreamException e) {
            NoSuchElementException n = new NoSuchElementException(e.getMessage());
            n.initCause(e);
            throw n;
        }
    }

    @Override
    public void remove() {
        throw new UnsupportedOperationException("events cannot be removed");
    }

    @Override
    public XMLEvent nextTag() throws XMLStreamException {
        check();
        for (;;) {
            XMLEvent e = peek();
            if (e == null) {
                throw new XMLStreamException("expected a start or end tag, found the end of the input",
                        last == null ? null : last.getLocation());
            }
            switch (e.getEventType()) {
                case XMLStreamConstants.START_ELEMENT, XMLStreamConstants.END_ELEMENT -> {
                    return nextEvent();
                }
                case XMLStreamConstants.START_DOCUMENT, XMLStreamConstants.COMMENT, XMLStreamConstants.PROCESSING_INSTRUCTION,
                        XMLStreamConstants.SPACE -> nextEvent();
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    if (!e.asCharacters().isWhiteSpace()) {
                        throw new XMLStreamException("expected a start or end tag, found non-whitespace text", e.getLocation());
                    }
                    nextEvent();
                }
                default -> throw new XMLStreamException("expected a start or end tag, found event " + e.getEventType(),
                        e.getLocation());
            }
        }
    }

    /**
     * Text of a text-only element. Precondition: the last delivered event is a START_ELEMENT (a peeked event after it
     * is fine). Comments and PIs are skipped; the END_ELEMENT is consumed. The assembled text is bounded by the
     * factory's {@code maxTextLength} in UTF-8 bytes ({@code TEXT_LENGTH_LIMIT}).
     */
    @Override
    public String getElementText() throws XMLStreamException {
        check();
        if (last == null || !last.isStartElement()) {
            throw new XMLStreamException("getElementText() requires the last event to be START_ELEMENT",
                    last == null ? null : last.getLocation());
        }
        StringBuilder sb = null;
        String first = null;
        long utf8 = 0;
        for (;;) {
            XMLEvent e = peek();
            if (e == null) {
                throw new XMLStreamException("unexpected end of input while reading element text", last.getLocation());
            }
            switch (e.getEventType()) {
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    String t = e.asCharacters().getData();
                    utf8 += utf8Length(t);
                    if (utf8 > maxTextLength) {
                        throw new XMLStreamException("TEXT_LENGTH_LIMIT: element text exceeds maxTextLength " + maxTextLength
                                + " (UTF-8 bytes)", e.getLocation());
                    }
                    if (first == null) {
                        first = t;
                    } else {
                        if (sb == null) {
                            sb = new StringBuilder(first);
                        }
                        sb.append(t);
                    }
                    nextEvent();
                }
                case XMLStreamConstants.COMMENT, XMLStreamConstants.PROCESSING_INSTRUCTION -> nextEvent();
                case XMLStreamConstants.END_ELEMENT -> {
                    nextEvent();
                    return sb != null ? sb.toString() : first != null ? first : "";
                }
                case XMLStreamConstants.START_ELEMENT -> throw new XMLStreamException(
                        "element text content may not contain START_ELEMENT", e.getLocation());
                default -> throw new XMLStreamException("unexpected event " + e.getEventType() + " while reading element text",
                        e.getLocation());
            }
        }
    }

    static long utf8Length(String s) {
        long n = 0;
        for (int i = 0, len = s.length(); i < len; i++) {
            char c = s.charAt(i);
            n += c < 0x80 ? 1 : c < 0x800 ? 2 : Character.isSurrogate(c) ? 2 : 3; // a surrogate pair is 4 bytes
        }
        return n;
    }

    @Override
    public Object getProperty(String name) {
        return r.getProperty(name);
    }

    @Override
    public void close() throws XMLStreamException {
        if (!closed) {
            closed = true;
            peeked = null;
            r.close();
        }
    }
}
