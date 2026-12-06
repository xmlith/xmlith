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
import javax.xml.stream.EventFilter;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.XMLEvent;

/**
 * {@link XMLEventReader} that delivers only the events an {@link EventFilter} accepts, with the JDK's
 * semantics: {@link #hasNext()} and {@link #peek()} look ahead through the underlying reader's {@code peek()},
 * consuming rejected events; {@link #nextTag()} returns the next accepted tag; {@link #getElementText()} delegates
 * unfiltered (valid only if no look-ahead consumed events since the START_ELEMENT). A read failure found while
 * looking ahead in {@link #hasNext()} makes it return true, so that the next read reports it.
 */
final class FilteredEventReader implements XMLEventReader {
    private final XMLEventReader r;
    private final EventFilter filter;

    FilteredEventReader(XMLEventReader r, EventFilter filter) {
        this.r = r;
        this.filter = filter;
    }

    @Override
    public XMLEvent peek() throws XMLStreamException {
        for (;;) {
            XMLEvent e = r.peek();
            if (e == null || filter.accept(e)) {
                return e;
            }
            r.nextEvent();
        }
    }

    @Override
    public boolean hasNext() {
        try {
            return peek() != null;
        } catch (XMLStreamException e) {
            return true; // the next read rethrows it
        }
    }

    @Override
    public XMLEvent nextEvent() throws XMLStreamException {
        if (peek() == null) {
            throw new NoSuchElementException("no more accepted events");
        }
        return r.nextEvent();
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
        for (;;) {
            XMLEvent e = r.nextTag();
            if (filter.accept(e)) {
                return e;
            }
        }
    }

    @Override
    public String getElementText() throws XMLStreamException {
        return r.getElementText();
    }

    @Override
    public Object getProperty(String name) {
        return r.getProperty(name);
    }

    @Override
    public void close() throws XMLStreamException {
        r.close();
    }
}
