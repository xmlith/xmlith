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
package io.github.xmlith.core.internal;

import java.io.IOException;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import io.github.xmlith.GzipLimits;
import io.github.xmlith.GzipStats;
import io.github.xmlith.XmlErrorCode;

/**
 * Strict RFC 1952 gzip decoder on the JDK {@link Inflater} (raw deflate). Per member: header (ID1 ID2, CM = 8,
 * reserved flag bits zero, FEXTRA/FNAME/FCOMMENT bounded, FHCRC verified), deflate stream, CRC-32 and ISIZE verified.
 * Concatenated members are accepted; any other byte after a member, a truncated member and corrupt data fail with
 * COMPRESSED_INPUT_INVALID (never a silently short document). Compressed bytes, decompressed bytes and the expansion
 * ratio are bounded while reading (COMPRESSED_INPUT_LIMIT). Buffers are fixed ({@link #BUFFER_BYTES}).
 */
public final class GzipInput extends ByteInput {
    /** Accounting estimate: input buffer + inflater state and 32 KiB window (native) + CRC. */
    public static final long BUFFER_BYTES = 64 * 1024 + 48 * 1024;

    private final ByteInput raw;
    private final GzipLimits limits;
    private final GzipStats stats;
    private final long maxDecompressed;
    private final byte[] in = new byte[64 * 1024];
    private int inPos;
    private int inLen;
    private boolean rawEof;
    private final Inflater inf = new Inflater(true);
    private final CRC32 crc = new CRC32();
    private long compressed;
    private long decompressed;
    private long memberOut;
    private int members;
    private int state; // 0 = expect header (or end), 1 = in deflate stream, 2 = done

    public GzipInput(ByteInput raw, GzipLimits limits, GzipStats stats, long engineMaxInput) {
        this.raw = raw;
        this.limits = limits;
        this.stats = stats;
        this.maxDecompressed = limits.maxDecompressedBytes() == 0 ? engineMaxInput : Math.min(limits.maxDecompressedBytes(), engineMaxInput);
    }

    private static InputFailure invalid(String m, long at) {
        return new InputFailure(XmlErrorCode.COMPRESSED_INPUT_INVALID, "gzip: " + m, at, -1);
    }

    private InputFailure limit(String m, long max) {
        return new InputFailure(XmlErrorCode.COMPRESSED_INPUT_LIMIT, "gzip: " + m, compressed, max);
    }

    /** Ensures at least one unread compressed byte; false at the raw end. */
    private boolean fill() throws IOException {
        if (inPos < inLen) {
            return true;
        }
        if (rawEof) {
            return false;
        }
        int n = raw.read(in, 0, in.length);
        if (n < 0) {
            rawEof = true;
            return false;
        }
        inPos = 0;
        inLen = n;
        compressed += n;
        if (compressed > limits.maxCompressedBytes()) {
            throw limit("compressed input exceeds " + limits.maxCompressedBytes() + " bytes", limits.maxCompressedBytes());
        }
        return n > 0 || fill();
    }

    private int u8(CRC32 h) throws IOException {
        if (!fill()) {
            throw invalid("truncated member header", compressed);
        }
        int b = in[inPos++] & 0xFF;
        if (h != null) {
            h.update(b);
        }
        return b;
    }

    private void header() throws IOException {
        CRC32 h = new CRC32();
        if (u8(h) != 0x1F || u8(h) != 0x8B) {
            throw invalid(members == 0 ? "not gzip data (bad magic)" : "trailing data after the last member", compressed - inLen + inPos);
        }
        if (u8(h) != 8) {
            throw invalid("unsupported compression method", compressed);
        }
        int flg = u8(h);
        if ((flg & 0xE0) != 0) {
            throw invalid("reserved header flags set", compressed);
        }
        for (int i = 0; i < 6; i++) {
            u8(h); // MTIME, XFL, OS
        }
        if ((flg & 4) != 0) {
            int xlen = u8(h) | u8(h) << 8;
            if (xlen > limits.maxHeaderFieldBytes()) {
                throw limit("FEXTRA field of " + xlen + " bytes", limits.maxHeaderFieldBytes());
            }
            for (int i = 0; i < xlen; i++) {
                u8(h);
            }
        }
        for (int f : new int[] {8, 16}) { // FNAME, FCOMMENT: zero-terminated
            if ((flg & f) != 0) {
                int n = 0;
                while (u8(h) != 0) {
                    if (++n > limits.maxHeaderFieldBytes()) {
                        throw limit("header string field above " + limits.maxHeaderFieldBytes() + " bytes", limits.maxHeaderFieldBytes());
                    }
                }
            }
        }
        if ((flg & 2) != 0) {
            int expect = (int) (h.getValue() & 0xFFFF);
            int got = u8(null) | u8(null) << 8;
            if (got != expect) {
                throw invalid("header CRC mismatch", compressed);
            }
        }
        if (++members > limits.maxMembers()) {
            throw limit("more than " + limits.maxMembers() + " members", limits.maxMembers());
        }
        inf.reset();
        crc.reset();
        memberOut = 0;
        state = 1;
    }

    private void trailer() throws IOException {
        long c = 0;
        for (int i = 0; i < 4; i++) {
            if (!fill()) {
                throw invalid("truncated member trailer", compressed);
            }
            c |= (long) (in[inPos++] & 0xFF) << (8 * i);
        }
        long size = 0;
        for (int i = 0; i < 4; i++) {
            if (!fill()) {
                throw invalid("truncated member trailer", compressed);
            }
            size |= (long) (in[inPos++] & 0xFF) << (8 * i);
        }
        if (c != crc.getValue()) {
            throw invalid("CRC-32 mismatch (corrupt data)", compressed);
        }
        if (size != (memberOut & 0xFFFFFFFFL)) {
            throw invalid("ISIZE mismatch (corrupt or truncated data)", compressed);
        }
        state = 0;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        for (;;) {
            if (state == 2) {
                return -1;
            }
            if (state == 0) {
                if (!fill()) {
                    if (members == 0) {
                        throw invalid("empty input", 0);
                    }
                    state = 2;
                    stats.update(compressed, decompressed, members);
                    return -1;
                }
                header();
            }
            if (inf.needsInput()) {
                if (!fill()) {
                    throw invalid("truncated deflate stream", compressed);
                }
                inf.setInput(in, inPos, inLen - inPos);
                inPos = inLen;
            }
            int n;
            try {
                n = inf.inflate(b, off, len);
            } catch (DataFormatException e) {
                throw invalid("corrupt deflate data (" + e.getMessage() + ")", compressed);
            }
            if (inf.needsDictionary()) {
                throw invalid("preset dictionary not allowed", compressed);
            }
            if (n > 0) {
                crc.update(b, off, n);
                memberOut += n;
                decompressed += n;
                if (decompressed > maxDecompressed) {
                    throw limit("decompressed input exceeds " + maxDecompressed + " bytes", maxDecompressed);
                }
                if (decompressed >= (1L << 20) && decompressed > (long) limits.maxExpansionRatio() * Math.max(1, compressed)) {
                    throw limit("expansion ratio above " + limits.maxExpansionRatio() + ":1 (decompression bomb?)", limits.maxExpansionRatio());
                }
            }
            if (inf.finished()) {
                // unconsumed input of the inflater belongs to the trailer (and possibly the next member)
                int rem = inf.getRemaining();
                inPos = inLen - rem;
                trailer();
                stats.update(compressed, decompressed, members);
            }
            if (n > 0) {
                return n;
            }
        }
    }

    @Override
    public boolean decompressing() {
        return true;
    }

    @Override
    void doClose() throws IOException {
        inf.end();
        raw.close();
    }
}
