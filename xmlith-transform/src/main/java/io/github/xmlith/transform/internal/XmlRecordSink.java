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
package io.github.xmlith.transform.internal;

import java.io.OutputStream;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlWriterOptions;
import io.github.xmlith.core.internal.Utf8XmlWriter;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;
import io.github.xmlith.transform.XmlRecordOptions;

/**
 * XML record writer on the engine's UTF-8 writer: {@code <root><record><field>v</field>...</record>...</root>},
 * null and omitted values omitted, repeated values as repeated elements, groups as nested elements. The root is
 * closed only by {@link #finish()}.
 */
public final class XmlRecordSink implements RecordSink, Serializer {
    private final Utf8XmlWriter w;
    private final XmlRecordOptions o;

    public XmlRecordSink(OutputStream out, XmlRecordOptions o, long maxOutputBytes) {
        this.w = new Utf8XmlWriter(out, XmlWriterOptions.defaults().withRepairNamespaces(true).withMaxOutputBytes(maxOutputBytes), false);
        this.o = o;
    }

    @Override
    public void open(OutputShape shape) {
        w.writeXmlDeclaration();
        start(o.rootName());
        if (!o.namespaceUri().isEmpty()) {
            w.writeNamespace(o.prefix(), o.namespaceUri());
        }
    }

    private void start(String local) {
        w.writeStartElement(o.namespaceUri(), local, o.prefix());
    }

    @Override
    public void accept(RecordView r) {
        start(o.recordName());
        body(r);
        w.writeEndElement();
        records++;
    }

    private void body(RecordView r) {
        OutputShape s = r.shape();
        for (int f = 0; f < s.size(); f++) {
            OutputShape.Column c = s.column(f);
            int n = r.count(f);
            if (c.group()) {
                for (int i = 0; i < n; i++) {
                    start(c.name());
                    body(r.item(f, i));
                    w.writeEndElement();
                }
                continue;
            }
            if (n == 0 || (c.max() == 1 && r.isNull(f))) {
                continue;
            }
            for (int i = 0; i < n; i++) {
                if (c.max() > 1 && r.isNullAt(f, i)) {
                    continue;
                }
                start(c.name());
                w.writeText(r.getString(f, i));
                w.writeEndElement();
            }
        }
    }

    @Override
    public void finish() {
        w.writeEndElement();
        w.writeEndDocument();
        w.flush();
    }

    @Override
    public void abort(XmlException cause) {
        try {
            w.flush();
        } catch (RuntimeException ignored) {
            // abort never throws
        }
    }

    /** Writer buffer (8 KiB) and its name/namespace stacks (estimate for the record shape depth). */
    static final long WRITER_RESERVE = 8192 + 4096;

    @Override
    public void attach(io.github.xmlith.query.internal.RunMemory m) {
        m.reserve(WRITER_RESERVE, XmlLocation.UNKNOWN);
    }

    private long records;

    @Override
    public long recordsWritten() {
        return records;
    }

    @Override
    public void fragmentMode() {
        throw new UnsupportedOperationException("XML record output is not parallel-eligible (namespace repair context)");
    }

    @Override
    public void beginBatch() {
    }

    @Override
    public void appendFragment(byte[] b, int off, int len, long n) {
        throw new UnsupportedOperationException("XML record output is not parallel-eligible");
    }

    @Override
    public void flushOutput() {
        w.flush();
    }

    @Override
    public long bytesProduced() {
        return w.bytesWritten();
    }

    @Override
    public long bytesDelivered() {
        return w.bytesDelivered();
    }

    @Override
    public boolean ioFailed() {
        return w.ioFailed();
    }

    public long bytesWritten() {
        return w.bytesWritten();
    }
}
