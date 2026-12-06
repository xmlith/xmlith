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
package io.github.xmlith.pipeline.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.XmlSource;

/**
 * One immutable, engine-owned copy of a source for a two-pass run (provider pre-pass, then the native pass).
 * The caller's source is read exactly once, bounded by the engine's {@code maxInputBytes}. Inputs up to
 * {@code maxHeapBytes} are held in a private array that is never exposed; larger inputs are spooled to a private
 * ({@code rw-------}) temporary file whose SHA-256 is computed while spooling, and every pass reads the spool through a
 * digesting stream: a pass whose bytes differ from the spooled bytes fails with {@code SOURCE_CHANGED} before
 * anything is published. Both passes see the same bytes and the original system identifier; encoding detection is
 * therefore identical. {@link #close()} deletes the spool.
 *
 * <p>: the snapshot is also the authoritative processing representation of a BATCH run; its identity
 * ({@link #sha256Hex()}) is computed over exactly the bytes every pass reads. The spool is bounded by
 * {@code min(maxInputBytes, maxSpoolBytes)} (SOURCE_SPOOL_LIMIT beyond the spool bound) and by the usable space of the
 * spool file system. A file source is acquired with a before/after check of size, modification time and file key
 * (SOURCE_CHANGED when they differ or the bytes read differ from the size): this detects common concurrent writers but
 * cannot prove a coherent copy of a file that is being modified in place; a producer that rewrites sources must publish
 * them immutably (write then rename).
 */
public final class SourceSnapshot implements AutoCloseable {
    private final String systemId;
    private final byte[] heap;
    private final int heapLength;
    private final Path spool;
    private final long spoolBytes;
    private final byte[] digest;
    private Tap lastTap;

    private SourceSnapshot(String systemId, byte[] heap, int heapLength, Path spool, long spoolBytes, byte[] digest) {
        this.systemId = systemId;
        this.heap = heap;
        this.heapLength = heapLength;
        this.spool = spool;
        this.spoolBytes = spoolBytes;
        this.digest = digest;
    }

    /** Reads {@code src} once into a snapshot; {@code spoolDir} null means the JVM temporary directory. */
    public static SourceSnapshot take(XmlSource src, long maxInputBytes, long maxHeapBytes, Path spoolDir) {
        return take(src, maxInputBytes, maxHeapBytes, Long.MAX_VALUE, spoolDir);
    }

    /** As {@link #take(XmlSource, long, long, Path)} with a spool bound ({@code maxSpoolBytes}; SOURCE_SPOOL_LIMIT). */
    public static SourceSnapshot take(XmlSource src, long maxInputBytes, long maxHeapBytes, long maxSpoolBytes, Path spoolDir) {
        int heapMax = (int) Math.min(Math.min(maxHeapBytes, maxInputBytes), Integer.MAX_VALUE - 16);
        switch (src) {
            case XmlSource.Bytes b -> {
                if (b.length() > maxInputBytes) {
                    throw tooLarge(maxInputBytes);
                }
                if (b.length() <= heapMax) {
                    return new SourceSnapshot(b.systemId(), Arrays.copyOfRange(b.data(), b.offset(), b.offset() + b.length()), b.length(),
                            null, 0, null);
                }
                return spool(b.systemId(), ByteBuffer.wrap(b.data(), b.offset(), b.length()), null, maxInputBytes, maxSpoolBytes, spoolDir);
            }
            case XmlSource.Buffer b -> {
                ByteBuffer v = b.buffer().duplicate();
                if (v.remaining() > maxInputBytes) {
                    throw tooLarge(maxInputBytes);
                }
                if (v.remaining() <= heapMax) {
                    byte[] a = new byte[v.remaining()];
                    v.get(a);
                    return new SourceSnapshot(b.systemId(), a, a.length, null, 0, null);
                }
                return spool(b.systemId(), v, null, maxInputBytes, maxSpoolBytes, spoolDir);
            }
            case XmlSource.PathSource p -> {
                FileStamp before = FileStamp.of(p.path());
                Checkpoint.point("source-acquiring");
                try (FileChannel ch = FileChannel.open(p.path(), StandardOpenOption.READ)) {
                    byte[] a = new byte[(int) Math.min(heapMax + 1L, Math.max(4096, Math.min(ch.size() + 1, heapMax + 1L)))];
                    int n = 0;
                    while (true) {
                        if (n == a.length) {
                            if (n > heapMax) {
                                break; // exceeds the heap bound: spool
                            }
                            a = Arrays.copyOf(a, (int) Math.min(heapMax + 1L, Math.max(4096, 2L * a.length)));
                        }
                        int r = ch.read(ByteBuffer.wrap(a, n, a.length - n));
                        if (r < 0) {
                            if (n > maxInputBytes) {
                                throw tooLarge(maxInputBytes);
                            }
                            before.verify(p.path(), n);
                            return new SourceSnapshot(p.systemId(), a, n, null, 0, null);
                        }
                        n += r;
                        if (n > maxInputBytes) {
                            throw tooLarge(maxInputBytes);
                        }
                    }
                    SourceSnapshot snap = spool(p.systemId(), ByteBuffer.wrap(a, 0, n), ch, maxInputBytes, maxSpoolBytes, spoolDir);
                    try {
                        before.verify(p.path(), snap.spoolBytes);
                    } catch (RuntimeException e) {
                        snap.close();
                        throw e;
                    }
                    return snap;
                } catch (IOException e) {
                    throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read " + p.path() + ": " + e.getMessage(), XmlLocation.UNKNOWN,
                            -1, e);
                }
            }
            default -> throw new IllegalArgumentException("a two-pass run needs bytes, a buffer or a path source");
        }
    }

    private static SourceSnapshot spool(String systemId, ByteBuffer head, FileChannel rest, long maxInputBytes, long maxSpoolBytes,
            Path dir) {
        Path tmp = null;
        long bound = Math.min(maxInputBytes, maxSpoolBytes);
        try {
            Path d = dir != null ? dir : Path.of(System.getProperty("java.io.tmpdir"));
            long expected = head.remaining() + (rest == null ? 0 : Math.max(0, rest.size() - rest.position()));
            if (expected > bound) {
                throw expected > maxInputBytes ? tooLarge(maxInputBytes) : spoolLimit(maxSpoolBytes);
            }
            long usable = Files.getFileStore(d).getUsableSpace();
            if (expected > usable) {
                throw new XmlException(XmlErrorCode.OUTPUT_STAGING_LIMIT, "the source spool needs " + expected + " bytes; " + d + " has "
                        + usable + " usable", XmlLocation.UNKNOWN);
            }
            FileAttribute<?>[] attrs = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new FileAttribute<?>[0];
            tmp = Files.createTempFile(d, "xmlith-snapshot-", ".spool", attrs);
            MessageDigest md = sha256();
            long total = 0;
            try (FileChannel out = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ByteBuffer buf = head;
                ByteBuffer chunk = rest == null ? null : ByteBuffer.allocate(1 << 16);
                while (true) {
                    total += buf.remaining();
                    if (total > bound) {
                        throw total > maxInputBytes ? tooLarge(maxInputBytes) : spoolLimit(maxSpoolBytes);
                    }
                    ByteBuffer dup = buf.duplicate();
                    md.update(dup);
                    while (buf.hasRemaining()) {
                        out.write(buf);
                    }
                    if (rest == null) {
                        break;
                    }
                    chunk.clear();
                    if (rest.read(chunk) < 0) {
                        break;
                    }
                    chunk.flip();
                    buf = chunk;
                }
                out.force(false);
            }
            return new SourceSnapshot(systemId, null, 0, tmp, total, md.digest());
        } catch (IOException e) {
            delete(tmp);
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot spool the source: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        } catch (RuntimeException e) {
            delete(tmp);
            throw e;
        }
    }

    private static void delete(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // private name in the temporary directory
            }
        }
    }

    private static XmlException spoolLimit(long max) {
        return new XmlException(XmlErrorCode.SOURCE_SPOOL_LIMIT, "the source exceeds maxSourceSpoolBytes (raise it explicitly for larger "
                + "BATCH inputs)", XmlLocation.UNKNOWN, max, null);
    }

    /** Size, modification time and file key of a file before it is read; {@link #verify} compares them afterwards. */
    record FileStamp(long size, java.nio.file.attribute.FileTime modified, Object key) {
        static FileStamp of(Path p) {
            try {
                var a = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class);
                return new FileStamp(a.size(), a.lastModifiedTime(), a.fileKey());
            } catch (IOException e) {
                throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot read " + p + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
            }
        }

        void verify(Path p, long read) {
            FileStamp after = of(p);
            if (!after.equals(this) || read != size) {
                throw new XmlException(XmlErrorCode.SOURCE_CHANGED, p + " changed while it was acquired (" + size + " bytes before, " + read
                        + " read, " + after.size + " after): publish sources immutably", XmlLocation.UNKNOWN);
            }
        }
    }

    /** SHA-256 (hex) of exactly the snapshot bytes (the BATCH source identity). */
    public String sha256Hex() {
        if (heap != null) {
            MessageDigest md = sha256();
            md.update(heap, 0, heapLength);
            return java.util.HexFormat.of().formatHex(md.digest());
        }
        return java.util.HexFormat.of().formatHex(digest);
    }

    /** Number of snapshot bytes. */
    public long length() {
        return heap != null ? heapLength : spoolBytes;
    }

    private static XmlException tooLarge(long max) {
        return new XmlException(XmlErrorCode.INPUT_SIZE_LIMIT, "input exceeds maxInputBytes", XmlLocation.UNKNOWN, max, null);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A new source over the snapshot for one pass (the previous pass must have been verified). */
    public XmlSource open() {
        if (heap != null) {
            return new XmlSource.Bytes(heap, 0, heapLength, systemId);
        }
        try {
            lastTap = new Tap(FileChannel.open(spool, StandardOpenOption.READ), sha256());
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot reopen the spool: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
        return new XmlSource.Stream(lastTap, true, systemId);
    }

    /**
     * Confirms that the last pass read exactly the snapshot bytes (spooled snapshots; heap snapshots are immutable by
     * construction). Consumes and closes what the pass left unread. Throws {@code SOURCE_CHANGED} otherwise.
     */
    public void verifyLastPass() {
        if (heap != null) {
            return;
        }
        Tap t = lastTap;
        lastTap = null;
        byte[] d;
        try {
            d = t.finish();
        } catch (IOException e) {
            throw new XmlException(XmlErrorCode.SOURCE_IO_ERROR, "cannot verify the spool: " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
        }
        if (t.count != spoolBytes || !MessageDigest.isEqual(d, digest)) {
            throw new XmlException(XmlErrorCode.SOURCE_CHANGED, "the spooled source changed between passes (" + spoolBytes + " bytes spooled, "
                    + t.count + " read): nothing is published", XmlLocation.UNKNOWN);
        }
    }

    public long heapBytes() {
        return heap == null ? 0 : heap.length;
    }

    public long spoolBytes() {
        return spoolBytes;
    }

    @Override
    public void close() {
        if (lastTap != null) {
            try {
                lastTap.close();
            } catch (IOException ignored) {
                // released below
            }
        }
        delete(spool);
    }

    /** A digesting stream over the spool; {@link #finish} digests the unread rest. */
    static final class Tap extends InputStream {
        final FileChannel ch;
        final InputStream in;
        final MessageDigest md;
        long count;
        boolean closed;
        byte[] result;

        Tap(FileChannel ch, MessageDigest md) {
            this.ch = ch;
            this.in = Channels.newInputStream(ch);
            this.md = md;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (closed) {
                throw new IOException("closed");
            }
            int n = in.read(b, off, len);
            if (n > 0) {
                md.update(b, off, n);
                count += n;
            }
            return n;
        }

        byte[] finish() throws IOException {
            if (result == null) {
                if (!closed) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf, 0, buf.length)) > 0) {
                        md.update(buf, 0, n);
                        count += n;
                    }
                }
                result = md.digest();
                closed = true;
                ch.close();
            }
            return result;
        }

        @Override
        public void close() throws IOException {
            finish(); // the rest is digested before the channel closes
        }
    }
}
