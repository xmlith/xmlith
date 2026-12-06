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
package io.github.xmlith.saxon.internal;

import javax.xml.stream.XMLStreamException;
import net.sf.saxon.s9api.BuildingStreamWriter;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XdmNode;
import io.github.xmlith.jaxp.spi.TreeSink;

/** Builds a Saxon TinyTree from native (or screened caller-DOM) events through s9api's BuildingStreamWriter. */
final class XdmSink implements TreeSink {
    /** Wraps checked builder failures; the provider maps them to the origin's rejection code. */
    static final class BuildFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        BuildFailure(Exception cause) {
            super(cause.getMessage(), cause);
        }
    }

    private final BuildingStreamWriter w;

    XdmSink(BuildingStreamWriter w) {
        this.w = w;
        try {
            w.writeStartDocument();
        } catch (XMLStreamException e) {
            throw new BuildFailure(e);
        }
    }

    XdmNode document() {
        try {
            return w.getDocumentNode();
        } catch (SaxonApiException e) {
            throw new BuildFailure(e);
        }
    }

    @FunctionalInterface
    private interface Op {
        void run() throws XMLStreamException;
    }

    private static void op(Op o) {
        try {
            o.run();
        } catch (XMLStreamException e) {
            throw new BuildFailure(e);
        }
    }

    @Override
    public void startElement(String namespaceUri, String localName, String prefix) {
        op(() -> w.writeStartElement(prefix, localName, namespaceUri));
    }

    @Override
    public void namespace(String prefix, String namespaceUri) {
        op(() -> {
            if (prefix.isEmpty()) {
                w.writeDefaultNamespace(namespaceUri);
            } else {
                w.writeNamespace(prefix, namespaceUri);
            }
        });
    }

    @Override
    public void attribute(String namespaceUri, String localName, String prefix, String value) {
        op(() -> w.writeAttribute(prefix, namespaceUri, localName, value));
    }

    @Override
    public void text(String text) {
        op(() -> w.writeCharacters(text));
    }

    @Override
    public void comment(String text) {
        op(() -> w.writeComment(text));
    }

    @Override
    public void processingInstruction(String target, String data) {
        op(() -> {
            if (data.isEmpty()) {
                w.writeProcessingInstruction(target);
            } else {
                w.writeProcessingInstruction(target, data);
            }
        });
    }

    @Override
    public void endElement() {
        op(w::writeEndElement);
    }

    @Override
    public void endDocument() {
        op(w::writeEndDocument);
    }
}
