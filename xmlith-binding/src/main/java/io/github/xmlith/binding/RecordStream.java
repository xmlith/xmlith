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
package io.github.xmlith.binding;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import io.github.xmlith.XmlCursor;
import io.github.xmlith.XmlEvent;
import io.github.xmlith.XmlName;
import io.github.xmlith.binding.spi.BindingReader;

/**
 * Streaming record binding. A record is returned only after its END_ELEMENT was consumed and its object
 * constructed; after the last record the rest of the document is validated before {@link #hasNext()} returns false.
 * A failure terminates the stream (the failing record is never returned) and releases all engine resources.
 * Single-threaded; close it (or exhaust it) to release the cursor.
 */
public final class RecordStream<T> implements Iterator<T>, AutoCloseable {
    private final BindingReader in;
    private final XmlCodec<T> codec;
    private final List<XmlName> ancestors;
    private final XmlCursor c;
    private final String rootUri;
    private final String rootLocal;
    /** depth of the current position in the document, and how many leading ancestor steps the current path matches */
    private int depth;
    private int matched;
    private T next;
    private boolean done;
    private boolean failed;
    private long count;

    RecordStream(BindingReader in, XmlCodec<T> codec, List<XmlName> ancestors) {
        this.in = in;
        this.codec = codec;
        this.ancestors = ancestors;
        this.c = in.cursor();
        this.rootUri = codec.elementName().namespaceUri();
        this.rootLocal = codec.elementName().localName();
    }

    private boolean step(int i) {
        XmlName a = ancestors.get(i);
        return a.localName().isEmpty() || in.isElement(a.namespaceUri(), a.localName());
    }

    private void advance() {
        try {
            for (;;) {
                XmlEvent e = c.next();
                if (e == XmlEvent.START_ELEMENT) {
                    depth++;
                    if (matched == depth - 1 && depth - 1 == ancestors.size() && in.isElement(rootUri, rootLocal)) {
                        in.beginRecord();
                        T v = codec.read(in);
                        in.endRecord();
                        depth--;
                        next = v;
                        count++;
                        return;
                    }
                    if (matched == depth - 1 && depth <= ancestors.size() && step(depth - 1)) {
                        matched = depth;
                    } else {
                        in.skipElement();
                        depth--;
                    }
                } else if (e == XmlEvent.END_ELEMENT) {
                    if (matched == depth) {
                        matched--;
                    }
                    depth--;
                } else if (e == XmlEvent.END_DOCUMENT) {
                    done = true;
                    in.close();
                    return;
                }
            }
        } catch (RuntimeException | Error x) {
            failed = true;
            done = true;
            in.close();
            throw x;
        }
    }

    @Override
    public boolean hasNext() {
        if (next == null && !done) {
            advance();
        }
        return next != null;
    }

    @Override
    public T next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        T v = next;
        next = null;
        return v;
    }

    /** A sequential stream over the remaining records; closing it closes this RecordStream. */
    public java.util.stream.Stream<T> stream() {
        return java.util.stream.StreamSupport.stream(java.util.Spliterators.spliteratorUnknownSize(this,
                java.util.Spliterator.ORDERED | java.util.Spliterator.NONNULL), false).onClose(this::close);
    }

    /** Records returned so far. */
    public long count() {
        return count;
    }

    public boolean failed() {
        return failed;
    }

    @Override
    public void close() {
        done = true;
        next = null;
        in.close();
    }
}
