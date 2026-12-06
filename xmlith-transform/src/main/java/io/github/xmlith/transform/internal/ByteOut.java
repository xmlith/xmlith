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

import java.io.IOException;
import java.io.OutputStream;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;

/**
 * Buffered byte output for the JSON/CSV writers (64 KiB buffer, I/O failures become SINK_IO_ERROR). Enforces
 * {@code maxOutputBytes} on every byte produced (headers, delimiters, escapes, finalization) <em>before</em> the byte
 * is buffered or written: a write that would exceed the limit fails with OUTPUT_SIZE_LIMIT and nothing of it is
 * produced.
 */
final class ByteOut {
    /** Buffer capacity (reserved by the owning writer). */
    static final int CAPACITY = 1 << 16;
    private final OutputStream out;
    private final byte[] buf;
    private final long max;
    private int n;
    /** Usable buffer bound: {@code min(CAPACITY, max - written)}; the hot paths test only this (no extra branch). */
    private int lim;
    long written;

    ByteOut(OutputStream out) {
        this(out, Long.MAX_VALUE);
    }

    ByteOut(OutputStream out, long maxOutputBytes) {
        this(out, maxOutputBytes, CAPACITY);
    }

    ByteOut(OutputStream out, long maxOutputBytes, int capacity) {
        this.out = out;
        this.max = maxOutputBytes;
        this.buf = new byte[capacity];
        this.lim = (int) Math.min(capacity, maxOutputBytes);
    }

    private XmlException tooLarge() {
        return new XmlException(XmlErrorCode.OUTPUT_SIZE_LIMIT, "output exceeds maxOutputBytes " + max, XmlLocation.UNKNOWN, max, null);
    }

    void write(int b) {
        if (n == lim) {
            if (written + n + 1 > max) {
                throw tooLarge();
            }
            drain();
        }
        buf[n++] = (byte) b;
    }

    void write(byte[] b, int o, int l) {
        if (l > lim - n) {
            if (written + n + l > max) {
                throw tooLarge();
            }
            drain();
            if (l > lim) {
                io(b, o, l);
                written += l;
                lim = (int) Math.min(buf.length, max - written);
                return;
            }
        }
        System.arraycopy(b, o, buf, n, l);
        n += l;
    }

    void write(byte[] b) {
        write(b, 0, b.length);
    }

    private void drain() {
        if (n > 0) {
            io(buf, 0, n);
            written += n;
            n = 0;
            lim = (int) Math.min(buf.length, max - written);
        }
    }

    /** True when an output write or flush failed (the stream may hold part of the failed write). */
    boolean ioFailed;

    private void io(byte[] b, int o, int l) {
        try {
            out.write(b, o, l);
        } catch (IOException | RuntimeException e) {
            if (e instanceof XmlException x && x.code() != XmlErrorCode.SINK_IO_ERROR) {
                throw x; // a bound of the destination (for example the staging limit), checked before writing
            }
            ioFailed = true;
            if (e instanceof XmlException x) {
                throw x;
            }
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "output write failed: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    void flush() {
        drain();
        try {
            out.flush();
        } catch (IOException e) {
            ioFailed = true;
            throw new XmlException(XmlErrorCode.SINK_IO_ERROR, "output flush failed: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
    }

    int capacity() {
        return buf.length;
    }

    long delivered() {
        return written;
    }

    long bytes() {
        return written + n;
    }
}
