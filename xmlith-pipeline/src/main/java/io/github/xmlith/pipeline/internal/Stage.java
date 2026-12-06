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
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import io.github.xmlith.XmlErrorCode;
import io.github.xmlith.XmlException;
import io.github.xmlith.XmlLocation;
import io.github.xmlith.transform.RecordSink;
import io.github.xmlith.transform.TransactionState;
import io.github.xmlith.transform.TransactionalSink;

/**
 * Output staging and publication.
 * <ul>
 * <li>STAGED file: a private temporary file beside the target, fsync, then publication by a hard link (no-clobber:
 * {@code link(2)} fails if the name exists, so an independently created target is never replaced) or, with
 * {@code replaceExisting()}, by an atomic rename. A file system without hard links cannot give the no-clobber
 * guarantee: publication is refused ({@code OUTPUT_ATOMIC_UNAVAILABLE}), never downgraded to a non-atomic move.
 * Atomic visibility is distinct from crash durability: after publication the directory is fsynced where the platform
 * allows it, and {@link #durable()} says whether that succeeded.</li>
 * <li>STAGED stream: bounded memory (chunk capacity never exceeds {@code maxStagedBytes}) or a private temporary file,
 * copied only on commit.</li>
 * <li>Transactional sinks: the {@link TransactionState} lifecycle; a failed {@code commit} is
 * {@code COMMIT_UNKNOWN} (no rollback is attempted, no clean rollback is claimed).</li>
 * <li>PROVISIONAL variants write directly; a replaced target is opened without truncation, checked against the
 * input's file identity, and only then truncated.</li>
 * </ul>
 * Every staging resource is released by commit or discard; cleanup failures are suppressed into the primary failure.
 */
public abstract class Stage {
    /** Test hook: when >= 0, staged file writes fail with "No space left on device" after this many bytes. */
    public static volatile long testFaultAfterBytes = -1;
    /** Test hook: runs between the staging file's fsync and its publication (concurrent-creation tests). */
    public static volatile Runnable testBeforePublish;

    public OutputStream stream() {
        return null;
    }

    public RecordSink records() {
        return null;
    }

    /** Publishes; returns the committed byte count. Throws OUTPUT_* on failure (the caller then discards). */
    public abstract long commit();

    /** Releases everything; never throws; cleanup failures are added to {@code primary} (may be null). */
    public abstract void discard(XmlException primary);

    public final void discard() {
        discard(null);
    }

    /** Bytes handed to the final destination so far (0 for staged output before commit). */
    public long delivered() {
        return 0;
    }

    /** False when a write to the final destination failed part-way (the destination may hold more than delivered()). */
    public boolean exact() {
        return true;
    }

    /** True when committed output is known to survive a crash (file data and directory entry synced). */
    public boolean durable() {
        return false;
    }

    /** Peak heap capacity of in-memory staging (bytes). */
    public long stagingHeapHighWater() {
        return 0;
    }

    /** Bytes written to staging files. */
    public long stagingDiskBytes() {
        return 0;
    }

    /** Lifecycle of a transactional sink, or null. */
    public TransactionState transaction() {
        return null;
    }

    /** Called when the traversal and the writer's finish completed. */
    public void finished() {
    }

    static XmlException io(XmlErrorCode code, String what, IOException e) {
        return new XmlException(code, what + ": " + e.getMessage(), XmlLocation.UNKNOWN, -1, e);
    }

    static void suppress(XmlException primary, Throwable t) {
        if (primary != null && t != null && primary != t) {
            primary.addSuppressed(t);
        }
    }


    /** The file key (device + inode where available) of {@code p}, following links; null if absent or unsupported. */
    public static Object fileKey(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class).fileKey();
        } catch (IOException e) {
            return null;
        }
    }

    /** True when {@code target} currently names the input file (same file key, or the same file by isSameFile). */
    public static boolean aliases(Path target, Object sourceKey, Path sourcePath) {
        if (sourcePath == null) {
            return false;
        }
        if (sourceKey != null) {
            Object k = fileKey(target);
            if (k != null) {
                return k.equals(sourceKey);
            }
        }
        try {
            return Files.exists(target) && Files.isSameFile(target, sourcePath);
        } catch (IOException e) {
            return false;
        }
    }

    static XmlException aliasError(Path target) {
        return new XmlException(XmlErrorCode.OUTPUT_ALIASES_INPUT, target + " is the input file (or a link to it): in-place output is "
                + "not supported; write to another path", XmlLocation.UNKNOWN);
    }


    public static Stage stagedFile(Path target, boolean replace, Object sourceKey, Path sourcePath) {
        Path dir = target.toAbsolutePath().getParent();
        try {
            FileAttribute<?>[] attrs = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new FileAttribute<?>[0];
            Path tmp = Files.createTempFile(dir, "." + target.getFileName() + ".", ".staging", attrs);
            FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE);
            return new StagedFile(target.toAbsolutePath(), replace, tmp, ch, sourceKey, sourcePath);
        } catch (IOException e) {
            throw io(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot create a staging file beside " + target, e);
        }
    }

    static final class Counting extends OutputStream {
        final OutputStream out;
        long n;
        final boolean faults;
        boolean failed;

        Counting(OutputStream out, boolean faults) {
            this.out = out;
            this.faults = faults;
        }

        @Override
        public void write(int b) throws IOException {
            check(1);
            try {
                out.write(b);
            } catch (IOException | RuntimeException e) {
                failed = true;
                throw e;
            }
            n++;
        }

        @Override
        public void write(byte[] b, int o, int l) throws IOException {
            check(l);
            try {
                out.write(b, o, l);
            } catch (IOException | RuntimeException e) {
                failed = true;
                throw e;
            }
            n += l;
        }

        private void check(int l) throws IOException {
            long f = testFaultAfterBytes;
            if (faults && f >= 0 && n + l > f) {
                failed = true;
                throw new IOException("No space left on device (injected)");
            }
        }

        @Override
        public void flush() throws IOException {
            try {
                out.flush();
            } catch (IOException | RuntimeException e) {
                failed = true;
                throw e;
            }
        }

        @Override
        public void close() throws IOException {
            try {
                out.close();
            } catch (IOException | RuntimeException e) {
                failed = true;
                throw e;
            }
        }
    }

    static final class StagedFile extends Stage {
        final Path target;
        final boolean replace;
        final Path tmp;
        final FileChannel ch;
        final Counting out;
        final Object sourceKey;
        final Path sourcePath;
        boolean published;
        boolean durable;
        long committed;

        StagedFile(Path target, boolean replace, Path tmp, FileChannel ch, Object sourceKey, Path sourcePath) {
            this.target = target;
            this.replace = replace;
            this.tmp = tmp;
            this.ch = ch;
            this.sourceKey = sourceKey;
            this.sourcePath = sourcePath;
            this.out = new Counting(new java.io.BufferedOutputStream(Channels.newOutputStream(ch), 1 << 16), true);
        }

        @Override
        public OutputStream stream() {
            return out;
        }

        @Override
        public long commit() {
            try {
                out.flush();
                ch.force(true);
                ch.close();
            } catch (IOException e) {
                throw io(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot flush the staging file", e);
            }
            Runnable hook = testBeforePublish;
            if (hook != null) {
                hook.run();
            }
            if (aliases(target, sourceKey, sourcePath)) {
                throw aliasError(target);
            }
            if (replace) {
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    throw io(XmlErrorCode.OUTPUT_ATOMIC_UNAVAILABLE, "the file system cannot rename atomically to " + target
                            + " (no non-atomic fallback)", e);
                } catch (IOException e) {
                    throw io(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot publish " + target, e);
                }
            } else {
                // no-clobber: link(2) atomically creates the name with the complete content, or fails if it exists
                try {
                    Files.createLink(target, tmp);
                } catch (FileAlreadyExistsException e) {
                    throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, target + " appeared during the run (not replaced)",
                            XmlLocation.UNKNOWN, -1, e);
                } catch (UnsupportedOperationException e) {
                    throw new XmlException(XmlErrorCode.OUTPUT_ATOMIC_UNAVAILABLE, "the file system has no hard links: atomic "
                            + "no-clobber publication of " + target + " is impossible (use replaceExisting() or another file system)",
                            XmlLocation.UNKNOWN, -1, e);
                } catch (java.nio.file.FileSystemException e) {
                    String r = String.valueOf(e.getReason());
                    XmlErrorCode code = r.contains("not supported") || r.contains("not permitted") ? XmlErrorCode.OUTPUT_ATOMIC_UNAVAILABLE
                            : XmlErrorCode.OUTPUT_COMMIT_FAILED;
                    throw io(code, "cannot publish " + target + " without replacement (no non-atomic fallback)", e);
                } catch (IOException e) {
                    throw io(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot publish " + target, e);
                }
                try {
                    Files.delete(tmp); // the published name keeps the data
                } catch (IOException ignored) {
                    // a hidden staging name remains; content is published either way
                }
            }
            published = true;
            committed = out.n;
            durable = syncDirectory(target.getParent());
            return out.n;
        }

        @Override
        public long delivered() {
            return committed;
        }

        @Override
        public boolean durable() {
            return durable;
        }

        @Override
        public long stagingDiskBytes() {
            return out.n;
        }

        @Override
        public long stagingHeapHighWater() {
            return 1 << 16; // the staging file's write buffer
        }

        @Override
        public void discard(XmlException primary) {
            try {
                ch.close();
            } catch (IOException e) {
                suppress(primary, e);
            }
            if (!published) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException e) {
                    suppress(primary, e); // the name is unique and hidden; reported
                }
            }
        }
    }

    /** fsyncs a directory where the platform supports it (Linux, macOS); false when it cannot be confirmed. */
    static boolean syncDirectory(Path dir) {
        try (FileChannel d = FileChannel.open(dir, StandardOpenOption.READ)) {
            d.force(true);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }


    public static Stage directFile(Path target, boolean replace, Object sourceKey, Path sourcePath) {
        FileChannel ch;
        try {
            if (replace) {
                // never truncate before the identity check: open, verify, then truncate
                Object before = fileKey(target);
                if (aliases(target, sourceKey, sourcePath)) {
                    throw aliasError(target);
                }
                ch = FileChannel.open(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                Object after = fileKey(target);
                if (aliases(target, sourceKey, sourcePath) || before != null && !before.equals(after)) {
                    ch.close();
                    throw before != null && !before.equals(after) ? new XmlException(XmlErrorCode.OUTPUT_COMMIT_FAILED, target
                            + " was replaced while it was opened", XmlLocation.UNKNOWN) : aliasError(target);
                }
                ch.truncate(0);
            } else {
                ch = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            }
        } catch (FileAlreadyExistsException e) {
            throw new XmlException(XmlErrorCode.OUTPUT_EXISTS, target + " exists", XmlLocation.UNKNOWN);
        } catch (IOException e) {
            throw io(XmlErrorCode.SINK_IO_ERROR, "cannot open " + target, e);
        }
        Counting c = new Counting(new java.io.BufferedOutputStream(Channels.newOutputStream(ch), 1 << 16), false);
        return new Stage() {
            boolean closed;

            @Override
            public OutputStream stream() {
                return c;
            }

            @Override
            public long commit() {
                closed = true;
                try {
                    c.close();
                } catch (IOException e) {
                    throw io(XmlErrorCode.SINK_IO_ERROR, "cannot close " + target, e);
                }
                return c.n;
            }

            @Override
            public long delivered() {
                return c.n;
            }

            @Override
            public boolean exact() {
                return !c.failed;
            }

            @Override
            public long stagingHeapHighWater() {
                return 1 << 16; // the file's write buffer
            }

            @Override
            public void discard(XmlException primary) {
                if (closed) {
                    return;
                }
                closed = true;
                try {
                    c.close(); // provisional output stays, incomplete; the report says FAILED
                } catch (IOException e) {
                    suppress(primary, e);
                }
            }
        };
    }


    public static Stage stagedStream(OutputStream dest, long maxBytes, Path stagingDir) {
        if (stagingDir != null) {
            try {
                FileAttribute<?>[] attrs = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
                        ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                        : new FileAttribute<?>[0];
                Path tmp = Files.createTempFile(stagingDir, "xmlith-", ".staging", attrs);
                FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.READ);
                Counting c = new Counting(new java.io.BufferedOutputStream(Channels.newOutputStream(ch), 1 << 16), true);
                return new Stage() {
                    long copied;
                    boolean partial;

                    @Override
                    public OutputStream stream() {
                        return c;
                    }

                    @Override
                    public long commit() {
                        try {
                            c.flush();
                            ch.position(0);
                            ByteBuffer buf = ByteBuffer.allocate(1 << 16);
                            try {
                                while (ch.read(buf) > 0) {
                                    buf.flip();
                                    dest.write(buf.array(), 0, buf.limit());
                                    copied += buf.limit();
                                    buf.clear();
                                }
                                dest.flush();
                            } catch (IOException e) {
                                partial = true;
                                throw io(XmlErrorCode.OUTPUT_COMMIT_INCOMPLETE, "copy to the destination stream failed after at least "
                                        + copied + " bytes; the destination may hold a partial copy (a stream cannot roll back)", e);
                            }
                            return c.n;
                        } catch (IOException e) {
                            throw io(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot read the staging file", e);
                        } finally {
                            discard(null);
                        }
                    }

                    @Override
                    public long delivered() {
                        return copied;
                    }

                    @Override
                    public boolean exact() {
                        return !partial;
                    }

                    @Override
                    public long stagingDiskBytes() {
                        return c.n;
                    }

                    @Override
                    public long stagingHeapHighWater() {
                        return 2 << 16; // write buffer and commit copy buffer
                    }

                    @Override
                    public void discard(XmlException primary) {
                        try {
                            ch.close();
                        } catch (IOException e) {
                            suppress(primary, e);
                        }
                        try {
                            Files.deleteIfExists(tmp);
                        } catch (IOException e) {
                            suppress(primary, e);
                        }
                    }
                };
            } catch (IOException e) {
                throw io(XmlErrorCode.OUTPUT_COMMIT_FAILED, "cannot create a staging file in " + stagingDir, e);
            }
        }
        Memory m = new Memory(maxBytes);
        return new Stage() {
            long copied;
            boolean partial;

            @Override
            public OutputStream stream() {
                return m;
            }

            @Override
            public long commit() {
                try {
                    for (int k = 0; k < m.chunks.size(); k++) {
                        byte[] ch = m.chunks.get(k);
                        int len = k == m.chunks.size() - 1 ? m.pos : ch.length;
                        dest.write(ch, 0, len);
                        copied += len;
                    }
                    dest.flush();
                } catch (IOException e) {
                    partial = true;
                    throw io(XmlErrorCode.OUTPUT_COMMIT_INCOMPLETE, "copy to the destination stream failed after at least " + copied
                            + " bytes; the destination may hold a partial copy (a stream cannot roll back)", e);
                } finally {
                    m.chunks.clear();
                }
                return m.n;
            }

            @Override
            public long delivered() {
                return copied;
            }

            @Override
            public boolean exact() {
                return !partial;
            }

            @Override
            public long stagingHeapHighWater() {
                return m.capacity;
            }

            @Override
            public void discard(XmlException primary) {
                m.chunks.clear();
            }
        };
    }

    /**
     * Bounded chunked in-memory stage: the total chunk <em>capacity</em> never exceeds {@code max} (A small bound no longer allocates a 64 KiB–16 MiB chunk),
     * and the bound is checked before any byte is copied.
     */
    static final class Memory extends OutputStream {
        final long max;
        final List<byte[]> chunks = new ArrayList<>();
        int pos;
        long n;
        long capacity;

        Memory(long max) {
            this.max = max;
        }

        @Override
        public void write(int b) {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int o, int l) {
            Objects.checkFromIndexSize(o, l, b.length);
            if (n + l > max) {
                throw new XmlException(XmlErrorCode.OUTPUT_STAGING_LIMIT, "staged output exceeds maxStagedBytes " + max
                        + " (use a staging directory or a file target)", XmlLocation.UNKNOWN, max, null);
            }
            while (l > 0) {
                if (chunks.isEmpty() || pos == chunks.get(chunks.size() - 1).length) {
                    int size = (int) Math.min(Math.min(16L << 20, Math.max(1 << 16, n)), max - capacity);
                    chunks.add(new byte[size]);
                    capacity += size;
                    pos = 0;
                }
                byte[] ch = chunks.get(chunks.size() - 1);
                int k = Math.min(l, ch.length - pos);
                System.arraycopy(b, o, ch, pos, k);
                pos += k;
                o += k;
                l -= k;
                n += k;
            }
        }
    }


    public static Stage directStream(OutputStream dest) {
        Counting c = new Counting(dest, false);
        return new Stage() {
            @Override
            public OutputStream stream() {
                return c;
            }

            @Override
            public long commit() {
                try {
                    c.flush();
                } catch (IOException e) {
                    throw io(XmlErrorCode.SINK_IO_ERROR, "flush failed", e);
                }
                return c.n;
            }

            @Override
            public long delivered() {
                return c.n;
            }

            @Override
            public boolean exact() {
                return !c.failed;
            }

            @Override
            public void discard(XmlException primary) {
                try {
                    c.flush();
                } catch (IOException e) {
                    suppress(primary, e); // provisional output stays incomplete; the report says FAILED
                }
            }
        };
    }


    /** Transactional sink lifecycle: see {@link TransactionState}. */
    public static Stage transactional(TransactionalSink s) {
        return new Stage() {
            TransactionState state = TransactionState.OPEN;

            @Override
            public RecordSink records() {
                return s;
            }

            @Override
            public TransactionState transaction() {
                return state;
            }

            @Override
            public void finished() {
                state = TransactionState.FINISHED;
            }

            @Override
            public long commit() {
                if (state != TransactionState.FINISHED) {
                    throw new IllegalStateException("commit in state " + state);
                }
                try {
                    s.prepare();
                } catch (RuntimeException e) {
                    throw callback("prepare", e, XmlErrorCode.SINK_CALLBACK_FAILED);
                }
                state = TransactionState.PREPARED;
                try {
                    s.commit();
                } catch (RuntimeException e) {
                    state = TransactionState.COMMIT_UNKNOWN;
                    throw callback("commit", e, XmlErrorCode.OUTPUT_COMMIT_UNKNOWN);
                }
                state = TransactionState.COMMITTED;
                return 0;
            }

            @Override
            public void discard(XmlException primary) {
                if (state == TransactionState.COMMITTED || state == TransactionState.COMMIT_UNKNOWN
                        || state == TransactionState.ROLLED_BACK || state == TransactionState.ROLLBACK_FAILED) {
                    return; // a commit of unknown outcome is never rolled back or reported as rolled back
                }
                try {
                    s.rollback();
                    state = TransactionState.ROLLED_BACK;
                } catch (RuntimeException | Error e) {
                    state = TransactionState.ROLLBACK_FAILED;
                    suppress(primary, e);
                }
            }
        };
    }

    static XmlException callback(String what, RuntimeException e, XmlErrorCode code) {
        if (e instanceof XmlException x && code == XmlErrorCode.SINK_CALLBACK_FAILED) {
            return x;
        }
        String m = code == XmlErrorCode.OUTPUT_COMMIT_UNKNOWN ? "sink commit failed after it may have taken effect: the outcome is unknown "
                + "(not rolled back; reconcile with the sink): " + e : "sink " + what + " failed: " + e;
        return new XmlException(code, m, XmlLocation.UNKNOWN, -1, e);
    }

    public static Stage directSink(RecordSink s) {
        return new Stage() {
            @Override
            public RecordSink records() {
                return s;
            }

            @Override
            public long commit() {
                return 0;
            }

            @Override
            public void discard(XmlException primary) {
            }
        };
    }
}
