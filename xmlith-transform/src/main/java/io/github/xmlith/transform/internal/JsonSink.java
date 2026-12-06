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
import java.nio.charset.StandardCharsets;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.project.FieldType;
import io.github.xmlith.transform.JsonOptions;
import io.github.xmlith.transform.MissingPolicy;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;

/**
 * JSON / NDJSON record writer (RFC 8259, UTF-8): key order = output column order, no whitespace,
 * exact canonical numbers, strings escaped ({@code " \\}, controls, optionally U+2028/U+2029). The JSON array is
 * closed only by {@link #finish()}: a failed run leaves it unterminated.
 */
public final class JsonSink implements RecordSink, Serializer {
    private static final byte[] NULL = "null".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HEX = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

    private final ByteOut out;
    private final JsonOptions opt;
    private byte[][][] keys;
    private boolean first = true;

    public JsonSink(OutputStream out, JsonOptions opt, long maxOutputBytes) {
        this.out = new ByteOut(out, maxOutputBytes);
        this.opt = opt;
    }

    private boolean fragment;

    @Override
    public void open(OutputShape shape) {
        if (opt.array() && !fragment) {
            out.write('[');
        }
    }

    @Override
    public void fragmentMode() {
        fragment = true;
    }

    @Override
    public void beginBatch() {
        first = true;
    }

    @Override
    public void appendFragment(byte[] b, int off, int len, long n) {
        if (len == 0) {
            return; // a non-empty fragment starts with a (possibly partial) record
        }
        if (opt.array() && !first) {
            out.write(',');
        }
        first = false;
        out.write(b, off, len);
        records += n;
    }

    @Override
    public void flushOutput() {
        out.flush();
    }

    private byte[] key(OutputShape s, int f) {
        // keys are escaped once per shape column and cached by identity of the shape (reserved:)
        byte[] k = s.column(f).name().getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(k.length + 3);
        ByteOut o = new ByteOut(bo, Long.MAX_VALUE, 6 * k.length + 3);
        string(o, k, 0, k.length);
        o.write(':');
        o.flush();
        return bo.toByteArray();
    }

    private final java.util.IdentityHashMap<OutputShape, byte[][]> keyCache = new java.util.IdentityHashMap<>();

    private io.github.xmlith.query.internal.RunMemory mem;

    private byte[][] keys(OutputShape s) {
        byte[][] k = keyCache.get(s);
        if (k == null) {
            long est = 64 + 16L * s.size(); // map entry + key array
            for (int f = 0; f < s.size(); f++) {
                est += 16 + 6L * s.column(f).name().length() * 3 + 3; // escaped UTF-8 key (upper bound) + transient scratch
            }
            if (mem != null) {
                mem.reserve(est, XmlLocation.UNKNOWN);
            }
            k = new byte[s.size()][];
            for (int f = 0; f < k.length; f++) {
                k[f] = key(s, f);
            }
            keyCache.put(s, k);
        }
        return k;
    }

    @Override
    public void attach(io.github.xmlith.query.internal.RunMemory m) {
        m.reserve(out.capacity() + 256L, XmlLocation.UNKNOWN);
        this.mem = m;
    }

    private long records;

    @Override
    public long recordsWritten() {
        return records;
    }

    @Override
    public long bytesProduced() {
        return out.bytes();
    }

    @Override
    public long bytesDelivered() {
        return out.delivered();
    }

    @Override
    public boolean ioFailed() {
        return out.ioFailed;
    }

    @Override
    public void accept(RecordView r) {
        if (opt.array()) {
            if (!first) {
                out.write(',');
            }
        }
        first = false;
        object(r);
        if (!opt.array()) {
            out.write('\n');
        }        records++;
    }

    private void object(RecordView r) {
        OutputShape s = r.shape();
        byte[][] k = keys(s);
        out.write('{');
        boolean any = false;
        for (int f = 0; f < s.size(); f++) {
            OutputShape.Column c = s.column(f);
            if (r.isOmitted(f) || (c.group() && r.count(f) == 0 && c.missing() == MissingPolicy.OMIT)) {
                continue;
            }
            if (any) {
                out.write(',');
            }
            any = true;
            out.write(k[f]);
            if (c.group()) {
                int n = r.count(f);
                if (c.max() > 1) {
                    out.write('[');
                    for (int i = 0; i < n; i++) {
                        if (i > 0) {
                            out.write(',');
                        }
                        object(r.item(f, i));
                    }
                    out.write(']');
                } else if (n == 0) {
                    out.write(NULL);
                } else {
                    object(r.item(f, 0));
                }
                continue;
            }
            if (c.max() > 1) {
                int n = r.count(f);
                out.write('[');
                for (int i = 0; i < n; i++) {
                    if (i > 0) {
                        out.write(',');
                    }
                    if (r.isNullAt(f, i)) {
                        out.write(NULL);
                    } else {
                        value(r, f, i, c.type());
                    }
                }
                out.write(']');
            } else if (r.isNull(f) || r.count(f) == 0) {
                out.write(NULL);
            } else {
                value(r, f, 0, c.type());
            }
        }
        out.write('}');
    }

    private void value(RecordView r, int f, int i, FieldType t) {
        byte[] a = r.utf8Array(f, i);
        int o = r.utf8Offset(f, i);
        int l = r.utf8Length(f, i);
        switch (t) {
            case INT, LONG, BIG_INTEGER, DECIMAL, BOOLEAN -> out.write(a, o, l);
            case DOUBLE -> {
                double d = r.getDouble(f, i);
                if (Double.isNaN(d) || Double.isInfinite(d)) {
                    if (!opt.nonFiniteAsString()) {
                        throw new XmlException(XmlErrorCode.TRANSFORM_VALUE, "record " + r.ordinal() + ": " + r.shape().column(f).name()
                                + " is " + d + ", not representable as a JSON number (JsonOptions.withNonFiniteAsString())", XmlLocation.UNKNOWN);
                    }
                    string(out, a, o, l);
                } else {
                    out.write(a, o, l);
                }
            }
            default -> string(out, a, o, l);
        }
    }

    private void string(ByteOut w, byte[] a, int o, int l) {
        w.write('"');
        int run = o;
        int end = o + l;
        for (int p = o; p < end; p++) {
            int b = a[p] & 0xFF;
            int esc = 0;
            if (b == '"' || b == '\\' || b < 0x20) {
                esc = 1;
            } else if (b == 0xE2 && opt.escapeLineSeparators() && p + 2 < end && (a[p + 1] & 0xFF) == 0x80
                    && ((a[p + 2] & 0xFF) == 0xA8 || (a[p + 2] & 0xFF) == 0xA9)) {
                esc = 3;
            }
            if (esc == 0) {
                continue;
            }
            w.write(a, run, p - run);
            if (esc == 3) {
                w.write('\\');
                w.write('u');
                w.write('2');
                w.write('0');
                w.write('2');
                w.write((a[p + 2] & 0xFF) == 0xA8 ? '8' : '9');
                p += 2;
            } else {
                w.write('\\');
                switch (b) {
                    case '"' -> w.write('"');
                    case '\\' -> w.write('\\');
                    case '\n' -> w.write('n');
                    case '\r' -> w.write('r');
                    case '\t' -> w.write('t');
                    case '\b' -> w.write('b');
                    case '\f' -> w.write('f');
                    default -> {
                        w.write('u');
                        w.write('0');
                        w.write('0');
                        w.write(HEX[b >> 4]);
                        w.write(HEX[b & 15]);
                    }
                }
            }
            run = p + 1;
        }
        w.write(a, run, end - run);
        w.write('"');
    }

    @Override
    public void finish() {
        if (opt.array() && !fragment) {
            out.write(']');
        }
        out.flush();
    }

    @Override
    public void abort(XmlException cause) {
        try {
            out.flush();
        } catch (RuntimeException ignored) {
            // abort never throws
        }
    }

    public long bytesWritten() {
        return out.bytes();
    }
}
