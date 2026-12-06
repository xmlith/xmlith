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
import java.util.ArrayList;
import java.util.List;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.transform.CsvOptions;
import io.github.xmlith.transform.OutputShape;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.RecordView;

/**
 * CSV record writer (RFC 4180, UTF-8). Null = empty unquoted field; the empty string = {@code ""}.
 * Fields are quoted only when they contain the delimiter, a quote, CR or LF, or have leading/trailing spaces.
 * Repeated values use the field's join/first rule; the exploded group yields one row per item (a record without
 * items yields one row with empty item columns, so no record disappears).
 */
public final class CsvSink implements RecordSink, Serializer {
    private final ByteOut out;
    private final CsvOptions opt;
    private final RProgram p;
    private final byte[] sep;
    private final byte delim;
    /** Output columns: {groupColumnIndexOrMinus1, fieldIndex} in header order. */
    private final List<int[]> cols = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private int explodeCol = -1;

    public CsvSink(OutputStream out, CsvOptions opt, RProgram p, long maxOutputBytes) {
        this.out = new ByteOut(out, maxOutputBytes);
        this.opt = opt;
        this.p = p;
        this.sep = opt.lineSeparator().getBytes(StandardCharsets.US_ASCII);
        this.delim = (byte) opt.delimiter();
    }

    @Override
    public void open(OutputShape shape) {
        for (int f = 0; f < shape.size(); f++) {
            OutputShape.Column c = shape.column(f);
            if (c.group()) {
                explodeCol = f;
                for (int k = 0; k < c.nested().size(); k++) {
                    cols.add(new int[] {f, k});
                    names.add(c.nested().column(k).name());
                }
            } else {
                cols.add(new int[] {-1, f});
                names.add(c.name());
            }
        }
        if (opt.header() && !fragment) {
            for (int k = 0; k < names.size(); k++) {
                if (k > 0) {
                    out.write(delim);
                }
                byte[] u = names.get(k).getBytes(StandardCharsets.UTF_8);
                field(u, 0, u.length, false);
            }
            out.write(sep);
        }
    }

    @Override
    public void accept(RecordView r) {
        int items = explodeCol < 0 ? 1 : Math.max(1, r.count(explodeCol));
        boolean noItems = explodeCol >= 0 && r.count(explodeCol) == 0;
        for (int it = 0; it < items; it++) {
            RecordView item = explodeCol < 0 || noItems ? null : r.item(explodeCol, it);
            for (int k = 0; k < cols.size(); k++) {
                if (k > 0) {
                    out.write(delim);
                }
                int[] cl = cols.get(k);
                if (cl[0] < 0) {
                    cell(r, cl[1]);
                } else if (item != null) {
                    cell(item, cl[1]);
                }
            }
            out.write(sep);
        }
        records++;
    }

    private void cell(RecordView r, int f) {
        OutputShape.Column c = r.shape().column(f);
        int n = r.count(f);
        if (c.max() > 1) {
            RProgram.Slot s = slotOf(f, r.shape());
            if (n == 0) {
                return;
            }
            if (s != null && s.first) {
                one(r, f, 0, false);
                return;
            }
            String j = s == null ? "|" : s.join;
            byte[] jb = j.getBytes(StandardCharsets.UTF_8);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            for (int i = 0; i < n; i++) {
                if (r.isNullAt(f, i)) {
                    throw new XmlException(XmlErrorCode.TRANSFORM_VALUE, "record " + r.ordinal() + ": a repeated value of '" + c.name()
                            + "' is nil, which a joined CSV cell cannot represent", XmlLocation.UNKNOWN);
                }
                byte[] a = r.utf8Array(f, i);
                int o = r.utf8Offset(f, i);
                int l = r.utf8Length(f, i);
                if (contains(a, o, l, jb)) {
                    throw new XmlException(XmlErrorCode.TRANSFORM_VALUE, "record " + r.ordinal() + ": a value of '" + c.name()
                            + "' contains the join separator", XmlLocation.UNKNOWN);
                }
                if (i > 0) {
                    bo.write(jb, 0, jb.length);
                }
                bo.write(a, o, l);
            }
            byte[] v = bo.toByteArray();
            field(v, 0, v.length, true);
            return;
        }
        if (n == 0 || r.isNull(f)) {
            return; // null: empty unquoted
        }
        one(r, f, 0, true);
    }

    /** The field slot behind column {@code f} of the group whose shape is {@code shape}. */
    private RProgram.Slot slotOf(int f, OutputShape shape) {
        for (RProgram.Group g : p.groups) {
            OutputShape gs = g.id == 0 ? p.shape : g.shape;
            if (gs == shape) {
                int[] cl = g.columns.get(f);
                return cl[0] == RProgram.COL_FIELD ? p.slots.get(cl[1]) : null;
            }
        }
        return null;
    }

    private void one(RecordView r, int f, int i, boolean neutralize) {
        field(r.utf8Array(f, i), r.utf8Offset(f, i), r.utf8Length(f, i), neutralize);
    }

    private static boolean contains(byte[] a, int o, int l, byte[] n) {
        outer:
        for (int i = o; i <= o + l - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (a[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private void field(byte[] a, int o, int l, boolean value) {
        boolean prefix = value && opt.neutralizeFormulas() && l > 0
                && (a[o] == '=' || a[o] == '+' || a[o] == '-' || a[o] == '@' || a[o] == '\t' || a[o] == '\r');
        boolean quote = l == 0 && value;
        if (!quote) {
            if (l > 0 && (a[o] == ' ' || a[o + l - 1] == ' ')) {
                quote = true;
            }
            for (int i = o; i < o + l && !quote; i++) {
                byte b = a[i];
                quote = b == delim || b == '"' || b == '\r' || b == '\n';
            }
        }
        if (!quote) {
            if (prefix) {
                out.write('\'');
            }
            out.write(a, o, l);
            return;
        }
        out.write('"');
        if (prefix) {
            out.write('\'');
        }
        int run = o;
        for (int i = o; i < o + l; i++) {
            if (a[i] == '"') {
                out.write(a, run, i - run + 1);
                out.write('"');
                run = i + 1;
            }
        }
        out.write(a, run, o + l - run);
        out.write('"');
    }

    @Override
    public void finish() {
        out.flush();
    }

    private boolean fragment;

    @Override
    public void fragmentMode() {
        fragment = true;
    }

    @Override
    public void beginBatch() {
    }

    @Override
    public void appendFragment(byte[] b, int off, int len, long n) {
        out.write(b, off, len);
        records += n;
    }

    @Override
    public void flushOutput() {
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

    @Override
    public void attach(io.github.xmlith.query.internal.RunMemory m) {
        long est = out.capacity() + 256L + sep.length;
        for (OutputShape.Column c : p.shape.columns()) {
            est += 64 + 6L * c.name().length(); // header name and column map entry (upper bound)
        }
        m.reserve(est, XmlLocation.UNKNOWN);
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

    public long bytesWritten() {
        return out.bytes();
    }
}
